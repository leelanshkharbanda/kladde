package com.kladde.app.photos

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DraftCameraInputTest {
    @get:Rule val scratch = TemporaryFolder()

    @Test
    fun acceptedOutputCanBeReadAfterItsNameIsRemoved() {
        val picture = scratch.newFile("accepted.jpg")
        val synthetic = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 7, 8)
        picture.writeBytes(synthetic)

        val readOnly = takeCameraOutput(picture, accepted = true)
        assertNotNull(readOnly)
        checkNotNull(readOnly).use {
            assertFalse(picture.exists())
            assertArrayEquals(synthetic, it.readBytes())
        }
        assertNull(takeCameraOutput(picture, accepted = true))
    }

    @Test
    fun cancellationDeletesEvenIfTheExternalCameraWroteBytes() {
        val picture = scratch.newFile("cancelled.jpg")
        picture.writeBytes(byteArrayOf(1, 2, 3))

        assertNull(takeCameraOutput(picture, accepted = false))
        assertFalse(picture.exists())
    }

    @Test
    fun anUnexpectedMissingOutputIsNotImported() {
        assertNull(takeCameraOutput(File(scratch.root, "missing.jpg"), accepted = true))
    }
}
