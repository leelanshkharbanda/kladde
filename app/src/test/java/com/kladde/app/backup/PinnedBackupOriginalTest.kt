package com.kladde.app.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnedBackupOriginalTest {
    @Test
    fun sortedLookupPreservesLengthsAndDoesNotAdmitUnknownIds() {
        val originals = listOf(original(2), original(7), original(9))
        assertEquals(1002L, originals.pinnedOriginalBytes(original(2).id))
        assertEquals(1007L, originals.pinnedOriginalBytes(original(7).id))
        assertEquals(1009L, originals.pinnedOriginalBytes(original(9).id))
        assertNull(originals.pinnedOriginalBytes(original(0).id))
        assertNull(originals.pinnedOriginalBytes(original(6).id))
        assertNull(originals.pinnedOriginalBytes(original(10).id))
        assertNull(emptyList<BackupOriginal>().pinnedOriginalBytes(original(7).id))
    }

    @Test
    fun oneThousandPinnedOriginalsDoNotNeedAFullScanPerLookup() {
        val originals = List(1_000, ::original)
        val linear = CountingList(originals)
        val indexed = CountingList(originals)
        originals.forEach { original ->
            assertEquals(original.bytes, linear.firstOrNull { it.id == original.id }?.bytes)
            assertEquals(original.bytes, indexed.pinnedOriginalBytes(original.id))
        }
        assertEquals(500_500, linear.visits)
        assertTrue(indexed.visits <= 11_000)
    }

    private fun original(number: Int): BackupOriginal =
        BackupOriginal("00000000-0000-0000-0000-${number.toString(16).padStart(12, '0')}", 1_000L + number)

    private class CountingList(
        private val originals: List<BackupOriginal>,
    ) : AbstractList<BackupOriginal>() {
        override val size get() = originals.size
        var visits = 0
            private set

        override fun get(index: Int): BackupOriginal = originals[index].also { visits++ }
    }
}
