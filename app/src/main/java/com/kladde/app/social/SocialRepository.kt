package com.kladde.app.social

import androidx.room.withTransaction
import com.kladde.app.database.KladdeDatabase
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal class SocialRepository(
    private val database: KladdeDatabase,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val entries = database.entryDao()

    fun observeThread(entryId: String) =
        entries.observeThread(entryId).distinctUntilChanged().map { rows ->
            val selected = rows.firstOrNull { it.id == entryId } ?: return@map null
            val root = rows.first { it.id == (selected.parentId ?: selected.id) }
            ReplyThread(selected, root, rows.filter { it.parentId == root.id })
        }

    fun observeBookmarks() = entries.observeBookmarks().distinctUntilChanged()

    suspend fun setBookmark(
        entryId: String,
        bookmarked: Boolean,
    ): Boolean =
        database.withTransaction {
            val entry = entries.getById(entryId) ?: return@withTransaction false
            if ((entry.bookmarkedMs != null) != bookmarked) {
                val now = clockMs()
                entries.setBookmark(entryId, now.takeIf { bookmarked }, now)
            }
            true
        }
}
