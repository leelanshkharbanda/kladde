package com.kladde.app.entries

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class TagDraftChangesTest {
    @Test
    fun removingOneStableTagLeavesLiteralTextSelectionMoodAndOtherLinksIntact() {
        val tea = DraftIdentity.Existing("tea")
        val walk = DraftTag(DraftIdentity.Existing("walk"), false, listOf(TextSpan(9, 14)))
        val draft =
            DraftPayload(
                EntryMoment.fromInstant(Instant.EPOCH, ZoneOffset.UTC),
                body = "Hey #Tea #walk",
                mood = 3,
                selection = TextSelection(8, 2),
                tags = listOf(DraftTag(tea, true, listOf(TextSpan(4, 8))), walk),
            )

        assertNull(draft.reconcileTagWrite(tea, "tea", TagDraftOperation.RENAME))
        assertEquals(draft.copy(tags = listOf(walk)), draft.reconcileTagWrite(tea, "tea", TagDraftOperation.REMOVE))
        assertNull(draft.reconcileTagWrite(DraftIdentity.Existing("other"), "other", TagDraftOperation.REMOVE))
    }
}
