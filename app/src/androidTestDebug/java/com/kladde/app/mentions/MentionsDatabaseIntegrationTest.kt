package com.kladde.app.mentions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.composer.ComposerText
import com.kladde.app.composer.applyMention
import com.kladde.app.composer.withText
import com.kladde.app.database.JournalRules
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.PersonEntity
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSelection
import com.kladde.app.entries.TextSpan
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MentionsDatabaseIntegrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val zone = ZoneId.of("Asia/Kolkata")
    private val moment = EntryMoment.fromInstant(Instant.parse("2026-10-20T12:00:00Z"), zone)

    @Test
    fun twoAnnasStayDistinctAfterHandleChangeAndSelectionLinksOnlyChosenId() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val peopleDao = db.peopleDao()
                val annaOne =
                    PersonEntity(
                        id = JournalRules.newId(),
                        handle = "ana",
                        handleKey = "ana",
                        displayName = "Anna",
                        createdMs = 1L,
                        updatedMs = 1L,
                    )
                val annaTwo =
                    PersonEntity(
                        id = JournalRules.newId(),
                        handle = "ann2",
                        handleKey = "ann2",
                        displayName = "Anna",
                        createdMs = 2L,
                        updatedMs = 2L,
                    )
                peopleDao.insertPerson(annaOne)
                peopleDao.insertPerson(annaTwo)

                val renamedOne = annaOne.copy(handle = "anna-west", handleKey = "anna-west", updatedMs = 3L)
                peopleDao.updatePerson(renamedOne)

                val observed = observeMentionPeople(peopleDao).first()
                assertEquals(setOf(annaOne.id, annaTwo.id), observed.map { it.id }.toSet())
                assertTrue(observed.all { it.displayNameKey == "anna" })

                val body = "😀 Anna@example.test, then Anna\nEnd"
                val prompts =
                    findMentionPrompts(
                        body = body,
                        selection = TextSelection(28, 28),
                        composition = null,
                        links = emptyList(),
                        people = observed,
                        key = JournalRules::normalizeKey,
                    )
                val namePrompt = checkNotNull(activeNamePrompt(prompts, TextSelection(28, 28)))
                assertEquals("Anna", body.substring(namePrompt.span.start, namePrompt.span.end))
                assertEquals(setOf(annaOne.id, annaTwo.id), namePrompt.choices.map { (it.identity as DraftIdentity.Existing).id }.toSet())

                val chosen = namePrompt.choices.filterIsInstance<MentionChoice.Existing>().single { it.person.id == annaTwo.id }
                val (payloadAfterSelect, applied) =
                    checkNotNull(
                        DraftPayload(moment, body, selection = TextSelection(28, 28)).applyMention(namePrompt, chosen),
                    )
                assertEquals("😀 Anna@example.test, then @ann2\nEnd", applied.body)
                assertEquals(TextSelection(32, 32), applied.selection)

                val repo = EntriesRepository(db)
                val draft = checkNotNull(repo.begin(DraftSlot.New, moment))
                val savedDraft = checkNotNull(repo.autosave(draft.stamp.id, 1, payloadAfterSelect))
                val published = repo.publish(savedDraft.stamp) as PublishResult.Published

                val storedMentions = peopleDao.getMentionsForEntry(published.entryId)
                assertEquals(1, storedMentions.size)
                assertEquals(annaTwo.id, storedMentions.single().personId)
                assertEquals("@ann2", applied.body.substring(storedMentions.single().startU16, storedMentions.single().endU16))

                peopleDao.updatePerson(annaTwo.copy(handle = "anna-east", handleKey = "anna-east", updatedMs = 4L))
                val editDraft = checkNotNull(repo.begin(DraftSlot.Edit(published.entryId), moment))
                assertEquals("😀 Anna@example.test, then @ann2\nEnd", editDraft.payload.body)
                assertEquals(listOf(DraftMention(DraftIdentity.Existing(annaTwo.id), applied.span)), editDraft.payload.mentions)
                val prefixed = editDraft.payload.withText(ComposerText.at("👍🏽\n${applied.body}", 0, 0), replaced = TextSpan(0, 0))
                assertEquals(
                    applied.span.start + 5,
                    prefixed.mentions
                        .single()
                        .span.start,
                )
                assertEquals(
                    applied.span.end + 5,
                    prefixed.mentions
                        .single()
                        .span.end,
                )
                assertEquals(DraftIdentity.Existing(annaTwo.id), prefixed.mentions.single().identity)
            }
        }

    @Test
    fun pendingMentionTypedTwiceCreatesNoProfileOnDiscardAndExactlyOneOnPublish() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val repo = EntriesRepository(db)
                val peopleDao = db.peopleDao()

                val firstDraft = checkNotNull(repo.begin(DraftSlot.New, moment))
                val body = "Met @newperson and @newperson again"
                val firstPayload =
                    listOf(14, 29).fold(DraftPayload(moment, body)) { payload, caret ->
                        val prompt =
                            checkNotNull(
                                findActiveMentionPrompt(
                                    body,
                                    TextSelection(caret, caret),
                                    payload.mentions.map { it.span },
                                    emptyList(),
                                    JournalRules::normalizeKey,
                                ),
                            )
                        val create = prompt.choices.single() as MentionChoice.Create
                        checkNotNull(payload.applyMention(prompt, create)).first
                    }
                assertEquals(
                    listOf(
                        DraftMention(DraftIdentity.Pending("newperson"), TextSpan(4, 14)),
                        DraftMention(DraftIdentity.Pending("newperson"), TextSpan(19, 29)),
                    ),
                    firstPayload.mentions,
                )
                checkNotNull(repo.autosave(firstDraft.stamp.id, 1, firstPayload))
                assertTrue(peopleDao.getAllPeople().isEmpty())
                assertTrue(repo.discard(firstDraft.stamp.id))
                assertTrue(peopleDao.getAllPeople().isEmpty())
                assertTrue(peopleDao.getAllMentions().isEmpty())

                val secondDraft = checkNotNull(repo.begin(DraftSlot.New, moment))
                val savedSecond = checkNotNull(repo.autosave(secondDraft.stamp.id, 1, firstPayload))
                assertTrue(peopleDao.getAllPeople().isEmpty())
                val published = repo.publish(savedSecond.stamp) as PublishResult.Published

                val people = peopleDao.getAllPeople()
                assertEquals(1, people.size)
                assertEquals("newperson", people.single().handle)
                assertEquals("newperson", people.single().handleKey)
                assertNull(people.single().displayName)
                val mentions = peopleDao.getMentionsForEntry(published.entryId)
                assertEquals(2, mentions.size)
                assertTrue(mentions.all { it.personId == people.single().id })
                assertEquals(listOf(published.entryId), db.searchDao().matchEntryIds("newperson"))
            }
        }

    @Test
    fun observeMentionPeopleHandlesBlankDisplayNamesWithoutCrashing() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val peopleDao = db.peopleDao()
                peopleDao.insertPerson(PersonEntity(JournalRules.newId(), "blank", "blank", "   ", null, 1L, 1L))
                peopleDao.insertPerson(PersonEntity(JournalRules.newId(), "empty", "empty", "", null, 2L, 2L))
                peopleDao.insertPerson(PersonEntity(JournalRules.newId(), "none", "none", null, null, 3L, 3L))

                val observed = observeMentionPeople(peopleDao).first()
                assertEquals(3, observed.size)
                assertTrue(observed.all { it.displayNameKey == null })
            }
        }

    private inner class Fixture : Closeable {
        private val generation = UUID.randomUUID().toString()
        private val key = ByteArray(32).also(SecureRandom()::nextBytes)
        private var session: VaultSession? = null

        suspend fun open(mode: VaultOpenMode): KladdeDatabase {
            session?.close()
            val fresh = VaultSession(generation, key).also { session = it }
            return KladdeDatabaseFactory.openForSession(context, fresh, mode)
        }

        override fun close() {
            session?.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            key.fill(0)
        }
    }
}
