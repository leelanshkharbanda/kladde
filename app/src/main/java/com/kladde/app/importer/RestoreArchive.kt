package com.kladde.app.importer

import com.kladde.app.backup.BackupCollection
import com.kladde.app.backup.BackupManifest
import com.kladde.app.backup.BackupMemberDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.pgpainless.PGPainless
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.util.Passphrase
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal enum class RestoreIssue { UNREADABLE, UNSUPPORTED_VERSION, INVALID_CONTENT, NO_STAGING_SPACE }

internal class RestoreRejected(
    val issue: RestoreIssue,
) : IOException("Backup rejected")

internal interface RestoreArchiveSink {
    suspend fun addRecord(
        collection: BackupCollection,
        value: JsonObject,
    )

    suspend fun stageOriginal(
        id: String,
        source: InputStream,
    )
}

internal fun rejectUnless(valid: Boolean) {
    if (!valid) throw RestoreRejected(RestoreIssue.INVALID_CONTENT)
}

internal val portableId = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")

internal object RestoreArchive {
    private const val MANIFEST = "manifest.json"
    private const val BUFFER_SIZE = 32 * 1024
    private const val IO_BUFFER_SIZE = 64 * 1024
    private const val MAX_RECORD_BYTES = 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 16 * 1024 * 1024
    private const val MAX_MEMBER_BYTES = 128L * 1024 * 1024
    private const val MAX_EXPANDED_BYTES = 2L * 1024 * 1024 * 1024
    private const val MAX_SOURCE_BYTES = MAX_EXPANDED_BYTES + 32L * 1024 * 1024
    private const val MAX_MEMBERS = 100_000
    private const val MAX_ROWS = 2_000_000
    private val json = Json { ignoreUnknownKeys = false }
    private val knownRecords = BackupCollection.entries.associateBy(BackupCollection::member)

    @Suppress("DEPRECATION")
    suspend fun read(
        encrypted: InputStream,
        password: CharArray,
        sink: RestoreArchiveSink,
        supportedSchemas: IntRange,
    ): BackupManifest {
        val secret = password.copyOf()
        val passphrase = Passphrase(secret)
        val scope = currentCoroutineContext()
        val api = PGPainless.getInstance()
        val expanded = ByteBound(MAX_EXPANDED_BYTES)
        val inputBudget = ByteBound(MAX_SOURCE_BYTES)
        val actual = linkedMapOf<String, BackupMemberDigest>()
        val counts = linkedMapOf<String, Int>()
        var expected: BackupManifest? = null
        var rows = 0
        val scratch = ByteArray(BUFFER_SIZE)
        var reachedOriginals = false
        try {
            val file = MeasuredInput(encrypted, inputBudget, null, scope::ensureActive)
            val bufferedInput = BufferedInputStream(file, IO_BUFFER_SIZE)
            val options = ConsumerOptions.get(api).addMessagePassphrase(passphrase)
            val opened = api.processMessage().onInputStream(bufferedInput).withOptions(options)
            opened.use { message ->
                ZipInputStream(message.leaveOpen()).use { zip ->
                    while (true) {
                        scope.ensureActive()
                        val entry = zip.nextEntry ?: break
                        val name = entry.name
                        val collection = knownRecords[name]
                        validateNextMember(name, entry.isDirectory, expected != null, actual.keys)
                        val member = ByteBound(if (name == MANIFEST) MAX_MANIFEST_BYTES.toLong() else MAX_MEMBER_BYTES)
                        val digest = MessageDigest.getInstance("SHA-256")
                        val source = MeasuredInput(zip, member, digest, scope::ensureActive, expanded)
                        when {
                            collection != null -> {
                                rejectUnless(!reachedOriginals)
                                val count =
                                    jsonl(source) { item ->
                                        scope.ensureActive()
                                        rejectUnless(++rows <= MAX_ROWS)
                                        sink.addRecord(collection, item)
                                    }
                                counts[collection.path] = count
                            }

                            name.startsWith("media/") -> {
                                val id = name.removePrefix("media/")
                                rejectUnless(portableId.matches(id) && BackupCollection.Media.path in counts)
                                reachedOriginals = true
                                sink.stageOriginal(id, source)
                                rejectUnless(source.read() == -1 && member.count > 0)
                            }

                            name == MANIFEST -> {
                                val contents = ByteArrayOutputStream()
                                drain(source, scratch) { size -> contents.write(scratch, 0, size) }
                                val bytes = contents.toByteArray()
                                try {
                                    expected =
                                        json.decodeFromString(
                                            BackupManifest.serializer(),
                                            bytes.decodeToString(throwOnInvalidSequence = true),
                                        )
                                } finally {
                                    bytes.fill(0)
                                }
                            }

                            else -> {
                                throw RestoreRejected(RestoreIssue.INVALID_CONTENT)
                            }
                        }
                        if (name != MANIFEST) actual[name] = BackupMemberDigest(member.count, digest.digest().toHexString())
                        zip.closeEntry()
                    }
                }
                // Consume the encapsulated ZIP directory and finish PGPainless before trusting anything staged.
                drain(message, scratch) { count -> expanded.add(count) }
            }
            rejectUnless(opened.metadata.isEncrypted)
            val manifest = expected ?: throw RestoreRejected(RestoreIssue.INVALID_CONTENT)
            if (manifest.formatVersion != 1 || manifest.roomSchemaVersion !in supportedSchemas) {
                throw RestoreRejected(RestoreIssue.UNSUPPORTED_VERSION)
            }
            val required =
                BackupCollection.entries
                    .filter {
                        manifest.roomSchemaVersion >= 4 || it != BackupCollection.PersonNoteDraft
                    }.mapTo(hashSetOf(), BackupCollection::path)
            rejectUnless(
                manifest.snapshotUtcMs > 0 && counts.keys.containsAll(required) &&
                    manifest.collectionCounts == counts && manifest.members == actual,
            )
            return manifest
        } finally {
            scratch.fill(0)
            passphrase.clear()
            secret.fill('\u0000')
        }
    }

    internal fun validateNextMember(
        name: String,
        isDirectory: Boolean,
        manifestSeen: Boolean,
        seen: Set<String>,
    ) {
        rejectUnless(!isDirectory && !manifestSeen && name !in seen)
        rejectUnless(if (name == MANIFEST) seen.size <= MAX_MEMBERS - 1 else seen.size < MAX_MEMBERS - 1)
    }

    private suspend fun jsonl(
        source: InputStream,
        save: suspend (JsonObject) -> Unit,
    ): Int {
        val chunk = ByteArray(BUFFER_SIZE)
        var line = ByteArray(4096)
        var used = 0
        var rows = 0
        try {
            while (true) {
                val read = source.read(chunk)
                if (read == -1) break
                rejectUnless(read > 0)
                var offset = 0
                while (offset < read) {
                    var nl = -1
                    for (i in offset until read) {
                        if (chunk[i] == '\n'.code.toByte()) {
                            nl = i
                            break
                        }
                    }
                    if (nl >= 0) {
                        val segmentLen = nl - offset
                        if (used == 0) {
                            rejectUnless(segmentLen in 1..MAX_RECORD_BYTES)
                            val item =
                                json.parseToJsonElement(
                                    chunk.decodeToString(offset, nl, throwOnInvalidSequence = true),
                                )
                            rejectUnless(item is JsonObject)
                            save(item as JsonObject)
                            rows += 1
                        } else {
                            rejectUnless(segmentLen <= MAX_RECORD_BYTES - used)
                            if (used + segmentLen > line.size) {
                                val nextCap = minOf(MAX_RECORD_BYTES, maxOf(line.size * 2, used + segmentLen))
                                val grown = line.copyOf(nextCap)
                                line.fill(0)
                                line = grown
                            }
                            System.arraycopy(chunk, offset, line, used, segmentLen)
                            used += segmentLen
                            val item =
                                json.parseToJsonElement(
                                    line.decodeToString(0, used, throwOnInvalidSequence = true),
                                )
                            rejectUnless(item is JsonObject)
                            save(item as JsonObject)
                            line.fill(0, 0, used)
                            used = 0
                            rows += 1
                        }
                        offset = nl + 1
                    } else {
                        val segmentLen = read - offset
                        rejectUnless(segmentLen <= MAX_RECORD_BYTES - used)
                        if (used + segmentLen > line.size) {
                            val nextCap = minOf(MAX_RECORD_BYTES, maxOf(line.size * 2, used + segmentLen))
                            val grown = line.copyOf(nextCap)
                            line.fill(0)
                            line = grown
                        }
                        System.arraycopy(chunk, offset, line, used, segmentLen)
                        used += segmentLen
                        offset = read
                    }
                }
            }
            rejectUnless(used == 0)
            return rows
        } finally {
            chunk.fill(0)
            line.fill(0)
        }
    }

    private fun drain(
        input: InputStream,
        buffer: ByteArray,
        accept: (Int) -> Unit,
    ) {
        while (true) {
            val size = input.read(buffer)
            if (size == -1) return
            rejectUnless(size > 0)
            accept(size)
        }
    }

    internal class ByteBound(
        private val max: Long,
    ) {
        var count = 0L
            private set

        fun add(size: Int) {
            rejectUnless(size >= 0 && count <= max - size)
            count += size
        }
    }

    private class MeasuredInput(
        input: InputStream,
        private val bound: ByteBound,
        private val digest: MessageDigest?,
        private val ensureActive: () -> Unit,
        private val total: ByteBound? = null,
    ) : FilterInputStream(input) {
        override fun read(): Int {
            ensureActive()
            val value = super.read()
            if (value >= 0) {
                bound.add(1)
                total?.add(1)
                digest?.update(value.toByte())
            }
            return value
        }

        override fun read(
            bytes: ByteArray,
            offset: Int,
            count: Int,
        ): Int {
            ensureActive()
            val read = super.read(bytes, offset, count)
            if (read > 0) {
                bound.add(read)
                total?.add(read)
                digest?.update(bytes, offset, read)
            }
            return read
        }

        override fun skip(n: Long): Long = 0

        override fun close() = Unit
    }

    private fun InputStream.leaveOpen() =
        object : FilterInputStream(this) {
            override fun close() = Unit
        }
}
