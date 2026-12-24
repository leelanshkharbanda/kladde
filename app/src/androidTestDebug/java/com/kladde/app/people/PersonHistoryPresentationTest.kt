package com.kladde.app.people

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MentionEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.media.MediaRepository
import com.kladde.app.notes.NotesRepository
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class PersonHistoryPresentationTest {
    @get:Rule val compose = createComposeRule()

    // Opt-in, disposable emulator proof of the synthetic view under this test only.
    private fun capture(
        context: Context,
        name: String,
    ) {
        if (InstrumentationRegistry.getArguments().getString("kladdePersonEvidence") != "disposable" ||
            !Build.PRODUCT.startsWith("sdk_") || Build.VERSION.SDK_INT != 37
        ) {
            return
        }
        val directory = File(context.filesDir, "person_history_evidence").apply { check(mkdirs() || isDirectory) }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(directory, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun readsVisibleBodiesOnlyAndStopsHistoryWhileNotesAreOpen() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val historyReads = AtomicInteger()
        val bodyReads = AtomicInteger()
        val largestBodyBatch = AtomicInteger()
        val db =
            Room
                .inMemoryDatabaseBuilder(context, KladdeDatabase::class.java)
                .setQueryCallback({ sql, arguments ->
                    val query = sql.trimStart()
                    when {
                        query.startsWith("SELECT e.id, e.local_day, e.minute, e.mood") -> {
                            historyReads.incrementAndGet()
                        }

                        query.startsWith("SELECT e.id, e.body") -> {
                            bodyReads.incrementAndGet()
                            // Date (twice) and person are the remaining bound arguments.
                            largestBodyBatch.accumulateAndGet(arguments.size - 3) { old, ids -> maxOf(old, ids) }
                        }

                        else -> {
                            Unit
                        }
                    }
                }, Executor(Runnable::run))
                .build()
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val vault = VaultSession(generation, key)
        val mounted = mutableStateOf(true)
        try {
            val people = PeopleRepository(db)
            val notes = NotesRepository(db, db.noteQueries(), vault)
            val media = runBlocking { MediaRepository.openForSession(context, db, vault) }
            val personId = runBlocking { (people.create("iris", "Iris") as PersonWriteResult.Saved).personId }
            val today = LocalDate.now()
            val rows =
                List(180) { i ->
                    val day = today.minusDays(i.toLong())
                    val time = day.atTime(8, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
                    EntryEntity(
                        "entry-$i",
                        "@iris Synthetic entry $i. " + "Quiet morning. ".repeat(32),
                        time,
                        "UTC",
                        0,
                        day.toString(),
                        480,
                        createdMs = time,
                        updatedMs = time,
                    )
                }
            runBlocking {
                db.withTransaction {
                    for (row in rows) {
                        db.entryDao().insert(row)
                        db.peopleDao().insertMentions(listOf(MentionEntity(row.id, 0, 5, personId)))
                    }
                }
                withTimeout(5_000) {
                    assertEquals(rows.map { it.id }, people.observeHistory(personId, day = null).first().map { it.id })
                }
            }
            var opened: String? = null
            val large = mutableStateOf(false)
            val germanConfiguration = Configuration(context.resources.configuration).apply { setLocale(Locale.GERMAN) }
            val german = context.createConfigurationContext(germanConfiguration)
            compose.setContent {
                val nativeDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalContext provides if (large.value) german else LocalContext.current,
                    LocalConfiguration provides if (large.value) germanConfiguration else LocalConfiguration.current,
                    LocalDensity provides if (large.value) Density(nativeDensity.density, 2f) else nativeDensity,
                    LocalLayoutDirection provides if (large.value) LayoutDirection.Rtl else LocalLayoutDirection.current,
                ) {
                    if (mounted.value) {
                        KladdeTheme(darkTheme = true) {
                            PersonDetailScreen(
                                personId,
                                people,
                                media,
                                null,
                                {},
                                {},
                                {},
                                { opened = it },
                                onAddPost = {},
                                privateNotes = notes,
                                onClose = {},
                            )
                        }
                    }
                }
            }

            fun footerOutsideHistory(
                resources: Context,
                addLabel: String,
            ) {
                val history = compose.onNodeWithTag("person-profile-list").fetchSemanticsNode().boundsInRoot
                val add =
                    compose
                        .onNodeWithContentDescription(addLabel)
                        .assertIsDisplayed()
                        .assertHeightIsAtLeast(48.dp)
                        .fetchSemanticsNode()
                        .boundsInRoot
                val edit =
                    compose
                        .onNodeWithContentDescription(resources.getString(R.string.people_edit_title))
                        .assertIsDisplayed()
                        .assertHeightIsAtLeast(48.dp)
                        .fetchSemanticsNode()
                        .boundsInRoot
                assertTrue(
                    "The journal viewport must end before the Write/Add and Edit rail",
                    history.bottom <= minOf(add.top, edit.top),
                )
            }

            fun scroll(index: Int) = compose.onNodeWithTag("person-profile-list").performScrollToIndex(index)

            fun waitFor(text: String) =
                compose.waitUntil(5_000) {
                    compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
                }

            fun tab(label: Int) {
                scroll(2)
                compose.onNodeWithText(context.getString(label)).performClick()
            }
            waitFor("Iris")
            scroll(3)
            waitFor(rows.first().body)
            footerOutsideHistory(context, context.getString(R.string.people_new_post, "iris"))
            val edited = rows.first().copy(body = "@iris Updated visible body")
            runBlocking { db.entryDao().update(edited) }
            waitFor(edited.body)
            assertTrue(bodyReads.get() > 0)
            assertTrue(largestBodyBatch.get() in 1..32)

            tab(R.string.people_tab_notes)
            footerOutsideHistory(context, context.getString(R.string.private_notes_new))
            scroll(0)
            waitFor("Iris")
            compose.waitForIdle()
            val beforeNotesReads = historyReads.get() to bodyReads.get()
            val notePhaseBody = edited.copy(body = "@iris Updated while Notes was open")
            runBlocking {
                db.withTransaction {
                    db.entryDao().update(notePhaseBody)
                    val iris = checkNotNull(people.getPerson(personId))
                    db.peopleDao().updatePerson(iris.copy(displayName = "Iris while on Notes"))
                }
            }
            waitFor("Iris while on Notes") // Header observed the same commit while the Entries tab was inactive.
            compose.waitForIdle()
            assertEquals(beforeNotesReads, historyReads.get() to bodyReads.get())

            tab(R.string.people_tab_entries)
            scroll(3)
            waitFor(notePhaseBody.body)
            scroll(3 + rows.lastIndex)
            val last = compose.onNodeWithText(rows.last().body)

            fun awaitVisibleHistory() {
                compose.waitUntil(5_000) {
                    compose
                        .onAllNodes(hasText("@iris Synthetic entry", substring = true))
                        .fetchSemanticsNodes()
                        .any { it.boundsInRoot.height > 0f }
                }
            }
            awaitVisibleHistory()
            // Loading long bodies after the initial lazy jump can shift the last item below
            // the viewport. Continue with ordinary scroll gestures, not another index jump.
            repeat(10) {
                if (!last.isDisplayed()) {
                    compose.onNodeWithTag("person-profile-list").performTouchInput { swipeUp(durationMillis = 500) }
                    awaitVisibleHistory()
                    compose.waitForIdle()
                }
            }
            last.assertIsDisplayed().performTouchInput { click() }
            compose.runOnIdle { assertEquals(rows.last().id, opened) }
            assertTrue(largestBodyBatch.get() in 1..32)
            compose.runOnIdle { large.value = true }
            compose.waitForIdle()
            footerOutsideHistory(german, german.getString(R.string.people_new_post, "iris"))
            capture(context, "06-dense-history-de-200-rtl.png")
            scroll(1)
            compose
                .onNodeWithText(german.getString(R.string.people_activity_dates))
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            compose
                .onNodeWithText(german.getString(R.string.people_show_activity_grid))
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            scroll(2)
            compose.onNodeWithText(german.getString(R.string.people_tab_notes)).performClick()
            footerOutsideHistory(german, german.getString(R.string.private_notes_new))
        } finally {
            compose.runOnIdle { mounted.value = false }
            compose.waitForIdle()
            vault.close()
            db.close()
            key.fill(0)
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
        }
    }

    @Test fun activityGridIsOptionalAndSelectingADateFiltersWithoutEditingJournal() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val vault = VaultSession(generation, key)
        val mounted = mutableStateOf(true)
        try {
            val people = PeopleRepository(db)
            val notes = NotesRepository(db, db.noteQueries(), vault)
            val media = runBlocking { MediaRepository.openForSession(context, db, vault) }
            val personId = runBlocking { (people.create("iris", "Iris") as PersonWriteResult.Saved).personId }
            val today = LocalDate.now()
            val rows =
                listOf(today, today.minusDays(1)).mapIndexed { index, day ->
                    val time = day.atTime(8, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
                    EntryEntity(
                        "activity-$index",
                        "@iris Activity fixture $index",
                        time,
                        "UTC",
                        0,
                        day.toString(),
                        480,
                        createdMs = time,
                        updatedMs = time,
                    )
                }
            runBlocking {
                db.withTransaction {
                    for (row in rows) {
                        db.entryDao().insert(row)
                        db.peopleDao().insertMentions(listOf(MentionEntity(row.id, 0, 5, personId)))
                    }
                }
            }
            val originalPerson = runBlocking { people.getPerson(personId) }
            var writes = 0
            var opened: String? = null
            compose.setContent {
                if (mounted.value) {
                    KladdeTheme {
                        PersonDetailScreen(
                            personId,
                            people,
                            media,
                            null,
                            {},
                            {},
                            {},
                            { opened = it },
                            onAddPost = { writes++ },
                            privateNotes = notes,
                            onClose = {},
                        )
                    }
                }
            }
            val dayLabel =
                today.format(
                    DateTimeFormatter
                        .ofLocalizedDate(FormatStyle.FULL)
                        .withLocale(context.resources.configuration.locales[0] ?: Locale.ROOT),
                )
            val cellLabel =
                context.getString(
                    R.string.people_activity_day_description,
                    dayLabel,
                    context.resources.getQuantityString(R.plurals.people_entry_count, 1, 1),
                )

            fun label(res: Int) = context.getString(res)

            fun button(res: Int) = compose.onNodeWithText(label(res))

            fun scroll(index: Int) = compose.onNodeWithTag("person-profile-list").performScrollToIndex(index)
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Iris")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitUntil(5_000) { compose.onNodeWithText(rows.first().body).isDisplayed() }
            capture(context, "01-compact-first-fold.png")
            scroll(1)
            button(R.string.people_activity_dates).assertIsDisplayed().assertIsNotSelected()
            button(R.string.people_show_activity_grid).assertIsDisplayed().assertIsNotSelected()
            compose.onNodeWithContentDescription(cellLabel).assertDoesNotExist()
            button(R.string.people_show_activity_grid).performClick()
            button(R.string.people_hide_activity_grid).assertIsDisplayed().assertIsSelected()
            compose.onNodeWithContentDescription(cellLabel).assertIsDisplayed()
            capture(context, "02-expanded-grid.png")
            button(R.string.people_activity_dates).performClick()
            button(R.string.people_hide_activity_dates).assertIsDisplayed().assertIsSelected()
            compose.onNodeWithContentDescription(cellLabel).assertDoesNotExist()
            capture(context, "03-activity-dates.png")
            compose.onNodeWithText(dayLabel).assertIsDisplayed().performClick()
            val selected = context.getString(R.string.people_filtered_day, dayLabel)
            scroll(1)
            compose.onNodeWithText(selected).assertIsDisplayed()
            button(R.string.people_activity_dates).assertIsNotSelected()
            button(R.string.people_show_activity_grid).assertIsNotSelected()
            scroll(3)
            compose.waitUntil(5_000) {
                compose.onNodeWithText(rows.first().body).isDisplayed()
            }
            compose.onNodeWithText(rows.last().body).assertDoesNotExist()
            capture(context, "04-filtered-history.png")
            compose.onNodeWithText(rows.first().body).performClick()
            compose.runOnIdle { assertEquals(rows.first().id, opened) }
            scroll(1)
            compose.onNodeWithText(selected).performClick()
            scroll(4)
            compose.waitUntil(5_000) { compose.onNodeWithText(rows.last().body).isDisplayed() }
            capture(context, "05-restored-history.png")
            compose.onNodeWithText(rows.last().body).performClick()
            compose.runOnIdle {
                assertEquals(rows.last().id, opened)
                assertEquals(0, writes)
            }
            runBlocking {
                assertEquals(originalPerson, people.getPerson(personId))
                assertEquals(2, db.entryDao().countAll())
                assertEquals(rows.map { it.id }, people.observeHistory(personId, null).first().map { it.id })
                val bodies = people.observeHistoryBodies(personId, null, rows.map { it.id }).first()
                assertEquals(rows.associate { it.id to it.body }, bodies)
            }
        } finally {
            compose.runOnIdle { mounted.value = false }
            compose.waitForIdle()
            vault.close()
            db.close()
            key.fill(0)
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
        }
    }
}
