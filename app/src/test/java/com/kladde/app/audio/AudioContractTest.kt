package com.kladde.app.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioContractTest {
    @Test
    fun ownerStillNeedsAnOutcomeWhenSystemFinishedTheTakeBeforeTheVaultCloses() {
        assertTrue(VoiceCaptureState.Review(4_100L, interrupted = true).hasUnkeptOutcome)
        assertTrue(VoiceCaptureState.Review(4_100L, interrupted = false).hasUnkeptOutcome)
        assertTrue(VoiceCaptureState.Failed.hasUnkeptOutcome)
        assertFalse(VoiceCaptureState.Idle.hasUnkeptOutcome)
        assertFalse(VoiceCaptureState.Saving.hasUnkeptOutcome)
    }

    @Test
    fun unrelatedSilencedRecordingDoesNotInterruptOurCapture() {
        val configurations = listOf(102 to true, 101 to false)
        assertFalse(configurations.hasSilencedRecording(101, { it.first }, { it.second }))
    }

    @Test
    fun ourSilencedRecordingInterruptsEvenWithAnotherActiveSession() {
        val configurations = listOf(102 to false, 101 to true)
        assertTrue(configurations.hasSilencedRecording(101, { it.first }, { it.second }))
    }

    @Test
    fun unassignedSessionDoesNotClaimAnAnonymousRecording() {
        val configurations = listOf(0 to true, 101 to false)
        assertFalse(configurations.hasSilencedRecording(0, { it.first }, { it.second }))
    }

    @Test
    fun wavPreservesExactFrameCountAndPcm() {
        val pcm = ByteArray(16_000 + 8) { (it % 95).toByte() }
        VoiceTake(pcm, 16_000).use { take ->
            val wav = take.open().use { it.readBytes() }
            val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVEfmt ", String(wav, 8, 8, Charsets.US_ASCII))
            assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
            assertEquals(16_036, header.getInt(4))
            assertEquals(16_000, header.getInt(24))
            assertEquals(16, header.getShort(34).toInt())
            assertEquals(16_000, header.getInt(40))
            assertEquals(500L, take.durationMs)
            assertEquals(16_044, wav.size)
            assertArrayEquals(pcm.copyOf(16_000), wav.copyOfRange(44, wav.size))
        }
    }

    @Test
    fun abortedTakeWipesPcmAndClosesOpenReaders() {
        val pcm = ByteArray(64) { 8 }
        val take = VoiceTake(pcm, 64)
        val reader = take.open()
        assertEquals(82, reader.read())
        take.close()
        assertArrayEquals(ByteArray(64), pcm)
        assertThrows(IOException::class.java) { reader.read() }
        assertThrows(IOException::class.java) { take.open().read() }
    }

    @Test
    fun failedWriteCanRetrySameTakeUntilItIsWiped() {
        VoiceTake(ByteArray(64) { 8 }, 64).use { take ->
            take.open().use { assertEquals(82, it.read()) }
            take.open().use { assertEquals(108, it.readBytes().size) }
        }
    }

    @Test
    fun fiveMinuteContainerAcceptsTheBoundaryAndRejectsOneMoreWholeFrame() {
        val framesAtLimit = 16_000 * 300
        val blockAlign = 2
        val size = framesAtLimit * blockAlign
        val buffer = ByteArray(size + blockAlign)
        VoiceTake(buffer, size).use { take ->
            val header = take.open().use { it.readNBytes(44) }
            val riff = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(300_000L, take.durationMs)
            assertEquals(44, header.size)
            assertEquals(9_600_036, riff.getInt(4))
            assertEquals(1, riff.getShort(20).toInt())
            assertEquals(1, riff.getShort(22).toInt())
            assertEquals(32_000, riff.getInt(28))
            assertEquals(2, riff.getShort(32).toInt())
            assertEquals(9_600_000, riff.getInt(40))
        }
        assertThrows(IllegalArgumentException::class.java) { VoiceTake(buffer, buffer.size) }
    }

    @Test
    fun emptyPartialAndOverLimitFramesCannotProduceAudio() {
        assertThrows(IllegalArgumentException::class.java) { VoiceTake(ByteArray(32), 0) }
        assertThrows(IllegalArgumentException::class.java) { VoiceTake(ByteArray(36), 33) }
        assertThrows(IllegalArgumentException::class.java) { VoiceTake(ByteArray(32), 34) }
    }

    @Test
    fun idleReadDoesNotCreateFramesAndTwoSecondTakeAllocatesLessThanOneHundredKiB() {
        val pcm = VoicePcm()
        var capacity = 0
        assertEquals(0, pcm.readFrom { _, _, _ -> 0 })
        assertEquals(0L, pcm.durationMs)
        assertEquals(null, pcm.finish(keep = true))
        var remaining = 64_000
        while (remaining > 0) {
            val read =
                pcm.readFrom { bytes, offset, max ->
                    capacity = bytes.size
                    val size = minOf(max, remaining)
                    bytes.fill(11, offset, offset + size)
                    size
                }
            remaining -= read
        }
        checkNotNull(pcm.finish(keep = true)).use { take ->
            assertEquals(2_000L, take.durationMs)
            assertEquals(64_044L, take.byteCount)
            assertTrue(capacity in 64_000..102_400)
            assertTrue(take.open().use { it.readBytes().drop(44).all { sample -> sample == 11.toByte() } })
        }
    }
}
