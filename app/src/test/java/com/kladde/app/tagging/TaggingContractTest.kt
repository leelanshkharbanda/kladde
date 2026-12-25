package com.kladde.app.tagging

import com.kladde.app.composer.ComposerText
import com.kladde.app.composer.withText
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.TextSelection
import com.kladde.app.entries.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class TaggingContractTest {
    @Test
    fun filteringReusesChoicesOnlyWithinOneStage() {
        val tea = TagOption("tea", "Tea", "tea", "🍵")
        val opened = TagSelection.stage(emptyList(), listOf(tea))
        val row = opened.choices().single()
        assertTrue(row === opened.choices("TE").single())
        assertTrue(opened.containsName("tEA"))
        assertFalse(opened.containsName("te"))

        val next = (opened.create("Tent") as TagCreation.Added).selection
        assertTrue(next.containsName("Tent"))
        assertFalse(opened.containsName("Tent"))
        assertEquals(listOf("Tea", "Tent"), next.choices("te").map { it.name })
        assertEquals(listOf(false, true), next.choices("te").map { it.selected })
    }

    @Test
    fun inlineTokensUseUtf16AndDoNotAttachUrlFragmentsEmailsOrEmbeddedHashes() {
        val body =
            "😀 (#TeA), #नमस्ते #cafe\u0301; C#word #pet.example mail@example.org(#no) " +
                "https://example.org/path(#no) example.org/#no //example.org/#no \\#escaped " +
                "#walk # fish # घर [#آخر] #next\u00A0#𐐀 （#茶）， #خانه\u200Cام।"
        val spans = inlineTags(body)
        assertEquals(TextSpan(4, 8), spans.first())
        assertEquals(
            listOf("#TeA", "#नमस्ते", "#cafe\u0301", "#walk", "#آخر", "#next", "#𐐀", "#茶", "#خانه\u200Cام"),
            spans.map { body.substring(it.start, it.end) },
        )
    }

    @Test
    fun onlyBlankFiltersShowAllAvailableTagChoices() {
        val tea = TagOption("tea-id", "Tea", "tea", "🍵")
        val walking = TagOption("walk-id", "Walk", "walk", null)
        val selection = TagSelection.stage(emptyList(), listOf(walking, tea, tea.copy(id = "duplicate-id")))
        val known = listOf(DraftIdentity.Existing(tea.id), DraftIdentity.Existing(walking.id))
        assertEquals(known, selection.choices().map(TagChoice::identity))
        assertEquals(known, selection.choices("  \t ").map(TagChoice::identity))

        val invalid = listOf("#", " ＃ ", "﹟", "##tea", "#＃tea", "\u200B", "tea\u0000walk", "tea\u2028walk")
        assertEquals(List(invalid.size) { emptyList<TagChoice>() }, invalid.map(selection::choices))
    }

    @Test
    fun stagesCanShareOptionsButDoNotShareAnEditIdentity() {
        val options = listOf(TagOption("tea", "Tea", "tea", "🍵"), TagOption("walk", "Walk", "walk", "🚶"))
        val first = TagSelection.stage(emptyList(), options)
        val other = TagSelection.stage(emptyList(), options)
        val tea = TagChoice(DraftIdentity.Existing("tea"), "Tea", "🍵", false)
        assertEquals(emptyList<TagChoice>(), first.choices("##tea"))
        val picked = first.toggle(tea)
        assertTrue(first.belongsTo(picked))
        assertFalse(other.belongsTo(picked))
        assertEquals(listOf(tea.copy(selected = true)), picked.choices().filter(TagChoice::selected))
        assertEquals(tea, first.choices().first())
    }

    @Test
    fun ordinaryAndCompatibilityHashPrefixesStillParseAValidName() {
        assertEquals(listOf("Tea", "Ｔｅａ", "茶"), listOf(" #Tea ", " ＃Ｔｅａ ", " ﹟茶 ").map(::tagName))
        assertEquals(null, tagName(" ##Tea "))
    }

    @Test
    fun selectionIsAnImmutableStageAndTogglingAnInlineTagOffClearsItsSpan() {
        val leaf = TagOption("tea-id", "Tea", "tea", "🍵")
        val initial = listOf(DraftTag(DraftIdentity.Existing(leaf.id), false, listOf(TextSpan(2, 6))))
        val opened = TagSelection.stage(initial, listOf(leaf))
        val row = opened.choices().single()
        val removed = opened.toggle(row)
        val restored = removed.toggle(removed.choices().single())
        assertEquals(initial, opened.tags)
        assertEquals(emptyList<DraftTag>(), removed.tags)
        assertEquals(initial.map { it.copy(picked = true) }, restored.tags)
        assertEquals(
            listOf(TagChoice(DraftIdentity.Existing("tea-id"), "Tea", "🍵", true)),
            restored.choices(),
        )
    }

    @Test
    fun removingTheLastInlineTagPreservesAnExplicitSelectionAndEditorText() {
        val moment = EntryMoment.fromInstant(Instant.EPOCH, ZoneOffset.UTC)
        val original = DraftPayload(moment, body = "memo ")
        val tagged = original.withText(ComposerText.at("memo #Tea", 9, 9))
        assertEquals(listOf(DraftTag(DraftIdentity.Pending("Tea"), false, listOf(TextSpan(5, 9)))), tagged.tags)

        val selected = tagged.copy(tags = tagged.tags.map { it.copy(picked = true) })
        val edited = selected.withText(ComposerText.at("memo ", 5, 5))
        assertEquals(listOf(DraftTag(DraftIdentity.Pending("Tea"), true)), edited.tags)
        assertEquals("memo ", edited.body)
        assertEquals(TextSelection(5, 5), edited.selection)
    }

    @Test
    fun libraryRenameKeepsOnePickedIdentityAndBothInlineSpans() {
        val river = DraftIdentity.Existing("tag-river")
        val walk = DraftIdentity.Existing("tag-walk")
        val first = TextSpan(0, 6)
        val second = TextSpan(10, 16)
        val other = DraftTag(walk, true)
        val opened =
            TagSelection.stage(
                listOf(DraftTag(river, false, listOf(first, second)), DraftTag(river, true, listOf(first)), other),
                listOf(TagOption(river.id, "River", "river", "🌊"), TagOption(walk.id, "Walk", "walk", null)),
            )
        val renamed =
            TagSelection.stage(
                opened.tags,
                listOf(TagOption(river.id, "Yesterday", "yesterday", null), TagOption(walk.id, "Walk", "walk", null)),
            )

        val choices = renamed.choices()
        assertEquals(listOf(TagChoice(walk, "Walk", null, true), TagChoice(river, "Yesterday", null, true)), choices)
        assertEquals(listOf(DraftTag(river, true, listOf(first, second)), other), renamed.tags)
        assertEquals(listOf(other), renamed.toggle(choices.last()).tags)
    }
}
