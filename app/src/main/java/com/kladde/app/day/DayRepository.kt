package com.kladde.app.day

import androidx.room.withTransaction
import com.kladde.app.database.FeedAttachmentCounts
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.vault.VaultSession
import com.kladde.app.weather.weatherPlaceFromEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal class DayRepository(
    private val database: KladdeDatabase,
    private val vault: VaultSession,
) {
    fun observe(request: DayRequest): Flow<DayJournal> =
        channelFlow<DayJournal> {
            checkVaultOpen()
            val closing =
                vault.scope.coroutineContext[Job]?.invokeOnCompletion {
                    this@channelFlow.cancel(CancellationException("Vault session is closed"))
                }
            try {
                database.invalidationTracker
                    .createFlow("entry", "entry_place", "mention", "person", "entry_media", "media", "entry_tag", "tag")
                    .map { read(request) }
                    .distinctUntilChanged()
                    .collect { day ->
                        checkVaultOpen()
                        send(day)
                    }
            } finally {
                closing?.dispose()
            }
        }.buffer(0)

    private suspend fun read(request: DayRequest): DayJournal {
        checkVaultOpen()
        val localDay = request.date.toString()
        val snapshot =
            try {
                database.withTransaction {
                    checkVaultOpen()
                    val rows = database.entryDao().getDayEntries(localDay)
                    val people = database.peopleDao()
                    val entryIds = rows.map { it.id }
                    val spans =
                        if (entryIds.isEmpty()) {
                            emptyMap()
                        } else {
                            entryIds.chunked(500).flatMap { people.getMentionsForEntries(it) }.groupBy { it.entryId }
                        }
                    val personIds =
                        spans.values
                            .flatten()
                            .map { it.personId }
                            .distinct()
                    val peopleById = personIds.chunked(500).flatMap { people.getPeopleByIds(it) }.associateBy { it.id }
                    val mentions =
                        spans.mapValues { (_, links) ->
                            links.mapNotNull { mention ->
                                peopleById[mention.personId]?.let { person ->
                                    DayMention(
                                        mention.entryId,
                                        person.id,
                                        mention.startU16,
                                        mention.endU16,
                                        person.handle,
                                        person.displayName,
                                        person.avatarId,
                                    )
                                }
                            }
                        }
                    val feed = database.feedDao()
                    // The same owned-link projection drives both the exact day total and each post.
                    // No decoder, external provider, or per-row query.
                    val attachments =
                        entryIds
                            .chunked(500)
                            .flatMap { feed.attachmentCounts(it) }
                            .associateBy(FeedAttachmentCounts::entryId)
                    val photos = attachments.values.sumOf(FeedAttachmentCounts::photos)
                    val tags = entryIds.chunked(500).flatMap { feed.tags(it) }.groupBy { it.entryId }
                    val weatherPlaces =
                        database.entryPlaceDao().weatherPlaces(localDay).mapNotNull { place ->
                            weatherPlaceFromEntity(place.entryId, place.label, place.latE7, place.lonE7)
                        }
                    DaySavedEntries(rows, mentions, photos, tags, weatherPlaces, attachments)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: Exception) {
                checkVaultOpen()
                throw problem
            }
        checkVaultOpen()
        return DayJournal.fromSaved(request, snapshot)
    }

    private fun checkVaultOpen() {
        if (!vault.isOpen) throw CancellationException("Vault session is closed")
    }
}
