package com.kladde.app.tagging

import android.icu.text.UnicodeSet
import com.kladde.app.database.JournalRules
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftTag

internal data class TagOption(
    val id: String,
    val name: String,
    val nameKey: String,
    val emoji: String?,
)

internal data class TagChoice(
    val identity: DraftIdentity,
    val name: String,
    val emoji: String?,
    val selected: Boolean,
)

internal sealed interface TagCreation {
    data class Added(
        val selection: TagSelection,
    ) : TagCreation

    data object InvalidName : TagCreation

    data object InvalidEmoji : TagCreation
}

internal class TagSelection private constructor(
    private val session: Any,
    private val options: List<TagOption>,
    private val original: List<DraftTag>,
    private val staged: List<DraftTag>,
) {
    val tags: List<DraftTag> get() = staged.toList()

    private val candidates by lazy {
        val selectedIds = staged.mapTo(hashSetOf()) { it.identity }
        val existing =
            options.map {
                val identity = DraftIdentity.Existing(it.id)
                TagChoice(identity, it.name, it.emoji, identity in selectedIds) to it.nameKey
            }
        val pending =
            (staged + original).distinctBy { it.identity }.mapNotNull { tag ->
                val identity = tag.identity as? DraftIdentity.Pending ?: return@mapNotNull null
                TagChoice(identity, identity.name, tag.emoji, identity in selectedIds) to
                    tagKey(identity.name)
            }
        (existing + pending).distinctBy { it.second }.sortedBy { it.second }
    }

    fun containsName(name: String): Boolean = candidates.binarySearchBy(tagKey(name)) { it.second } >= 0

    fun choices(query: String = ""): List<TagChoice> {
        val filter = query.trim()
        val filterKey =
            if (filter.isEmpty()) {
                ""
            } else {
                tagName(filter)?.let(JournalRules::normalizeTagKey) ?: return emptyList()
            }
        return candidates.mapNotNull { (choice, key) ->
            choice.takeIf { filterKey in key || choice.emoji?.contains(filter) == true }
        }
    }

    fun toggle(choice: TagChoice): TagSelection {
        val identity = choice.identity
        if (staged.any { it.identity == identity }) return update(staged.filterNot { it.identity == identity })
        val previous = original.firstOrNull { it.identity == identity }
        val existing = identity is DraftIdentity.Existing && options.any { it.id == identity.id }
        return when {
            previous != null -> update(staged + previous.copy(picked = true))
            existing -> update(staged + DraftTag(identity, true))
            else -> this
        }
    }

    fun create(
        rawName: String,
        rawEmoji: String? = null,
    ): TagCreation {
        val name = tagName(rawName) ?: return TagCreation.InvalidName
        val key = JournalRules.normalizeTagKey(name)
        val existing = options.firstOrNull { it.nameKey == key }
        if (existing != null) {
            return TagCreation.Added(pick(DraftIdentity.Existing(existing.id)))
        }
        val emoji = rawEmoji?.trim()?.takeIf(String::isNotEmpty)
        if (!validTagEmoji(emoji)) return TagCreation.InvalidEmoji
        val prior =
            (staged + original).firstOrNull { tag ->
                val identity = tag.identity as? DraftIdentity.Pending
                identity != null && tagKey(identity.name) == key
            }
        return TagCreation.Added(
            if (prior?.picked == true) {
                pick(prior.identity, prior.emoji)
            } else {
                pick(DraftIdentity.Pending(name), emoji, prior)
            },
        )
    }

    fun editPendingEmoji(
        choice: TagChoice,
        rawEmoji: String,
    ): TagCreation {
        val identity = choice.identity as? DraftIdentity.Pending ?: return TagCreation.InvalidName
        if (staged.none { it.identity == identity }) return TagCreation.InvalidName
        val emoji = rawEmoji.trim().takeIf(String::isNotEmpty)
        if (!validTagEmoji(emoji)) return TagCreation.InvalidEmoji
        return TagCreation.Added(pick(identity, emoji))
    }

    internal fun belongsTo(selection: TagSelection): Boolean = session === selection.session

    private fun pick(
        identity: DraftIdentity,
        emoji: String? = null,
        equivalent: DraftTag? = null,
    ): TagSelection {
        val previous = equivalent ?: (staged + original).firstOrNull { it.identity == identity }
        val picked = DraftTag(identity, true, previous?.spans.orEmpty(), emoji)
        val index = staged.indexOfFirst { it.identity == (previous?.identity ?: identity) }
        return update(if (index < 0) staged + picked else staged.toMutableList().apply { this[index] = picked })
    }

    private fun update(tags: List<DraftTag>) = TagSelection(session, options, original, tags)

    companion object {
        fun pickExisting(
            tags: List<DraftTag>,
            option: TagOption,
        ): List<DraftTag> = stage(tags, listOf(option)).pick(DraftIdentity.Existing(option.id)).tags

        fun stage(
            tags: List<DraftTag>,
            options: List<TagOption>,
        ): TagSelection {
            val known = options.associateBy(TagOption::nameKey)
            val normalized =
                tags
                    .groupBy { tag ->
                        when (val identity = tag.identity) {
                            is DraftIdentity.Existing -> {
                                identity
                            }

                            is DraftIdentity.Pending -> {
                                val key = tagKey(identity.name)
                                known[key]?.let { DraftIdentity.Existing(it.id) } ?: DraftIdentity.Pending(key)
                            }
                        }
                    }.map { (equivalent, variants) ->
                        val preferred = variants.firstOrNull(DraftTag::picked) ?: variants.first()
                        DraftTag(
                            identity = if (equivalent is DraftIdentity.Existing) equivalent else preferred.identity,
                            picked = variants.any(DraftTag::picked),
                            spans = variants.flatMap(DraftTag::spans).distinct(),
                            emoji = preferred.emoji.takeIf { equivalent is DraftIdentity.Pending },
                        )
                    }
            return TagSelection(Any(), options.toList(), normalized, normalized)
        }
    }
}

internal fun tagName(raw: String): String? {
    val trimmed = raw.trim()
    val name = if (trimmed.firstOrNull()?.let { it in TAG_PREFIXES } == true) trimmed.drop(1).trim() else trimmed
    return name.takeUnless {
        it.isEmpty() || it.any { char -> char.isISOControl() || char == '\u2028' || char == '\u2029' } ||
            it.codePoints().noneMatch { cp ->
                !Character.isWhitespace(cp) && !Character.isSpaceChar(cp) &&
                    Character.getType(cp) !in nonLabelTypes && cp !in tagPrefixCodes
            } || it.firstOrNull()?.let { first -> first in TAG_PREFIXES } == true
    }
}

private const val TAG_PREFIXES = "#＃﹟"
private val tagPrefixCodes = TAG_PREFIXES.map(Char::code).toSet()
private val nonLabelTypes = setOf(Character.FORMAT.toInt(), Character.SURROGATE.toInt(), Character.UNASSIGNED.toInt())
private val emojiSequences by lazy { UnicodeSet("[:RGI_Emoji:]").freeze() }

internal fun tagKey(name: String): String = JournalRules.normalizeTagKey(requireNotNull(tagName(name)) { "Invalid tag name" })

internal fun validTagEmoji(emoji: String?): Boolean = emoji == null || emojiSequences.contains(emoji)
