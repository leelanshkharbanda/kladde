package com.kladde.app.backup

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.bouncycastle.openpgp.api.MessageEncryptionMechanism
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.SymmetricKeyAlgorithm
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.util.Passphrase
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
internal data class BackupMemberDigest(
    val byteCount: Long,
    val sha256Hex: String,
)

@Serializable
internal data class BackupManifest(
    val formatVersion: Int,
    val roomSchemaVersion: Int,
    val snapshotUtcMs: Long,
    val collectionCounts: Map<String, Int>,
    val members: Map<String, BackupMemberDigest>,
)

internal enum class BackupCollection(
    val path: String,
) {
    Entry("entry"),
    Place("entry_place"),
    Draft("draft"),
    DraftMedia("draft_media"),
    Media("media"),
    EntryMedia("entry_media"),
    Transcript("transcript"),
    Profile("profile"),
    Person("person"),
    Mention("mention"),
    NoteCategory("note_category"),
    PersonNote("person_note"),
    PersonNoteDraft("person_note_draft"),
    Tag("tag"),
    EntryTag("entry_tag"),
    TagSpan("tag_span"),
    Visit("visit"),
    Reminder("reminder"),
    Preferences("preferences"),
    ;

    val member get() = "records/$path.jsonl"
}

internal data class BackupOriginal(
    val id: String,
    val bytes: Long,
)

internal interface BackupRecordSnapshot {
    val schemaVersion: Int
    val utcMillis: Long

    suspend fun records(
        collection: BackupCollection,
        emit: suspend (JsonObject) -> Unit,
    )
}

internal interface BackupMediaSnapshot {
    val originals: List<BackupOriginal>

    suspend fun openOriginal(id: String): InputStream
}

internal fun interface BackupSnapshotReader {
    suspend fun withSnapshot(
        writeRecords: suspend (BackupRecordSnapshot) -> Unit,
        writeMedia: suspend (BackupMediaSnapshot) -> BackupManifest,
    ): BackupManifest
}

internal class InvalidBackupException : IOException("The backup did not pass read-back verification")

/** The K02-compatible binary PGPainless stream encloses the archive; no member is staged on disk. */
internal object BackupArchive {
    private const val FORMAT = 1
    private const val MANIFEST = "manifest.json"
    private const val BUFFER_BYTES = 32 * 1024
    private const val IO_BUFFER_BYTES = 64 * 1024
    private const val MAX_MEMBER_BYTES = 128L * 1024 * 1024
    private const val MAX_ARCHIVE_BYTES = 2L * 1024 * 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 16 * 1024 * 1024
    private const val MAX_MEMBER_COUNT = 100_000
    private val idPattern = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    private val json =
        Json {
            encodeDefaults = true
            ignoreUnknownKeys = false
        }
    private val knownCollections = BackupCollection.entries.associateBy(BackupCollection::member)

    suspend fun write(
        output: OutputStream,
        secret: CharArray,
        reader: BackupSnapshotReader,
        onBytes: (Long) -> Unit,
    ): BackupManifest =
        withPassphrase(secret) { passphrase ->
            val api = PGPainless.getInstance()
            val encryption =
                EncryptionOptions
                    .encryptCommunications(api)
                    .addMessagePassphrase(passphrase)
                    .overrideEncryptionMechanism(MessageEncryptionMechanism.integrityProtected(SymmetricKeyAlgorithm.AES_256.algorithmId))
            val options = ProducerOptions.encrypt(encryption).setAsciiArmor(false)
            val counts = linkedMapOf<String, Int>()
            val index = linkedMapOf<String, BackupMemberDigest>()
            val budget = ArchiveBudget()
            val scratch = ByteArray(BUFFER_BYTES)
            try {
                val bufferedOut = BufferedOutputStream(output.withoutClosing(), IO_BUFFER_BYTES)
                val manifest =
                    api.generateMessage().onOutputStream(bufferedOut).withOptions(options).use { encrypted ->
                        ZipOutputStream(BufferedOutputStream(encrypted.withoutClosing(), BUFFER_BYTES)).use { zip ->
                            var schemaVersion = 0
                            var snapshotUtcMs = 0L
                            reader.withSnapshot(
                                writeRecords = { snapshot ->
                                    schemaVersion = snapshot.schemaVersion
                                    snapshotUtcMs = snapshot.utcMillis
                                    checkArchive(schemaVersion > 0 && snapshotUtcMs > 0)
                                    for (collection in BackupCollection.entries) {
                                        currentCoroutineContext().ensureActive()
                                        val name = collection.member
                                        val member = MemberDigest(MAX_MEMBER_BYTES, budget)
                                        var count = 0
                                        zip.putNextEntry(ZipEntry(name))
                                        snapshot.records(collection) { record ->
                                            currentCoroutineContext().ensureActive()
                                            val bytes = json.encodeToString(JsonObject.serializer(), record).encodeToByteArray()
                                            try {
                                                member.update(bytes, bytes.size)
                                                zip.write(bytes)
                                                member.newline()
                                                zip.write('\n'.code)
                                                count = Math.addExact(count, 1)
                                            } finally {
                                                bytes.fill(0)
                                            }
                                        }
                                        zip.closeEntry()
                                        index[name] = member.finish()
                                        counts[collection.path] = count
                                        onBytes(budget.bytes)
                                    }
                                },
                                writeMedia = { snapshot ->
                                    val originals = snapshot.originals
                                    checkArchive(originals.size <= MAX_MEMBER_COUNT - BackupCollection.entries.size - 1)
                                    // Owned photos and compressed audio rarely shrink under DEFLATE; skip wasting CPU.
                                    zip.setLevel(Deflater.NO_COMPRESSION)
                                    for (original in originals) {
                                        checkArchive(idPattern.matches(original.id) && original.bytes in 1..MAX_MEMBER_BYTES)
                                        val name = "media/${original.id}"
                                        checkArchive(name !in index)
                                        val member = MemberDigest(original.bytes, budget)
                                        zip.putNextEntry(ZipEntry(name))
                                        snapshot.openOriginal(original.id).use { input ->
                                            copy(input, scratch) { size ->
                                                member.update(scratch, size)
                                                zip.write(scratch, 0, size)
                                                onBytes(budget.bytes)
                                            }
                                        }
                                        zip.closeEntry()
                                        val measured = member.finish()
                                        checkArchive(measured.byteCount == original.bytes)
                                        index[name] = measured
                                    }
                                    zip.setLevel(Deflater.DEFAULT_COMPRESSION)
                                    val manifest = BackupManifest(FORMAT, schemaVersion, snapshotUtcMs, counts, index)
                                    val bytes = json.encodeToString(BackupManifest.serializer(), manifest).encodeToByteArray()
                                    try {
                                        checkArchive(bytes.size <= MAX_MANIFEST_BYTES)
                                        budget.add(bytes.size)
                                        zip.putNextEntry(ZipEntry(MANIFEST))
                                        zip.write(bytes)
                                        zip.closeEntry()
                                    } finally {
                                        bytes.fill(0)
                                    }
                                    manifest
                                },
                            )
                        }
                    }
                bufferedOut.flush()
                output.flush()
                manifest
            } finally {
                scratch.fill(0)
            }
        }

    /** Reopens the written artifact through the library and verifies every expected member, then reaches authenticated EOF. */
    suspend fun verify(
        input: InputStream,
        secret: CharArray,
        expected: BackupManifest,
    ): Unit =
        withPassphrase(secret) { passphrase ->
            val api = PGPainless.getInstance()
            val options = ConsumerOptions.get(api).addMessagePassphrase(passphrase)
            val decrypted =
                api
                    .processMessage()
                    .onInputStream(BufferedInputStream(input.withoutClosing(), IO_BUFFER_BYTES))
                    .withOptions(options)
            val budget = ArchiveBudget()
            val scratch = ByteArray(BUFFER_BYTES)
            try {
                val checked = linkedSetOf<String>()
                var manifest: BackupManifest? = null
                decrypted.use { message ->
                    ZipInputStream(message.withoutClosing()).use { zip ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val entry = zip.nextEntry ?: break
                            checkArchive(!entry.isDirectory && manifest == null && checked.add(entry.name))
                            if (entry.name == MANIFEST) {
                                val bytes = ByteArrayOutputStream()
                                copy(zip, scratch) { size ->
                                    budget.add(size)
                                    checkArchive(bytes.size() <= MAX_MANIFEST_BYTES - size)
                                    bytes.write(scratch, 0, size)
                                }
                                val raw = bytes.toByteArray()
                                try {
                                    manifest =
                                        json.decodeFromString(
                                            BackupManifest.serializer(),
                                            raw.decodeToString(throwOnInvalidSequence = true),
                                        )
                                } finally {
                                    raw.fill(0)
                                }
                            } else {
                                val wanted = expected.members[entry.name] ?: throw InvalidBackupException()
                                val member = MemberDigest(wanted.byteCount, budget)
                                val collection = knownCollections[entry.name]
                                var lineCount = 0
                                var lastByte = 0
                                copy(zip, scratch) { size ->
                                    member.update(scratch, size)
                                    if (collection != null) {
                                        for (i in 0 until size) if (scratch[i] == '\n'.code.toByte()) lineCount++
                                        lastByte = scratch[size - 1].toInt()
                                    }
                                }
                                checkArchive(member.finish() == wanted)
                                if (collection != null) {
                                    checkArchive(lineCount == expected.collectionCounts[collection.path])
                                    checkArchive(wanted.byteCount == 0L || lastByte == '\n'.code)
                                }
                            }
                            zip.closeEntry()
                        }
                    }
                    // ZipInputStream stops at its directory. Finish the PGPainless message before using its metadata.
                    copy(message, scratch) { size -> budget.add(size) }
                }
                checkArchive(decrypted.metadata.isEncrypted)
                checkArchive(manifest == expected && checked == expected.members.keys + MANIFEST)
            } finally {
                scratch.fill(0)
            }
        }

    @Suppress("DEPRECATION")
    private suspend fun <T> withPassphrase(
        secret: CharArray,
        body: suspend (Passphrase) -> T,
    ): T {
        checkArchive(secret.isNotEmpty())
        val copy = secret.copyOf()
        val passphrase = Passphrase(copy)
        return try {
            body(passphrase)
        } finally {
            passphrase.clear()
            copy.fill('\u0000')
        }
    }

    private suspend fun copy(
        source: InputStream,
        buffer: ByteArray,
        consume: (Int) -> Unit,
    ) {
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = source.read(buffer)
            if (n == -1) return
            checkArchive(n > 0)
            consume(n)
        }
    }

    private class ArchiveBudget(
        var bytes: Long = 0,
    ) {
        fun add(size: Int) {
            checkArchive(size >= 0 && bytes <= MAX_ARCHIVE_BYTES - size)
            bytes += size
        }
    }

    private class MemberDigest(
        private val limit: Long,
        private val archive: ArchiveBudget,
    ) {
        private var size = 0L
        private val digest = MessageDigest.getInstance("SHA-256")

        fun update(
            bytes: ByteArray,
            count: Int,
        ) {
            advance(count)
            digest.update(bytes, 0, count)
        }

        fun newline() {
            advance(1)
            digest.update('\n'.code.toByte())
        }

        fun finish() = BackupMemberDigest(size, digest.digest().toHexString())

        private fun advance(count: Int) {
            checkArchive(size <= limit - count)
            archive.add(count)
            size += count
        }
    }

    private fun checkArchive(condition: Boolean) {
        if (!condition) throw InvalidBackupException()
    }

    private fun InputStream.withoutClosing() =
        object : FilterInputStream(this) {
            override fun close() = Unit
        }

    private fun OutputStream.withoutClosing() =
        object : FilterOutputStream(this) {
            override fun write(
                bytes: ByteArray,
                offset: Int,
                count: Int,
            ) = out.write(bytes, offset, count)

            override fun close() = out.flush()
        }
}
