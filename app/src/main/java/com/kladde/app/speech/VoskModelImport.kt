package com.kladde.app.speech

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlin.coroutines.CoroutineContext

internal data class AuditedVoskArchive(
    val pack: VoskPack,
    val bytes: Long,
    val sha256: String,
    val files: Map<String, ApprovedModelFile>,
) {
    init {
        require(bytes in 1..(80L * 1024 * 1024) && SHA256_HEX.matches(sha256))
        require(files.size in 1..256 && files.keys.all(::modelPath))
        require(files.values.all { it.bytes in 0..MAX_CONTENT_BYTES && SHA256_HEX.matches(it.sha256) })
        require(files.values.sumOf { it.bytes } in 1..MAX_CONTENT_BYTES)
    }

    private companion object {
        private const val MAX_CONTENT_BYTES = 256L * 1024 * 1024
        private val SHA256_HEX = Regex("[a-f0-9]{64}")
        private val SEGMENT = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")

        fun modelPath(path: String) = path.length <= 512 && path.split('/').all(SEGMENT::matches)
    }
}

internal sealed interface ModelImportResult {
    data class Ready(
        val model: VerifiedVoskPack,
    ) : ModelImportResult

    data object UnexpectedFile : ModelImportResult

    data object ExistingModelInvalid : ModelImportResult

    data object StorageUnavailable : ModelImportResult
}

/** Imports only a caller-selected, independently audited archive into app-owned no-backup storage. */
internal class VoskModelImport(
    private val modelRoot: File,
) {
    suspend fun import(
        audit: AuditedVoskArchive,
        openSelected: () -> InputStream?,
    ): ModelImportResult = withContext(Dispatchers.IO) { install(audit, openSelected, currentCoroutineContext()) }

    private fun install(
        audit: AuditedVoskArchive,
        openSelected: () -> InputStream?,
        cancellation: CoroutineContext,
    ): ModelImportResult {
        cancellation.ensureActive()
        val root =
            try {
                modelRoot.canonicalFile
            } catch (_: IOException) {
                return ModelImportResult.StorageUnavailable
            }
        if (!root.isDirectory && !root.mkdirs()) return ModelImportResult.StorageUnavailable
        val model = File(root, audit.pack.release)
        if (Files.exists(model.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            return verified(audit, root) ?: ModelImportResult.ExistingModelInvalid
        }
        val stage =
            try {
                Files.createTempDirectory(root.toPath(), "model-import-").toFile()
            } catch (_: IOException) {
                return ModelImportResult.StorageUnavailable
            }
        try {
            val zip = File(stage, "archive.zip")
            val input = openSelected() ?: return ModelImportResult.UnexpectedFile
            val digest = MessageDigest.getInstance("SHA-256")
            input.use { reader ->
                zip.outputStream().use { out ->
                    copyExact(reader, audit.bytes, digest, cancellation) { buffer, size -> out.write(buffer, 0, size) }
                }
            }
            if (digest.finishHex() != audit.sha256) return ModelImportResult.UnexpectedFile
            val unpacked = File(stage, audit.pack.release)
            if (!unpacked.mkdir()) return ModelImportResult.StorageUnavailable
            if (!extract(zip, unpacked, audit, cancellation)) {
                return ModelImportResult.UnexpectedFile
            }
            cancellation.ensureActive()
            try {
                Files.move(unpacked.toPath(), model.toPath(), ATOMIC_MOVE)
            } catch (_: FileAlreadyExistsException) {
                return verified(audit, root) ?: ModelImportResult.ExistingModelInvalid
            }
            return ModelImportResult.Ready(VerifiedVoskPack.fromVerifiedImport(audit.pack, model))
        } catch (_: EOFException) {
            return ModelImportResult.UnexpectedFile
        } catch (_: java.util.zip.ZipException) {
            return ModelImportResult.UnexpectedFile
        } catch (_: IOException) {
            return ModelImportResult.StorageUnavailable
        } catch (_: SecurityException) {
            return ModelImportResult.StorageUnavailable
        } finally {
            stage.deleteRecursively()
        }
    }

    private fun extract(
        archive: File,
        target: File,
        audit: AuditedVoskArchive,
        cancellation: CoroutineContext,
    ): Boolean {
        val seen = HashSet<String>()
        val prefix = audit.pack.release + "/"
        var entries = 0
        ZipInputStream(archive.inputStream().buffered()).use { zip ->
            while (true) {
                cancellation.ensureActive()
                val entry = zip.nextEntry ?: break
                if (++entries > audit.files.size * 8 || !entry.name.startsWith(prefix)) return false
                val path = entry.name.removePrefix(prefix)
                if (entry.isDirectory) {
                    if (path.isNotEmpty() && audit.files.keys.none { it.startsWith(path) }) return false
                    zip.closeEntry()
                    continue
                }
                val expected = audit.files[path] ?: return false
                if (!seen.add(path) || (entry.size != -1L && entry.size != expected.bytes)) return false
                val file = File(target, path)
                val parent = file.parentFile ?: return false
                if (!parent.isDirectory && !parent.mkdirs()) return false
                val fileDigest = MessageDigest.getInstance("SHA-256")
                BufferedOutputStream(Files.newOutputStream(file.toPath(), CREATE_NEW, WRITE), 64 * 1024).use { out ->
                    copyExact(zip, expected.bytes, fileDigest, cancellation) { buffer, size -> out.write(buffer, 0, size) }
                }
                if (fileDigest.finishHex() != expected.sha256) return false
                zip.closeEntry()
            }
        }
        return seen == audit.files.keys
    }

    private fun copyExact(
        input: InputStream,
        bytes: Long,
        digest: MessageDigest?,
        cancellation: CoroutineContext,
        write: (ByteArray, Int) -> Unit,
    ) {
        val buffer = ByteArray(64 * 1024)
        var remaining = bytes
        while (remaining > 0) {
            cancellation.ensureActive()
            val size = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (size <= 0) throw EOFException("Unexpected model payload size")
            digest?.update(buffer, 0, size)
            write(buffer, size)
            remaining -= size
        }
        if (input.read() != -1) throw EOFException("Unexpected model payload size")
    }

    private fun verified(
        audit: AuditedVoskArchive,
        root: File,
    ) = VerifiedVoskPack.verify(audit.pack, root, audit.files)?.let { ModelImportResult.Ready(it) }

    private fun MessageDigest.finishHex() = digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
