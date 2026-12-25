package com.kladde.app.mentions

import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.TextSelection
import com.kladde.app.entries.TextSpan

internal data class MentionPerson(
    val id: String,
    val handle: String,
    val handleKey: String,
    val displayName: String?,
    val avatarId: String?,
    val displayNameKey: String? = null,
)

internal sealed interface MentionChoice {
    val handle: String
    val identity: DraftIdentity

    data class Existing(
        val person: MentionPerson,
    ) : MentionChoice {
        override val handle get() = person.handle
        override val identity get() = DraftIdentity.Existing(person.id)
    }

    data class Create(
        override val handle: String,
    ) : MentionChoice {
        override val identity get() = DraftIdentity.Pending(handle)
    }
}

internal data class MentionPrompt(
    val span: TextSpan,
    val choices: List<MentionChoice>,
)

internal data class MentionPrompts(
    val active: MentionPrompt? = null,
    val names: List<MentionPrompt> = emptyList(),
)

private const val WORD = """[\p{L}\p{N}_][\p{L}\p{M}\p{N}_]*"""
private val handlePattern = Regex("""$WORD(?:-$WORD)*""")
private val wordPattern = Regex("""$WORD(?:['’\-]$WORD)*""")
private val linkPattern = Regex("""[a-z][a-z0-9+.\-]*://|mailto:|www\.""", RegexOption.IGNORE_CASE)
private val trailingGrapheme = Regex("""\X\z""")
private const val OPENING = "([{<,;“‘"
private const val CLOSING = ")]}>,;!?…\u201D\u2019\"'"

internal fun isMentionHandle(handle: String): Boolean = handlePattern.matches(handle)

internal fun mentionHandleAt(
    body: String,
    span: TextSpan,
): String? {
    if (span.start !in body.indices || span.end !in (span.start + 2)..body.length) return null
    if (explicitToken(body, span.start) != span) return null
    return body.substring(span.start + 1, span.end)
}

internal fun findMentionPrompts(
    body: String,
    selection: TextSelection,
    composition: TextSpan?,
    links: List<TextSpan>,
    people: List<MentionPerson>,
    key: (String) -> String,
): MentionPrompts {
    if (composition != null) return MentionPrompts()
    selection.validate(body)

    return MentionPrompts(
        active = findActiveMentionPrompt(body, selection, links, people, key),
        names = findNameMentionPrompts(body, links, people, key),
    )
}

internal fun findActiveMentionPrompt(
    body: String,
    selection: TextSelection,
    links: List<TextSpan>,
    people: List<MentionPerson>,
    key: (String) -> String,
): MentionPrompt? =
    if (selection.anchor == selection.focus) {
        body
            .lastIndexOf('@', selection.focus - 1)
            .takeIf { it >= 0 }
            ?.let { explicitToken(body, it, allowTrailingHyphen = true) }
            ?.takeIf { selection.focus <= it.end && !it.overlapsAny(links) }
            ?.let { token ->
                val query = body.substring(token.start + 1, selection.focus)
                val queryKey = if (query.isEmpty()) "" else key(query)
                val matches =
                    people
                        .filter {
                            it.handleKey.startsWith(queryKey) || it.normalizedDisplayNameKey(key)?.startsWith(queryKey) == true
                        }.sortedByDescending { it.handleKey == queryKey }
                        .map { MentionChoice.Existing(it) }
                val handle = body.substring(token.start + 1, token.end)
                val handleKey =
                    if (!isMentionHandle(handle)) {
                        null
                    } else if (handle == query) {
                        queryKey
                    } else {
                        key(handle)
                    }
                val choices =
                    if (handleKey != null && people.none { it.handleKey == handleKey }) {
                        matches + MentionChoice.Create(handle)
                    } else {
                        matches
                    }
                MentionPrompt(token, choices)
            }
    } else {
        null
    }

internal fun findNameMentionPrompts(
    body: String,
    links: List<TextSpan>,
    people: List<MentionPerson>,
    key: (String) -> String,
    checkActive: () -> Unit = {},
): List<MentionPrompt> = MentionNameIndex(people, key).find(body, links, checkActive)

internal class MentionNameIndex(
    people: List<MentionPerson>,
    private val key: (String) -> String,
) {
    private val names =
        people
            .mapNotNull { person -> person.normalizedDisplayNameKey(key)?.let { it to person } }
            .groupBy({ it.first }, { it.second })
    private val countsByFirstWord = HashMap<String, MutableSet<Int>>(names.size)

    init {
        for (nameKey in names.keys) {
            val words = wordPattern.findAll(nameKey).toList()
            if (words.isEmpty()) continue
            countsByFirstWord.getOrPut(words.first().value) { sortedSetOf(compareByDescending { it }) }.add(words.size)
        }
    }

    fun find(
        body: String,
        links: List<TextSpan>,
        checkActive: () -> Unit = {},
    ): List<MentionPrompt> {
        if (countsByFirstWord.isEmpty()) return emptyList()
        val words = wordPattern.findAll(body).onEach { checkActive() }.toList()
        return buildList {
            var nextStart = 0
            for ((index, first) in words.withIndex()) {
                checkActive()
                val start = first.range.first
                if (start < nextStart) continue
                val firstWordKey = key(first.value)
                val counts =
                    countsByFirstWord[firstWordKey]
                        ?: wordPattern.find(firstWordKey)?.value?.let(countsByFirstWord::get)
                        ?: continue
                for (count in counts) {
                    val last = words.getOrNull(index + count - 1) ?: continue
                    val end = last.range.last + 1
                    val span = TextSpan(start, end)
                    val lookupKey = if (count == 1) firstWordKey else key(body.substring(start, end))
                    val choices = names[lookupKey] ?: continue
                    if (span.overlapsAny(links) || linkLike(body, start, rejectAt = true) ||
                        linkLike(body, end - 1, rejectAt = true)
                    ) {
                        continue
                    }
                    add(MentionPrompt(span, choices.map { MentionChoice.Existing(it) }))
                    nextStart = end
                    break
                }
            }
        }
    }
}

private fun explicitToken(
    body: String,
    start: Int,
    allowTrailingHyphen: Boolean = false,
): TextSpan? {
    if (body[start] != '@' || !startsAtBoundary(body, start) || linkLike(body, start)) return null
    val handleEnd =
        handlePattern
            .matchAt(body, start + 1)
            ?.range
            ?.last
            ?.plus(1) ?: start + 1
    val end =
        if (allowTrailingHyphen && handleEnd > start + 1 && body.getOrNull(handleEnd) == '-') {
            handleEnd + 1
        } else {
            handleEnd
        }
    val next = body.getOrNull(end)
    if (next != null && !next.isWhitespace() && next !in CLOSING && !body.codePointAt(end).isSymbol()) {
        val after = body.getOrNull(end + 1)
        if (next !in ".:" || (after != null && !after.isWhitespace() && after !in CLOSING)) return null
    }
    return TextSpan(start, end)
}

private fun startsAtBoundary(
    body: String,
    start: Int,
): Boolean {
    if (start == 0) return true
    val previous = body[start - 1]
    if (previous in "\"'") return start == 1 || body[start - 2].let { it.isWhitespace() || it in OPENING }
    if (previous.isWhitespace() || previous in OPENING) return true
    val previousPoint = body.codePointBefore(start)
    if (previousPoint.isSymbol()) return true
    val type = Character.getType(previousPoint)
    if (type != Character.NON_SPACING_MARK.toInt() && type != Character.MODIFIER_SYMBOL.toInt()) return false
    return trailingGrapheme
        .find(body.substring(0, start))
        ?.value
        ?.codePointAt(0)
        ?.isSymbol() == true
}

private fun linkLike(
    body: String,
    offset: Int,
    rejectAt: Boolean = false,
): Boolean {
    var start = offset
    while (start > 0 && !body[start - 1].isWhitespace()) start--
    var end = offset + 1
    while (end < body.length && !body[end].isWhitespace()) end++
    val segment = body.substring(start, end)
    return (rejectAt && '@' in segment) || linkPattern.containsMatchIn(segment) || '#' in segment
}

private fun MentionPerson.normalizedDisplayNameKey(key: (String) -> String): String? =
    displayNameKey?.takeIf { it.isNotEmpty() } ?: displayName?.takeIf { it.isNotBlank() }?.let(key)

private fun Int.isSymbol(): Boolean = Character.getType(this) == Character.OTHER_SYMBOL.toInt()

private fun TextSpan.overlapsAny(others: List<TextSpan>): Boolean = others.any { start < it.end && it.start < end }
