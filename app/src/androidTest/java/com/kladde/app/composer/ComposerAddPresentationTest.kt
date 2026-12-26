package com.kladde.app.composer

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.EntryMoment
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComposerAddPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun groupedActionsKeepTheirCallbacksAndDiscardStillRequiresConfirmation() {
        val panel = mutableStateOf<ComposerPanel?>(ComposerPanel.Add)
        val actions = mutableListOf<String>()
        val store =
            object : ComposerDraftStore {
                override suspend fun recover() = null

                override suspend fun begin(moment: EntryMoment) = error("Unexpected draft creation")

                override suspend fun write(
                    id: DraftId,
                    revision: Int,
                    payload: DraftPayload,
                ) = error("Unexpected write")

                override suspend fun discard(id: DraftId) = error("Unexpected deletion")

                override suspend fun orderAttachments(
                    stamp: DraftStamp,
                    orderedIds: List<String>,
                ) = error("Unexpected reorder")

                override suspend fun publish(stamp: DraftStamp) = error("Unexpected publication")
            }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                KladdeTheme(reducedMotion = true) {
                    val scope = rememberCoroutineScope()
                    val controller = remember { ComposerController(store, scope) }
                    ComposerDialogs(
                        panel = panel.value,
                        unavailable = null,
                        controller = controller,
                        hasDraft = true,
                        canSave = true,
                        onClose = { panel.value = ComposerPanel.Add },
                        onResumeDraft = { error("Unexpected resume") },
                        onSaveNow = { actions += "save" },
                        onDiscard = { actions += "discard" },
                        onAskDiscard = { panel.value = ComposerPanel.Discard },
                        onLibrary = { actions += "photos" },
                        onUnsupported = { error("Unexpected unavailable action") },
                        onMention = { actions += "mention" },
                        onCamera = { actions += "camera" },
                        onOpenDateTime = { actions += "date" },
                        onOpenPlace = { actions += "place" },
                        onOpenMood = { actions += "mood" },
                        onOpenTags = { actions += "tags" },
                    )
                }
            }
        }
        for (title in listOf("Attachments", "Entry details", "Draft")) {
            compose
                .onNodeWithText(title)
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        }
        for (action in listOf(
            "Take photo",
            "Choose photos",
            "Date and time",
            "Location",
            "Mood",
            "Tags",
            "Insert mention",
            "Save without prompts",
            "Discard draft",
        )) {
            compose
                .onNodeWithText(action)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }
        compose.onNodeWithText("This deletes only this unsaved draft.").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(listOf("camera", "photos", "date", "place", "mood", "tags", "mention", "save"), actions) }
    }
}
