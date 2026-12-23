package com.kladde.app.speech

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

internal enum class VoskPack(
    val locale: String,
    val release: String,
    val approximateArchiveMb: Int,
) {
    English("en-US", "vosk-model-small-en-us-0.15", 40),
    German("de-DE", "vosk-model-small-de-0.15", 45),
    ;

    companion object {
        fun forLocale(locale: String) = entries.firstOrNull { it.locale == locale }
    }
}

internal data class ApprovedModelFile(
    val bytes: Long,
    val sha256: String,
)

/** A model from an audited artifact manifest, verified at import, in an app-owned model directory. */
internal class VerifiedVoskPack private constructor(
    val pack: VoskPack,
    val directory: File,
) {
    companion object {
        private const val MAX_FILES = 256
        private const val MAX_BYTES = 256L * 1024 * 1024
        private val hashPattern = Regex("[0-9a-f]{64}")

        internal fun fromVerifiedImport(
            pack: VoskPack,
            directory: File,
        ): VerifiedVoskPack = VerifiedVoskPack(pack, directory)

        internal fun snapshotMetadata(
            pack: VoskPack,
            appModelRoot: File,
            auditedFiles: Map<String, ApprovedModelFile>,
        ): Map<String, Pair<Long, Long>>? {
            val model = File(appModelRoot.canonicalFile, pack.release)
            if (model.canonicalFile != model.absoluteFile) return null
            val root = model.toPath()
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return null
            val meta = HashMap<String, Pair<Long, Long>>(auditedFiles.size)
            Files.walk(root).use { listing ->
                val paths = listing.iterator()
                var visited = 0
                while (paths.hasNext()) {
                    val path = paths.next()
                    if (++visited > 4 * MAX_FILES || Files.isSymbolicLink(path)) return null
                    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue
                    val key = root.relativize(path).toString().replace(File.separatorChar, '/')
                    val expected = auditedFiles[key] ?: return null
                    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
                    val size = Files.size(path)
                    if (size != expected.bytes) return null
                    meta[key] = size to Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis()
                }
            }
            return meta.takeIf { it.keys == auditedFiles.keys }
        }

        fun verify(
            pack: VoskPack,
            appModelRoot: File,
            auditedFiles: Map<String, ApprovedModelFile>,
        ): VerifiedVoskPack? {
            if (auditedFiles.isEmpty() || auditedFiles.size > MAX_FILES) return null
            if (auditedFiles.values.any { it.bytes !in 0..MAX_BYTES || !hashPattern.matches(it.sha256) } ||
                auditedFiles.values.sumOf { it.bytes } !in 1..MAX_BYTES
            ) {
                return null
            }
            val model = File(appModelRoot.canonicalFile, pack.release)
            if (model.canonicalFile != model.absoluteFile) return null
            val root = model.toPath()
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return null
            val verified = HashSet<String>()
            val buffer = ByteArray(16_384)
            Files.walk(root).use { listing ->
                val paths = listing.iterator()
                var visited = 0
                while (paths.hasNext()) {
                    val path = paths.next()
                    if (++visited > 4 * MAX_FILES || Files.isSymbolicLink(path)) return null
                    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue
                    val key = root.relativize(path).toString().replace(File.separatorChar, '/')
                    val expected = auditedFiles[key] ?: return null
                    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) != expected.bytes) return null
                    val digest = MessageDigest.getInstance("SHA-256")
                    Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
                        var remaining = expected.bytes
                        while (remaining > 0) {
                            val size = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                            if (size <= 0) return null
                            digest.update(buffer, 0, size)
                            remaining -= size
                        }
                        if (input.read() != -1) return null
                    }
                    val bytes =
                        expected.sha256
                            .chunked(2)
                            .map { it.toInt(16).toByte() }
                            .toByteArray()
                    if (!MessageDigest.isEqual(digest.digest(), bytes)) return null
                    verified += key
                }
            }
            return VerifiedVoskPack(pack, model).takeIf { verified == auditedFiles.keys }
        }
    }
}
