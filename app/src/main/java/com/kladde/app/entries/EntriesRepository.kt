package com.kladde.app.entries

import androidx.room.withTransaction
import com.kladde.app.database.DraftEntity
import com.kladde.app.database.DraftMediaEntity
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.JournalRules
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaKind
import com.kladde.app.database.REPLY_DRAFT_SLOT_PREFIX
import com.kladde.app.media.MediaReadResult
import com.kladde.app.media.UnavailableMediaException
import com.kladde.app.placement.PlacementChange
import com.kladde.app.placement.withPhotoSuggestions
import com.kladde.app.search.SearchIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId

class EntriesRepository(
    private val database: KladdeDatabase,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val entries = database.entryDao()
    private val drafts = database.draftDao()
    private val media = database.mediaDao()
    private val relations = EntryRelations(database)

    suspend fun getEntry(id: String): EntryEntity? = entries.getById(id)

    fun observeEntry(id: String) = entries.observeById(id)

    fun observeDay(localDay: String) = entries.observeDay(localDay)

    internal fun observeRecoverableFollowUp(entryId: String) =
        drafts
            .observeReplyDraftForEntry(entryId)
            .map { row ->
                val draft = row?.draft ?: return@map null
                val slot = draft.validSlot() as? DraftSlot.Reply ?: return@map null
                slot.rootId.takeIf { decode(draft).hasRecoverableContent(row.hasMedia) }
            }.distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    suspend fun readPage(
        limit: Int,
        after: EntryEntity? = null,
    ): List<EntryEntity> {
        require(limit > 0) { "Page size must be positive" }
        return if (after == null) {
            entries.getFeedPage(limit)
        } else {
            entries.getFeedPageAfter(after.localDay, after.occurredMs, after.id, limit)
        }
    }

    suspend fun begin(
        slot: DraftSlot,
        initialMoment: EntryMoment = EntryMoment.fromInstant(Instant.ofEpochMilli(clockMs()), ZoneId.systemDefault()),
    ): JournalDraft? = beginDraft(slot, initialMoment, freshOnly = false)

    internal suspend fun beginFreshEdit(
        slot: DraftSlot.Edit,
        moment: EntryMoment,
    ): JournalDraft? = beginDraft(slot, moment, freshOnly = true)

    private suspend fun beginDraft(
        slot: DraftSlot,
        initialMoment: EntryMoment,
        freshOnly: Boolean,
    ): JournalDraft? =
        database.withTransaction {
            val key = slot.storageKey()
            drafts.getBySlot(key)?.let { return@withTransaction if (freshOnly) null else snapshot(it) }
            val original = if (slot is DraftSlot.Edit) entries.getById(slot.entryId) ?: return@withTransaction null else null
            val parent =
                if (slot is DraftSlot.Reply) {
                    entries.getById(slot.rootId)?.takeIf { it.parentId == null } ?: return@withTransaction null
                } else {
                    null
                }
            val payload = original?.let { relations.editPayload(it) } ?: DraftPayload(initialMoment)
            payload.validateSpans()
            val row =
                DraftEntity(
                    id = JournalRules.newId(),
                    slot = key,
                    targetId = original?.id,
                    baseRevision = original?.revision,
                    parentId = parent?.id,
                    payloadVersion = PAYLOAD_VERSION,
                    payload = Json.encodeToString(DraftPayload.serializer(), payload),
                    revision = 0,
                    updatedMs = clockMs(),
                )
            drafts.upsert(row)
            if (original != null) {
                drafts.insertDraftMedia(media.getEntryMedia(original.id).map { DraftMediaEntity(row.id, it.position, it.mediaId) })
            }
            snapshot(row)
        }

    suspend fun recover(slot: DraftSlot): JournalDraft? =
        database.withTransaction {
            drafts.getBySlot(slot.storageKey())?.let { snapshot(it) }
        }

    suspend fun autosave(
        id: DraftId,
        revision: Int,
        payload: DraftPayload,
    ): JournalDraft? =
        database.withTransaction {
            val row = drafts.getById(id.value) ?: return@withTransaction null
            if (revision <= row.revision || row.validSlot() == null) return@withTransaction null
            val saved = payload.autosaveSnapshot()
            saved.validateSpans()
            val updated =
                row.copy(
                    payloadVersion = PAYLOAD_VERSION,
                    payload = Json.encodeToString(saved),
                    revision = revision,
                    updatedMs = clockMs(),
                )
            drafts.update(updated)
            JournalDraft(currentStamp(updated), saved)
        }

    internal suspend fun applyPlacement(change: PlacementChange): JournalDraft? =
        database.withTransaction {
            val row = drafts.getById(change.stamp.id.value)?.takeIf { it.validSlot() != null } ?: return@withTransaction null
            val draft = snapshot(row)
            val payload = change.applyTo(draft) ?: return@withTransaction null
            savePlacement(row, draft, payload)
        }

    internal suspend fun hasDraft(id: DraftId): Boolean = drafts.getById(id.value) != null

    internal suspend fun isCurrentDraftPhoto(
        stamp: DraftStamp,
        mediaId: String,
    ): Boolean = database.withTransaction { currentPhotoDraft(stamp, mediaId) != null }

    internal suspend fun applyDraftPhotoMetadata(
        stamp: DraftStamp,
        mediaId: String,
        moment: EntryMoment?,
        place: DraftPlace?,
    ): JournalDraft? =
        database.withTransaction {
            val row = currentPhotoDraft(stamp, mediaId) ?: return@withTransaction null
            val draft = JournalDraft(stamp, decode(row))
            savePlacement(row, draft, draft.payload.withPhotoSuggestions(moment, place))
        }

    suspend fun discard(id: DraftId): Boolean =
        database.withTransaction {
            if (drafts.getById(id.value) == null) return@withTransaction false
            drafts.deleteById(id.value)
            true
        }

    internal suspend fun discardPristineEdit(
        slot: DraftSlot.Edit,
        stamp: DraftStamp,
    ): Boolean =
        database.withTransaction {
            val row = drafts.getById(stamp.id.value) ?: return@withTransaction false
            if (stamp.revision != 0 || row.validSlot() != slot || currentStamp(row) != stamp) return@withTransaction false
            val original = entries.getById(slot.entryId) ?: return@withTransaction false
            if (row.baseRevision != original.revision || decode(row) != relations.editPayload(original) ||
                stamp.mediaIds != media.getEntryMedia(original.id).map { it.mediaId }
            ) {
                return@withTransaction false
            }
            drafts.deleteById(row.id)
            true
        }

    internal suspend fun discardUnusedPhotoDraft(id: DraftId): Boolean =
        database.withTransaction {
            val row = drafts.getById(id.value) ?: return@withTransaction false
            if (row.validSlot() != DraftSlot.New || row.revision != 0 || drafts.getDraftMedia(row.id).isNotEmpty()) {
                return@withTransaction false
            }
            val payload = decode(row)
            if (payload != DraftPayload(payload.moment)) return@withTransaction false
            drafts.deleteById(row.id)
            true
        }

    suspend fun orderAttachments(
        stamp: DraftStamp,
        orderedIds: List<String>,
    ): JournalDraft? =
        database.withTransaction {
            val row = drafts.getById(stamp.id.value) ?: return@withTransaction null
            if (stamp != currentStamp(row) || row.validSlot() == null) return@withTransaction null
            require(orderedIds.size == orderedIds.toSet().size && stamp.mediaIds.containsAll(orderedIds)) {
                "Only the draft's existing attachments can be ordered or removed"
            }
            if (orderedIds == stamp.mediaIds) return@withTransaction snapshot(row)
            val updated = row.copy(updatedMs = clockMs())
            drafts.update(updated)
            drafts.clearDraftMedia(row.id)
            drafts.insertDraftMedia(orderedIds.mapIndexed { position, id -> DraftMediaEntity(row.id, position, id) })
            snapshot(updated)
        }

    suspend fun publish(stamp: DraftStamp): PublishResult = publish(stamp, asNew = false)

    internal suspend fun publishEditAsNew(stamp: DraftStamp): PublishResult = publish(stamp, asNew = true)

    private suspend fun publish(
        stamp: DraftStamp,
        asNew: Boolean,
    ): PublishResult {
        suspend fun missingDraft(): PublishResult = if (asNew) PublishResult.DraftClosed else completed(stamp.id)

        suspend fun blocked(row: DraftEntity): PublishResult? =
            when {
                stamp != currentStamp(row) -> PublishResult.DraftChanged
                asNew && row.validSlot() !is DraftSlot.Edit -> PublishResult.DraftClosed
                else -> null
            }

        val open =
            database.withTransaction {
                val row = drafts.getById(stamp.id.value) ?: return@withTransaction missingDraft()
                blocked(row)
            }
        if (open != null) return open
        return try {
            database.media.withReadyAttachments(stamp.mediaIds) {
                val row = drafts.getById(stamp.id.value) ?: return@withReadyAttachments missingDraft()
                blocked(row)?.let { return@withReadyAttachments it }
                publish(row, stamp.mediaIds, asNew)
            }
        } catch (failure: UnavailableMediaException) {
            if (failure.reason == MediaReadResult.Reason.LOCKED) {
                throw CancellationException("Attachment verification canceled by vault lock", failure)
            }
            database.withTransaction {
                val row = drafts.getById(stamp.id.value) ?: return@withTransaction missingDraft()
                blocked(row) ?: PublishResult.AttachmentUnavailable
            }
        }
    }

    internal suspend fun tagDraftChanges(
        tagId: String,
        oldKey: String,
        operation: TagDraftOperation,
    ): List<TagDraftChange> {
        check(database.inTransaction())
        val identity = DraftIdentity.Existing(tagId)
        return drafts
            .getAll()
            .mapNotNull { row ->
                decode(row).reconcileTagWrite(identity, oldKey, operation)?.let { TagDraftChange(row, it) }
            }.sortedBy { it.row.id }
    }

    internal suspend fun applyTagDraftChanges(
        changes: List<TagDraftChange>,
        now: Long,
    ) {
        check(database.inTransaction())
        for ((row, payload) in changes) {
            drafts.update(
                row.copy(
                    payloadVersion = PAYLOAD_VERSION,
                    payload = Json.encodeToString(DraftPayload.serializer(), payload),
                    revision = Math.addExact(row.revision, 1),
                    updatedMs = now,
                ),
            )
        }
    }

    suspend fun deletionImpact(id: String): DeletionImpact? = database.withTransaction { impact(id) }

    suspend fun deleteConfirmed(confirmation: DeletionImpact): DeleteResult =
        database.withTransaction {
            val current = impact(confirmation.entryId) ?: return@withTransaction DeleteResult.NOT_FOUND
            if (current != confirmation) return@withTransaction DeleteResult.CONFIRM_AGAIN
            current.drafts.forEach { drafts.deleteById(it.id.value) }
            database.searchDao().deleteDocument(current.entryId)
            entries.deleteById(current.entryId)
            DeleteResult.DELETED
        }

    private suspend fun publish(
        row: DraftEntity,
        mediaIds: List<String>,
        asNew: Boolean,
    ): PublishResult {
        val payload = decode(row)
        if (!payload.hasPublishableContent(mediaIds.size)) return PublishResult.Empty
        payload.validateSpans()

        val existing =
            when (val slot = row.validSlot() ?: return PublishResult.DraftClosed) {
                DraftSlot.New -> {
                    null
                }

                is DraftSlot.Edit -> {
                    val target = entries.getById(slot.entryId) ?: return PublishResult.DraftClosed
                    if (!asNew && target.revision != row.baseRevision) {
                        return PublishResult.EditConflict(target.id, target.revision)
                    }
                    target.takeUnless { asNew }
                }

                is DraftSlot.Reply -> {
                    val root = entries.getById(slot.rootId) ?: return PublishResult.DraftClosed
                    if (root.parentId != null) return PublishResult.DraftClosed
                    null
                }
            }

        val now = clockMs()
        val entry = payload.toEntry(row, existing, now)
        if (existing == null) entries.insert(entry) else entries.update(entry)
        media.clearEntryMedia(entry.id)
        media.insertEntryMedia(mediaIds.mapIndexed { position, id -> EntryMediaEntity(entry.id, position, id) })
        relations.replace(entry, payload, now, existing)
        SearchIndex(database).refresh(entry.id)
        drafts.deleteById(row.id)
        return PublishResult.Published(entry.id, entry.localDay)
    }

    private suspend fun completed(id: DraftId): PublishResult =
        entries.getById(id.value)?.let {
            PublishResult.Published(it.id, it.localDay)
        } ?: PublishResult.DraftClosed

    private suspend fun savePlacement(
        row: DraftEntity,
        draft: JournalDraft,
        payload: DraftPayload,
    ): JournalDraft {
        if (payload == draft.payload) return draft
        val updated =
            row.copy(
                payloadVersion = PAYLOAD_VERSION,
                payload = Json.encodeToString(payload),
                revision = row.revision + 1,
                updatedMs = clockMs(),
            )
        drafts.update(updated)
        return JournalDraft(draft.stamp.copy(revision = updated.revision), payload)
    }

    private suspend fun currentPhotoDraft(
        stamp: DraftStamp,
        mediaId: String,
    ): DraftEntity? {
        if (mediaId !in stamp.mediaIds) return null
        val row = drafts.getById(stamp.id.value) ?: return null
        return row.takeIf { stamp == currentStamp(it) && media.getById(mediaId)?.kind == MediaKind.IMAGE.code }
    }

    private suspend fun currentStamp(row: DraftEntity): DraftStamp =
        DraftStamp(DraftId(row.id), row.revision, drafts.getDraftMedia(row.id).map { it.mediaId })

    private suspend fun snapshot(row: DraftEntity): JournalDraft = JournalDraft(currentStamp(row), decode(row))

    private suspend fun impact(id: String): DeletionImpact? {
        val entry = entries.getById(id) ?: return null
        return DeletionImpact(
            entry.id,
            entry.revision,
            entries.getReplies(id).map { it.id },
            drafts.getDraftsAffectedByEntry(id).map { currentStamp(it) },
            media.getEntryMedia(id).map { it.mediaId },
        )
    }

    private fun decode(row: DraftEntity): DraftPayload {
        check(row.payloadVersion in 1..PAYLOAD_VERSION) { "Unsupported draft format" }
        return try {
            val payload = Json.decodeFromString(DraftPayload.serializer(), row.payload)
            if (row.payloadVersion == 1) payload.copy(manualTime = true) else payload
        } catch (_: IllegalArgumentException) {
            throw IllegalStateException("Draft data could not be read")
        }
    }

    private companion object {
        const val PAYLOAD_VERSION = 2
    }
}

private fun DraftSlot.storageKey(): String =
    when (this) {
        DraftSlot.New -> "new"
        is DraftSlot.Edit -> "edit:$entryId"
        is DraftSlot.Reply -> "$REPLY_DRAFT_SLOT_PREFIX$rootId"
    }

private fun DraftEntity.validSlot(): DraftSlot? {
    val candidate =
        when {
            targetId != null && baseRevision != null && parentId == null -> DraftSlot.Edit(targetId)
            targetId == null && baseRevision == null && parentId != null -> DraftSlot.Reply(parentId)
            targetId == null && baseRevision == null && parentId == null -> DraftSlot.New
            else -> return null
        }
    return candidate.takeIf { it.storageKey() == slot }
}

private fun DraftPayload.toEntry(
    draft: DraftEntity,
    existing: EntryEntity?,
    now: Long,
): EntryEntity =
    EntryEntity(
        id = existing?.id ?: draft.id,
        body = body,
        occurredMs = moment.occurredMs,
        zoneId = moment.zoneId,
        offsetSec = moment.offsetSec,
        localDay = moment.localDay,
        minute = moment.minute,
        manualTime = manualTime,
        manualPlace = manualPlace,
        mood = mood,
        parentId = if (existing == null) draft.parentId else existing.parentId,
        bookmarkedMs = existing?.bookmarkedMs,
        revision = existing?.let { Math.addExact(it.revision, 1) } ?: 1,
        createdMs = existing?.createdMs ?: now,
        updatedMs = now,
    )
