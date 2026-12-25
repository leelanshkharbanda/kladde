package com.kladde.app.widget

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.ComposerDraftStore
import com.kladde.app.composer.ComposerLaunch
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.JournalDraft
import com.kladde.app.entries.TextSelection
import com.kladde.app.settings.PortablePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class QuickCaptureComposerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun quickCaptureFocusesTheExistingOlderDraftWithoutReplacingIt() {
        val body = "Draft from the last train"
        val moment = EntryMoment.fromInstant(Instant.parse("2024-10-21T18:30:00Z"), ZoneOffset.UTC)
        val draft =
            JournalDraft(
                DraftStamp(DraftId("26f62dfc-d491-4b96-bcfd-3a7456a3658f"), 4, emptyList()),
                DraftPayload(moment, body = body, selection = TextSelection(4, 2)),
            )
        val store =
            object : ComposerDraftStore {
                override suspend fun recover() = draft

                override suspend fun begin(moment: EntryMoment) = error("Opened a duplicate draft")

                override suspend fun write(
                    id: DraftId,
                    revision: Int,
                    payload: DraftPayload,
                ) = error("Changed the saved draft")

                override suspend fun discard(id: DraftId) = error("Discarded the saved draft")

                override suspend fun orderAttachments(
                    stamp: DraftStamp,
                    orderedIds: List<String>,
                ) = error("Reordered media")

                override suspend fun publish(stamp: DraftStamp) = error("Published from the launcher")
            }
        lateinit var controller: ComposerController
        compose.setContent {
            val scope = rememberCoroutineScope()
            val writer = remember { ComposerController(store, scope) }
            controller = writer
            KladdeTheme(reducedMotion = true) {
                ComposerBar(
                    writer,
                    PortablePreferences(),
                    collapse = false,
                    availableHeight = 640.dp,
                    launch = ComposerLaunch.Quick,
                )
            }
        }
        compose.onNode(hasSetTextAction()).assertIsFocused()
        compose.runOnIdle {
            val state = controller.state.value
            assertEquals(draft.payload, state.payload)
            assertNull(state.panel)
            assertNull(state.posted)
        }
    }
}
