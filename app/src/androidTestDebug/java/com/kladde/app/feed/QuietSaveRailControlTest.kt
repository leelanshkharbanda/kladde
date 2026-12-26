package com.kladde.app.feed

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.ComposerDraftStore
import com.kladde.app.composer.ComposerProblem
import com.kladde.app.composer.ComposerWork
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSelection
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Holds real persistence at the existing store boundary solely to observe its pending UI. */
@RunWith(AndroidJUnit4::class)
class QuietSaveRailControlTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val args get() = InstrumentationRegistry.getArguments()
    private val legacy get() = args.getString("kladdeSaveRailExpected") == "legacy"
    private val dark get() = args.getString("kladdeSaveRailDark") == "true"
    private val theme get() = if (dark) "dark" else "light"
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun physicallySavingKeepsTruthfulPendingActionAndDurableReceipt() = exercise(failFirst = false)

    @Test fun failedSaveKeepsDraftAndPhysicalRetryPublishesExactlyOnce() = exercise(failFirst = true)

    @Test fun longUnfocusedDraftSaveReportsTheActualHeldFieldViewport() = exercise(failFirst = false, longBody = true)

    private fun exercise(
        failFirst: Boolean,
        longBody: Boolean = false,
    ) {
        val mode =
            if (longBody) {
                "long"
            } else if (failFirst) {
                "retry"
            } else {
                "success"
            }
        val body =
            if (longBody) {
                "I stopped at the little stationery shop after class and bought a used novel with a green jacket. " +
                    "The owner had left a note inside it.\n\n" +
                    "By the time I reached the park the rain had stopped. " +
                    "I sat on a bench for a while and watched the puddles catch the evening light.\n\n" +
                    "I want to remember how ordinary the afternoon felt. " +
                    "No big plans or rush, just enough time to read a few pages before heading home."
            } else {
                "A quiet synthetic thought for the Save rail."
            }
        if (longBody) assertEquals(398, body.length)
        val visible = mutableStateOf(true)
        VoiceMediaDeviceTest.Fixture().use { fixture ->
            val db = runBlocking { fixture.open(VaultOpenMode.CREATE) }
            val entries = EntriesRepository(db)
            val original =
                runBlocking {
                    val draft = checkNotNull(entries.begin(DraftSlot.New))
                    checkNotNull(
                        entries.autosave(
                            draft.stamp.id,
                            1,
                            draft.payload.copy(body = body, selection = TextSelection(body.length, body.length)),
                        ),
                    )
                }
            val actual = VaultComposerDrafts(entries)
            val publishGate = HeldPublish(actual, failFirst)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val controller = ComposerController(publishGate, scope)
            val confirms = CopyOnWriteArrayList<HapticFeedbackType>()
            val hapticProbe =
                object : HapticFeedback {
                    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                        if (hapticFeedbackType == HapticFeedbackType.Confirm) confirms.add(hapticFeedbackType)
                    }
                }
            val savedEntries = mutableListOf<String>()
            val today = LocalDate.now().toString()
            try {
                compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
                val repository = FeedRepository(db)
                val position = FeedPosition()
                compose.setContent {
                    if (visible.value) {
                        KladdeTheme(darkTheme = dark, reducedMotion = false) {
                            CompositionLocalProvider(LocalHapticFeedback provides hapticProbe) {
                                FeedScreen(
                                    repository,
                                    position,
                                    "synthetic-save-rail",
                                    "Me",
                                    null,
                                    actions = FeedActions(profile = {}),
                                    editor = { collapse, height ->
                                        ComposerBar(
                                            controller,
                                            PortablePreferences(hapticsEnabled = true),
                                            collapse,
                                            height,
                                            openEntry = { savedEntries += it },
                                            homeCapture = true,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                val save = compose.onNodeWithContentDescription(label(R.string.composer_save))
                val add = compose.onNodeWithContentDescription(label(R.string.composer_add))
                val voice = compose.onNodeWithContentDescription(label(R.string.composer_voice))
                val pendingLabel = label(R.string.composer_saving)
                val field = compose.onNode(hasSetTextAction())
                compose.waitUntil(8_000) {
                    controller.state.value.editable && runCatching { save.assertIsDisplayed().assertIsEnabled() }.isSuccess
                }
                field.assertIsDisplayed()
                val beforeSave = save.getUnclippedBoundsInRoot()
                val beforeAdd = add.assertIsDisplayed().getUnclippedBoundsInRoot()
                val beforeVoice = voice.assertIsDisplayed().getUnclippedBoundsInRoot()
                val beforeField = if (longBody) field.getUnclippedBoundsInRoot() else null
                if (beforeField != null) {
                    assertTrue("The ordinary resting long draft is genuinely bounded", beforeField.bottom - beforeField.top <= 113.dp)
                }
                assertTrue(beforeSave.bottom - beforeSave.top >= 48.dp)
                assertEquals(original, runBlocking { entries.recover(DraftSlot.New) })
                capture("save-rail-$theme-$mode-before.png")
                save.performTouchInput { click(center) }
                compose.waitUntil(8_000) { publishGate.entered.isCompleted && controller.state.value.work == ComposerWork.SAVE }
                val pending = if (legacy) save else compose.onNodeWithContentDescription(pendingLabel)
                pending.assertIsDisplayed().assertIsNotEnabled()
                val pendingSave = pending.getUnclippedBoundsInRoot()
                val pendingAdd = add.assertIsDisplayed().getUnclippedBoundsInRoot()
                val pendingVoice = voice.assertIsDisplayed().getUnclippedBoundsInRoot()
                val pendingField =
                    if (longBody) {
                        compose
                            .onNodeWithContentDescription(label(R.string.feed_write))
                            .assertIsDisplayed()
                            .getUnclippedBoundsInRoot()
                    } else {
                        null
                    }
                if (beforeField != null && pendingField != null) {
                    record(
                        "$theme long legacy=$legacy fieldBefore=${beforeField.toRecord()} fieldPending=${pendingField.toRecord()} " +
                            "heightBefore=${beforeField.bottom - beforeField.top} heightPending=${pendingField.bottom - pendingField.top}",
                    )
                    // Observe the old actual geometry without assuming that source-derived expansion occurs.
                    if (!legacy) assertEquals("Pending ordinary long Save must not inflate or move its editor", beforeField, pendingField)
                }
                if (legacy) {
                    val extra = compose.onNodeWithText(pendingLabel).assertIsDisplayed().getUnclippedBoundsInRoot()
                    assertTrue("Old separate pending row sits underneath its action rail", extra.top >= pendingAdd.bottom)
                    assertTrue("Old rail moves upward while actual publication waits", pendingAdd.top < beforeAdd.top - 4.dp)
                } else {
                    pending.assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                    assertEquals("Pending Save must keep its existing hit rectangle", beforeSave, pendingSave)
                    assertEquals("Pending Save must not move Add", beforeAdd, pendingAdd)
                    assertEquals("Pending Save must not move Voice", beforeVoice, pendingVoice)
                    compose.onNodeWithText(pendingLabel).assertDoesNotExist()
                }
                record(
                    "$theme $mode legacy=$legacy addBefore=${beforeAdd.toRecord()} addPending=${pendingAdd.toRecord()} " +
                        "saveBefore=${beforeSave.toRecord()} savePending=${pendingSave.toRecord()}",
                )
                assertEquals(1, publishGate.attempts.get())
                assertTrue(runBlocking { db.entryDao().getDayEntries(today).isEmpty() })
                assertEquals(original, runBlocking { entries.recover(DraftSlot.New) })
                compose.onNodeWithText(label(R.string.composer_saved)).assertDoesNotExist()
                assertTrue("No success haptic before persistence", confirms.isEmpty())
                // Actual physical tap while work is held must not queue a second publish.
                pending.performTouchInput { click(center) }
                assertEquals(1, publishGate.attempts.get())
                capture("save-rail-$theme-$mode-pending.png")
                publishGate.release.complete(Unit)
                if (failFirst) {
                    compose.waitUntil(8_000) { controller.state.value.problem == ComposerProblem.SAVE }
                    compose.onNodeWithText(label(R.string.composer_save_error)).assertIsDisplayed()
                    compose.onNodeWithText(label(R.string.composer_saved)).assertDoesNotExist()
                    assertEquals(original, runBlocking { entries.recover(DraftSlot.New) })
                    assertTrue(runBlocking { db.entryDao().getDayEntries(today).isEmpty() })
                    assertTrue("No success haptic on failed publish", confirms.isEmpty())
                    capture("save-rail-$theme-$mode-failed.png")
                    compose
                        .onNodeWithText(label(R.string.feed_retry))
                        .assertIsDisplayed()
                        .assertIsEnabled()
                        .performTouchInput { click(center) }
                }
                val receipt = compose.onNodeWithText(label(R.string.composer_saved))
                compose.waitUntil(8_000) {
                    runCatching { receipt.assertIsDisplayed() }.isSuccess && confirms.size == 1 &&
                        runBlocking { db.entryDao().getDayEntries(today).size == 1 }
                }
                val saved = runBlocking { db.entryDao().getDayEntries(today).single() }
                assertEquals(body, saved.body)
                assertEquals(if (failFirst) 2 else 1, publishGate.attempts.get())
                assertNull(runBlocking { entries.recover(DraftSlot.New) })
                assertEquals(listOf(HapticFeedbackType.Confirm), confirms.toList())
                val view = compose.onNodeWithText(label(R.string.composer_view_entry)).assertIsDisplayed().assertIsEnabled()
                val rail = add.getUnclippedBoundsInRoot()
                val viewBounds = view.getUnclippedBoundsInRoot()
                assertTrue(viewBounds.top < rail.bottom && viewBounds.bottom > rail.top)
                capture("save-rail-$theme-$mode-receipt.png")
                view.performTouchInput { click(center) }
                compose.runOnIdle { assertEquals(listOf(saved.id), savedEntries) }
                record("$theme $mode exactSavedBody=true receiptAfterPublication=true confirms=1 attempts=${publishGate.attempts.get()}")
            } finally {
                publishGate.release.complete(Unit)
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                scope.cancel()
            }
        }
    }

    private fun DpRect.toRecord() = listOf(left.value, top.value, right.value, bottom.value)

    private fun label(resId: Int) = context.getString(resId)

    private fun capture(name: String) {
        if (args.getString("kladdeSaveRailEvidence") != "true" ||
            !Build.PRODUCT.startsWith("sdk_") || Build.VERSION.SDK_INT != 37
        ) {
            return
        }
        context.openFileOutput(name, Context.MODE_PRIVATE).use {
            assertTrue(
                compose
                    .onRoot()
                    .captureToImage()
                    .asAndroidBitmap()
                    .compress(Bitmap.CompressFormat.PNG, 100, it),
            )
        }
    }

    private fun record(message: String) =
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply { putString("stream", "\nQUIET_SAVE_RAIL $message\n") },
        )

    private class HeldPublish(
        private val actual: ComposerDraftStore,
        private val failFirst: Boolean,
    ) : ComposerDraftStore by actual {
        val entered = CompletableDeferred<DraftStamp>()
        val release = CompletableDeferred<Unit>()
        val attempts = AtomicInteger(0)

        override suspend fun publish(stamp: DraftStamp): PublishResult {
            if (attempts.incrementAndGet() == 1) {
                entered.complete(stamp)
                release.await()
                if (failFirst) throw IOException("Synthetic first publication failure")
            }
            return actual.publish(stamp)
        }
    }
}
