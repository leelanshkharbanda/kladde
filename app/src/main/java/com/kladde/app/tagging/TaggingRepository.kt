package com.kladde.app.tagging

import androidx.room.withTransaction
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.TagEntity
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.EntryRelations
import com.kladde.app.search.SearchIndex
import kotlinx.coroutines.flow.map

internal class TagEdit internal constructor(
    internal val entryId: String,
    internal val revision: Int,
    val selection: TagSelection,
)

internal enum class TagEditResult { APPLIED, STALE, MISSING }

internal class TaggingRepository(
    private val database: KladdeDatabase,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val tags = database.tagDao()
    private val entries = database.entryDao()
    private val relations = EntryRelations(database)

    fun observeOptions() = tags.observeAllTags().map { it.map(TagEntity::toOption) }

    fun observeEntryTags(entryId: String) = tags.observeTagsForEntry(entryId).map { it.map(TagEntity::toOption) }

    suspend fun openEdit(entryId: String): TagEdit? =
        database.withTransaction {
            val entry = entries.getById(entryId) ?: return@withTransaction null
            TagEdit(entry.id, entry.revision, TagSelection.stage(relations.readTags(entryId), tags.getAllTags().map(TagEntity::toOption)))
        }

    suspend fun confirmEdit(
        edit: TagEdit,
        selection: TagSelection,
    ): TagEditResult =
        database.withTransaction {
            val entry = entries.getById(edit.entryId) ?: return@withTransaction TagEditResult.MISSING
            if (entry.revision != edit.revision || !edit.selection.belongsTo(selection)) return@withTransaction TagEditResult.STALE
            val chosen = selection.tags
            val current = relations.readTags(entry.id)
            if (current != edit.selection.tags) return@withTransaction TagEditResult.STALE
            if (chosen == current) return@withTransaction TagEditResult.APPLIED
            for (tag in chosen) {
                val identity = tag.identity as? DraftIdentity.Existing ?: continue
                if (tags.getTagById(identity.id) == null) return@withTransaction TagEditResult.STALE
            }

            val now = clockMs()
            val updated = entry.copy(revision = Math.addExact(entry.revision, 1), updatedMs = now)
            relations.replaceTags(entry.id, chosen, now)
            entries.update(updated)
            SearchIndex(database).refresh(updated.id)
            TagEditResult.APPLIED
        }
}

internal fun TagEntity.toOption() = TagOption(id, name, nameKey, emoji)
