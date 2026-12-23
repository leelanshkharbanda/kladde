package com.kladde.app.social

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoShareLogicTest {
    @Test
    fun downsamplesOversizedDimensionsAndKeepsNormalPhotosAtFullScale() {
        assertEquals(1, computeShareSampleSize(4000, 3000))
        assertEquals(2, computeShareSampleSize(8192, 6144))
        assertEquals(2, computeShareSampleSize(10_000, 1000))
        assertEquals(4, computeShareSampleSize(16_385, 1000))
        assertEquals(8, computeShareSampleSize(20_000, 15_000))
    }

    @Test
    fun registryStagesOneGenericGrantReplacesOldTokenAndZeroesOnRevoke() {
        val registry = SharedPhotoGrantRegistry()
        val firstBytes = byteArrayOf(1, 2, 3, 4)
        val first = checkNotNull(registry.stage(firstBytes, "image/jpeg"))
        assertEquals("photo.jpg", first.displayName)
        assertEquals("image/jpeg", first.mime)
        assertEquals(4L, first.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), first.copyBytes())
        assertNotNull(registry.find(first.token))

        firstBytes.fill(9)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), first.copyBytes())

        val second = checkNotNull(registry.stage(byteArrayOf(7, 8), "image/png"))
        assertEquals("photo.png", second.displayName)
        assertNull(registry.find(first.token))
        assertFalse(registry.revoke(first.token))
        assertNotNull(registry.find(second.token))

        assertTrue(registry.revoke(second.token))
        assertNull(registry.find(second.token))
        assertArrayEquals(byteArrayOf(0, 0), second.copyBytes())
    }

    @Test
    fun registryRejectsUnsupportedMimeEmptyBytesAndInvalidPaths() {
        val registry = SharedPhotoGrantRegistry()
        assertNull(registry.stage(byteArrayOf(1, 2), "image/webp"))
        assertNull(registry.stage(byteArrayOf(), "image/jpeg"))
        assertNull(SharedPhotoGrantRegistry.extractToken(listOf("photo", "../secret")))
        assertNull(SharedPhotoGrantRegistry.extractToken(listOf("other", "11111111-1111-1111-1111-111111111111")))
        assertNull(SharedPhotoGrantRegistry.extractToken(listOf("photo", "11111111-1111-1111-1111-111111111111", "extra")))
        assertEquals(
            "11111111-1111-1111-1111-111111111111",
            SharedPhotoGrantRegistry.extractToken(listOf("photo", "11111111-1111-1111-1111-111111111111")),
        )
    }
}
