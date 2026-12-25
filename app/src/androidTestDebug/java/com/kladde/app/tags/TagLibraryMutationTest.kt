package com.kladde.app.tags

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.composer.ComposerText
import com.kladde.app.composer.withText
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.media.MediaRepository
import com.kladde.app.tagging.TagOption
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TagLibraryMutationTest {
    @Test
    fun duplicateAndCollisionKeepIdentityWhileRenameReindexesAndRepairsPendingDrafts() =
        runBlocking {
            withLibrary { db, library, entries ->
                val tea = (library.add("Tea", "🍵") as TagWriteResult.Saved).tag
                val work = (library.add("Work", "💼") as TagWriteResult.Saved).tag
                assertEquals(TagWriteResult.Existing(tea), library.add(" ＃ＴＥＡ ", "🫖"))
                assertEquals(TagWriteResult.InvalidEmoji, library.add("Invalid", "tea"))
                val literal = publish(entries, "Between #tea and #Tea.")
                val explicit = publish(entries, "Quiet station", tea)
                val sentinel = publish(entries, "Work note", work)
                val original = entries.getEntry(literal)
                val spans = db.tagDao().getTagSpans(literal)
                val draft = draft(entries, "Draft #tea")
                assertEquals(TagWriteResult.Collision(work), library.rename(tea.id, "ＷＯＲＫ"))
                assertEquals(draft, entries.recover(DraftSlot.New))
                assertEquals(setOf(literal, explicit), db.searchDao().matchEntryIds("tea").toSet())
                assertEquals(emptyList<String>(), db.searchDao().matchEntryIds("chai"))

                val chai = tea.copy(name = "Chai", nameKey = "chai")
                assertEquals(TagWriteResult.Saved(chai), library.rename(tea.id, " #Chai "))
                assertEquals(chai, library.observeDetail(tea.id, range).first()?.tag)
                assertEquals(setOf(literal, explicit), db.searchDao().matchEntryIds("chai").toSet())
                assertEquals(listOf(literal), db.searchDao().matchEntryIds("tea"))
                assertEquals(original, entries.getEntry(literal))
                assertEquals(spans, db.tagDao().getTagSpans(literal))
                assertEquals(listOf(tea.id), db.tagDao().getEntryTags(literal).map { it.tagId })
                assertEquals(listOf(work.id), db.tagDao().getEntryTags(sentinel).map { it.tagId })

                val repaired = checkNotNull(entries.recover(DraftSlot.New))
                assertEquals(draft.payload.body, repaired.payload.body)
                assertEquals(draft.payload.selection, repaired.payload.selection)
                assertEquals(
                    draft.payload.tags.map { it.copy(identity = DraftIdentity.Existing(tea.id), emoji = null) },
                    repaired.payload.tags,
                )
                assertEquals(draft.stamp.revision + 1, repaired.stamp.revision)
                assertNull(entries.autosave(draft.stamp.id, draft.stamp.revision + 1, draft.payload))
                assertEquals(TagWriteResult.InvalidEmoji, library.changeEmoji(tea.id, "x"))
                assertEquals(TagWriteResult.Saved(chai.copy(emoji = "🫖")), library.changeEmoji(tea.id, " 🫖 "))
                assertEquals(TagWriteResult.Saved(chai.copy(emoji = null)), library.changeEmoji(tea.id, " "))
                assertEquals(
                    listOf(tea.id to null),
                    library
                        .observeDirectory()
                        .first()
                        .filter { it.tag.id == tea.id }
                        .map { it.tag.id to it.tag.emoji },
                )
                assertEquals(setOf(literal, explicit), db.searchDao().matchEntryIds("chai").toSet())
            }
        }

    @Test
    fun deletionNeedsFreshDraftImpactAndRollsBackBeforeRemovingLinksNotBodies() =
        runBlocking {
            withLibrary { db, library, entries ->
                val walk = (library.add("Walk", "🚶") as TagWriteResult.Saved).tag
                val other = (library.add("Quiet") as TagWriteResult.Saved).tag
                val literal = publish(entries, "Left #walk")
                val explicit = publish(entries, "Road note", walk, other)
                val sentinel = publish(entries, "Unrelated", other)
                val before = listOf(literal, explicit, sentinel).map { entries.getEntry(it) }
                val draft = draft(entries, "Draft #walk")
                val first = checkNotNull(library.prepareDelete(walk.id))
                assertEquals(2, first.postCount)
                assertEquals(1, first.draftCount)
                assertEquals(setOf(literal, explicit), db.searchDao().matchEntryIds("walk").toSet())

                val edited = draft.payload.withText(ComposerText.at("Another draft #walk", 7, 2))
                val saved = checkNotNull(entries.autosave(draft.stamp.id, draft.stamp.revision + 1, edited))
                assertEquals(TagDeletionResult.CONFIRM_AGAIN, library.confirmDelete(first))
                assertEquals(saved, entries.recover(DraftSlot.New))
                val reviewed = checkNotNull(library.prepareDelete(walk.id))
                assertEquals(first.postCount, reviewed.postCount)
                assertEquals(first.draftCount, reviewed.draftCount)

                val writer = db.openHelper.writableDatabase
                writer.execSQL(
                    """
                    CREATE TRIGGER reject_synthetic_tag_removal BEFORE UPDATE ON draft
                    BEGIN SELECT RAISE(ABORT, 'synthetic draft write failure'); END
                    """.trimIndent(),
                )
                try {
                    val failure = runCatching { library.confirmDelete(reviewed) }
                    assertTrue(
                        failure
                            .exceptionOrNull()
                            ?.message
                            .orEmpty()
                            .contains("synthetic draft write failure"),
                    )
                    assertEquals(walk, library.observeDetail(walk.id, range).first()?.tag)
                    assertEquals(listOf(walk.id), db.tagDao().getEntryTags(literal).map { it.tagId })
                    assertEquals(setOf(literal, explicit), db.searchDao().matchEntryIds("walk").toSet())
                    assertEquals(saved, entries.recover(DraftSlot.New))
                } finally {
                    writer.execSQL("DROP TRIGGER reject_synthetic_tag_removal")
                }

                assertEquals(TagDeletionResult.DELETED, library.confirmDelete(reviewed))
                assertEquals(TagDeletionResult.MISSING, library.confirmDelete(reviewed))
                assertNull(library.observeDetail(walk.id, range).first())
                assertEquals(before, listOf(literal, explicit, sentinel).map { entries.getEntry(it) })
                assertEquals(listOf(literal), db.searchDao().matchEntryIds("walk"))
                assertEquals(listOf(other.id), db.tagDao().getEntryTags(explicit).map { it.tagId })
                assertEquals(setOf(explicit, sentinel), db.searchDao().matchEntryIds("quiet").toSet())
                assertEquals(emptyList<String>(), db.tagDao().getTagSpans(literal).map { it.tagId })
                assertEquals(listOf(other.id), db.tagDao().getEntryTags(sentinel).map { it.tagId })
                val after = checkNotNull(entries.recover(DraftSlot.New))
                assertEquals(saved.payload.copy(tags = emptyList()), after.payload)
                assertEquals(saved.stamp.revision + 1, after.stamp.revision)

                val reopen = checkNotNull(entries.begin(DraftSlot.Edit(literal)))
                val amended = reopen.payload.withText(ComposerText.at("Today: Left #walk", 5, 1))
                val amendment = checkNotNull(entries.autosave(reopen.stamp.id, reopen.stamp.revision + 1, amended))
                assertEquals(literal, (entries.publish(amendment.stamp) as PublishResult.Published).entryId)
                assertNull(db.tagDao().getTagByKey("walk"))
                assertEquals("Today: Left #walk", entries.getEntry(literal)?.body)
            }
        }

    private suspend fun draft(
        entries: EntriesRepository,
        body: String,
    ) = checkNotNull(entries.begin(DraftSlot.New)).let { start ->
        val field = start.payload.withText(ComposerText.at(body, body.length, 2))
        checkNotNull(entries.autosave(start.stamp.id, start.stamp.revision + 1, field))
    }

    private suspend fun publish(
        entries: EntriesRepository,
        body: String,
        vararg tags: TagOption,
    ): String {
        val initial = checkNotNull(entries.begin(DraftSlot.New))
        val text = initial.payload.withText(ComposerText.at(body, body.length, body.length))
        val selected = text.copy(tags = text.tags + tags.map { DraftTag(DraftIdentity.Existing(it.id), true) })
        val saved = checkNotNull(entries.autosave(initial.stamp.id, initial.stamp.revision + 1, selected))
        return (entries.publish(saved.stamp) as PublishResult.Published).entryId
    }

    private suspend fun withLibrary(block: suspend (KladdeDatabase, TagsRepository, EntriesRepository) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val session = VaultSession(generation, key)
        key.fill(0)
        try {
            db.media = MediaRepository.openForSession(context, db, session)
            val clock = { 123L }
            block(db, TagsRepository(db, clock), EntriesRepository(db, clock))
        } finally {
            session.close()
            db.close()
            context.noBackupFilesDir
                .resolve("media")
                .resolve(generation)
                .deleteRecursively()
        }
    }

    private val range = TagActivityRange(LocalDate.of(2026, 12, 1), LocalDate.of(2027, 1, 1))
}
