package com.kladde.app.composer

import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.TextSelection
import com.kladde.app.entries.TextSpan
import com.kladde.app.mentions.unchangedTextSpans
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class ComposerTextSpansTest {
    @Test
    fun committedEditUpdatesMentionsAndTagsFromTheSameEvidence() {
        val first = DraftMention(DraftIdentity.Existing("person-one"), TextSpan(0, 4))
        val second = DraftMention(DraftIdentity.Existing("person-two"), TextSpan(5, 9))
        val tag = DraftTag(DraftIdentity.Existing("tag-one"), picked = false, spans = listOf(TextSpan(10, 15)))
        val initial =
            DraftPayload(
                moment = EntryMoment.fromInstant(Instant.EPOCH, ZoneOffset.UTC),
                body = "@ana @ana #keep",
                mentions = listOf(first, second),
                tags = listOf(tag),
            )
        val text = "@ana #keep"
        val selection = TextSelection(4, 4)
        val boundaries = Regex("""\X""").findAll(text).map { it.range.last + 1 }.toSet() + 0

        fun project(replaced: TextSpan?) =
            initial.withMappedText(
                text,
                selection,
                unchangedTextSpans(initial.body, text, replaced, boundaries::contains),
            )

        val unknown = project(null)
        assertEquals(text, unknown.body)
        assertEquals(selection, unknown.selection)
        assertEquals(emptyList<DraftMention>(), unknown.mentions)
        assertEquals(listOf(tag.copy(spans = listOf(TextSpan(5, 10)))), unknown.tags)
        assertEquals(unknown.copy(mentions = listOf(second.copy(span = TextSpan(0, 4)))), project(TextSpan(0, 5)))
    }
}
