package com.kladde.app.detail

import com.kladde.app.database.EntryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailContractTest {
    @Test
    fun copyTextExposesOnlyNonBlankLiteralBody() {
        val blank = sampleEntry("   \n\t  ")
        assertNull(DetailEntry(blank, placeLabel = "Private park", attachments = emptyList()).copyText)

        val body = "Met @ana near https://example.org/note"
        val entry = sampleEntry(body)
        assertEquals(body, DetailEntry(entry, placeLabel = "Private park", attachments = emptyList()).copyText)
    }

    @Test
    fun clipboardWriteSwallowsSecurityAndRuntimeFailures() {
        assertTrue(tryClipboardWrite {})
        assertFalse(tryClipboardWrite { throw SecurityException("denied") })
        assertFalse(tryClipboardWrite { throw IllegalStateException("unavailable") })
        assertFalse(tryClipboardWrite { throw RuntimeException("binder failure") })
    }

    private fun sampleEntry(body: String) =
        EntryEntity(
            id = "10000000-0000-4000-8000-000000000001",
            body = body,
            occurredMs = 0,
            zoneId = "UTC",
            offsetSec = 0,
            localDay = "2026-10-21",
            minute = 480,
            createdMs = 0,
            updatedMs = 0,
        )
}
