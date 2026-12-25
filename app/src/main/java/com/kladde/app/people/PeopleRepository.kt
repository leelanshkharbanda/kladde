package com.kladde.app.people

import androidx.room.withTransaction
import com.kladde.app.database.JournalRules
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftPayload
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.PersonMissingException
import com.kladde.app.mentions.isMentionHandle
import com.kladde.app.notes.NotesRepository
import com.kladde.app.search.SearchIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.time.LocalDate

internal class PeopleRepository(
    private val database: KladdeDatabase,
    private val privateNotes: NotesRepository? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val people = database.peopleDao()
    private val directory = database.peopleQueries()
    private val drafts = database.draftDao()
    private val index = SearchIndex(database)

    fun observeDirectory(query: String = ""): Flow<List<PersonDirectoryRow>> =
        directory
            .observeDirectory()
            .map { rows -> filterPeopleDirectory(rows, query, JournalRules::normalizeKey) }
            .distinctUntilChanged()

    fun observeProfile(personId: String): Flow<PersonProfile?> =
        database.invalidationTracker
            .createFlow("person", "mention", "entry")
            .conflate()
            .map {
                val person = people.getPersonById(personId) ?: return@map null
                PersonProfile(person, directory.activity(personId))
            }.distinctUntilChanged()

    fun observeHistory(
        personId: String,
        day: LocalDate?,
    ): Flow<List<PersonHistoryEntry>> = directory.observeHistory(personId, day?.toString()).distinctUntilChanged()

    fun observeHistoryBodies(
        personId: String,
        day: LocalDate?,
        visibleIds: List<String>,
    ): Flow<Map<String, String>> {
        if (visibleIds.isEmpty()) return flowOf(emptyMap())
        return directory
            .observeHistoryBodies(personId, day?.toString(), visibleIds)
            .map { rows -> rows.associate { it.id to it.body } }
            .distinctUntilChanged()
    }

    suspend fun getPerson(personId: String): PersonEntity? = people.getPersonById(personId)

    suspend fun create(
        handle: String,
        displayName: String?,
    ): PersonWriteResult = saveIdentity(null, handle, displayName)

    suspend fun update(
        personId: String,
        handle: String,
        displayName: String?,
    ): PersonWriteResult = saveIdentity(personId, handle, displayName)

    suspend fun replacePortrait(
        personId: String,
        pngBytes: ByteArray,
        widthPx: Int,
        heightPx: Int,
    ): MediaEntity? {
        if (people.getPersonById(personId) == null) return null
        val saved =
            try {
                database.media.importImage(
                    MediaOwner.Person(personId),
                    pngBytes.inputStream(),
                    widthPx,
                    heightPx,
                    "image/png",
                )
            } catch (_: PersonMissingException) {
                reconcileMediaQuietly()
                return null
            }
        reconcileMediaQuietly()
        return saved
    }

    suspend fun removePortrait(personId: String) {
        val avatarId = people.getPersonById(personId)?.avatarId ?: return
        database.media.unlink(MediaOwner.Person(personId), avatarId)
        reconcileMediaQuietly()
    }

    suspend fun deletionPreview(personId: String): PersonDeletionPreview? = database.withTransaction { readDeletionPreview(personId) }

    suspend fun deleteConfirmed(preview: PersonDeletionPreview): PersonDeleteResult {
        val result =
            database.withTransaction {
                val personId = preview.person.id
                val current = readDeletionPreview(personId) ?: return@withTransaction PersonDeleteResult.Missing
                if (current != preview) return@withTransaction PersonDeleteResult.ReviewAgain(current)
                invalidatePersonInDrafts(personId)
                people.deletePersonById(personId)
                reindex(current.linkedEntryIds)
                PersonDeleteResult.Deleted
            }
        if (result == PersonDeleteResult.Deleted) reconcileMediaQuietly()
        return result
    }

    private suspend fun readDeletionPreview(personId: String): PersonDeletionPreview? {
        val person = people.getPersonById(personId) ?: return null
        return PersonDeletionPreview(
            person,
            people.getEntryIdsMentioning(personId).sorted(),
            people.countNotesForPerson(personId),
            privateNotes?.draftStamp(personId),
        )
    }

    private suspend fun saveIdentity(
        personId: String?,
        rawHandle: String,
        displayName: String?,
    ): PersonWriteResult {
        val handle = rawHandle.trim().removePrefix("@").trim()
        if (!isMentionHandle(handle)) return PersonWriteResult.InvalidHandle
        val key = JournalRules.normalizeHandleKey(handle)
        val name = displayName?.trim()?.ifBlank { null }
        return database.withTransaction {
            val previous =
                personId?.let {
                    people.getPersonById(it) ?: return@withTransaction PersonWriteResult.Missing
                }
            people.getPersonByHandleKey(key)?.takeIf { it.id != personId }?.let {
                return@withTransaction PersonWriteResult.HandleTaken(it.id)
            }
            val now = clockMs()
            if (previous == null) {
                val id = JournalRules.newId()
                people.insertPerson(PersonEntity(id, handle, key, name, createdMs = now, updatedMs = now))
                PersonWriteResult.Saved(id)
            } else {
                if (previous.handle != handle || previous.displayName != name) {
                    people.updatePerson(previous.copy(handle = handle, handleKey = key, displayName = name, updatedMs = now))
                    reindex(people.getEntryIdsMentioning(previous.id))
                }
                PersonWriteResult.Saved(previous.id)
            }
        }
    }

    private suspend fun invalidatePersonInDrafts(personId: String) {
        val now = clockMs()
        for (draft in drafts.getAll()) {
            val payload =
                runCatching { Json.decodeFromString(DraftPayload.serializer(), draft.payload) }.getOrNull()
                    ?: continue
            val stripped = stripDeletedPersonFromDraft(payload, personId) ?: continue
            drafts.update(
                draft.copy(
                    payload = Json.encodeToString(DraftPayload.serializer(), stripped),
                    revision = draft.revision + 1,
                    updatedMs = now,
                ),
            )
        }
    }

    private suspend fun reindex(entryIds: List<String>) {
        index.refreshAll(entryIds)
    }

    private suspend fun reconcileMediaQuietly() {
        try {
            database.media.reconcile()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Unit
        }
    }
}

internal fun filterPeopleDirectory(
    rows: List<PersonDirectoryRow>,
    query: String,
    normalizeKey: (String) -> String,
): List<PersonDirectoryRow> {
    val handleOnly = query.trimStart().startsWith('@')
    val key =
        query
            .trim()
            .removePrefix("@")
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.let(normalizeKey)
            ?: return rows
    return rows.filter { (person) ->
        key in person.handleKey ||
            (
                !handleOnly && person.displayName
                    ?.takeIf { it.isNotBlank() }
                    ?.let { key in normalizeKey(it) } == true
            )
    }
}

internal fun stripDeletedPersonFromDraft(
    payload: DraftPayload,
    personId: String,
): DraftPayload? {
    val remaining =
        payload.mentions.filterNot {
            it.identity is DraftIdentity.Existing && it.identity.id == personId
        }
    return if (remaining.size == payload.mentions.size) null else payload.copy(mentions = remaining)
}
