package com.kladde.app.search

import androidx.sqlite.db.SimpleSQLiteQuery
import com.kladde.app.database.EntryFtsEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.SearchMapEntity

internal class SearchIndex(
    private val database: KladdeDatabase,
) {
    suspend fun refresh(entryId: String) {
        check(database.inTransaction())
        val content =
            database.query(SimpleSQLiteQuery(INDEX_DOCUMENT, arrayOf(entryId))).use { cursor ->
                check(cursor.moveToFirst())
                if (cursor.isNull(0)) null else cursor.getString(0)
            }
        if (content != null) database.searchDao().upsertDocument(entryId, content)
    }

    suspend fun refreshAll(entryIds: Collection<String>) {
        check(database.inTransaction())
        val unique = entryIds.distinct()
        if (unique.isEmpty()) return
        if (unique.size == 1) {
            refresh(unique[0])
            return
        }
        val searchDao = database.searchDao()
        for (chunk in unique.chunked(BATCH_SIZE)) {
            val placeholders = List(chunk.size) { "?" }.joinToString(",")
            val sql = INDEX_DOCUMENTS_BATCH.replace("%IDS%", placeholders)
            val missingMaps = ArrayList<SearchMapEntity>()
            val existingFts = ArrayList<EntryFtsEntity>(chunk.size)
            val missingContents = ArrayList<String>()
            database.query(SimpleSQLiteQuery(sql, chunk.toTypedArray())).use { cursor ->
                while (cursor.moveToNext()) {
                    val entryId = cursor.getString(0)
                    if (cursor.isNull(2)) continue
                    val content = cursor.getString(2)
                    if (cursor.isNull(1)) {
                        missingMaps.add(SearchMapEntity(entryId = entryId))
                        missingContents.add(content)
                    } else {
                        existingFts.add(EntryFtsEntity(rowid = cursor.getLong(1), content = content))
                    }
                }
            }
            if (missingMaps.isNotEmpty()) {
                val insertedRowIds = searchDao.insertMaps(missingMaps)
                for (i in insertedRowIds.indices) {
                    existingFts.add(EntryFtsEntity(rowid = insertedRowIds[i], content = missingContents[i]))
                }
            }
            if (existingFts.isNotEmpty()) {
                searchDao.upsertFtsAll(existingFts)
            }
        }
    }

    fun rebuildAll() {
        check(database.inTransaction())
        val sql = database.openHelper.writableDatabase
        sql.execSQL("DELETE FROM entry_fts")
        sql.execSQL("DELETE FROM search_map")
        sql.execSQL("INSERT INTO search_map(entry_id) SELECT id FROM entry ORDER BY local_day DESC, occurred_ms DESC, id DESC")
        sql.execSQL(REBUILD_ALL_SEARCH_FTS)
    }

    // Call from the transaction that commits or withdraws a completed transcript.
    suspend fun refreshForMedia(mediaId: String) {
        check(database.inTransaction())
        refreshAll(database.mediaDao().getEntriesUsingMedia(mediaId))
    }

    private companion object {
        const val BATCH_SIZE = 500
    }
}
