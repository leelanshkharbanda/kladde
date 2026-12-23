package com.kladde.app.notes

import com.kladde.app.entries.TextSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class NotesContractTest {
    @Test
    fun autosaveKeepsExactTextAndSelectionAndRejectsAnOlderRevision() {
        val current = NoteDraft("draft", "person", "note", null, 31, "", 0, 0, 1)
        val text = NoteEditorText("😀\nSentence  ", TextSelection(3, 2), "category")
        val changed = checkNotNull(current.apply(3, text))
        assertEquals(NoteDraftStamp("draft", 3), changed.stamp)
        assertEquals(NoteEditorText("😀\nSentence  ", TextSelection(3, 2), "category"), changed.text)
        assertEquals("person", changed.personId)
        assertEquals("note", changed.targetId)
        assertEquals(31L, changed.baseUpdatedMs)
        assertNull(changed.apply(2, NoteEditorText("late", TextSelection(4, 4), null)))
    }

    @Test
    fun selectionCannotSplitASurrogatePair() {
        assertThrows(IllegalArgumentException::class.java) { NoteEditorText("😀", TextSelection(1, 2), null) }
        assertEquals(TextSelection(2, 2), NoteEditorText("😀", TextSelection(2, 2), null).selection)
    }
}
