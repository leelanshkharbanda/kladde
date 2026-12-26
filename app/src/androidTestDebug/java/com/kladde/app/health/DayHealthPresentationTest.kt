package com.kladde.app.health

import android.content.Context
import android.health.connect.datatypes.ExerciseSessionType
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.consent.VaultSourceConsentStore
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.day.DayDetailScreen
import com.kladde.app.day.DayRepository
import com.kladde.app.day.DayTimeline
import com.kladde.app.day.DayTimelineLanes
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.events.CalendarId
import com.kladde.app.events.CalendarInstance
import com.kladde.app.events.CalendarOccurrenceId
import com.kladde.app.events.CalendarProvider
import com.kladde.app.events.CalendarRange
import com.kladde.app.events.CalendarSelection
import com.kladde.app.events.VisibleCalendar
import com.kladde.app.events.rememberDayCalendarOpener
import com.kladde.app.feed.FeedClock
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class DayHealthPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val utc = ZoneId.of("UTC")
    private val dayOne = LocalDate.of(2026, 10, 21)
    private val dayTwo = dayOne.plusDays(1)

    @Test
    fun healthCoexistsWithCalendarWithoutDuplicateChipsAndHandlesRevocation() =
        runBlocking {
            withFixture { session, db ->
                val entries = EntriesRepository(db)
                val moment = EntryMoment.fromInstant(Instant.parse("2026-10-21T08:30:00Z"), utc)
                val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                val saved =
                    checkNotNull(
                        entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = "Sentinel journal entry", mood = 4)),
                    )
                entries.publish(saved.stamp) as PublishResult.Published

                val accessMap =
                    mutableMapOf(
                        JournalSource.CALENDAR to SourceAccess.READY,
                        JournalSource.HEALTH_STEPS to SourceAccess.READY,
                        JournalSource.HEALTH_SLEEP to SourceAccess.READY,
                        JournalSource.HEALTH_WORKOUTS to SourceAccess.READY,
                        JournalSource.HEALTH_HISTORY to SourceAccess.READY,
                    )
                val consent =
                    openConsent(
                        initialEnabled =
                            setOf(
                                JournalSource.CALENDAR,
                                JournalSource.HEALTH_STEPS,
                                JournalSource.HEALTH_SLEEP,
                                JournalSource.HEALTH_WORKOUTS,
                            ),
                        accessOf = { accessMap[it] ?: SourceAccess.UNAVAILABLE },
                    )
                try {
                    val sleepInterval =
                        HealthInterval(
                            Instant.parse("2026-10-20T23:00:00Z"),
                            Instant.parse("2026-10-21T07:00:00Z"),
                        )
                    val awakeInterval =
                        HealthInterval(
                            Instant.parse("2026-10-21T03:00:00Z"),
                            Instant.parse("2026-10-21T03:30:00Z"),
                        )
                    val sleepSummary =
                        SleepSummary(
                            id = "night-1",
                            time = sleepInterval,
                            stages =
                                listOf(
                                    SleepStage(HealthInterval(sleepInterval.start, awakeInterval.start), SleepKind.ASLEEP),
                                    SleepStage(awakeInterval, SleepKind.AWAKE),
                                    SleepStage(HealthInterval(awakeInterval.end, sleepInterval.end), SleepKind.ASLEEP),
                                ),
                        )
                    val workout =
                        WorkoutRecord(
                            id = "run-1",
                            time =
                                HealthInterval(
                                    Instant.parse("2026-10-21T07:30:00Z"),
                                    Instant.parse("2026-10-21T08:15:00Z"),
                                ),
                            exerciseType = ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING,
                        )
                    val calendarProvider =
                        FakeCalendarProvider(
                            listOf(
                                CalendarInstance(
                                    calendarId = CalendarId(7L),
                                    eventId = 101L,
                                    beginMs = Instant.parse("2026-10-21T09:00:00Z").toEpochMilli(),
                                    endMs = Instant.parse("2026-10-21T10:00:00Z").toEpochMilli(),
                                    allDay = false,
                                    title = "Team Standup",
                                    canceled = false,
                                ),
                            ),
                        )
                    val repo = DayRepository(db, session)
                    val clock = FeedClock(today = dayTwo, is24Hour = true, locale = java.util.Locale.US, zone = utc)

                    compose.setContent {
                        val initial = remember { DayTimeline.open(dayOne, utc) }
                        val journal by remember(repo, initial.request) { repo.observe(initial.request) }.collectAsState(initial = null)
                        val sources = remember(initial.request) { DayTimelineLanes(initial) }
                        val openCalendar =
                            rememberDayCalendarOpener(
                                consent = consent,
                                provider = calendarProvider,
                                sources = sources,
                                retry = 0,
                                isCurrent = { true },
                                selectedCalendars = remember { MutableStateFlow(CalendarSelection(setOf(CalendarId(7)))) },
                                onOpenView = {},
                            )
                        val healthSnapshot =
                            rememberDayHealthLane(
                                consent = consent,
                                readHealth = { kind, window ->
                                    if (window.date != dayOne) {
                                        HealthResult.Missing
                                    } else {
                                        when (kind) {
                                            HealthKind.STEPS -> HealthResult.Ready(HealthValue.Steps(8_420L))
                                            HealthKind.SLEEP -> HealthResult.Ready(HealthValue.Sleep(listOf(sleepSummary)))
                                            HealthKind.WORKOUTS -> HealthResult.Ready(HealthValue.Workouts(listOf(workout)))
                                        }
                                    }
                                },
                                sources = sources,
                                retry = 0,
                            )
                        val timeline by sources.timeline.collectAsState()
                        KladdeTheme(reducedMotion = true) {
                            DayDetailScreen(
                                timeline = journal?.let(timeline::updateJournal) ?: timeline,
                                failed = false,
                                clock = clock,
                                author = "Synthetic Owner",
                                authorPortrait = null,
                                media = db.media,
                                useFahrenheit = false,
                                onBack = {},
                                onPreviousDay = null,
                                onNextDay = null,
                                onAdd = {},
                                onOpenEntry = {},
                                onOpenPerson = {},
                                onOpenTag = {},
                                onOpenMood = { _, _ -> },
                                onRetry = {},
                                onOpenSource = openCalendar,
                                healthRow = { row -> DayHealthRow(row, healthSnapshot, utc, use24Hours = true) },
                                healthNotices = { HealthAvailabilityNotices(healthSnapshot, onOpenHealthSettings = {}) },
                            )
                        }
                    }

                    val stepsText = context.getString(R.string.day_steps, "8,420")
                    val workoutsText = context.resources.getQuantityString(R.plurals.day_workouts, 1, 1)
                    val eventsText = context.resources.getQuantityString(R.plurals.day_events, 1, 1)
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithText(stepsText).fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodesWithText(workoutsText).fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodesWithText(eventsText).fetchSemanticsNodes().isNotEmpty()
                    }

                    // Exactly one steps chip and one workout chip (no duplicate HealthSummaryChips).
                    compose.onAllNodesWithText(stepsText).assertCountEquals(1)
                    compose.onAllNodesWithText(workoutsText).assertCountEquals(1)
                    compose.onAllNodesWithText(eventsText).assertCountEquals(1)

                    // Chronological rows: sleep crossing midnight (awake excluded), workout, manual post, calendar event.
                    compose.onNodeWithText("Woke up", substring = true).assertIsDisplayed()
                    compose.onNodeWithText("Slept 7 hr, 30 min", substring = true).assertIsDisplayed()
                    compose.onNodeWithText("Running", substring = true).assertIsDisplayed()
                    compose.onNodeWithText("Sentinel journal entry").assertIsDisplayed()
                    compose.onNodeWithText("Team Standup").assertIsDisplayed()

                    // Revoke sleep outside Kladde and return -> sleep drops, steps/workouts/calendar/post stay intact.
                    accessMap[JournalSource.HEALTH_SLEEP] = SourceAccess.REVOKED
                    consent.setForeground(false)
                    consent.setForeground(true)
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithText("Woke up", substring = true).fetchSemanticsNodes().isEmpty() &&
                            compose.onAllNodesWithText("Sleep permission is off", substring = true).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onAllNodesWithText(stepsText).assertCountEquals(1)
                    compose.onAllNodesWithText(workoutsText).assertCountEquals(1)
                    compose.onNodeWithText("Running", substring = true).assertIsDisplayed()
                    compose.onNodeWithText("Sentinel journal entry").assertIsDisplayed()
                    compose.onNodeWithText("Team Standup").assertIsDisplayed()

                    // Disable remaining health sources -> health data gone, manual post & calendar stay intact.
                    consent.setEnabled(JournalSource.HEALTH_STEPS, false)
                    consent.setEnabled(JournalSource.HEALTH_WORKOUTS, false)
                    consent.setEnabled(JournalSource.HEALTH_SLEEP, false)
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithText(stepsText).fetchSemanticsNodes().isEmpty() &&
                            compose.onAllNodesWithText(workoutsText).fetchSemanticsNodes().isEmpty() &&
                            compose.onAllNodesWithText("Running", substring = true).fetchSemanticsNodes().isEmpty()
                    }
                    compose.onNodeWithText("Sentinel journal entry").assertIsDisplayed()
                    compose.onNodeWithText("Team Standup").assertIsDisplayed()
                } finally {
                    consent.close()
                }
            }
        }

    @Test
    fun midFlightRevocationDropsLateHealthResultAndDarkLargeTextRemainsVisible() =
        runBlocking {
            withFixture { session, db ->
                val consent =
                    openConsent(
                        initialEnabled = setOf(JournalSource.HEALTH_STEPS, JournalSource.HEALTH_WORKOUTS),
                        accessOf = {
                            if (it == JournalSource.HEALTH_STEPS || it == JournalSource.HEALTH_WORKOUTS) {
                                SourceAccess.READY
                            } else {
                                SourceAccess.UNAVAILABLE
                            }
                        },
                    )
                val started = CountDownLatch(1)
                val release = CompletableDeferred<Unit>()
                val workout =
                    WorkoutRecord(
                        id = "walk-1",
                        time =
                            HealthInterval(
                                Instant.parse("2026-10-21T11:00:00Z"),
                                Instant.parse("2026-10-21T11:30:00Z"),
                            ),
                        exerciseType = ExerciseSessionType.EXERCISE_SESSION_TYPE_WALKING,
                    )
                try {
                    val repo = DayRepository(db, session)
                    val clock = FeedClock(today = dayTwo, is24Hour = true, locale = java.util.Locale.US, zone = utc)
                    compose.setContent {
                        val initial = remember { DayTimeline.open(dayOne, utc) }
                        val journal by remember(repo, initial.request) { repo.observe(initial.request) }.collectAsState(initial = null)
                        val sources = remember(initial.request) { DayTimelineLanes(initial) }
                        val healthSnapshot =
                            rememberDayHealthLane(
                                consent = consent,
                                readHealth = { kind, _ ->
                                    when (kind) {
                                        HealthKind.STEPS -> {
                                            withContext(NonCancellable) {
                                                started.countDown()
                                                release.await()
                                                HealthResult.Ready(HealthValue.Steps(9_999L))
                                            }
                                        }

                                        HealthKind.WORKOUTS -> {
                                            HealthResult.Ready(HealthValue.Workouts(listOf(workout)))
                                        }

                                        HealthKind.SLEEP -> {
                                            HealthResult.Missing
                                        }
                                    }
                                },
                                sources = sources,
                                retry = 0,
                            )
                        val timeline by sources.timeline.collectAsState()
                        CompositionLocalProvider(LocalDensity provides Density(2f, fontScale = 1.6f)) {
                            KladdeTheme(darkTheme = true, reducedMotion = true) {
                                Box(Modifier.width(360.dp).height(720.dp)) {
                                    DayDetailScreen(
                                        timeline = journal?.let(timeline::updateJournal) ?: timeline,
                                        failed = false,
                                        clock = clock,
                                        author = "Synthetic Owner",
                                        authorPortrait = null,
                                        media = db.media,
                                        useFahrenheit = false,
                                        onBack = {},
                                        onPreviousDay = null,
                                        onNextDay = null,
                                        onAdd = {},
                                        onOpenEntry = {},
                                        onOpenPerson = {},
                                        onOpenTag = {},
                                        onOpenMood = { _, _ -> },
                                        onRetry = {},
                                        healthRow = { row -> DayHealthRow(row, healthSnapshot, utc, use24Hours = true) },
                                        healthNotices = { HealthAvailabilityNotices(healthSnapshot, onOpenHealthSettings = {}) },
                                    )
                                }
                            }
                        }
                    }

                    assertTrue(started.await(5, TimeUnit.SECONDS))
                    consent.setEnabled(JournalSource.HEALTH_STEPS, false)
                    release.complete(Unit)

                    val workoutsText = context.resources.getQuantityString(R.plurals.day_workouts, 1, 1)
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithText(workoutsText).fetchSemanticsNodes().isNotEmpty()
                    }
                    val staleSteps = context.getString(R.string.day_steps, "9,999")
                    compose.onAllNodesWithText(staleSteps).assertCountEquals(0)
                    compose.onAllNodesWithText(workoutsText).assertCountEquals(1)
                    compose.onNodeWithText("Walking", substring = true).assertIsDisplayed()
                } finally {
                    release.complete(Unit)
                    consent.close()
                }
            }
        }

    @Test
    fun turningOffOnlyHealthHistoryDropsAnOldDayReadAndKeepsRecentStepsAndCalendar() =
        runBlocking {
            withFixture { session, db ->
                val steps = JournalSource.HEALTH_STEPS
                val history = JournalSource.HEALTH_HISTORY
                val calendar = JournalSource.CALENDAR
                val store = VaultSourceConsentStore(db, session)
                val consent = SourceConsentGate.open(store) { SourceAccess.READY }
                val old = HealthDayWindow(dayOne, utc)
                val recent = HealthDayWindow(dayTwo, utc)
                val oldCalls = AtomicInteger()
                val recentCalls = AtomicInteger()
                val waiting = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val returned = CompletableDeferred<Unit>()
                try {
                    consent.setForeground(true)
                    assertTrue(consent.setEnabled(steps, true))
                    assertTrue(consent.setEnabled(calendar, true))
                    val gateway =
                        object : HealthGateway {
                            override fun available() = true

                            override fun granted(kind: HealthKind) = kind == HealthKind.STEPS

                            override fun historyGranted() = true

                            override suspend fun steps(interval: HealthInterval): Long =
                                when (interval) {
                                    HealthInterval(old.start, old.endExclusive) -> {
                                        when (oldCalls.incrementAndGet()) {
                                            1 -> {
                                                347L
                                            }

                                            2 -> {
                                                withContext(NonCancellable) {
                                                    waiting.complete(Unit)
                                                    release.await()
                                                    returned.complete(Unit)
                                                    777L
                                                }
                                            }

                                            else -> {
                                                error("Old provider read after History was turned off")
                                            }
                                        }
                                    }

                                    HealthInterval(recent.start, recent.endExclusive) -> {
                                        recentCalls.incrementAndGet()
                                        621L
                                    }

                                    else -> {
                                        error("Unexpected selected date range")
                                    }
                                }

                            override suspend fun sleep(
                                interval: HealthInterval,
                                ensureGranted: () -> Unit,
                            ): List<SleepRecord> = error("Sleep was not enabled")

                            override suspend fun workouts(
                                interval: HealthInterval,
                                ensureGranted: () -> Unit,
                            ): List<WorkoutRecord> = error("Workouts were not enabled")
                        }
                    val reader =
                        HealthDayReader(gateway, { consent.states.value.toHealthGrant() }) {
                            recent.start.plusSeconds(30L * 24 * 60 * 60)
                        }
                    val readHealth = reader::read
                    val calendarProvider =
                        FakeCalendarProvider(
                            listOf(
                                CalendarInstance(
                                    calendarId = CalendarId(7),
                                    eventId = 19,
                                    beginMs = old.start.plusSeconds(3600).toEpochMilli(),
                                    endMs = old.start.plusSeconds(7200).toEpochMilli(),
                                    allDay = false,
                                    title = "Independent synthetic calendar event",
                                    canceled = false,
                                ),
                            ),
                        )
                    val repo = DayRepository(db, session)
                    val clock = FeedClock(dayTwo, true, java.util.Locale.US, utc)
                    var selectedDay by mutableStateOf(dayOne)
                    compose.setContent {
                        val day = selectedDay
                        val initial = remember(day) { DayTimeline.open(day, utc) }
                        val sources = remember(initial) { DayTimelineLanes(initial) }
                        val timeline by sources.timeline.collectAsState()
                        val journal by remember(initial) { repo.observe(initial.request) }.collectAsState(null)
                        val health = rememberDayHealthLane(consent, readHealth, sources, retry = 0)
                        val openCalendar =
                            rememberDayCalendarOpener(
                                consent,
                                calendarProvider,
                                sources,
                                0,
                                { selectedDay == day },
                                remember { MutableStateFlow(CalendarSelection(setOf(CalendarId(7)))) },
                            ) {}
                        KladdeTheme(reducedMotion = true) {
                            DayDetailScreen(
                                timeline = journal?.let(timeline::updateJournal) ?: timeline,
                                failed = false,
                                clock = clock,
                                author = "Synthetic",
                                authorPortrait = null,
                                media = db.media,
                                useFahrenheit = false,
                                onBack = {},
                                onPreviousDay = { selectedDay = dayOne },
                                onNextDay = { selectedDay = dayTwo },
                                onAdd = {},
                                onOpenEntry = {},
                                onOpenPerson = {},
                                onOpenTag = {},
                                onOpenMood = { _, _ -> },
                                onRetry = {},
                                onOpenSource = openCalendar,
                                healthRow = { DayHealthRow(it, health, utc, use24Hours = true) },
                                healthNotices = { HealthAvailabilityNotices(health) },
                            )
                        }
                    }

                    val restricted = context.getString(R.string.health_history_restricted)
                    val event = context.resources.getQuantityString(R.plurals.day_events, 1, 1)

                    fun stepsLabel(count: String) = context.getString(R.string.day_steps, count)

                    fun shown(label: String) = compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()

                    fun waitFor(label: String) {
                        compose.waitUntil(8_000) { shown(label) }
                        compose.onNodeWithText(label).assertIsDisplayed()
                    }

                    fun move(control: Int) = compose.onNodeWithContentDescription(context.getString(control)).performClick()

                    waitFor(restricted)
                    waitFor(event)
                    assertEquals(0, oldCalls.get())
                    assertTrue(consent.setEnabled(history, true))
                    waitFor(stepsLabel("347"))
                    move(R.string.day_next)
                    waitFor(stepsLabel("621"))
                    move(R.string.day_previous)
                    compose.waitUntil(8_000) { waiting.isCompleted }
                    waitFor(event)

                    assertTrue(consent.setEnabled(history, false))
                    release.complete(Unit)
                    compose.waitUntil(8_000) { returned.isCompleted }
                    waitFor(restricted)
                    compose.onNodeWithText(stepsLabel("777")).assertDoesNotExist()
                    compose.onNodeWithText(event).assertIsDisplayed()
                    move(R.string.day_next)
                    waitFor(stepsLabel("621"))
                    move(R.string.day_previous)
                    waitFor(restricted)
                    compose.onNodeWithText(stepsLabel("777")).assertDoesNotExist()
                    compose.onNodeWithText(event).assertIsDisplayed()
                    assertEquals(2, oldCalls.get())
                    assertEquals(2, recentCalls.get())
                    assertEquals(setOf(steps, calendar), store.enabled())
                    Log.i("K47_HEALTH_HISTORY", "oldDenied=true enabledRead=true lateDropped=true recentStepsAndCalendarRemain=true")
                } finally {
                    release.complete(Unit)
                    consent.close()
                }
            }
        }

    @Test
    fun focusedPerfHealthDayFirstVisibleFeedbackWithinBudget() =
        runBlocking {
            withFixture { session, db ->
                val consent =
                    openConsent(
                        initialEnabled = setOf(JournalSource.HEALTH_STEPS, JournalSource.HEALTH_SLEEP),
                        accessOf = { SourceAccess.READY },
                    )
                try {
                    val repo = DayRepository(db, session)
                    val clock = FeedClock(today = dayTwo, is24Hour = true, locale = java.util.Locale.US, zone = utc)
                    val sleepInterval =
                        HealthInterval(
                            Instant.parse("2026-10-20T23:00:00Z"),
                            Instant.parse("2026-10-21T07:00:00Z"),
                        )
                    val sleepSummary =
                        SleepSummary(
                            id = "perf-night",
                            time = sleepInterval,
                            stages = listOf(SleepStage(sleepInterval, SleepKind.ASLEEP)),
                        )
                    var iteration by mutableStateOf(0)
                    val expectedSteps = AtomicReference("")
                    compose.setContent {
                        val currentIter = iteration
                        val initial = remember(currentIter) { DayTimeline.open(dayOne, utc) }
                        val journal by remember(repo, initial.request) { repo.observe(initial.request) }.collectAsState(initial = null)
                        val sources = remember(initial.request) { DayTimelineLanes(initial) }
                        val healthSnapshot =
                            rememberDayHealthLane(
                                consent = consent,
                                readHealth = { kind, _ ->
                                    when (kind) {
                                        HealthKind.STEPS -> HealthResult.Ready(HealthValue.Steps(5_000L + currentIter))
                                        HealthKind.SLEEP -> HealthResult.Ready(HealthValue.Sleep(listOf(sleepSummary)))
                                        HealthKind.WORKOUTS -> HealthResult.Missing
                                    }
                                },
                                sources = sources,
                                retry = 0,
                            )
                        val timeline by sources.timeline.collectAsState()
                        KladdeTheme(reducedMotion = true) {
                            DayDetailScreen(
                                timeline = journal?.let(timeline::updateJournal) ?: timeline,
                                failed = false,
                                clock = clock,
                                author = "Synthetic Owner",
                                authorPortrait = null,
                                media = db.media,
                                useFahrenheit = false,
                                onBack = {},
                                onPreviousDay = null,
                                onNextDay = null,
                                onAdd = {},
                                onOpenEntry = {},
                                onOpenPerson = {},
                                onOpenTag = {},
                                onOpenMood = { _, _ -> },
                                onRetry = {},
                                healthRow = { row -> DayHealthRow(row, healthSnapshot, utc, use24Hours = true) },
                                healthNotices = { HealthAvailabilityNotices(healthSnapshot) },
                            )
                        }
                    }

                    // Warm up iteration 0
                    val warmupSteps = context.getString(R.string.day_steps, "5,000")
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithText(warmupSteps).fetchSemanticsNodes().isNotEmpty()
                    }

                    val samplesMs = mutableListOf<Long>()
                    for (i in 1..10) {
                        val formatted =
                            java.text.NumberFormat
                                .getIntegerInstance(java.util.Locale.US)
                                .format(5_000L + i)
                        val target = context.getString(R.string.day_steps, formatted)
                        expectedSteps.set(target)
                        val startNs = System.nanoTime()
                        compose.runOnUiThread { iteration = i }
                        compose.waitUntil(5_000) {
                            compose.onAllNodesWithText(target).fetchSemanticsNodes().isNotEmpty()
                        }
                        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
                        samplesMs += elapsedMs
                    }
                    val sorted = samplesMs.sorted()
                    val median = sorted[sorted.size / 2]
                    val p95 = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.lastIndex)]
                    Log.i("K30Perf", "samplesMs=$samplesMs medianMs=$median p95Ms=$p95")
                    assertEquals(10, samplesMs.size)
                    assertTrue("Expected median health feedback <= 500 ms, got $median ms ($samplesMs)", median <= 500L)
                } finally {
                    consent.close()
                }
            }
        }

    private suspend fun openConsent(
        initialEnabled: Set<JournalSource>,
        accessOf: (JournalSource) -> SourceAccess,
    ): SourceConsentGate {
        val enabledSources = initialEnabled.toMutableSet()
        val gate =
            SourceConsentGate.open(
                object : SourceConsentStore {
                    override suspend fun enabled(): Set<JournalSource> = enabledSources.toSet()

                    override suspend fun write(
                        source: JournalSource,
                        enabled: Boolean,
                    ) {
                        if (enabled) enabledSources.add(source) else enabledSources.remove(source)
                    }
                },
                accessOf,
            )
        gate.setForeground(true)
        return gate
    }

    private suspend fun withFixture(block: suspend (VaultSession, KladdeDatabase) -> Unit) {
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val session = VaultSession(generation, key)
        val mediaDir = File(context.noBackupFilesDir, "media/$generation")
        try {
            val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
            block(session, db)
        } finally {
            session.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            mediaDir.deleteRecursively()
            key.fill(0)
        }
    }

    private class FakeCalendarProvider(
        private val items: List<CalendarInstance>,
    ) : CalendarProvider {
        override suspend fun visibleCalendars(): List<VisibleCalendar> = listOf(VisibleCalendar(CalendarId(7L), "Synthetic Calendar"))

        override suspend fun instances(
            range: CalendarRange,
            selected: Set<CalendarId>,
            occurrence: CalendarOccurrenceId?,
        ): List<CalendarInstance> =
            items.filter {
                it.calendarId in selected && (occurrence == null || it.id == occurrence)
            }
    }
}
