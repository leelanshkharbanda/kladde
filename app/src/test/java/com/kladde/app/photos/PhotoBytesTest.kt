package com.kladde.app.photos

import com.kladde.app.media.MediaSizeLimitException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PhotoBytesTest {
    @Test
    fun readStopsJustPastTheLimitAndTheValidatedBufferIsClearedOnClose() =
        runBlocking {
            val exact = byteArrayOf(1, 2, 3)
            val buffer =
                PhotoBytes(initialCapacity = 1).use { bytes ->
                    bytes.read(exact.inputStream(), 3) {}
                    bytes.useContents { data, count ->
                        assertEquals(3, count)
                        assertArrayEquals(exact, data.copyOf(count))
                        data
                    }
                }
            assertArrayEquals(byteArrayOf(0, 0, 0), buffer)

            val oversized = byteArrayOf(1, 2, 3, 4, 5).inputStream()
            PhotoBytes(initialCapacity = 1).use { bytes ->
                assertThrows(MediaSizeLimitException::class.java) { bytes.read(oversized, 3) {} }
            }
            assertEquals(5, oversized.read())
        }
}
