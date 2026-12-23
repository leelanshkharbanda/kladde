package com.kladde.app.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RestoreArchivePolicyTest {
    @Test fun rejectsAnAlreadySeenMemberAndAnyMemberAfterTheManifest() {
        val entries = "records/entry.jsonl"
        val drafts = "records/draft.jsonl"
        val manifest = "manifest.json"
        val seen = setOf(entries)

        RestoreArchive.validateNextMember(drafts, false, false, seen)
        RestoreArchive.validateNextMember(manifest, false, false, seen)
        invalidContent { RestoreArchive.validateNextMember(entries, false, false, seen) }
        invalidContent { RestoreArchive.validateNextMember(drafts, false, true, seen) }
        invalidContent { RestoreArchive.validateNextMember(manifest, false, true, seen) }
    }

    @Test fun acceptsExactlyTheByteBudgetAndRejectsTheNextByteWithoutIncrementing() {
        val expanded = RestoreArchive.ByteBound(2L * 1024 * 1024 * 1024)

        expanded.add(Int.MAX_VALUE)
        expanded.add(1)
        assertEquals(2_147_483_648L, expanded.count)
        invalidContent { expanded.add(1) }
        assertEquals(2_147_483_648L, expanded.count)
    }

    @Test fun checksEachIncrementAgainstTheRemainingSmallBudget() {
        val expanded = RestoreArchive.ByteBound(4)

        expanded.add(3)
        invalidContent { expanded.add(2) }
        invalidContent { expanded.add(-1) }
        assertEquals(3L, expanded.count)
        expanded.add(1)
        assertEquals(4L, expanded.count)
    }

    private fun invalidContent(operation: () -> Unit) {
        val failure = assertThrows(RestoreRejected::class.java) { operation() }
        assertEquals(RestoreIssue.INVALID_CONTENT, failure.issue)
    }
}
