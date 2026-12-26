package com.kladde.app.people

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.MentionEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

class PeopleRecallNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun directoryQueryAndPersonDaySurviveChildBackAndResetOnDirectoryClose() {
        VoiceMediaDeviceTest.Fixture().use { fixture ->
            val db = runBlocking { fixture.open(VaultOpenMode.CREATE) }
            val people = PeopleRepository(db)
            val today = LocalDate.now()
            val yesterday = today.minusDays(1)
            val irisName = "Iris Sample"
            val otherName = "Rook Sample"
            val (irisId, rookId, wantedId) =
                runBlocking {
                    val iris = (people.create("iris", irisName) as PersonWriteResult.Saved).personId
                    val rook = (people.create("rook", otherName) as PersonWriteResult.Saved).personId
                    val wanted = UUID.randomUUID().toString()
                    for ((day, id, body) in listOf(
                        Triple(today, UUID.randomUUID().toString(), "@iris Today synthetic fixture"),
                        Triple(yesterday, wanted, "@iris Yesterday synthetic fixture"),
                    )) {
                        val time = day.atTime(8, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
                        db.entryDao().insert(
                            EntryEntity(
                                id,
                                body,
                                time,
                                "UTC",
                                0,
                                day.toString(),
                                480,
                                createdMs = time,
                                updatedMs = time,
                            ),
                        )
                        db.peopleDao().insertMentions(listOf(MentionEntity(id, 0, 5, iris)))
                    }
                    Triple(iris, rook, wanted)
                }
            val nav =
                KladdeNavigationState().apply {
                    setPrivateVisible(true)
                    navigate(KladdeRoute.PeopleDirectory)
                }
            val mounted = mutableStateOf(true)
            var observedPosition: PeopleNavigationState? = null
            try {
                compose.setContent {
                    if (mounted.value) {
                        KladdeTheme(reducedMotion = true) {
                            val position = checkNotNull(rememberPeopleNavigation(fixture.session))
                            SideEffect { observedPosition = position }
                            val visible by nav.visible.collectAsState()
                            BackHandler(enabled = visible.canGoBack, onBack = nav::back)
                            when (val route = visible.route) {
                                KladdeRoute.PeopleDirectory -> {
                                    PeopleDirectoryScreen(
                                        people,
                                        db.media,
                                        onOpenPerson = { nav.navigate(KladdeRoute.PersonDetail(it)) },
                                        onClose = {
                                            position.closeDirectory()
                                            nav.back()
                                        },
                                        position = position.directory,
                                    )
                                }

                                is KladdeRoute.PersonDetail -> {
                                    val detail = remember(route) { position.detail(route.personId) }
                                    PersonDetailScreen(
                                        route.personId,
                                        people,
                                        db.media,
                                        null,
                                        {},
                                        {},
                                        {},
                                        { nav.navigate(KladdeRoute.EntryDetail(it)) },
                                        onAddPost = {},
                                        privateNotes = db.notes,
                                        onClose = nav::back,
                                        position = detail,
                                    )
                                }

                                is KladdeRoute.EntryDetail -> {
                                    Text("Synthetic reader")
                                }

                                else -> {
                                    Text("Synthetic parent")
                                }
                            }
                        }
                    }
                }

                fun label(id: Int) = context.getString(id)

                fun await(text: String) =
                    compose.waitUntil(8_000) {
                        compose.onNodeWithText(text).isDisplayed()
                    }

                fun scroll(index: Int) = compose.onNodeWithTag("person-profile-list").performScrollToIndex(index)

                fun awaitList() =
                    compose.waitUntil(8_000) {
                        runCatching { compose.onNodeWithTag("person-profile-list").assertIsDisplayed() }.isSuccess
                    }

                fun query(value: String) = compose.onNode(hasSetTextAction()).performTextInput(value)

                fun awaitDirectory(
                    expectedQuery: String,
                    visibleName: String,
                    excludedName: String? = null,
                ) {
                    val field = compose.onNode(hasSetTextAction())
                    try {
                        compose.waitUntil(8_000) {
                            nav.visible.value.route == KladdeRoute.PeopleDirectory
                        }
                        compose.runOnIdle {
                            assertEquals(
                                "Retained directory query",
                                expectedQuery,
                                checkNotNull(observedPosition).directory.query,
                            )
                        }
                        compose.waitUntil(8_000) {
                            compose.onNodeWithText(label(R.string.people_title)).isDisplayed() &&
                                field.isDisplayed() && compose.onNodeWithText(visibleName).isDisplayed()
                        }
                        field.assertIsDisplayed()
                        assertEquals(
                            "Displayed editable query",
                            expectedQuery,
                            field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text,
                        )
                        if (excludedName != null) compose.onNodeWithText(excludedName).assertDoesNotExist()
                    } catch (failure: Throwable) {
                        runCatching { captureEvidence("directory-query-check-failure.png") }
                        val actualQuery = runCatching { compose.runOnIdle { observedPosition?.directory?.query } }.getOrNull()
                        val semantics = runCatching { compose.onRoot().printToString(maxDepth = 5) }.getOrNull()
                        throw AssertionError(
                            "Directory check failed: route=${nav.visible.value.route}; " +
                                "expected query='$expectedQuery', retained query='$actualQuery'\n$semantics",
                            failure,
                        )
                    }
                }

                fun openPerson(
                    name: String,
                    handle: String,
                    count: Int,
                ) {
                    val countLabel = context.resources.getQuantityString(R.plurals.people_entry_count, count, count)
                    compose.onNodeWithContentDescription("$name, @$handle, $countLabel").performClick()
                }

                fun back() {
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    compose.waitForIdle()
                }

                awaitDirectory("", irisName)
                query("iris")
                awaitDirectory("iris", irisName, excludedName = otherName)
                openPerson(irisName, "iris", 2)
                compose.waitUntil(8_000) { nav.visible.value.route == KladdeRoute.PersonDetail(irisId) }
                await("@iris Today synthetic fixture")
                scroll(1)
                compose.onNodeWithText(label(R.string.people_activity_dates)).performClick()
                val dayText =
                    yesterday.format(
                        DateTimeFormatter
                            .ofLocalizedDate(FormatStyle.FULL)
                            .withLocale(context.resources.configuration.locales[0]),
                    )
                compose.onNodeWithText(dayText).performClick()
                val selected = context.getString(R.string.people_filtered_day, dayText)
                scroll(1)
                compose.onNodeWithText(selected).assertIsDisplayed()
                scroll(3)
                await("@iris Yesterday synthetic fixture")
                compose.onNodeWithText("@iris Today synthetic fixture").assertDoesNotExist()
                compose.onNodeWithText("@iris Yesterday synthetic fixture").performClick()
                await("Synthetic reader")
                compose.runOnIdle { assertEquals(KladdeRoute.EntryDetail(wantedId), nav.visible.value.route) }
                back()
                awaitList()
                scroll(1)
                compose.onNodeWithText(selected).assertIsDisplayed()
                captureEvidence("selected-day-back.png")
                scroll(3)
                await("@iris Yesterday synthetic fixture")
                compose.onNodeWithText("@iris Today synthetic fixture").assertDoesNotExist()

                scroll(2)
                compose.onNodeWithText(label(R.string.people_tab_notes)).performClick()
                compose.onNodeWithText(label(R.string.people_tab_notes)).assertIsSelected()
                compose.runOnIdle { nav.navigate(KladdeRoute.EntryDetail(wantedId)) }
                await("Synthetic reader")
                back()
                awaitList()
                scroll(2)
                compose.onNodeWithText(label(R.string.people_tab_notes)).assertIsSelected()

                back()
                compose.runOnIdle { assertEquals(KladdeRoute.PersonDetail(irisId), nav.visible.value.route) }
                awaitList()
                scroll(1)
                compose.onNodeWithText(selected).assertIsDisplayed()
                scroll(2)
                compose.onNodeWithText(label(R.string.people_tab_entries)).assertIsSelected()
                scroll(3)
                await("@iris Yesterday synthetic fixture")
                compose.onNodeWithText("@iris Today synthetic fixture").assertDoesNotExist()

                back()
                awaitDirectory("iris", irisName, excludedName = otherName)
                captureEvidence("directory-query-back.png")
                compose.onNodeWithText(label(R.string.action_clear)).performClick()
                await(otherName)
                openPerson(otherName, "rook", 0)
                await(otherName)
                compose.runOnIdle { assertEquals(KladdeRoute.PersonDetail(rookId), nav.visible.value.route) }
                awaitList()
                scroll(2)
                compose.onNodeWithText(label(R.string.people_tab_entries)).assertIsSelected()
                compose.onNodeWithText(selected).assertDoesNotExist()

                back()
                await(irisName)
                query("iris")
                compose.onNodeWithContentDescription(label(R.string.action_close)).performClick()
                await("Synthetic parent")
                compose.runOnIdle { nav.navigate(KladdeRoute.PeopleDirectory) }
                awaitDirectory("", otherName)

                query("iris")
                back()
                if (nav.visible.value.route == KladdeRoute.PeopleDirectory) back()
                await("Synthetic parent")
                compose.runOnIdle { nav.navigate(KladdeRoute.PeopleDirectory) }
                awaitDirectory("", otherName)
            } finally {
                compose.runOnIdle { mounted.value = false }
                compose.waitForIdle()
            }
        }
    }

    private fun captureEvidence(name: String) {
        if (InstrumentationRegistry.getArguments().getString("kladdePeopleRecallEvidence") != "disposable") return
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        check(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
        check(target.packageName == "com.kladde.app.debug")
        val dir = File(target.filesDir, "people-recall-evidence")
        check(dir.isDirectory || dir.mkdirs())
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        try {
            File(dir, name).outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
    }

    @Test
    fun vaultRemovalClearsQueryAndPersonStateWithoutTransferringItToNewVault() {
        val first = VaultSession(UUID.randomUUID().toString(), ByteArray(32))
        val second = VaultSession(UUID.randomUUID().toString(), ByteArray(32))
        val visible = mutableStateOf<VaultSession?>(first)
        val covered = mutableStateOf(false)
        var observed: PeopleNavigationState? = null
        lateinit var oldState: PeopleNavigationState
        lateinit var oldPosition: PersonDetailPosition
        try {
            compose.setContent {
                val state = rememberPeopleNavigation(visible.value)
                SideEffect { observed = state }
                Text(
                    when {
                        state == null -> "Locked fixture"
                        covered.value -> "Covered fixture"
                        else -> "Open fixture"
                    },
                )
            }
            compose.runOnIdle {
                oldState = checkNotNull(observed)
                oldState.directory.updateQuery("synthetic private query")
                oldPosition = oldState.detail("person-one")
                oldPosition.selectedDay = LocalDate.of(2025, 6, 10)
                oldPosition.tab = PersonDetailTab.NOTES
                assertNull(oldState.detail("person-two").selectedDay)
                covered.value = true
            }
            compose.onNodeWithText("Covered fixture").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(oldState, observed)
                assertEquals("synthetic private query", oldState.directory.query)
                assertEquals(PersonDetailTab.NOTES, oldPosition.tab)
                covered.value = false
                visible.value = null
            }
            compose.onNodeWithText("Locked fixture").assertIsDisplayed()
            first.close()
            compose.runOnIdle {
                assertEquals("", oldState.directory.query)
                assertNull(oldPosition.selectedDay)
                assertEquals(PersonDetailTab.ENTRIES, oldPosition.tab)
                visible.value = second
            }
            compose.onNodeWithText("Open fixture").assertIsDisplayed()
            compose.runOnIdle {
                val fresh = checkNotNull(observed)
                assertNotSame(oldState, fresh)
                assertEquals("", fresh.directory.query)
                assertNull(fresh.detail("person-one").selectedDay)
                assertEquals(PersonDetailTab.ENTRIES, fresh.detail("person-one").tab)
                visible.value = null
            }
            compose.waitForIdle()
        } finally {
            first.close()
            second.close()
        }
    }
}
