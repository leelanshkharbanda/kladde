package com.kladde.app.people

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.design.KladdeTheme
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

class PeopleDirectoryLoadingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun existingPeopleNeverAppearAsAnEmptyDirectoryBeforeTheFirstRead() = verify(seedPerson = true)

    @Test fun actualEmptyDirectoryOffersAddOnlyAfterTheFirstRead() = verify(seedPerson = false)

    private fun verify(seedPerson: Boolean): Unit =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val empty = context.getString(R.string.people_empty_title)
            val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val people = PeopleRepository(db)
                if (seedPerson) check(people.create("anna-sample", "Anna Sample") is PersonWriteResult.Saved)
                val gate = CompletableDeferred<Unit>()
                val delayedFirstRead = people.observeDirectory().onStart { gate.await() }
                val showing = mutableStateOf(true)
                compose.setContent {
                    if (showing.value) {
                        KladdeTheme(reducedMotion = true) {
                            PeopleDirectoryContent(delayedFirstRead, db.media, {}, {}, {})
                        }
                    }
                }
                try {
                    compose.onNode(progress).assertIsDisplayed()
                    compose.onNodeWithText(empty).assertDoesNotExist()
                    compose.onNodeWithText("Anna Sample").assertDoesNotExist()
                    gate.complete(Unit)
                    val expected = if (seedPerson) "Anna Sample" else empty
                    compose.waitUntil(8_000) { compose.onAllNodesWithText(expected).fetchSemanticsNodes().size == 1 }
                    compose.onNodeWithText(expected).assertIsDisplayed()
                    compose.onNode(progress).assertDoesNotExist()
                    if (seedPerson) {
                        compose.onNodeWithText(empty).assertDoesNotExist()
                    } else {
                        compose.onNodeWithText(context.getString(R.string.people_add)).assertIsDisplayed()
                    }
                } finally {
                    compose.runOnIdle { showing.value = false }
                    compose.waitForIdle()
                }
            }
        }
}
