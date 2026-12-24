package com.kladde.app.tagging

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.composer.ComposerText
import com.kladde.app.composer.withText
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSpan
import com.kladde.app.feed.FeedRepository
import com.kladde.app.media.MediaRepository
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.security.SecureRandom
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TaggingPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun label(id: Int) = context.getString(id)

    @Test
    fun firstTagGuidanceDiffersFromAnUnmatchedQuery() {
        val initial = TagSelection.stage(emptyList(), emptyList())
        val result = mutableListOf<DraftTag>()
        val visible = mutableStateOf(true)
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                if (visible.value) {
                    TagChooserSheet(initial, {
                        result += it.tags
                        visible.value = false
                    }, { visible.value = false })
                }
            }
        }
        compose.onNodeWithText(label(R.string.recall_tags_empty)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.tag_no_matches)).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextReplacement("Leaf")
        compose.onNodeWithText(label(R.string.recall_tags_empty)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.tag_no_matches)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.tag_create_named, "Leaf")).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.action_done)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(emptyList<DraftTag>(), result) }
    }

    @Test
    fun pickerRejectsMalformedFilterAndStagesEditedEmojiUntilDone() {
        val initial = TagSelection.stage(emptyList(), listOf(TagOption("tea", "Tea", "tea", "🍵"), TagOption("day", "Day", "day", "📅")))
        val visible = mutableStateOf(true)
        val result = mutableListOf<DraftTag>()
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                if (visible.value) {
                    TagChooserSheet(initial, {
                        result += it.tags
                        visible.value = false
                    }, { visible.value = false })
                }
            }
        }
        compose.onNodeWithText("🍵 Tea").assertIsDisplayed()
        compose.onNodeWithText("📅 Day").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("＃ＴＥ")
        compose.onNodeWithText("🍵 Tea").assertIsDisplayed()
        compose.onNodeWithText("📅 Day").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextReplacement("🍵")
        compose.onNodeWithText("🍵 Tea").assertIsDisplayed()
        compose.onNodeWithText("📅 Day").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextReplacement("##tea")
        compose.onNodeWithText(label(R.string.tag_no_matches)).assertIsDisplayed()
        compose.onNodeWithText("🍵 Tea").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextReplacement("Walk")
        compose.onNodeWithText(context.getString(R.string.tag_create_named, "Walk")).performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("x")
        compose.onNodeWithText(label(R.string.tag_create)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.tag_emoji_invalid)).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("🚶")
        compose.onNodeWithText(label(R.string.tag_create)).performScrollTo().performClick()
        compose.onNodeWithText("🚶 Walk").assertIsOn()
        compose.onNodeWithText(label(R.string.tag_edit_emoji)).performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("🍂")
        compose.onNodeWithText(label(R.string.action_done)).performScrollTo().performClick()
        compose.onNodeWithText("🍂 Walk").assertIsOn()
        compose.onNodeWithText("🍵 Tea").performClick().assertIsOn()
        compose.runOnIdle { assertEquals(emptyList<DraftTag>(), result) }
        compose.onNodeWithText(label(R.string.action_done)).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(
                listOf(DraftTag(DraftIdentity.Pending("Walk"), true, emoji = "🍂"), DraftTag(DraftIdentity.Existing("tea"), true)),
                result,
            )
        }
    }

    @Test
    fun editingTheEmojiOfAnInlineOnlyTagKeepsItsSpanAndSelectsItExplicitly() {
        val tag = DraftTag(DraftIdentity.Pending("Tea"), false, listOf(TextSpan(0, 4)))
        val initial = TagSelection.stage(listOf(tag), emptyList())
        val visible = mutableStateOf(true)
        val result = mutableListOf<DraftTag>()
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                if (visible.value) {
                    TagChooserSheet(initial, {
                        result += it.tags
                        visible.value = false
                    }, { visible.value = false })
                }
            }
        }

        compose.onNodeWithText("Tea").assertIsOn()
        compose.onNodeWithText(label(R.string.tag_edit_emoji)).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("🍵")
        compose.onNodeWithText(label(R.string.action_done)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.tag_name_invalid)).assertDoesNotExist()
        compose.onNodeWithText("🍵 Tea").assertIsOn()
        compose.onNodeWithText(label(R.string.action_done)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(tag.copy(picked = true, emoji = "🍵")), result) }
    }

    @Test
    fun oneStableTagSurvivesEditingItsInlineTokenAndQuickRemovalLeavesLiteralText() =
        runBlocking {
            TagJournalFixture(context).use { fixture ->
                var db = fixture.reopen()
                var entries = EntriesRepository(db)
                var tagging = TaggingRepository(db)
                val draft = checkNotNull(entries.begin(DraftSlot.New))
                val original = draft.payload.withText(ComposerText.at("☕😀 (#ＴＥＡ), #tea! #नमस्ते", 5, 2))
                val stage = TagSelection.stage(original.tags, emptyList())
                val chosen = (stage.create("＃Tea", "👩🏽‍💻") as TagCreation.Added).selection
                val persisted = checkNotNull(entries.autosave(draft.stamp.id, 1, original.copy(tags = chosen.tags)))
                assertEquals(emptyList<TagOption>(), tagging.observeOptions().first())
                val id = (entries.publish(persisted.stamp) as PublishResult.Published).entryId
                db = fixture.reopen()
                entries = EntriesRepository(db)
                tagging = TaggingRepository(db)
                val saved = checkNotNull(tagging.openEdit(id)).selection
                assertEquals(listOf("Tea"), saved.choices("👩🏽‍💻").map(TagChoice::name))
                val teaId = checkNotNull(db.tagDao().getTagByKey("tea")).id
                assertEquals(
                    listOf(1),
                    db
                        .tagDao()
                        .getEntryTags(id)
                        .filter { it.tagId == teaId }
                        .map { it.picked },
                )
                assertEquals(2, db.tagDao().getTagSpans(id).count { it.tagId == teaId })
                assertEquals(
                    listOf("Tea" to "👩🏽‍💻", "नमस्ते" to null),
                    FeedRepository(db)
                        .read(null)
                        .window.tags
                        .getValue(id)
                        .map { it.name to it.emoji },
                )

                val reopen = checkNotNull(entries.begin(DraftSlot.Edit(id)))
                val amended = reopen.payload.withText(ComposerText.at("Today #walk", 0, 0))
                val update = checkNotNull(entries.autosave(reopen.stamp.id, 1, amended))
                assertEquals(id, (entries.publish(update.stamp) as PublishResult.Published).entryId)
                assertEquals(listOf(id), db.searchDao().matchEntryIds("tea"))

                val quick = checkNotNull(tagging.openEdit(id))
                val current = quick.selection.choices().filter(TagChoice::selected)
                val removed = current.fold(quick.selection, TagSelection::toggle)
                assertEquals(TagEditResult.STALE, tagging.confirmEdit(checkNotNull(tagging.openEdit(id)), removed))
                assertEquals(TagEditResult.APPLIED, tagging.confirmEdit(quick, removed))
                assertEquals("Today #walk", entries.getEntry(id)?.body)
                assertEquals(emptyList<String>(), db.searchDao().matchEntryIds("tea"))
                assertEquals("👩🏽‍💻", db.tagDao().getTagById(teaId)?.emoji)
                assertEquals(emptyList<TagOption>(), tagging.observeEntryTags(id).first())
                assertEquals(
                    emptySet<String>(),
                    FeedRepository(db)
                        .read(null)
                        .window.tags.keys,
                )
            }
        }
}

private class TagJournalFixture(
    private val context: Context,
) : Closeable {
    private val generation = UUID.randomUUID().toString()
    private val name = "tags-$generation.db"
    private val key = ByteArray(32).also(SecureRandom()::nextBytes)
    private var session: VaultSession? = null
    private var database: KladdeDatabase? = null

    suspend fun reopen(): KladdeDatabase {
        closeHandles()
        val opened = Room.databaseBuilder(context, KladdeDatabase::class.java, name).build()
        val next = VaultSession(generation, key)
        try {
            opened.media = MediaRepository.openForSession(context, opened, next)
        } catch (failure: Exception) {
            next.close()
            opened.close()
            throw failure
        }
        session = next
        database = opened
        return opened
    }

    private fun closeHandles() {
        session?.close()
        database?.close()
        session = null
        database = null
    }

    override fun close() {
        closeHandles()
        context.deleteDatabase(name)
        context.noBackupFilesDir
            .resolve("media")
            .resolve(generation)
            .deleteRecursively()
        key.fill(0)
    }
}
