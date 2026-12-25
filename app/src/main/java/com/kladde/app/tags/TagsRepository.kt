package com.kladde.app.tags

import androidx.room.withTransaction
import com.kladde.app.database.JournalRules
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.TagEntity
import com.kladde.app.database.TagOptionRow
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.TagDraftChange
import com.kladde.app.entries.TagDraftOperation
import com.kladde.app.search.SearchIndex
import com.kladde.app.tagging.TagOption
import com.kladde.app.tagging.tagKey
import com.kladde.app.tagging.tagName
import com.kladde.app.tagging.toOption
import com.kladde.app.tagging.validTagEmoji
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.LocalDate

internal class TagsRepository(
    private val database: KladdeDatabase,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val reads = database.tagReadDao()
    private val tags = database.tagDao()
    private val entries = EntriesRepository(database, clockMs)
    private val index = SearchIndex(database)

    suspend fun get(tagId: String) = tags.getTagById(tagId)?.toOption()

    fun observeDirectory() =
        reads
            .observeDirectory()
            .map { rows ->
                rows.map { TagDirectoryItem(it.tag.toTagOption(), it.postCount) }
            }.distinctUntilChanged()

    fun observeDetail(
        tagId: String,
        range: TagActivityRange,
        selectedDay: LocalDate? = null,
        before: TagHistoryCursor? = null,
        limit: Int = 50,
    ): Flow<TagDetail?> {
        require(limit in 1..200) { "Tag history page limit is out of range" }
        return reads
            .observeDetail(
                tagId,
                range.start.toString(),
                range.endExclusive.toString(),
                selectedDay?.toString(),
                before?.day,
                before?.occurredMs,
                before?.entryId,
                limit + 1,
            ).map { rows ->
                val tag = rows.firstOrNull()?.tag?.toTagOption() ?: return@map null
                val days =
                    rows.mapNotNull { row ->
                        row.activityDay?.let { TagActivityDay(LocalDate.parse(it), checkNotNull(row.postCount)) }
                    }
                TagDetail.page(tag, days, rows.mapNotNull(TagDetailRow::entry), limit)
            }.distinctUntilChanged()
    }

    private fun TagOptionRow.toTagOption() = TagOption(id, name, nameKey, emoji)

    suspend fun add(
        rawName: String,
        rawEmoji: String? = null,
    ): TagWriteResult {
        val name = tagName(rawName) ?: return TagWriteResult.InvalidName
        val key = tagKey(name)
        return database.withTransaction {
            val existing = tags.getTagByKey(key)
            if (existing != null) return@withTransaction TagWriteResult.Existing(existing.toOption())
            val emoji = rawEmoji.cleanEmoji()
            if (!validTagEmoji(emoji)) return@withTransaction TagWriteResult.InvalidEmoji
            val now = clockMs()
            val tag = TagEntity(JournalRules.newId(), name, key, emoji, createdMs = now, updatedMs = now)
            tags.insertTag(tag)
            TagWriteResult.Saved(tag.toOption())
        }
    }

    suspend fun rename(
        tagId: String,
        rawName: String,
    ): TagWriteResult {
        val name = tagName(rawName) ?: return TagWriteResult.InvalidName
        val key = tagKey(name)
        return database.withTransaction {
            val old = tags.getTagById(tagId) ?: return@withTransaction TagWriteResult.Missing
            if (name == old.name) return@withTransaction TagWriteResult.Saved(old.toOption())
            val collision = tags.getTagByKey(key)
            if (collision != null && collision.id != tagId) return@withTransaction TagWriteResult.Collision(collision.toOption())
            val now = clockMs()
            val updated = old.copy(name = name, nameKey = key, updatedMs = now)
            tags.updateTag(updated)
            if (key != old.nameKey) {
                val changes = entries.tagDraftChanges(tagId, old.nameKey, TagDraftOperation.RENAME)
                entries.applyTagDraftChanges(changes, now)
            }
            refreshEntries(tags.getEntryIdsForTag(tagId))
            TagWriteResult.Saved(updated.toOption())
        }
    }

    suspend fun changeEmoji(
        tagId: String,
        rawEmoji: String?,
    ): TagWriteResult {
        val emoji = rawEmoji.cleanEmoji()
        if (!validTagEmoji(emoji)) return TagWriteResult.InvalidEmoji
        return database.withTransaction {
            val old = tags.getTagById(tagId) ?: return@withTransaction TagWriteResult.Missing
            val updated = if (old.emoji == emoji) old else old.copy(emoji = emoji, updatedMs = clockMs()).also { tags.updateTag(it) }
            TagWriteResult.Saved(updated.toOption())
        }
    }

    suspend fun prepareDelete(tagId: String): TagDeletionImpact? = database.withTransaction { deletion(tagId)?.first }

    suspend fun confirmDelete(impact: TagDeletionImpact): TagDeletionResult =
        database.withTransaction {
            val (current, changes) = deletion(impact.tag.id) ?: return@withTransaction TagDeletionResult.MISSING
            if (current != impact) return@withTransaction TagDeletionResult.CONFIRM_AGAIN
            tags.deleteTagById(current.tag.id)
            entries.applyTagDraftChanges(changes, clockMs())
            refreshEntries(current.entries)
            TagDeletionResult.DELETED
        }

    private suspend fun deletion(tagId: String): Pair<TagDeletionImpact, List<TagDraftChange>>? {
        val tag = tags.getTagById(tagId) ?: return null
        val linked = tags.getEntryIdsForTag(tagId).sorted()
        val drafts = entries.tagDraftChanges(tagId, tag.nameKey, TagDraftOperation.REMOVE)
        return TagDeletionImpact(tag, linked, drafts.map { it.row.id to it.row.revision }) to drafts
    }

    private suspend fun refreshEntries(ids: List<String>) {
        index.refreshAll(ids)
    }
}

private fun String?.cleanEmoji(): String? = this?.trim()?.takeIf(String::isNotEmpty)
