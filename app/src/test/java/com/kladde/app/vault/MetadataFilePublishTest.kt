package com.kladde.app.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

class MetadataFilePublishTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun firstPublishAndUpdateKeepTheMarkerAndReplaceTheBytes() {
        val path =
            temporary.root
                .toPath()
                .resolve("settings")
                .resolve("preferences.txt")
        val marker = metadataMarker(path)
        assertFalse(Files.exists(path))
        assertFalse(Files.exists(marker))

        val initial = "colour=blue".encodeToByteArray()
        publishMetadataFile(path, initial)
        assertArrayEquals(initial, Files.readAllBytes(path))
        assertTrue(Files.isRegularFile(marker))
        assertEquals(0L, Files.size(marker))

        val revised = "colour=green".encodeToByteArray()
        publishMetadataFile(path, revised)
        assertArrayEquals(revised, Files.readAllBytes(path))
        assertTrue(Files.isRegularFile(marker))
        assertNoStageFiles(path.parent)
    }

    @Test
    fun firstMoveFailureDoesNotLeaveAMarkerOrChangeThePreviousTarget() {
        val dir = temporary.newFolder("fixture").toPath()
        val path = dir.resolve("unreplaceable")
        Files.createDirectory(path)
        val ordinaryContent = Files.writeString(path.resolve("keep.txt"), "keep this")

        assertThrows(IOException::class.java) {
            publishMetadataFile(path, "next settings".encodeToByteArray())
        }

        assertEquals("keep this", Files.readString(ordinaryContent))
        assertFalse(Files.exists(metadataMarker(path)))
        assertNoStageFiles(dir)
    }

    @Test
    fun moveFailureWithARegularMarkerKeepsThatMarker() {
        val dir = temporary.newFolder("fixture").toPath()
        val path = dir.resolve("unreplaceable")
        Files.createDirectory(path)
        Files.writeString(path.resolve("keep.txt"), "keep this")
        val marker = Files.writeString(metadataMarker(path), "existing marker")

        assertThrows(IOException::class.java) {
            publishMetadataFile(path, "next settings".encodeToByteArray())
        }

        assertEquals("existing marker", Files.readString(marker))
        assertNoStageFiles(dir)
    }

    @Test
    fun nonregularMarkerFailsBeforeCurrentBytesAreReplaced() {
        val dir = temporary.newFolder("fixture").toPath()
        val path = Files.writeString(dir.resolve("preferences.txt"), "original")
        val marker = Files.createDirectory(metadataMarker(path))

        assertThrows(IllegalStateException::class.java) {
            publishMetadataFile(path, "updated".encodeToByteArray())
        }

        assertEquals("original", Files.readString(path))
        assertTrue(Files.isDirectory(marker))
        assertNoStageFiles(dir)
    }

    @Test
    fun danglingMarkerBlocksReplacementButALinkToARegularMarkerStillWorks() {
        val dir = temporary.newFolder("fixture").toPath()
        val path = Files.writeString(dir.resolve("preferences.txt"), "original")
        val target = dir.resolve("marker-target.txt")
        val marker = Files.createSymbolicLink(metadataMarker(path), target)

        assertThrows(IllegalStateException::class.java) {
            publishMetadataFile(path, "updated".encodeToByteArray())
        }
        assertEquals("original", Files.readString(path))
        assertTrue(Files.isSymbolicLink(marker))
        assertFalse(Files.exists(target))
        assertNoStageFiles(dir)

        Files.writeString(target, "existing marker")
        publishMetadataFile(path, "updated".encodeToByteArray())
        assertEquals("updated", Files.readString(path))
        assertEquals("existing marker", Files.readString(marker))
        assertTrue(Files.isSymbolicLink(marker))
        assertNoStageFiles(dir)
    }

    private fun assertNoStageFiles(dir: Path) {
        assertFalse(Files.list(dir).use { files -> files.anyMatch { it.fileName.toString().endsWith(".tmp") } })
    }
}
