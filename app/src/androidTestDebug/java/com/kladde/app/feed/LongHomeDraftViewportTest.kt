package com.kladde.app.feed

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.audio.syntheticVoiceTone
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.database.EntryEntity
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId

/** Matched control for the proposed resting viewport: measures the real editor, not a mock layout. */
@RunWith(AndroidJUnit4::class)
class LongHomeDraftViewportTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun existingTextDraftDirectFocusBackAndSave() = exercise(Scenario.SOFT)

    @Test fun sameDraftWithARealHardwareKeyboard() {
        // Set show_ime_with_hard_keyboard=0 only in the reserved test emulator, restore afterwards.
        assumeTrue(InstrumentationRegistry.getArguments().getString("kladdeDraftHardware") == "true")
        exercise(Scenario.HARDWARE)
    }

    @Test fun historicalDraftKeepsItsExplicitMomentAndFullWriter() = exercise(Scenario.HISTORICAL)

    @Test fun voiceDraftKeepsItsClipAndFullWriter() = exercise(Scenario.VOICE)

    private enum class Scenario { SOFT, HARDWARE, HISTORICAL, VOICE }

    private val body =
        "I stopped at the little stationery shop after class and bought a used novel with a green jacket. " +
            "The owner had left a note inside it.\n\n" +
            "By the time I reached the park the rain had stopped. " +
            "I sat on a bench for a while and watched the puddles catch the evening light.\n\n" +
            "I want to remember how ordinary the afternoon felt. " +
            "No big plans or rush, just enough time to read a few pages before heading home."

    private fun exercise(scenario: Scenario) {
        assertEquals(398, body.length)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val today = LocalDate.now()
        val savedDay = if (scenario == Scenario.HISTORICAL) today.minusDays(2) else today
        val zone = ZoneId.systemDefault()
        val moment = EntryMoment.fromInstant(savedDay.atTime(12, 0).atZone(zone).toInstant(), zone)
        VoiceMediaDeviceTest.Fixture().use { fixture ->
            val database = runBlocking { fixture.open(VaultOpenMode.CREATE) }
            val entries = EntriesRepository(database)
            val notes = VaultVoiceNotes(database.media, fixture.session)
            val original =
                runBlocking {
                    repeat(10) { i ->
                        val depth = 600 - i
                        val instant =
                            today
                                .atStartOfDay(zone)
                                .plusMinutes(depth.toLong())
                                .toInstant()
                                .toEpochMilli()
                        database.entryDao().insert(
                            EntryEntity(
                                id = "e7e7e7e7-0000-4000-8000-${i.toString().padStart(12, '0')}",
                                body = "Synthetic history $i: A quiet page before the afternoon walk.",
                                occurredMs = instant,
                                zoneId = zone.id,
                                offsetSec = today.atStartOfDay(zone).offset.totalSeconds,
                                localDay = today.toString(),
                                minute = depth,
                                createdMs = instant,
                                updatedMs = instant,
                            ),
                        )
                    }
                    val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                    checkNotNull(
                        entries.autosave(
                            draft.stamp.id,
                            1,
                            draft.payload.copy(
                                body = body,
                                selection = TextSelection(6, 6),
                                manualTime = scenario == Scenario.HISTORICAL,
                            ),
                        ),
                    )
                    if (scenario == Scenario.VOICE) syntheticVoiceTone(760, 440.0).use { notes.attach(draft.stamp.id, it) }
                    checkNotNull(entries.recover(DraftSlot.New))
                }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val writer = ComposerController(VaultComposerDrafts(entries), scope)
            val visible = mutableStateOf(true)
            val repository = FeedRepository(database)
            val position = FeedPosition()
            var available = 0.dp
            try {
                compose.runOnUiThread {
                    compose.activity.enableEdgeToEdge()
                    compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    if (scenario == Scenario.HARDWARE) {
                        val configuration = compose.activity.resources.configuration
                        assertEquals(
                            "The opt-in hardware fixture needs a real QWERTY keyboard",
                            Configuration.KEYBOARD_QWERTY,
                            configuration.keyboard,
                        )
                    }
                }
                compose.setContent {
                    if (visible.value) {
                        KladdeTheme(darkTheme = false, reducedMotion = false) {
                            FeedScreen(
                                repository,
                                position,
                                "synthetic-long-draft",
                                "Me",
                                null,
                                FeedActions(profile = {}, search = {}, calendar = {}),
                                editor = { collapsed, height ->
                                    SideEffect { available = height }
                                    ComposerBar(
                                        writer,
                                        PortablePreferences(),
                                        collapse = collapsed,
                                        availableHeight = height,
                                        homeCapture = true,
                                        media = database.media,
                                        voiceNotes = notes,
                                    )
                                },
                            )
                        }
                    }
                }
                val field = compose.onNode(hasSetTextAction())
                val add = compose.onNodeWithContentDescription(context.getString(R.string.composer_add))
                val mic = compose.onNodeWithContentDescription(context.getString(R.string.composer_voice))
                val save = compose.onNodeWithContentDescription(context.getString(R.string.composer_save))
                compose.waitUntil(8_000) {
                    writer.state.value.editable &&
                        runCatching { field.assertIsDisplayed().assertIsNotFocused() }.isSuccess &&
                        keyboardHidden()
                }
                val resting = field.getUnclippedBoundsInRoot().let { it.bottom - it.top }
                val restingAvailable = compose.runOnIdle { available }
                assertTrue(resting >= 48.dp && resting <= restingAvailable / 2 + 1.dp)
                assertEquals(original, runBlocking { entries.recover(DraftSlot.New) })
                add.assertIsDisplayed()
                mic.assertIsDisplayed()
                save.assertIsDisplayed().assertIsEnabled()
                record("$scenario rest=${resting.value}dp available=${restingAvailable.value}dp ime=false chars=${body.length}")
                capture("draft-viewport-${scenario.name.lowercase()}-resting.png", context)

                if (scenario == Scenario.HISTORICAL || scenario == Scenario.VOICE) {
                    // These explicit-context drafts must not get the optional ordinary text-only cap.
                    if (restingAvailable >= 300.dp) assertTrue("Keep explicit-context editor roomy", resting > 112.dp)
                    if (scenario == Scenario.HISTORICAL) {
                        assertEquals(
                            moment,
                            writer.state.value.payload
                                ?.moment,
                        )
                    } else {
                        assertEquals(
                            mapOf(original.stamp.mediaIds.single() to 760L),
                            runBlocking {
                                database.media.voiceDurations(original.stamp.mediaIds)
                            },
                        )
                    }
                    return
                }

                val expectBounded = InstrumentationRegistry.getArguments().getString("kladdeDraftViewportExpected") != "legacy"
                if (expectBounded) assertTrue("Ordinary long draft must not exceed its resting viewport: $resting", resting <= 113.dp)

                field.performTouchInput { click(center) }
                compose.waitUntil(8_000) {
                    runCatching { field.assertIsFocused().assertIsDisplayed() }.isSuccess &&
                        (if (scenario == Scenario.SOFT) keyboardShowing() else keyboardHidden())
                }
                val focus = field.getUnclippedBoundsInRoot().let { it.bottom - it.top }
                val focusAvailable = compose.runOnIdle { available }
                assertTrue(focus >= 48.dp && focus <= focusAvailable / 2 + 1.dp)
                val selected = field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
                assertTrue(selected.min in 0..body.length && selected.max in 0..body.length)
                val appended = if (scenario == Scenario.SOFT) " z" else "z"
                val expected = body.replaceRange(selected.min, selected.max, appended)
                val caret = TextSelection(selected.min + appended.length, selected.min + appended.length)
                if (scenario == Scenario.SOFT) {
                    field.performTextInput(appended)
                } else {
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_Z)
                }
                compose.waitUntil(8_000) {
                    runBlocking {
                        entries.recover(DraftSlot.New)?.payload?.let { it.body == expected && it.selection == caret } == true
                    }
                }
                val edited = runBlocking { checkNotNull(entries.recover(DraftSlot.New)) }
                assertEquals(original.stamp.id, edited.stamp.id)
                assertEquals(original.payload.moment, edited.payload.moment)
                assertEquals(original.stamp.mediaIds, edited.stamp.mediaIds)
                record(
                    "$scenario focus=${focus.value}dp available=${focusAvailable.value}dp " +
                        "ime=${keyboardShowing()} tap=1 caret=${caret.focus}",
                )
                capture("draft-viewport-${scenario.name.lowercase()}-focused.png", context)

                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitUntil(8_000) { keyboardHidden() && runCatching { field.assertIsNotFocused() }.isSuccess }
                val returned = field.getUnclippedBoundsInRoot().let { it.bottom - it.top }
                if (expectBounded) assertTrue("Physical Back should restore the bounded resting viewport: $returned", returned <= 113.dp)
                val afterBack = runBlocking { checkNotNull(entries.recover(DraftSlot.New)) }
                assertEquals(edited.payload, afterBack.payload)
                assertEquals(edited.stamp.id, afterBack.stamp.id)
                assertEquals(edited.stamp.mediaIds, afterBack.stamp.mediaIds)
                record("$scenario backRest=${returned.value}dp ime=false exactBody=true selection=true")
                capture("draft-viewport-${scenario.name.lowercase()}-back.png", context)
                // No extra editor step to publish the still-durable draft.
                save.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                compose.waitUntil(8_000) {
                    runBlocking {
                        database.entryDao().getDayEntries(savedDay.toString()).any { it.body == expected }
                    }
                }
                assertNull(runBlocking { entries.recover(DraftSlot.New) })
                record("$scenario directSave=1 persisted=true draftCleared=true")
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                scope.cancel()
            }
        }
    }

    private fun keyboardShowing() =
        compose.runOnUiThread {
            val insets = compose.activity.window.decorView.rootWindowInsets ?: return@runOnUiThread false
            insets.isVisible(WindowInsets.Type.ime()) && insets.getInsets(WindowInsets.Type.ime()).bottom > 0
        }

    private fun keyboardHidden() =
        compose.runOnUiThread {
            val insets = compose.activity.window.decorView.rootWindowInsets ?: return@runOnUiThread false
            !insets.isVisible(WindowInsets.Type.ime()) && insets.getInsets(WindowInsets.Type.ime()).bottom == 0
        }

    private fun record(message: String) =
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply { putString("stream", "\nLONG_DRAFT_VIEWPORT $message\n") },
        )

    private fun capture(
        name: String,
        context: Context,
    ) {
        if (InstrumentationRegistry.getArguments().getString("kladdeDraftViewportEvidence") != "true" ||
            !Build.PRODUCT.startsWith("sdk_") || Build.VERSION.SDK_INT != 37
        ) {
            return
        }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        context.openFileOutput(name, Context.MODE_PRIVATE).use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
