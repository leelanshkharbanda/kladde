package com.kladde.app.tags

import com.kladde.app.database.EntryEntity
import com.kladde.app.database.TagEntity
import com.kladde.app.tagging.TagOption
import com.kladde.app.tagging.tagKey
import com.kladde.app.tagging.tagName
import com.kladde.app.tagging.toOption
import java.time.LocalDate

internal data class TagDirectoryItem(
    val tag: TagOption,
    val postCount: Int,
) {
    fun matches(query: String): Boolean {
        val text = query.trim()
        if (text.isEmpty()) return true
        val name = tagName(text) ?: return false
        return tagKey(name) in tag.nameKey || tag.emoji?.contains(text) == true
    }
}

internal data class TagActivityDay(
    val date: LocalDate,
    val postCount: Int,
)

internal data class TagHistoryCursor(
    val day: String,
    val occurredMs: Long,
    val entryId: String,
)

internal data class TagDetail(
    val tag: TagOption,
    val days: List<TagActivityDay>,
    val entries: List<EntryEntity>,
    val nextPage: TagHistoryCursor?,
) {
    companion object {
        fun page(
            tag: TagOption,
            days: List<TagActivityDay>,
            fetched: List<EntryEntity>,
            limit: Int,
        ): TagDetail {
            val entries = fetched.take(limit)
            val cursor =
                if (fetched.size > limit) {
                    entries.last().let { TagHistoryCursor(it.localDay, it.occurredMs, it.id) }
                } else {
                    null
                }
            return TagDetail(tag, days, entries, cursor)
        }
    }
}

internal sealed interface TagWriteResult {
    data class Saved(
        val tag: TagOption,
    ) : TagWriteResult

    data class Existing(
        val tag: TagOption,
    ) : TagWriteResult

    data class Collision(
        val tag: TagOption,
    ) : TagWriteResult

    data object Missing : TagWriteResult

    data object InvalidName : TagWriteResult

    data object InvalidEmoji : TagWriteResult
}

@ConsistentCopyVisibility
internal data class TagDeletionImpact internal constructor(
    internal val record: TagEntity,
    internal val entries: List<String>,
    internal val drafts: List<Pair<String, Int>>,
) {
    val tag: TagOption get() = record.toOption()
    val postCount: Int get() = entries.size
    val draftCount: Int get() = drafts.size
}

internal enum class TagDeletionResult { DELETED, MISSING, CONFIRM_AGAIN }
