package com.kladde.app.feed

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.settings.PortablePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class HomeShelfFirstMeasureTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun returningFromAnEntryMeasuresTheWriterAtItsActualViewportBeforeAnimation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val visible = mutableStateOf(true)
        val heights = mutableListOf<Dp>()
        val row = syntheticEntry()
        try {
            runBlocking { database.entryDao().insert(row) }
            val repository = FeedRepository(database)
            val position = FeedPosition()
            val writer = ComposerController(VaultComposerDrafts(EntriesRepository(database)), scope)
            compose.setContent {
                KladdeTheme(reducedMotion = false) {
                    BackHandler(enabled = !visible.value) { visible.value = true }
                    if (visible.value) {
                        FeedScreen(
                            repository,
                            position,
                            "synthetic-shelf",
                            "Me",
                            null,
                            FeedActions(
                                profile = {},
                                openEntry = { id ->
                                    check(id == row.id)
                                    visible.value = false
                                },
                            ),
                            editor = { collapsed, height ->
                                SideEffect { heights += height }
                                ComposerBar(writer, PortablePreferences(), collapsed, height, homeCapture = true)
                            },
                        )
                    } else {
                        Text("Synthetic reader")
                    }
                }
            }
            compose.waitUntil(8_000) {
                writer.state.value.editable &&
                    compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
            }
            val add = context.getString(R.string.composer_add)
            val save = context.getString(R.string.composer_save)
            compose.onNodeWithContentDescription(add).assertIsDisplayed()
            compose.onNodeWithContentDescription(save).assertIsDisplayed()
            compose.waitUntil(8_000) { compose.onAllNodesWithText(row.body).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(row.body).assertIsDisplayed().performTouchInput { click(center) }
            compose.onNodeWithText("Synthetic reader").assertIsDisplayed()
            compose.runOnIdle { heights.clear() }

            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(row.body).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(row.body).assertIsDisplayed()
            compose.onNodeWithContentDescription(add).assertIsDisplayed()
            compose.onNodeWithContentDescription(save).assertIsDisplayed()
            val measured = compose.runOnIdle { heights.toList() }

            assertTrue(
                "The writer must receive a real viewport on its first returning composition: $measured",
                measured.isNotEmpty() && measured.first() > 0.dp,
            )
            assertEquals("No zero-height to full-height animation on an unchanged viewport", measured.last(), measured.first())
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            scope.cancel()
            database.close()
        }
    }

    private fun syntheticEntry(): EntryEntity {
        val day = LocalDate.now()
        val minute = 720
        val instant =
            day
                .atStartOfDay()
                .plusMinutes(minute.toLong())
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        return EntryEntity(
            id = "c1c1c1c1-0000-4000-8000-000000000001",
            body = "A synthetic entry for the Home return.",
            occurredMs = instant,
            zoneId = "UTC",
            offsetSec = 0,
            localDay = day.toString(),
            minute = minute,
            createdMs = instant,
            updatedMs = instant,
        )
    }
}
