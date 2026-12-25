package com.kladde.app.mentions

import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.TextSelection
import com.kladde.app.entries.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.text.Normalizer
import java.util.Locale

class MentionsContractTest {
    private val annas =
        listOf(
            MentionPerson("one", "ana", "ana", "Anna", null),
            MentionPerson("two", "ann2", "ann2", "Anna", null),
        )

    @Test
    fun nameIndexReusesPeopleButRechecksBodyAndLinkedRanges() {
        var nameReads = 0
        val index =
            MentionNameIndex(annas) {
                if (it == "Anna") nameReads++
                key(it)
            }
        val first = index.find("anna", emptyList()).single()
        assertEquals(listOf("ana", "ann2"), first.choices.map { it.handle })
        val changed = index.find("anna and anna", listOf(first.span))
        assertEquals(listOf(first.copy(span = TextSpan(9, 13))), changed)
        assertEquals(2, nameReads)
        assertEquals(emptyList<MentionPrompt>(), index.find("anna@example.test", emptyList()))
        val updated = MentionNameIndex(annas.take(1), ::key)
        assertEquals(
            1,
            updated
                .find("anna", emptyList())
                .single()
                .choices.size,
        )
    }

    @Test
    fun caretInsideHandleTargetsWholeUtf16TokenWithoutCrossingLine() {
        val body = "☕😀 @ana\nLeave this"
        val active = checkNotNull(prompts(body, caret = 6).active)
        assertEquals(TextSpan(4, 8), active.span)
        assertEquals(listOf(DraftIdentity.Existing("one"), DraftIdentity.Existing("two")), active.choices.map { it.identity })
        assertNull(prompts(body, caret = 9).active)
        assertEquals(TextSpan(4, 8), prompts(body, caret = 8).active?.span)
        assertEquals(TextSpan(11, 14), prompts("a sentence\n@an", caret = 14).active?.span)
    }

    @Test
    fun emailAddressesAndUrlFragmentsNeverBecomeMentionChoices() {
        val literals =
            listOf(
                "Anna@example.test",
                "\"Anna\"@localhost",
                "mailto:Anna@example.test",
                "https://example.test/?person=@ana",
                "https://example.test/#@ana",
                "@ana.example",
                "Anna!@localhost",
                "Anna?@localhost",
            )
        for (literal in literals) {
            val caret = literal.indexOf('@') + 2
            assertEquals(literal, MentionPrompts(), prompts(literal, caret))
        }
        val body = "😀 Anna@example.test, then Anna and (@ana)."
        assertEquals(listOf("Anna"), prompts(body, caret = 0).names.map { body.substring(it.span.start, it.span.end) })
        assertEquals("ana", mentionHandleAt(body, TextSpan(37, 41)))
        assertEquals("ana", mentionHandleAt("😀@ana", TextSpan(2, 6)))
        assertEquals("anna-marie", mentionHandleAt("(@anna-marie😀)", TextSpan(1, 12)))
    }

    @Test
    fun displayNameAmbiguityIsNotResolvedByHandleOrder() {
        val body = "😀 Anna met Anna María"
        val maria = MentionPerson("three", "maría", "maría", "Anna María", null)
        val parsed = prompts(body, caret = body.length, people = annas + maria)
        assertEquals(
            listOf(TextSpan(3, 7), TextSpan(12, 22)),
            parsed.names.map { it.span },
        )
        assertEquals(listOf("one", "two"), parsed.names[0].choices.map { (it.identity as DraftIdentity.Existing).id })
        assertEquals(
            DraftIdentity.Existing("three"),
            parsed.names[1]
                .choices
                .single()
                .identity,
        )
        assertNull(parsed.active)
    }

    @Test
    fun composingAndExpandedSelectionDoNotOpenAHardMentionPrompt() {
        val body = "Anna @an"
        assertEquals(MentionPrompts(), prompts(body, caret = 8, composition = TextSpan(6, 8)))
        assertNull(findMentionPrompts(body, TextSelection(8, 6), null, emptyList(), annas, ::key).active)
    }

    @Test
    fun normalizationOffersAnExistingHandleOnceAndUnknownTextNeedsAnExplicitChoice() {
        val known = checkNotNull(prompts("@ＡＮＡ", caret = 4).active)
        assertEquals(listOf(MentionChoice.Existing(annas[0])), known.choices)
        val unknown = checkNotNull(prompts("@नया", caret = 4).active)
        assertEquals(listOf(MentionChoice.Create("नया")), unknown.choices)
        assertEquals("e\u0301", mentionHandleAt("@e\u0301", TextSpan(0, 3)))
        assertNull(mentionHandleAt("@e\u0301", TextSpan(0, 2)))
        assertNull(prompts("@ana", caret = 4, links = listOf(TextSpan(0, 4))).active)
    }

    @Test
    fun oneTrailingHyphenKeepsExistingHandleSuggestionsButCannotBeSavedOrCreated() {
        val aliceSmith = MentionPerson("one", "alice-smith", "alice-smith", "Alice Smith", null)
        val alice = MentionPerson("two", "alice", "alice", "Alice", null)
        val prefix = "😀 "
        val incomplete = "@alice-"
        val span = TextSpan(prefix.length, prefix.length + incomplete.length)
        val body = "$prefix$incomplete, then leave"

        val prompt = prompts(body, span.end, listOf(alice, aliceSmith)).active
        assertEquals(span, prompt?.span)
        val active = checkNotNull(prompt)
        assertEquals(listOf(MentionChoice.Existing(aliceSmith)), active.choices)
        assertEquals(
            "😀 @alice-smith, then leave",
            body.replaceRange(active.span.start, active.span.end, "@${active.choices.single().handle}"),
        )
        assertEquals(emptyList<MentionChoice>(), prompts(body, span.end, listOf(alice)).active?.choices.orEmpty())
        assertNull(mentionHandleAt(body, span))
        assertNull(mentionHandleAt(body, TextSpan(span.start, span.end - 1)))
        assertNull(prompts("@alice--", caret = 8, people = listOf(aliceSmith)).active)
        assertNull(mentionHandleAt("@alice--", TextSpan(0, 8)))
        assertNull(prompts("@-", caret = 2, people = listOf(aliceSmith)).active)
        assertEquals("alice-smith", mentionHandleAt("@alice-smith,", TextSpan(0, 12)))

        val completed = "@alice-stone"
        assertEquals(
            listOf(MentionChoice.Create("alice-stone")),
            prompts(completed, completed.length, listOf(aliceSmith)).active?.choices,
        )
    }

    @Test
    fun adjacentEmojiGraphemesAreBoundariesButAccentedEmailLocalPartsAreNot() {
        for (prefix in listOf("☕️", "👍🏽", "❤️")) {
            val body = "$prefix@ana"
            val token = TextSpan(prefix.length, body.length)
            assertEquals(prefix, "ana", mentionHandleAt(body, token))
            assertEquals(token, prompts(body, caret = body.length).active?.span)
        }
        val email = "a\u0301@ana"
        assertNull(mentionHandleAt(email, TextSpan(2, email.length)))
        assertNull(prompts(email, caret = email.length).active)
    }

    @Test
    fun exactDuplicateEditKeepsOnlyTheProvenPersonAndAmbiguousEditKeepsLiteralText() {
        val before = "@ana @ana"
        val after = "@ana"
        val first = DraftMention(DraftIdentity.Existing("one"), TextSpan(0, 4))
        val second = DraftMention(DraftIdentity.Existing("two"), TextSpan(5, 9))
        val prior = listOf(first, second)

        assertEquals(listOf(second.copy(span = TextSpan(0, 4))), afterEdit(before, after, prior, TextSpan(0, 5)))
        assertEquals(listOf(first), afterEdit(before, after, prior, TextSpan(4, 9)))
        assertEquals(emptyList<DraftMention>(), afterEdit(before, after, prior, null))
        assertEquals(emptyList<DraftMention>(), afterEdit(before, after, prior, TextSpan(1, 2)))
    }

    @Test
    fun utf16OffsetsMoveAcrossNewLinesButOverwrittenAndLengthenedHandlesDropIdentity() {
        val before = "Hi\n@ana"
        val mention = DraftMention(DraftIdentity.Existing("one"), TextSpan(3, 7))
        val prefix = "👍🏽\n"
        assertEquals(
            listOf(mention.copy(span = TextSpan(prefix.length + 3, prefix.length + 7))),
            afterEdit(before, prefix + before, listOf(mention), TextSpan(0, 0)),
        )
        assertEquals(emptyList<DraftMention>(), afterEdit(before, "Hi\n@anna", listOf(mention), TextSpan(6, 6)))
        assertEquals(emptyList<DraftMention>(), afterEdit(before, "Hi\n@anax", listOf(mention), TextSpan(7, 7)))
    }

    @Test
    fun pastingAnotherHandleWithTheSameDisplayNameDoesNotRelinkEitherSpan() {
        val sameLabel = prompts("Anna", caret = 0).names.single().choices
        val first = DraftMention(sameLabel[0].identity, TextSpan(3, 7))
        val second = DraftMention(sameLabel[1].identity, TextSpan(15, 20))
        val before = "😀 @ana beside @ann2"
        val after = "😀 @ann2 beside @ann2"

        for (replacement in listOf(first.span, null)) {
            val retained = afterEdit(before, after, listOf(first, second), replacement)
            assertEquals(listOf(second.copy(span = TextSpan(16, 21))), retained)
            assertEquals(DraftIdentity.Existing("two"), retained.single().identity)
            val literal = prompts(after, caret = 8, links = retained.map { it.span }).active
            assertEquals(TextSpan(3, 8), literal?.span)
            assertEquals(listOf(MentionChoice.Existing(annas[1])), literal?.choices)
            assertNull(prompts(after, caret = 21, links = retained.map { it.span }).active)
        }
    }

    @Test
    fun blankDisplayNameNeverCallsKeyAndDoesNotCrashOrMatchAsName() {
        val strictKey: (String) -> String = { value ->
            val trimmed = value.trim()
            require(trimmed.isNotEmpty()) { "Empty key" }
            key(trimmed)
        }
        val people =
            listOf(
                MentionPerson("one", "empty", "empty", "", null),
                MentionPerson("two", "spaces", "spaces", "   ", null),
                MentionPerson("three", "nullname", "nullname", null, null),
            )
        val atRoot = findMentionPrompts("@", TextSelection(1, 1), null, emptyList(), people, strictKey)
        assertEquals(listOf("empty", "spaces", "nullname"), atRoot.active?.choices?.map { it.handle })
        assertEquals(emptyList<MentionPrompt>(), atRoot.names)

        val filtered = findMentionPrompts("@sp", TextSelection(3, 3), null, emptyList(), people, strictKey)
        assertEquals(
            listOf("spaces"),
            filtered.active
                ?.choices
                ?.filterIsInstance<MentionChoice.Existing>()
                ?.map { it.handle },
        )
        assertEquals(emptyList<MentionPrompt>(), filtered.names)
    }

    @Test
    fun preNormalizedDisplayNameKeyAvoidsCallingKeyForPersonDisplayName() {
        val calls = mutableListOf<String>()
        val trackingKey: (String) -> String = { value ->
            calls += value
            key(value)
        }
        val people =
            listOf(
                MentionPerson("one", "h1", "h1", "Anna", null, displayNameKey = "anna"),
                MentionPerson("two", "h2", "h2", "Anna", null, displayNameKey = "anna"),
            )
        val noNameInBody = findMentionPrompts("Other @an", TextSelection(9, 9), null, emptyList(), people, trackingKey)
        assertEquals(
            listOf("one", "two"),
            noNameInBody.active
                ?.choices
                ?.filterIsInstance<MentionChoice.Existing>()
                ?.map { it.person.id },
        )
        assertEquals(emptyList<MentionPrompt>(), noNameInBody.names)
        assertEquals(false, calls.contains("Anna"))

        calls.clear()
        val withNameInBody = findMentionPrompts("Anna @an", TextSelection(8, 8), null, emptyList(), people, trackingKey)
        assertEquals(
            listOf("one", "two"),
            withNameInBody.active
                ?.choices
                ?.filterIsInstance<MentionChoice.Existing>()
                ?.map { it.person.id },
        )
        assertEquals(listOf(TextSpan(0, 4)), withNameInBody.names.map { it.span })
        assertEquals(
            listOf("one", "two"),
            withNameInBody.names
                .single()
                .choices
                .map { (it.identity as DraftIdentity.Existing).id },
        )
        assertEquals(1, calls.count { it == "Anna" })
    }

    @Test
    fun selectingDisplayNameOrHandleReplacesOnlyTokenAndPlacesCaretRightAfter() {
        val body = "☕😀 Anna met @ann2\nEnd"
        val parsed = prompts(body, caret = 6)
        val namePrompt = checkNotNull(activeNamePrompt(parsed, TextSelection(6, 6)))
        val secondAnna = namePrompt.choices[1]
        val applied = checkNotNull(applyChoice(body, listOf(TextSpan(13, 18)), namePrompt, secondAnna))

        assertEquals("☕😀 @ann2 met @ann2\nEnd", applied.body)
        assertEquals(TextSelection(9, 9), applied.selection)
        assertEquals(DraftMention(DraftIdentity.Existing("two"), TextSpan(4, 9)), applied.mention)
        assertEquals(TextSpan(14, 19), applied.map(TextSpan(13, 18)))

        assertNull(activeNamePrompt(parsed, TextSelection(4, 6)))
        assertNull(activeNamePrompt(prompts("Anna @an", caret = 8), TextSelection(4, 4)))
        assertNull(applyChoice(applied.body, listOf(applied.span), namePrompt, secondAnna))
        assertNull(
            applyChoice(
                "@alice-",
                emptyList(),
                MentionPrompt(TextSpan(0, 7), listOf(MentionChoice.Create("alice-"))),
                MentionChoice.Create("alice-"),
            ),
        )
    }

    @Test
    fun contiguousEditRangeTracksSingleAndSequentialEditsAndRejectsAmbiguousOnes() {
        val tracker = ContiguousEditRange("@ana @ana")
        tracker.record("@ana @ana", "@ana", replacedStart = 0, replacedEnd = 5, newLength = 0, singleChange = true)
        assertEquals(TextSpan(0, 5), tracker.replacedSpanFor("@ana @ana", "@ana"))
        assertNull(tracker.replacedSpanFor("@ana @ana", "@ana "))

        tracker.reset("@ana @ana")
        tracker.record("@ana @ana", "@ana@ana", replacedStart = 4, replacedEnd = 5, newLength = 0, singleChange = true)
        tracker.record("@ana@ana", "@an@ana", replacedStart = 3, replacedEnd = 4, newLength = 0, singleChange = true)
        tracker.record("@an@ana", "@a@ana", replacedStart = 2, replacedEnd = 3, newLength = 0, singleChange = true)
        tracker.record("@a@ana", "@@ana", replacedStart = 1, replacedEnd = 2, newLength = 0, singleChange = true)
        tracker.record("@@ana", "@ana", replacedStart = 0, replacedEnd = 1, newLength = 0, singleChange = true)
        assertEquals(TextSpan(0, 5), tracker.replacedSpanFor("@ana @ana", "@ana"))

        tracker.reset("@ana @ana")
        tracker.record("@ana @ana", "👍🏽\n@ana @ana", replacedStart = 0, replacedEnd = 0, newLength = 5, singleChange = true)
        assertEquals(TextSpan(0, 0), tracker.replacedSpanFor("@ana @ana", "👍🏽\n@ana @ana"))

        tracker.reset("@ana @ana")
        tracker.record("@ana @ana", "@ana @ana", replacedStart = 0, replacedEnd = 0, newLength = 0, singleChange = false)
        assertNull(tracker.replacedSpanFor("@ana @ana", "@ana @ana"))
    }

    private fun applyChoice(
        body: String,
        links: List<TextSpan>,
        prompt: MentionPrompt,
        choice: MentionChoice,
    ): AppliedMention? =
        applyMentionChoice(body, links, prompt, choice) { text ->
            val boundaries = Regex("""\X""").findAll(text).map { it.range.last + 1 }.toSet() + 0
            boundaries::contains
        }

    private fun afterEdit(
        before: String,
        after: String,
        mentions: List<DraftMention>,
        replaced: TextSpan?,
    ): List<DraftMention> {
        val boundaries = Regex("""\X""").findAll(after).map { it.range.last + 1 }.toSet() + 0
        return retainMentions(after, mentions, unchangedTextSpans(before, after, replaced, boundaries::contains))
    }

    private fun prompts(
        body: String,
        caret: Int,
        people: List<MentionPerson> = annas,
        composition: TextSpan? = null,
        links: List<TextSpan> = emptyList(),
    ): MentionPrompts = findMentionPrompts(body, TextSelection(caret, caret), composition, links, people, ::key)

    private fun key(value: String): String = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
}
