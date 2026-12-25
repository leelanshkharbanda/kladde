package com.kladde.app.memories

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kladde.app.R
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.design.KladdeTheme
import com.kladde.app.feed.FeedClock
import com.kladde.app.gallery.MediaStoreDayGallery
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MemoriesScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val gate = runBlocking {
        SourceConsentGate.open(
            object : SourceConsentStore {
                override suspend fun enabled() = emptySet<JournalSource>()
                override suspend fun write(source: JournalSource, enabled: Boolean) {
                    error("The memories screen must not change source permissions")
                }
            },
        ) { SourceAccess.DISABLED }
    }
    private val clock = FeedClock(LocalDate.of(2026, 12, 25), false, Locale.US, ZoneOffset.UTC)
    private val anniversary = Anniversary(MonthDay.of(6, 10), clock.today, clock.zone)

    @After
    fun closeConsent() = gate.close()

    @Test
    fun failedLocalReadRetriesOnSameDateAndOpensRecoveredEntry() {
        val calls = AtomicInteger()
        val recovered = CompletableDeferred<Unit>()
        val post = AnniversaryPostRow("2024-06-10", "memory-1", "A synthetic June memory", 1)
        val posts = flow {
            if (calls.incrementAndGet() == 1) error("synthetic local read failure")
            recovered.await()
            emit(listOf(post))
        }
        var opened: String? = null
        showMemories(posts, onOpenEntry = { opened = it })

        val errorLabel = readErrorLabel()
        awaitText(errorLabel)
        rule.onNodeWithText("June 10").assertIsDisplayed()
        rule.onNodeWithText(label(R.string.memories_empty)).assertDoesNotExist()
        rule.onNodeWithText("synthetic local read failure").assertDoesNotExist()
        assertEquals(1, calls.get())

        rule.onNodeWithText(label(R.string.action_retry)).assertIsDisplayed().performClick()
        rule.waitUntil(5_000) { calls.get() == 2 }
        rule.onNodeWithText("June 10").assertIsDisplayed()
        rule.onNodeWithText(errorLabel).assertDoesNotExist()
        rule.onNodeWithText(label(R.string.memories_empty)).assertDoesNotExist()
        rule.onNodeWithText(label(R.string.action_retry)).assertDoesNotExist()

        recovered.complete(Unit)
        awaitText(post.preview)
        rule.onNodeWithText(post.preview).assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(post.id, opened) }
    }

    @Test
    fun noOlderEntriesOffersCalendarWithoutRetryOrPermissionPrompt() {
        var calendarOpens = 0
        showMemories(flow { emit(emptyList()) }, onCalendar = { calendarOpens++ })

        awaitText(label(R.string.memories_empty))
        rule.onNodeWithText(readErrorLabel()).assertDoesNotExist()
        rule.onNodeWithText(label(R.string.action_retry)).assertDoesNotExist()
        rule.onNodeWithText(label(R.string.memories_calendar)).assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(1, calendarOpens) }
    }

    private fun showMemories(
        posts: Flow<List<AnniversaryPostRow>>,
        onCalendar: () -> Unit = {},
        onOpenEntry: (String) -> Unit = {},
    ) {
        val gallery = MediaStoreDayGallery(rule.activity, gate)
        rule.setContent {
            KladdeTheme {
                MemoriesScreen(
                    anniversary, clock, posts, gallery, isCurrent = { true },
                    onBack = {}, onChooseDate = {}, onToday = {}, onCalendar = onCalendar,
                    onOpenDay = {}, onOpenEntry = onOpenEntry,
                )
            }
        }
    }

    private fun label(id: Int) = rule.activity.getString(id)
    private fun readErrorLabel() = label(R.string.memories_journal_unavailable)
    private fun awaitText(text: String) = rule.waitUntil(5_000) {
        rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }
}
