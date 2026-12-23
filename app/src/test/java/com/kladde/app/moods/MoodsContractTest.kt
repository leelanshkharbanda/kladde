package com.kladde.app.moods

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoodsContractTest {
    @Test
    fun clearingAnExistingLevelCanBeConfirmedButClearingANewChoiceCannot() {
        val existing = MoodSelection(MoodSelection.Session(4)).stage(null)
        assertNull(existing.level)
        assertTrue(existing.canConfirm)

        val new = MoodSelection(MoodSelection.Session(null))
        val selected = new.stage(1)
        assertEquals(1, selected.level)
        assertTrue(selected.canConfirm)
        assertFalse(selected.stage(null).canConfirm)
    }

    @Test
    fun levelsOutsideTheJournalRangeLeaveTheCurrentChoiceAlone() {
        val choice = MoodSelection(MoodSelection.Session(4)).stage(1)
        assertEquals(1, choice.stage(0).level)
        assertEquals(1, choice.stage(6).level)
        assertEquals(5, choice.stage(5).level)
    }
}
