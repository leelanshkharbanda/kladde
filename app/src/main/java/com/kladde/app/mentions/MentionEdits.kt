package com.kladde.app.mentions

import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.TextSelection
import com.kladde.app.entries.TextSpan

internal data class AppliedMention(
    val body: String,
    val selection: TextSelection,
    val span: TextSpan,
    val map: (TextSpan) -> TextSpan?,
    val mention: DraftMention,
)

internal fun applyMentionChoice(
    body: String,
    links: List<TextSpan>,
    prompt: MentionPrompt,
    choice: MentionChoice,
    graphemeBoundaries: (String) -> (Int) -> Boolean,
): AppliedMention? {
    if (choice !in prompt.choices || !isMentionHandle(choice.handle)) return null
    val span = prompt.span
    if (span.start !in 0..span.end || span.end > body.length) return null
    if (links.any { span.start < it.end && it.start < span.end }) return null
    val replacement = "@${choice.handle}"
    val newBody = body.replaceRange(span.start, span.end, replacement)
    val newSpan = TextSpan(span.start, span.start + replacement.length)
    if (mentionHandleAt(newBody, newSpan) != choice.handle) return null
    val boundaries = graphemeBoundaries(newBody)
    if (!boundaries(newSpan.start) || !boundaries(newSpan.end)) return null
    val map = unchangedTextSpans(body, newBody, span, boundaries)
    return AppliedMention(
        body = newBody,
        selection = TextSelection(newSpan.end, newSpan.end),
        span = newSpan,
        map = map,
        mention = DraftMention(choice.identity, newSpan),
    )
}

internal fun activeNamePrompt(
    prompts: MentionPrompts,
    selection: TextSelection,
): MentionPrompt? {
    if (prompts.active != null || selection.anchor != selection.focus) return null
    val caret = selection.focus
    return prompts.names.firstOrNull { caret in it.span.start..it.span.end }
}

internal class ContiguousEditRange(
    initialBody: String,
) {
    private var baseBody: String = initialBody
    private var currentBody: String = initialBody
    private var hasEdit: Boolean = false
    private var uncertain: Boolean = false
    private var start: Int = 0
    private var oldEnd: Int = 0
    private var delta: Int = 0

    fun reset(body: String) {
        baseBody = body
        currentBody = body
        hasEdit = false
        uncertain = false
        start = 0
        oldEnd = 0
        delta = 0
    }

    fun record(
        before: String,
        after: String,
        replacedStart: Int,
        replacedEnd: Int,
        newLength: Int,
        singleChange: Boolean,
    ) {
        if (!singleChange || before != currentBody) {
            uncertain = true
            currentBody = after
            return
        }
        val changeStart = minOf(replacedStart, replacedEnd)
        val changeEnd = maxOf(replacedStart, replacedEnd)
        val changeDelta = newLength - (changeEnd - changeStart)
        if (!hasEdit) {
            hasEdit = true
            start = changeStart
            oldEnd = changeEnd
            delta = changeDelta
        } else if (!uncertain) {
            val mappedStart = mapToBase(changeStart, isEnd = false)
            val mappedEnd = mapToBase(changeEnd, isEnd = true)
            start = minOf(start, mappedStart)
            oldEnd = maxOf(oldEnd, mappedEnd)
            delta += changeDelta
        }
        currentBody = after
    }

    fun replacedSpanFor(
        committedBody: String,
        after: String,
    ): TextSpan? {
        if (committedBody != baseBody || after != currentBody || !hasEdit || uncertain) return null
        if (start !in 0..oldEnd || oldEnd > baseBody.length) return null
        return TextSpan(start, oldEnd)
    }

    private fun mapToBase(
        offset: Int,
        isEnd: Boolean,
    ): Int =
        when {
            offset <= start -> offset
            offset >= oldEnd + delta -> offset - delta
            isEnd -> oldEnd
            else -> start
        }
}

internal fun unchangedTextSpans(
    before: String,
    after: String,
    replaced: TextSpan?,
    isGraphemeBoundary: (Int) -> Boolean,
): (TextSpan) -> TextSpan? {
    val delta = after.length - before.length
    val exact =
        replaced?.takeIf { (start, end) ->
            start in 0..end && end <= before.length && end + delta >= start &&
                before.regionMatches(0, after, 0, start) &&
                before.regionMatches(end, after, end + delta, before.length - end)
        }
    if (exact == null && before == after) return { it }
    val (start, oldEnd) = exact ?: uncertainChange(before, after)
    return { span ->
        val moved =
            when {
                span.end <= start -> span
                span.start >= oldEnd -> TextSpan(span.start + delta, span.end + delta)
                else -> null
            }
        moved?.takeIf { isGraphemeBoundary(it.start) && isGraphemeBoundary(it.end) }
    }
}

internal fun retainMentions(
    body: String,
    mentions: List<DraftMention>,
    map: (TextSpan) -> TextSpan?,
): List<DraftMention> =
    mentions.mapNotNull { mention ->
        map(mention.span)?.takeIf { mentionHandleAt(body, it) != null }?.let { mention.copy(span = it) }
    }

private fun uncertainChange(
    before: String,
    after: String,
): TextSpan {
    val prefix = before.commonPrefixWith(after).length
    val suffixStart = before.length - before.commonSuffixWith(after).length
    val afterSuffixStart = after.length - before.length + suffixStart
    // Repeated text admits multiple edit sites; only spans outside all of them are safe.
    return TextSpan(
        minOf(prefix, suffixStart, afterSuffixStart),
        maxOf(suffixStart, prefix + (before.length - after.length).coerceAtLeast(0)),
    )
}
