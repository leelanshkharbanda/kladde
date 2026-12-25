package com.kladde.app.tagging

import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.TextSpan

private val word = Regex("""[^\s\p{Z}\u0085]+""")
private const val TAG_PART = """[\p{L}\p{M}\p{N}_]"""
private val hashtag = Regex("""#[\p{L}\p{N}_]$TAG_PART*(?:[\u200C\u200D]$TAG_PART+)*""")
private val bareDomain = Regex("""(?:[\p{L}\p{N}-]+\.)+[\p{L}]{2,}(?=[:/?#])""")
private val scheme = Regex("""(?:https?|mailto|file):|www\.""", RegexOption.IGNORE_CASE)
private const val OPEN = "([{<,;:!?\"'“‘"
private const val CLOSE = ")]}>,;:!?.…\"'”’"

internal fun inlineTags(body: String): List<TextSpan> {
    if ('#' !in body) return emptyList()
    return word
        .findAll(body)
        .filter { '#' in it.value && !it.value.isLinkLike() }
        .flatMap { segment ->
            val text = segment.value
            hashtag
                .findAll(text)
                .filter { match ->
                    val start = match.range.first
                    val end = match.range.last + 1
                    val starts =
                        start == 0 || (
                            (
                                text.codePointBefore(start).opensToken() &&
                                    (text[start - 1] !in "\"'" || start == 1 || text.codePointBefore(start - 1).opensToken())
                            ) ||
                                text.codePointBefore(start).isSymbol()
                        )
                    val ends =
                        end == text.length || (
                            (
                                text.codePointAt(end).closesToken() &&
                                    (text[end] !in ".:" || end == text.lastIndex || text.codePointAt(end + 1).closesToken())
                            ) ||
                                text.codePointAt(end).isSymbol()
                        )
                    starts && ends
                }.map { TextSpan(segment.range.first + it.range.first, segment.range.first + it.range.last + 1) }
        }.toList()
}

private fun String.isLinkLike(): Boolean {
    if ('@' in this || "://" in this) return true
    val start = indexOfFirst { !it.code.opensToken() }
    if (start < 0) return false
    return startsWith("//", start) || scheme.matchAt(this, start) != null || ('.' in this && bareDomain.matchAt(this, start) != null)
}

private fun Int.opensToken(): Boolean =
    (this <= 127 && toChar() in OPEN) || this == '“'.code || this == '‘'.code ||
        Character.getType(this) in openingPunctuation

private fun Int.closesToken(): Boolean =
    (this <= 127 && toChar() in CLOSE) ||
        when (Character.getType(this)) {
            Character.END_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt() -> true
            Character.OTHER_PUNCTUATION.toInt() -> this > 127 && this != '＃'.code && this != '﹟'.code
            Character.DASH_PUNCTUATION.toInt() -> this == '—'.code || this == '–'.code
            else -> false
        }

private val openingPunctuation =
    setOf(
        Character.START_PUNCTUATION.toInt(),
        Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
    )

private fun Int.isSymbol(): Boolean = Character.getType(this) == Character.OTHER_SYMBOL.toInt()

internal fun reconcileInlineTags(
    before: String,
    after: String,
    tags: List<DraftTag>,
    relocate: (TextSpan) -> TextSpan?,
): List<DraftTag> {
    val found = inlineTags(after).toSet()
    // An unchanged literal token without a span was not linked. Editing nearby text must not recreate it.
    val unchanged = inlineTags(before).mapNotNull(relocate).toSet()
    val retained =
        tags.mapNotNull { tag ->
            val spans = tag.spans.mapNotNull(relocate).filter { it in found }
            tag.copy(spans = spans).takeIf { it.picked || spans.isNotEmpty() }
        }
    val retainedSpans = retained.flatMapTo(hashSetOf()) { it.spans }
    val added =
        found.filter { it !in unchanged && it !in retainedSpans }.map { span ->
            DraftTag(DraftIdentity.Pending(after.substring(span.start + 1, span.end)), false, listOf(span))
        }
    return retained + added
}
