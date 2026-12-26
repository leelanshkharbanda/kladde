package com.kladde.app.composer

import android.content.Context
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.audio.syntheticVoiceTone
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.TextSelection
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class CompetingDraftResumeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun explicitResumeFromAnotherDayFocusesOriginalDraftAtItsCaret() = exercise(resume = true)

    @Test fun backDismissesCompetingDayWithoutFocusingOrChangingDraft() = exercise(resume = false)

    private fun exercise(resume: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceMediaDeviceTest.Fixture().use { fixture ->
            val db = runBlocking { fixture.open(VaultOpenMode.CREATE) }
            val entries = EntriesRepository(db)
            val notes = VaultVoiceNotes(db.media, fixture.session)
            val sourceDay = LocalDate.now().minusDays(2)
            val targetDay = sourceDay.minusDays(1)
            val oldBody = "Coffee and notes."
            val oldSelection = TextSelection(6, 6)
            val original =
                runBlocking {
                    val draft =
                        checkNotNull(
                            entries.begin(
                                DraftSlot.New,
                                EntryMoment.fromInstant(sourceDay.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC),
                            ),
                        )
                    checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = oldBody, selection = oldSelection)))
                    syntheticVoiceTone(760, 440.0).use { notes.attach(draft.stamp.id, it) }
                    checkNotNull(entries.recover(DraftSlot.New))
                }
            val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val controller = ComposerController(VaultComposerDrafts(entries), controllerScope)
            val launch = mutableStateOf<ComposerLaunch?>(ComposerLaunch.OnDay(targetDay))
            val visible = mutableStateOf(true)
            try {
                compose.runOnUiThread {
                    compose.activity.enableEdgeToEdge()
                    compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                }
                compose.setContent {
                    if (visible.value) {
                        KladdeTheme(reducedMotion = true) {
                            ComposerBar(
                                controller,
                                PortablePreferences(),
                                collapse = false,
                                availableHeight = 560.dp,
                                launch = launch.value,
                                onLaunchHandled = { launch.value = null },
                                media = db.media,
                                voiceNotes = notes,
                                homeCapture = true,
                            )
                        }
                    }
                }

                val dialogResume =
                    compose.onNode(
                        hasText(context.getString(R.string.composer_resume)) and hasClickAction() and hasAnyAncestor(isDialog()),
                    )
                compose.waitUntil(8_000) { runCatching { dialogResume.assertIsDisplayed() }.isSuccess }
                assertEquals(ComposerPanel.Replace(targetDay), controller.state.value.panel)
                assertEquals(original, runBlocking { entries.recover(DraftSlot.New) })

                if (resume) {
                    dialogResume.performTouchInput { click(center) }
                } else {
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                }

                val field = compose.onNode(hasSetTextAction())
                compose.waitUntil(8_000) {
                    controller.state.value.panel == null &&
                        runCatching {
                            field.assertIsDisplayed()
                            if (resume) field.assertIsFocused() else field.assertIsNotFocused()
                        }.isSuccess
                }
                if (resume) {
                    field.assertIsDisplayed().assertIsFocused()
                } else {
                    field.assertIsDisplayed().assertIsNotFocused()
                }
                assertEquals(original, runBlocking { entries.recover(DraftSlot.New) })

                if (resume) {
                    field.performTextInput(" first")
                    val expected = "Coffee first and notes."
                    compose.waitUntil(8_000) {
                        runBlocking { entries.recover(DraftSlot.New)?.payload?.body == expected }
                    }
                    val edited = runBlocking { checkNotNull(entries.recover(DraftSlot.New)) }
                    assertEquals(original.stamp.id, edited.stamp.id)
                    assertEquals(original.stamp.mediaIds, edited.stamp.mediaIds)
                    assertEquals(original.payload.moment, edited.payload.moment)
                    assertEquals(expected, edited.payload.body)
                    assertEquals(TextSelection(12, 12), edited.payload.selection)
                    assertEquals(
                        mapOf(original.stamp.mediaIds.single() to 760L),
                        runBlocking { db.media.voiceDurations(edited.stamp.mediaIds) },
                    )
                    assertEquals(emptyList<String>(), runBlocking { entries.readPage(2).map { it.id } })
                }
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                controllerScope.cancel()
            }
        }
    }
}
