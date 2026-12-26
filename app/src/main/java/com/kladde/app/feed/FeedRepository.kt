package com.kladde.app.feed

import androidx.room.withTransaction
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.FeedPhotoPreview
import com.kladde.app.database.KladdeDatabase
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map

internal data class FeedCursor(
    val day: String,
    val occurredMs: Long,
    val id: String,
)

internal val EntryEntity.feedCursor: FeedCursor
    get() = FeedCursor(localDay, occurredMs, id)

internal data class FeedAnchor(
    val cursor: FeedCursor,
    val offset: Int,
    val atHeader: Boolean = false,
)

internal enum class FeedDirection { Newer, Older }

internal data class FeedWindow(
    val rows: List<EntryEntity>,
    val days: Map<String, FeedDaySummary>,
    val hasNewer: Boolean,
    val hasOlder: Boolean,
    val parentQuotes: Map<String, FeedParentQuote> = emptyMap(),
    val tags: Map<String, List<FeedTag>> = emptyMap(),
    val attachments: Map<String, FeedAttachmentCounts> = emptyMap(),
    val photoPreviews: Map<String, FeedPhotoPreview> = emptyMap(),
)

internal data class FeedLoad(
    val window: FeedWindow,
    val anchor: FeedAnchor?,
)

internal class FeedRepository(
    private val database: KladdeDatabase,
    private val pageSize: Int = 24,
) {
    private val entries = database.entryDao()
    private val dao = database.feedDao()
    val media get() = database.media

    val changes =
        database.invalidationTracker
            .createFlow("entry", "entry_media", "media", "entry_tag", "tag", "media_thumbnail")
            .conflate()
            .map { Unit }

    suspend fun read(anchor: FeedAnchor?): FeedLoad =
        database.withTransaction {
            val cursor = anchor?.cursor
            if (cursor == null) return@withTransaction latest()
            val dayHeader = if (anchor.atHeader) dao.firstOn(cursor.day) else null
            val row =
                dayHeader ?: entries.getById(cursor.id)
                    ?: older(cursor, 1).firstOrNull() ?: newer(cursor, 1).firstOrNull()
            if (row == null) return@withTransaction latest()
            around(row, anchor.offset, anchor.atHeader && cursor.day == row.localDay)
        }

    suspend fun jump(day: String): FeedLoad? =
        database.withTransaction {
            val row = dao.firstOn(day) ?: return@withTransaction null
            around(row, offset = 0, atHeader = true)
        }

    suspend fun extend(
        window: FeedWindow,
        direction: FeedDirection,
    ): FeedWindow =
        database.withTransaction {
            when (direction) {
                FeedDirection.Newer -> {
                    val page = newer(window.rows.first().feedCursor, pageSize + 1)
                    val rows = page.take(pageSize).asReversed()
                    val combined = rows + window.rows
                    window.copy(
                        rows = combined,
                        days = window.days + summaries(rows),
                        hasNewer = page.size > pageSize,
                        parentQuotes = window.parentQuotes + parentQuotes(rows),
                        tags = window.tags + tags(rows),
                        attachments = window.attachments + attachmentCounts(rows),
                        photoPreviews = window.photoPreviews + photoPreviews(rows),
                    )
                }

                FeedDirection.Older -> {
                    val page = older(window.rows.last().feedCursor, pageSize + 1)
                    val rows = page.take(pageSize)
                    val combined = window.rows + rows
                    window.copy(
                        rows = combined,
                        days = window.days + summaries(rows),
                        hasOlder = page.size > pageSize,
                        parentQuotes = window.parentQuotes + parentQuotes(rows),
                        tags = window.tags + tags(rows),
                        attachments = window.attachments + attachmentCounts(rows),
                        photoPreviews = window.photoPreviews + photoPreviews(rows),
                    )
                }
            }
        }

    suspend fun days(): List<String> = entries.getAllPopulatedDaysDesc()

    private suspend fun latest(): FeedLoad {
        val page = entries.getFeedPage(pageSize + 1)
        val rows = page.take(pageSize)
        return FeedLoad(
            FeedWindow(
                rows,
                summaries(rows),
                hasNewer = false,
                hasOlder = page.size > pageSize,
                parentQuotes = parentQuotes(rows),
                tags = tags(rows),
                attachments = attachmentCounts(rows),
                photoPreviews = photoPreviews(rows),
            ),
            null,
        )
    }

    private suspend fun around(
        row: EntryEntity,
        offset: Int,
        atHeader: Boolean,
    ): FeedLoad {
        val key = row.feedCursor
        val next = older(key, pageSize + 1)
        val previous = newer(key, pageSize + 1)
        val rows = previous.take(pageSize).asReversed() + row + next.take(pageSize)
        return FeedLoad(
            FeedWindow(
                rows,
                summaries(rows),
                hasNewer = previous.size > pageSize,
                hasOlder = next.size > pageSize,
                parentQuotes = parentQuotes(rows),
                tags = tags(rows),
                attachments = attachmentCounts(rows),
                photoPreviews = photoPreviews(rows),
            ),
            FeedAnchor(key, offset, atHeader),
        )
    }

    private suspend fun summaries(rows: List<EntryEntity>): Map<String, FeedDaySummary> =
        if (rows.isEmpty()) emptyMap() else dao.summaries(rows.map(EntryEntity::localDay).distinct()).associateBy { it.day }

    private suspend fun parentQuotes(rows: List<EntryEntity>): Map<String, FeedParentQuote> =
        rows
            .mapNotNull { row -> row.id.takeIf { row.parentId != null } }
            .distinct()
            .chunked(500)
            .flatMap { dao.parentQuotes(it) }
            .associateBy(FeedParentQuote::replyId)

    private suspend fun tags(rows: List<EntryEntity>): Map<String, List<FeedTag>> =
        rows
            .map(EntryEntity::id)
            .chunked(500)
            .flatMap { dao.tags(it) }
            .groupBy(FeedTag::entryId)

    private suspend fun attachmentCounts(rows: List<EntryEntity>): Map<String, FeedAttachmentCounts> =
        rows
            .map(EntryEntity::id)
            .chunked(500)
            .flatMap { dao.attachmentCounts(it) }
            .associateBy(FeedAttachmentCounts::entryId)

    private suspend fun photoPreviews(rows: List<EntryEntity>): Map<String, FeedPhotoPreview> =
        rows
            .map(EntryEntity::id)
            .chunked(500)
            .flatMap { dao.photoPreviews(it) }
            .associateBy(FeedPhotoPreview::entryId)

    private suspend fun older(
        cursor: FeedCursor,
        limit: Int,
    ) = entries.getFeedPageAfter(cursor.day, cursor.occurredMs, cursor.id, limit)

    private suspend fun newer(
        cursor: FeedCursor,
        limit: Int,
    ) = dao.before(cursor.day, cursor.occurredMs, cursor.id, limit)
}
