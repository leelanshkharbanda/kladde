package com.kladde.app.search

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.DraftEntity
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.EntryTagEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MediaEntity
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.database.TagEntity
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSelection
import com.kladde.app.media.MediaOwner
import com.kladde.app.tagging.TagCreation
import com.kladde.app.tagging.TagEditResult
import com.kladde.app.tagging.TaggingRepository
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SearchDatabaseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val day = LocalDate.of(2027, 1, 2)
    private val todayTime = 1798828200000L
    private val first = entry("00000000-0000-0000-0000-000000000001", "@ana @ana OR NEAR répos", 4)
    private val second = entry("00000000-0000-0000-0000-000000000002", "@ana-other हिंदी", 2)
    private val person = id()
    private val sameNamePerson = id()
    private val tag = id()
    private val clip = id()
    private val secondClip = id()

    @Test
    fun boundSearchUsesTheEncryptedIndexAndTheSameSavedRowsForAllFacets() =
        runBlocking {
            Fixture().use { fixture ->
                val (session, database) = fixture.open(VaultOpenMode.CREATE)
                val search = SearchRepository(database, session)
                assertEquals(SearchResult.Unfiltered(emptyList()), search.search(SearchRequest()))
                assertFalse(search.search(SearchRequest("station")).hasEntries)
                seed(database)
                assertTrue(search.search(SearchRequest("nomatchfixture")).hasEntries)
                assertEquals(emptyList<SearchMatch>(), search.search(SearchRequest("nomatchfixture")).matches)
                val criteria =
                    SearchFilters(
                        personIds = setOf(person),
                        tagIds = setOf(tag),
                        moods = setOf(4),
                        dates = SearchDates(day, day),
                        bookmarkedOnly = true,
                        media = setOf(SearchMedia.AUDIO),
                    )
                val result = search.search(SearchRequest("stat", criteria)) as SearchResult.Filtered
                assertEquals(7, result.activeCount)
                assertEquals(listOf(SearchMatch(first.id, day, todayTime, 19800, 0, 4)), result.matches)
                val excerpts = search.excerpts("stat", result.matches).getValue(first.id)
                assertEquals(
                    listOf(SearchExcerptSource.Recording(clip), SearchExcerptSource.Recording(secondClip)),
                    excerpts.map { it.source },
                )
                assertEquals(
                    listOf("station", "station"),
                    excerpts.map { excerpt ->
                        val span = excerpt.highlights.single()
                        excerpt.text.substring(span.start, span.endExclusive)
                    },
                )
                assertEquals(
                    SearchExcerptSource.Body,
                    search
                        .excerpts("repos", search.search(SearchRequest("repos")).matches)
                        .getValue(first.id)
                        .single()
                        .source,
                )
                assertEquals(
                    emptyMap<String, List<SearchExcerpt>>(),
                    search.excerpts("noteprivacyonly", search.search(SearchRequest()).matches),
                )
                assertEquals(listOf(second.id, first.id), search.ids())
                assertEquals(listOf(second.id), search.ids(filters = SearchFilters(personIds = setOf(sameNamePerson))))
                assertEquals(listOf(first.id), search.ids("\"OR\" NEAR *"))
                assertEquals(listOf(second.id), search.ids("हिंदी"))
                assertEquals(listOf(first.id), search.ids("repos"))
                assertTrue(search.search(SearchRequest("!?\"📓", criteria)) is SearchResult.InvalidQuery)
                assertEquals(emptyList<String>(), search.ids("noteprivacyonly"))
                assertEquals(emptyList<String>(), search.ids("draftprivacyonly"))

                val (reopened, current) = fixture.open(VaultOpenMode.EXISTING)
                val fresh = SearchRepository(current, reopened)
                assertEquals(listOf(first.id), fresh.ids("station"))
                current.media.unlink(MediaOwner.Entry(first.id), clip)
                val remaining = fresh.excerpts("station", fresh.search(SearchRequest("station")).matches).getValue(first.id)
                assertEquals(SearchExcerptSource.Recording(secondClip), remaining.single().source)
                current.media.unlink(MediaOwner.Entry(first.id), secondClip)
                assertEquals(emptyList<String>(), fresh.ids("station"))
                assertEquals(emptyList<String>(), fresh.ids(filters = SearchFilters(media = setOf(SearchMedia.AUDIO))))

                val entries = EntriesRepository(current)
                val draft = checkNotNull(entries.begin(DraftSlot.Edit(first.id)))
                val replacement = "replacementneedle"
                val stamp =
                    checkNotNull(
                        entries.autosave(
                            draft.stamp.id,
                            1,
                            draft.payload.copy(
                                body = replacement,
                                mentions = emptyList(),
                                selection = TextSelection(replacement.length, replacement.length),
                            ),
                        ),
                    ).stamp
                assertEquals(PublishResult.Published(first.id, day.toString()), entries.publish(stamp))
                assertEquals(emptyList<String>(), fresh.ids("repos"))
                assertEquals(listOf(first.id), fresh.ids("replacementneedle"))

                val tags = TaggingRepository(current)
                val tagEdit = checkNotNull(tags.openEdit(first.id))
                val withoutTea = tagEdit.selection.toggle(tagEdit.selection.choices("Tea").single())
                val withRiverside = (withoutTea.create("Riverside") as TagCreation.Added).selection
                assertEquals(TagEditResult.APPLIED, tags.confirmEdit(tagEdit, withRiverside))
                assertEquals(listOf(second.id), fresh.ids("tea"))
                val riverside = checkNotNull(current.tagDao().getTagByKey("riverside"))
                val matches = fresh.search(SearchRequest("riverside")).matches
                assertEquals(listOf(first.id), matches.map { it.entryId })
                assertEquals(
                    SearchExcerptSource.Tag(riverside.id),
                    fresh
                        .excerpts("riverside", matches)
                        .getValue(first.id)
                        .single()
                        .source,
                )

                entries.deleteConfirmed(checkNotNull(entries.deletionImpact(first.id)))
                assertEquals(emptyList<String>(), fresh.ids("replacementneedle"))
                assertEquals(listOf(second.id), fresh.ids())
            }
        }

    @Test
    fun latestRequestAndVaultLockControlTheSameObserver() =
        runBlocking {
            Fixture().use { fixture ->
                val (session, database) = fixture.open(VaultOpenMode.CREATE)
                seed(database)
                val search = SearchRepository(database, session)
                val queries = Channel<SearchRequest>(Channel.UNLIMITED)
                val observed = Channel<List<String>>(Channel.UNLIMITED)
                val collector =
                    async {
                        search.observe(queries.receiveAsFlow()).collect { result ->
                            observed.send(result.matches.map(SearchMatch::entryId))
                        }
                    }
                queries.send(SearchRequest("repos"))
                assertEquals("initial indexed text query", listOf(first.id), withTimeoutOrNull(5_000) { observed.receive() })
                queries.send(SearchRequest("nothingmatches"))
                queries.send(SearchRequest("हिंदी"))
                val latest =
                    withTimeoutOrNull(5_000) {
                        val ids = observed.receive()
                        if (ids.isEmpty()) observed.receive() else ids
                    }
                assertEquals("latest query after rapid replacement", listOf(second.id), latest)

                session.close()
                assertEquals(
                    "vault close cancels collection without ending the request publisher",
                    true,
                    withTimeoutOrNull(5_000) {
                        collector.join()
                        collector.isCancelled
                    },
                )
                queries.close()
                assertTrue(runCatching { search.search(SearchRequest()) }.exceptionOrNull() is CancellationException)
            }
        }

    @Test
    fun viewportUsesOnlyPublishedBodiesAndKeepsRecordingSourceIds() =
        runBlocking {
            Fixture().use { fixture ->
                val (session, database) = fixture.open(VaultOpenMode.CREATE)
                seed(database)
                val search = SearchRepository(database, session)
                val directory = withTimeout(5_000) { search.observeDirectory().first() }
                assertEquals(setOf("ana", "ana-other"), directory.people.mapNotNull { it.detail }.toSet())
                assertEquals(listOf("Tea"), directory.tags.map { it.label })
                val all = search.search(SearchRequest()).matches
                val preview = withTimeout(5_000) { search.observeViewport("", all).first() }
                assertEquals(first.body, preview.getValue(first.id).single().text)
                assertEquals(setOf(first.id, second.id), preview.keys)
                val matching = search.search(SearchRequest("station")).matches
                val snippets = withTimeout(5_000) { search.observeViewport("station", matching).first() }
                assertEquals(
                    listOf(SearchExcerptSource.Recording(clip), SearchExcerptSource.Recording(secondClip)),
                    snippets.getValue(first.id).map { it.source },
                )
            }
        }

    private suspend fun SearchRepository.ids(
        query: String = "",
        filters: SearchFilters = SearchFilters(),
    ): List<String> = search(SearchRequest(query, filters)).matches.map(SearchMatch::entryId)

    private fun entry(
        id: String,
        body: String,
        mood: Int,
    ) = EntryEntity(
        id,
        body,
        todayTime,
        "Asia/Kolkata",
        19800,
        day.toString(),
        0,
        mood,
        bookmarkedMs = todayTime + 1,
        createdMs = todayTime,
        updatedMs = todayTime,
    )

    private suspend fun seed(database: KladdeDatabase) =
        database.withTransaction {
            database.entryDao().insert(first)
            database.entryDao().insert(second)
            val people = database.peopleDao()
            people.insertPerson(PersonEntity(person, "ana", "ana", "Ana", createdMs = 1, updatedMs = 1))
            people.insertPerson(PersonEntity(sameNamePerson, "ana-other", "ana-other", "Ana", createdMs = 1, updatedMs = 1))
            people.insertMentions(
                listOf(
                    MentionEntity(first.id, 0, 4, person),
                    MentionEntity(first.id, 5, 9, person),
                    MentionEntity(second.id, 0, 10, sameNamePerson),
                ),
            )
            people.insertNote(PersonNoteEntity(id(), person, body = "noteprivacyonly", createdMs = 1, updatedMs = 1))
            database.tagDao().insertTag(TagEntity(tag, "Tea", "tea", createdMs = 1, updatedMs = 1))
            database.tagDao().insertEntryTags(listOf(EntryTagEntity(first.id, tag, 0, 1), EntryTagEntity(second.id, tag, 0, 1)))
            val media = database.mediaDao()
            media.insert(MediaEntity(clip, "audio", "audio/mp4", 10, durationMs = 1000, createdMs = 1))
            media.insert(MediaEntity(secondClip, "audio", "audio/mp4", 10, durationMs = 1000, createdMs = 1))
            media.insertEntryMedia(listOf(EntryMediaEntity(first.id, 0, clip), EntryMediaEntity(first.id, 1, secondClip)))
            media.upsertTranscript(TranscriptEntity(clip, "complete", text = "station", updatedMs = 1))
            media.upsertTranscript(TranscriptEntity(secondClip, "complete", text = "🚆 metro station", updatedMs = 1))
            val index = SearchIndex(database)
            index.refreshForMedia(clip)
            index.refresh(second.id)
            database.draftDao().upsert(
                DraftEntity(id(), "new", payloadVersion = 1, payload = "draftprivacyonly", revision = 1, updatedMs = 1),
            )
        }

    private fun id() = UUID.randomUUID().toString()

    private inner class Fixture : Closeable {
        private val generation = id()
        private val name = KladdeDatabase.fileNameForGeneration(generation)
        private val key = ByteArray(32).also(SecureRandom()::nextBytes)
        private var session: VaultSession? = null

        suspend fun open(mode: VaultOpenMode): Pair<VaultSession, KladdeDatabase> {
            session?.close()
            val opened = VaultSession(generation, key).also { session = it }
            return opened to KladdeDatabaseFactory.openForSession(context, opened, mode)
        }

        override fun close() {
            session?.close()
            context.deleteDatabase(name)
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
            key.fill(0)
        }
    }
}
