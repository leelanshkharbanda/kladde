package com.kladde.app.vault

import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ

internal fun metadataMarker(path: Path): Path = path.resolveSibling("${path.fileName}.created")

internal fun publishMetadataFile(
    path: Path,
    bytes: ByteArray,
) {
    val dir = Files.createDirectories(path.parent)
    val marker = metadataMarker(path)
    val hasMarker = !Files.notExists(marker, NOFOLLOW_LINKS)
    if (hasMarker) {
        check(Files.isRegularFile(marker))
    } else {
        dir.parent?.let(::syncDirectory)
    }
    val staged = Files.createTempFile(dir, "vault-metadata-", ".tmp")
    try {
        FileOutputStream(staged.toFile()).use {
            it.write(bytes)
            it.fd.sync()
        }
        Files.move(staged, path, ATOMIC_MOVE, REPLACE_EXISTING)
        syncDirectory(dir)
        if (!hasMarker) {
            try {
                Files.createFile(marker)
            } catch (_: FileAlreadyExistsException) {
                check(Files.isRegularFile(marker))
            }
            syncDirectory(dir)
        }
    } finally {
        Files.deleteIfExists(staged)
    }
}

internal fun syncDirectory(dir: Path) = FileChannel.open(dir, READ).use { it.force(true) }
