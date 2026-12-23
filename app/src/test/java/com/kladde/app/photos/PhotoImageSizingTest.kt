package com.kladde.app.photos

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoImageSizingTest {
    @Test
    fun validationSampleUsesTheLongestDisplayEdge() {
        assertEquals(1, validationSampleSize(512, 10))
        assertEquals(2, validationSampleSize(10, 513))
        assertEquals(2, validationSampleSize(1024, 10))
        assertEquals(40, validationSampleSize(10, 20_000))
    }
}
