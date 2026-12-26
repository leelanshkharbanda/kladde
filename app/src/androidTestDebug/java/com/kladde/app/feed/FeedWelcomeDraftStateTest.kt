package com.kladde.app.feed

import android.content.Context
import android.graphics.Bitmap
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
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
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Real persisted first-draft flow. The same product ComposerState property feeds Home. */
class FeedWelcomeDraftStateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val evidence get() = args.getString("kladdeWelcomeEvidence") == "true"
    private val dark get() = args.getString("kladdeWelcomeTheme") == "dark"
    private val theme get() = if (dark) "dark" else "light"

    @Test
    fun welcomeBelongsOnlyToTrueEmptyAndReturnsAfterDiscardUntilFirstPublication() {
        val visible = mutableStateOf(true)
        VoiceMediaDeviceTest.Fixture().use { fixture ->
            val db = runBlocking { fixture.open(VaultOpenMode.CREATE) }
            val entries = EntriesRepository(db)
            val store = HeldFirstPublish(VaultComposerDrafts(entries))

            fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            var scope = newScope()
            val writer = mutableStateOf(ComposerController(store, scope))
            val position = FeedPosition()
            val repository = FeedRepository(db)
            val first = "A small synthetic first thought."
            val body = "One quiet synthetic line worth saving."
            val opened = mutableListOf<String>()
            try {
                compose.runOnUiThread {
                    compose.activity.enableEdgeToEdge()
                    compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                }
                compose.setContent {
                    if (visible.value) {
                        key(writer.value) {
                            KladdeTheme(darkTheme = dark, reducedMotion = false) {
                                val controller = writer.value
                                val showEmptyWelcome by remember(controller) {
                                    controller.state.map { it.showEmptyWelcome }.distinctUntilChanged()
                                }.collectAsState(initial = false)
                                FeedScreen(
                                    repository,
                                    position,
                                    "synthetic-first-welcome",
                                    "Me",
                                    null,
                                    actions = FeedActions(profile = {}),
                                    editor = { collapse, height ->
                                        ComposerBar(
                                            controller,
                                            PortablePreferences(),
                                            collapse,
                                            height,
                                            homeCapture = true,
                                            openEntry = { opened += it },
                                        )
                                    },
                                    showEmptyWelcome = showEmptyWelcome,
                                )
                            }
                        }
                    }
                }
                val field = compose.onNode(hasSetTextAction())
                val save = compose.onNodeWithContentDescription(label(R.string.composer_save))
                awaitWelcome()
                assertTrue(runBlocking { db.entryDao().getAll().isEmpty() })
                assertNull(runBlocking { entries.recover(DraftSlot.New) })
                capture("empty")
                field.assertIsDisplayed().performTouchInput { click() }
                compose.waitUntil(8_000) { keyboardShowing() && runCatching { field.assertIsFocused() }.isSuccess }
                // Keyboard focus alone is not a draft and does not retire the welcome.
                compose.onNodeWithText(label(R.string.feed_empty_hint)).assertExists()
                assertTrue(writer.value.state.value.showEmptyWelcome)

                field.performTextInput(first)
                compose.waitUntil(8_000) {
                    runBlocking { entries.recover(DraftSlot.New)?.payload?.body == first } && !writer.value.state.value.showEmptyWelcome
                }
                assertNoWelcome()
                backFromKeyboard()
                val original = runBlocking { checkNotNull(entries.recover(DraftSlot.New)) }
                assertEquals(first, original.payload.body)
                capture("draft-back")

                // Recreate the writer from the actual durable, unpublished first draft.
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                scope.cancel()
                scope = newScope()
                val recovered = ComposerController(store, scope)
                compose.runOnIdle {
                    writer.value = recovered
                    visible.value = true
                }
                compose.waitUntil(8_000) {
                    recovered.state.value.editable && recovered.state.value.payload
                        ?.body == first &&
                        runCatching { field.assertIsDisplayed().assertIsNotFocused() }.isSuccess
                }
                assertNoWelcome()
                assertEquals(original, runBlocking { entries.recover(DraftSlot.New) })
                capture("recovered")
                discardDraft()
                awaitWelcome()
                assertNull(runBlocking { entries.recover(DraftSlot.New) })
                capture("discard-restored")

                // Deliberate non-text context also counts as real writing.
                openAdd()
                compose
                    .onNodeWithText(label(R.string.composer_mood))
                    .performScrollTo()
                    .assertIsDisplayed()
                    .performTouchInput { click() }
                compose.onNodeWithText(label(R.string.mood_good)).assertIsDisplayed().performTouchInput { click() }
                compose.onNodeWithText(label(R.string.action_done)).assertIsEnabled().performTouchInput { click() }
                compose.waitUntil(8_000) {
                    runBlocking { entries.recover(DraftSlot.New)?.payload?.let { it.body.isEmpty() && it.mood == 4 } == true }
                }
                assertNoWelcome()
                capture("context")
                discardDraft()
                awaitWelcome()
                assertNull(runBlocking { entries.recover(DraftSlot.New) })

                field.assertIsDisplayed().performTouchInput { click() }
                compose.waitUntil(8_000) { keyboardShowing() && runCatching { field.assertIsFocused() }.isSuccess }
                compose.onNodeWithText(label(R.string.feed_empty_hint)).assertExists()
                field.performTextInput(body)
                compose.waitUntil(8_000) { runBlocking { entries.recover(DraftSlot.New)?.payload?.body == body } }
                backFromKeyboard()
                assertNoWelcome()
                val draft = runBlocking { checkNotNull(entries.recover(DraftSlot.New)) }
                val seen = CopyOnWriteArrayList<Boolean>()
                scope.launch {
                    recovered.state
                        .map { it.showEmptyWelcome }
                        .distinctUntilChanged()
                        .collect { seen.add(it) }
                }
                compose.waitUntil(8_000) { seen.isNotEmpty() }
                save.assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
                compose.waitUntil(8_000) { store.entered.isCompleted && recovered.state.value.work == ComposerWork.SAVE }
                compose.onNodeWithContentDescription(label(R.string.composer_saving)).assertIsDisplayed().assertIsNotEnabled()
                assertNoWelcome()
                assertEquals(draft, runBlocking { entries.recover(DraftSlot.New) })
                assertTrue(runBlocking { db.entryDao().getAll().isEmpty() })
                capture("pending")
                store.release.complete(Unit)
                compose.waitUntil(8_000) { recovered.state.value.problem == ComposerProblem.SAVE }
                compose.onNodeWithText(label(R.string.composer_save_error)).assertIsDisplayed()
                assertNoWelcome()
                assertEquals(draft, runBlocking { entries.recover(DraftSlot.New) })
                assertTrue(runBlocking { db.entryDao().getAll().isEmpty() })
                capture("failed")
                compose.onNodeWithText(label(R.string.feed_retry)).assertIsDisplayed().performTouchInput { click() }
                compose.waitUntil(8_000) {
                    recovered.state.value.posted != null &&
                        runCatching { compose.onNodeWithText(label(R.string.composer_saved)).assertIsDisplayed() }.isSuccess &&
                        runBlocking { db.entryDao().getAll().size == 1 }
                }
                val saved = runBlocking { db.entryDao().getAll().single() }
                assertEquals(body, saved.body)
                assertNull(runBlocking { entries.recover(DraftSlot.New) })
                assertEquals(2, store.attempts.get())
                assertNoWelcome()
                compose.waitUntil(8_000) { compose.onAllNodesWithText(body).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(body).assertIsDisplayed()
                assertEquals(listOf(false), seen.toList())
                capture("receipt")
                compose.onNodeWithText(label(R.string.composer_view_entry)).assertIsDisplayed().performTouchInput { click() }
                compose.runOnIdle { assertEquals(listOf(saved.id), opened) }
                assertNoWelcome()
            } finally {
                store.release.complete(Unit)
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                scope.cancel()
            }
        }
    }

    private fun awaitWelcome() {
        compose.waitUntil(8_000) {
            runCatching { compose.onNodeWithText(label(R.string.feed_empty_hint)).assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithText(label(R.string.app_name)).assertIsDisplayed()
    }

    private fun assertNoWelcome() {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(label(R.string.feed_empty_hint)).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(label(R.string.app_name)).assertDoesNotExist()
    }

    private fun openAdd() {
        compose.onNodeWithContentDescription(label(R.string.composer_add)).assertIsDisplayed().performTouchInput { click() }
    }

    private fun discardDraft() {
        openAdd()
        val discard = hasText(label(R.string.composer_discard)) and hasClickAction()
        compose
            .onNode(discard)
            .performScrollTo()
            .assertIsDisplayed()
            .performTouchInput { click() }
        compose.onNodeWithText(label(R.string.composer_discard_warning)).assertIsDisplayed()
        compose.onNode(discard).assertIsDisplayed().performTouchInput { click() }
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

    private fun backFromKeyboard() {
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(8_000) {
            keyboardHidden() && runCatching { compose.onNode(hasSetTextAction()).assertIsNotFocused() }.isSuccess
        }
    }

    private fun label(id: Int) = context.getString(id)

    private fun capture(stage: String) {
        if (!evidence) return
        context.openFileOutput("feed-first-welcome-$theme-$stage.png", Context.MODE_PRIVATE).use {
            check(
                compose
                    .onRoot()
                    .captureToImage()
                    .asAndroidBitmap()
                    .compress(Bitmap.CompressFormat.PNG, 100, it),
            )
        }
    }

    private class HeldFirstPublish(
        private val actual: ComposerDraftStore,
    ) : ComposerDraftStore by actual {
        val entered = CompletableDeferred<DraftStamp>()
        val release = CompletableDeferred<Unit>()
        val attempts = AtomicInteger(0)

        override suspend fun publish(stamp: DraftStamp): PublishResult {
            if (attempts.incrementAndGet() == 1) {
                entered.complete(stamp)
                release.await()
                throw IOException("Synthetic first publication failure")
            }
            return actual.publish(stamp)
        }
    }
}
