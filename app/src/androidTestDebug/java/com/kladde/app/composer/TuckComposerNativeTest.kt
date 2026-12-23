package com.kladde.app.composer

import android.app.LocaleManager
import android.graphics.Bitmap
import android.os.Build
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import android.view.WindowManager
import android.view.WindowInsets
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.TextSelection
import com.kladde.app.feed.FeedActions
import com.kladde.app.feed.FeedPosition
import com.kladde.app.feed.FeedRepository
import com.kladde.app.feed.FeedScreen
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.moods.MoodJournalDatabase
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

@RunWith(AndroidJUnit4::class)
class TuckComposerNativeTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val localized = RuleChain.outerRule(TestRule { statement, description ->
        object : Statement() {
            override fun evaluate() {
                val locale = when (description.methodName) {
                    "freshPromptWritesOnlyTheAnswer", "fourCompanionsOfferDistinctLocalQuestions" -> Locale.US
                    "germanReducedMotionCanHideAndReadQuietly" -> Locale.GERMANY
                    "spanishRecoveredDraftAndOrdinaryComposer" -> Locale.forLanguageTag("es-ES")
                    else -> error("Missing locale for ${description.methodName}")
                }
                val app = instrumentation.targetContext
                check(app.packageName == "com.kladde.app.debug")
                val manager = checkNotNull(app.getSystemService(LocaleManager::class.java))
                val previous = manager.applicationLocales
                try {
                    instrumentation.runOnMainSync { manager.applicationLocales = LocaleList(locale) }
                    statement.evaluate()
                } finally {
                    instrumentation.runOnMainSync { manager.applicationLocales = previous }
                }
            }
        }
    }).around(compose)

    @Test
    fun freshPromptWritesOnlyTheAnswer() = withJournal(Locale.US, dark = false, reduced = false) { journal ->
        compose.runOnIdle { journal.optIn.value = false }
        ask().assertDoesNotExist()
        editor().assertIsDisplayed()
        frame("en-00-feature-off")
        compose.runOnIdle { journal.optIn.value = true }
        val button = ask().assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        frame("en-01-rest")
        val restingBounds = button.getUnclippedBoundsInRoot()
        compose.mainClock.autoAdvance = false
        try {
            button.performTouchInput { down(center); advanceEventTime(360) }
            compose.mainClock.advanceTimeBy(360)
            frame("en-02-pressed")
            button.performTouchInput { cancel() }
            compose.mainClock.advanceTimeBy(180)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        assertEquals(restingBounds, button.getUnclippedBoundsInRoot())
        assertNoQuestion()
        assertBlank(journal, 0)

        button.performTouchInput { click() }
        val initial = shownQuestion()
        assertTrue(initial in companionQuestions("Mallow"))
        editor().assert(hasContentDescription(label(R.string.tuck_write_here))).assertIsFocused()
        assertBlank(journal, 0)
        compose.onNodeWithContentDescription(label(R.string.composer_save)).assertIsNotEnabled()
        frame("en-03-opened")

        compose.onNodeWithContentDescription(label(R.string.tuck_another)).performTouchInput { click() }
        val rotated = shownQuestion()
        assertNotEquals(initial, rotated)
        assertBlank(journal, 0)

        selectCompanion("Loop")
        val selectedQuestion = shownQuestion()
        assertTrue(selectedQuestion in companionQuestions("Loop"))
        assertBlank(journal, 0)

        val answer = "The kettle clicked twice."
        editor().performTextInput(answer)
        compose.waitUntil(8_000) { journal.controller.state.value.payload?.body == answer }
        compose.onNodeWithText(selectedQuestion).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.tuck_another)).assertDoesNotExist()
        frame("en-04-writing")
        compose.waitUntil(8_000) { imeVisible() }
        pressBack()
        compose.waitUntil(8_000) { !imeVisible() }
        compose.onNodeWithText(selectedQuestion).assertIsDisplayed()
        editor().assertTextContains(answer).assertIsDisplayed()
        assertEquals(answer, journal.controller.state.value.payload?.body)
        frame("en-04b-writing-after-back")
        save()
        compose.waitUntil(8_000) { journal.controller.state.value.let { (it.editorEpoch > 0 && it.draftId == null && it.payload == null) || it.problem != null } }
        assertNull("Publication problem", journal.controller.state.value.problem)
        runBlocking {
            assertEquals(listOf(answer), journal.entries.readPage(32).map { it.body })
            assertNull(journal.entries.recover(DraftSlot.New))
        }
        assertNoQuestion()
        frame("en-05-saved")
        compose.waitUntil(8_000) { journal.controller.state.value.posted == null }
        ask().assertIsDisplayed().performTouchInput { click() }
        assertTrue(shownQuestion() in companionQuestions("Loop"))
        openCompanionPicker()
        companionOption("Loop").performScrollTo().assertIsSelected()
        modalFrame("en-session-loop")
        cancelCompanionPicker()
        assertBlank(journal, 1)
        compose.onNodeWithContentDescription(label(R.string.tuck_hide)).performTouchInput { click() }
        assertNoQuestion()
    }

    @Test
    fun fourCompanionsOfferDistinctLocalQuestions() =
        withJournal(Locale.US, dark = false, reduced = false) { journal ->
            ask().assertIsDisplayed().performTouchInput { click() }
            val initial = shownQuestion()
            assertTrue(initial in companionQuestions("Mallow"))
            openCompanionPicker()
            verifyCompanionPicker("Mallow", "en")
            cancelCompanionPicker()
            assertEquals(initial, shownQuestion())
            assertBlank(journal, 0)

            for (name in listOf("Pip", "Mallow", "Loop", "Tuck")) {
                selectCompanion(name)
                val first = shownQuestion()
                frame("en-cast-${name.lowercase(Locale.ROOT)}")
                val expected = companionQuestions(name)
                val seen = mutableSetOf<String>()
                repeat(expected.size) {
                    val cue = shownQuestion()
                    assertTrue("$name offered a question outside its own group: $cue", cue in expected)
                    assertTrue("$name repeated before completing its local group", seen.add(cue))
                    compose.onNodeWithContentDescription(label(R.string.tuck_another)).performTouchInput { click() }
                }
                assertEquals(expected, seen)
                assertEquals(first, shownQuestion())
                assertBlank(journal, 0)

                openCompanionPicker()
                companionOption(name).performScrollTo().assertIsSelected().performTouchInput { click() }
                awaitCompanionPickerClosed()
                assertEquals(first, shownQuestion())
            }
            val prior = shownQuestion()
            openCompanionPicker()
            companionOption("Tuck").performScrollTo().assertIsSelected()
            cancelCompanionPicker()
            assertEquals(prior, shownQuestion())
            assertBlank(journal, 0)
            compose.onNodeWithContentDescription(label(R.string.tuck_hide)).performTouchInput { click() }
            assertNoQuestion()
            assertBlank(journal, 0)
        }

    @Test
    fun germanReducedMotionCanHideAndReadQuietly() =
        withJournal(Locale.GERMANY, dark = true, reduced = true, seedCount = 12) { journal ->
            ask().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performTouchInput { click() }
            val question = shownQuestion()
            editor().assert(hasContentDescription(label(R.string.tuck_write_here))).assertIsFocused()
            frame("de-01-prompt")
            openCompanionPicker()
            verifyCompanionPicker("Mallow", "de")
            cancelCompanionPicker()
            assertEquals(question, shownQuestion())
            assertBlank(journal, 12)
            for (name in listOf("Pip", "Loop", "Tuck", "Mallow")) {
                selectCompanion(name)
                assertTrue(shownQuestion() in companionQuestions(name))
                frame("de-cast-${name.lowercase(Locale.ROOT)}")
                assertBlank(journal, 12)
            }
            assertEquals(question, shownQuestion())
            compose.onNodeWithContentDescription(label(R.string.tuck_hide))
                .assertWidthIsAtLeast(48.dp).performTouchInput { click() }
            compose.onNodeWithText(question).assertDoesNotExist()
            assertBlank(journal, 12)
            ask().assertIsDisplayed().performTouchInput { click() }
            shownQuestion()
            editor().assertIsFocused()
            compose.waitUntil(8_000) { imeVisible() }
            pressBack()
            compose.waitUntil(8_000) { !imeVisible() }
            compose.waitUntil(8_000) { questions().none { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() } }
            assertNoQuestion()
            assertBlank(journal, 12)
            compose.onNodeWithTag("journal-feed").performTouchInput { swipeUp() }
            compose.waitUntil(8_000) {
                compose.onAllNodesWithContentDescription(askLabel()).fetchSemanticsNodes().isEmpty()
            }
            val ordinary = compose.onNode(hasText(label(R.string.composer_hint)) and hasClickAction())
            ordinary.assertIsDisplayed()
            frame("de-02-quiet")
            ordinary.performTouchInput { click() }
            compose.waitUntil(8_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
            assertNoQuestion()
            assertBlank(journal, 12)
        }

    @Test
    fun spanishRecoveredDraftAndOrdinaryComposer() =
        withJournal(Locale.forLanguageTag("es-ES"), dark = false, reduced = true, recovered = "Previous unsent line.") { journal ->
            compose.onNodeWithText("Previous unsent line.").assertIsDisplayed()
            ask().assertDoesNotExist()
            assertNoQuestion()
            frame("es-01-recovered")
            save()
            compose.waitUntil(8_000) { journal.controller.state.value.let { (it.editorEpoch > 0 && it.draftId == null && it.payload == null) || it.problem != null } }
            assertNull("Publication problem", journal.controller.state.value.problem)
            runBlocking {
                assertEquals(listOf("Previous unsent line."), journal.entries.readPage(32).map { it.body })
                assertNull(journal.entries.recover(DraftSlot.New))
            }
            compose.runOnIdle { journal.optIn.value = false }
            compose.waitUntil(8_000) { journal.controller.state.value.posted == null }
            ask().assertDoesNotExist()
            editor().assertIsDisplayed()
            assertNoQuestion()
            compose.runOnIdle { journal.optIn.value = true }
            ask().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performTouchInput { click() }
            val question = shownQuestion()
            editor().assert(hasContentDescription(label(R.string.tuck_write_here))).assertIsFocused()
            frame("es-02-prompt")
            assertBlank(journal, 1)
            compose.onNodeWithContentDescription(label(R.string.tuck_hide)).performTouchInput { click() }
            compose.onNodeWithText(question).assertDoesNotExist()
            assertBlank(journal, 1)
        }

    private class Journal(
        val entries: EntriesRepository,
        val controller: ComposerController,
        val optIn: androidx.compose.runtime.MutableState<Boolean>,
    )

    private fun withJournal(
        locale: Locale, dark: Boolean, reduced: Boolean, seedCount: Int = 0,
        recovered: String? = null, verify: (Journal) -> Unit,
    ) {
        compose.waitUntil(5_000) { compose.activity.resources.configuration.locales[0].language == locale.language }
        if (InstrumentationRegistry.getArguments().getString("tuckNativeLargeText") == "true") {
            assertEquals(2f, compose.activity.resources.configuration.fontScale, 0.01f)
        }
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge()
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val journalDatabase = MoodJournalDatabase(compose.activity)
        val database = runBlocking { journalDatabase.reopen() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val showing = mutableStateOf(true)
        try {
            val entries = EntriesRepository(database)
            runBlocking {
                val day = LocalDate.now()
                repeat(seedCount) { index ->
                    val instant = day.atTime(index, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
                    database.entryDao().insert(
                        EntryEntity(
                            id = "a2000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                            body = "Synthetic earlier thought $index", localDay = day.toString(), minute = index * 60,
                            occurredMs = instant, zoneId = "UTC", offsetSec = 0, createdMs = instant, updatedMs = instant,
                        ),
                    )
                }
                if (recovered != null) {
                    val draft = checkNotNull(entries.begin(DraftSlot.New))
                    checkNotNull(entries.autosave(draft.stamp.id, 1,
                        draft.payload.copy(body = recovered, selection = TextSelection(recovered.length, recovered.length))))
                }
            }
            val controller = ComposerController(VaultComposerDrafts(entries), scope)
            val journal = Journal(entries, controller, mutableStateOf(true))
            val feed = FeedRepository(database)
            val position = FeedPosition()
            compose.setContent {
                KladdeTheme(darkTheme = dark, reducedMotion = reduced) {
                    if (showing.value) FeedScreen(
                        feed, position, "tuck-fixture", "Owner", null,
                        FeedActions(profile = {}),
                        editor = { collapsed, availableHeight ->
                            ComposerBar(
                                controller, PortablePreferences(hapticsEnabled = false),
                                collapsed, availableHeight, showWritingCompanion = journal.optIn.value,
                            )
                        },
                    )
                }
            }
            compose.waitUntil(8_000) { controller.state.value.editable }
            verify(journal)
        } finally {
            compose.runOnIdle { showing.value = false }
            compose.waitForIdle()
            scope.cancel()
            journalDatabase.close()
        }
    }

    private fun label(id: Int) = compose.activity.getString(id)

    private fun askLabel() = when (compose.activity.resources.configuration.locales[0].language) {
        "de" -> "Eine Schreibidee holen"
        "es" -> "Pedir una idea para escribir"
        else -> "Get a writing prompt"
    }

    private fun ask() = compose.onNodeWithContentDescription(askLabel())

    private fun editor() = compose.onNode(hasSetTextAction())

    private fun imeVisible() = compose.runOnUiThread {
        val insets = compose.activity.window.decorView.rootWindowInsets
        insets != null && insets.isVisible(WindowInsets.Type.ime()) && insets.getInsets(WindowInsets.Type.ime()).bottom > 0
    }

    private fun questions() = compose.activity.resources.getStringArray(R.array.tuck_prompts)

    private fun companionQuestions(name: String): Set<String> {
        val indexes = when (name) {
            "Pip" -> listOf(0, 1, 2, 4, 7, 11)
            "Mallow" -> listOf(3, 6, 9, 10, 13)
            "Loop" -> listOf(5, 8, 10, 11, 12)
            "Tuck" -> (0..13).toList()
            else -> error("Unknown companion $name")
        }
        return indexes.map { questions()[it] }.toSet()
    }

    private fun companionOption(name: String) = compose.onNode(
        hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
    )

    private fun openCompanionPicker() {
        compose.onNodeWithContentDescription(label(R.string.companion_choose))
            .assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            .performTouchInput { click() }
        compose.waitUntil(8_000) { compose.onAllNodesWithText("Mallow").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitCompanionPickerClosed() {
        compose.waitUntil(8_000) { compose.onAllNodesWithText("Mallow").fetchSemanticsNodes().isEmpty() }
        compose.waitUntil(8_000) { runCatching { editor().assertIsDisplayed().assertIsFocused() }.isSuccess }
        editor().assertIsDisplayed().assertIsFocused()
    }

    private fun selectCompanion(name: String) {
        openCompanionPicker()
        companionOption(name).performScrollTo().assertIsDisplayed().performTouchInput { click() }
        awaitCompanionPickerClosed()
    }

    private fun verifyCompanionPicker(selected: String, prefix: String) {
        for (name in listOf("Pip", "Mallow", "Loop", "Tuck")) {
            val option = companionOption(name).performScrollTo().assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            if (name == selected) option.assertIsSelected() else option.assertIsNotSelected()
            if (name == "Pip") modalFrame("$prefix-chooser-top")
            if (name == "Tuck") modalFrame("$prefix-chooser-bottom")
        }
    }

    private fun cancelCompanionPicker() {
        compose.onNodeWithContentDescription(label(R.string.action_cancel)).assertIsDisplayed()
            .performTouchInput { click() }
        awaitCompanionPickerClosed()
    }

    private fun modalFrame(name: String) {
        if (InstrumentationRegistry.getArguments().getString("tuckCapture") != "true") return
        check(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
        compose.waitForIdle()
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val dir = File(compose.activity.filesDir, "tuck_synthetic_evidence").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        image.recycle()
    }

    private fun shownQuestion(): String {
        compose.waitUntil(5_000) {
            questions().any { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        }
        return questions().single { compose.onAllNodesWithText(it).fetchSemanticsNodes().size == 1 }
            .also { compose.onNodeWithText(it).assertIsDisplayed() }
    }

    private fun assertNoQuestion() {
        assertTrue(questions().all { compose.onAllNodesWithText(it).fetchSemanticsNodes().isEmpty() })
    }

    private fun assertBlank(journal: Journal, entries: Int) {
        assertNull(journal.controller.state.value.draftId)
        runBlocking {
            assertNull(journal.entries.recover(DraftSlot.New))
            assertEquals(entries, journal.entries.readPage(32).size)
        }
    }

    private fun save() {
        compose.onNodeWithContentDescription(label(R.string.composer_save)).performScrollTo()
            .assertIsDisplayed().performTouchInput { click() }
    }

    private fun frame(name: String) {
        if (InstrumentationRegistry.getArguments().getString("tuckCapture") != "true") return
        check(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
        val dir = File(compose.activity.filesDir, "tuck_synthetic_evidence").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use {
            check(compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
