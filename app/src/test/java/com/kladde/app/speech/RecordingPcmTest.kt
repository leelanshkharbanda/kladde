package com.kladde.app.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RecordingPcmTest {
    @Test
    fun classicK35HeaderExposesOnlyDeclaredMonoSamples() {
        val input = wav()
        val pcm = checkNotNull(RecordingPcm.open(input.inputStream(), input.size.toLong()))
        val chunk = ByteArray(2)
        assertEquals(2, pcm.read(chunk))
        assertArrayEquals(byteArrayOf(1, 0), chunk)
        assertTrue(pcm.fullyRead)
        assertEquals(-1, pcm.read(chunk))
    }

    @Test
    fun truncatedAudioAndWrongFormatAreNotSpeechInputs() {
        val wrongRate = wav(rate = 48_000)
        assertNull(RecordingPcm.open(wrongRate.inputStream(), wrongRate.size.toLong()))
        val valid = wav()
        assertNull(RecordingPcm.open(valid.inputStream(), valid.size.toLong() + 2L))
        val short = valid.copyOf(valid.size - 1)
        val pcm = checkNotNull(RecordingPcm.open(short.inputStream(), valid.size.toLong()))
        assertThrows(EOFException::class.java) { pcm.read(ByteArray(2)) }
    }

    private fun wav(rate: Int = 16_000): ByteArray =
        ByteBuffer
            .allocate(46)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".encodeToByteArray())
            .putInt(38)
            .put("WAVEfmt ".encodeToByteArray())
            .putInt(16)
            .putShort(1.toShort())
            .putShort(1.toShort())
            .putInt(rate)
            .putInt(rate * 2)
            .putShort(2.toShort())
            .putShort(16.toShort())
            .put("data".encodeToByteArray())
            .putInt(2)
            .putShort(1.toShort())
            .array()
}
