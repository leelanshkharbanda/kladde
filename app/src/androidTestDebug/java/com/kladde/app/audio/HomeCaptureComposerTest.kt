package com.kladde.app.audio

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.vault.VaultOpenMode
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

@RunWith(AndroidJUnit4::class)
class HomeCaptureComposerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun saveEvidence(name: String) {
        if (InstrumentationRegistry.getArguments().getString("kladdeCaptureEvidence") != "true" ||
            !Build.PRODUCT.startsWith("sdk_") || Build.VERSION.SDK_INT != 37
        ) {
            return
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        context.openFileOutput(name, Context.MODE_PRIVATE).use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun compactHomeRecordsOnlyOnExplicitTapAndResumesAMediaOnlyDraft() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceMediaDeviceTest.Fixture().use { fixture ->
            val database = runBlocking { fixture.open(VaultOpenMode.CREATE) }
            val entries = EntriesRepository(database)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val controller = ComposerController(VaultComposerDrafts(entries), scope)
            val notes = VaultVoiceNotes(database.media, fixture.session)
            val visible = mutableStateOf(true)
            val notice = mutableStateOf<Int?>(null)
            var allowed = false
            VoiceCapture(context, fixture.session, notes) { _, activate ->
                val recording = TestRecording(syntheticVoiceTone(760, 440.0))
                check(activate(recording) {})
                recording
            }.use { capture ->
                try {
                    compose.runOnUiThread {
                        compose.activity.enableEdgeToEdge()
                        compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    }
                    compose.setContent {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                            KladdeTheme(darkTheme = true, reducedMotion = true) {
                                if (visible.value) {
                                    ComposerBar(
                                        controller,
                                        PortablePreferences(),
                                        collapse = true,
                                        availableHeight = 560.dp,
                                        homeCapture = true,
                                        media = database.media,
                                        voiceNotes = notes,
                                        voice =
                                            VoiceComposerControls(
                                                capture,
                                                start = {
                                                    if (!allowed) {
                                                        notice.value = R.string.voice_microphone_denied
                                                    } else {
                                                        notice.value = null
                                                        controller.prepareVoice(capture::start)
                                                    }
                                                },
                                                notice = notice.value,
                                            ),
                                    )
                                }
                            }
                        }
                    }
                    compose.waitUntil(8_000) { controller.state.value.editable }
                    val write = compose.onNodeWithText(context.getString(R.string.feed_write))
                    write.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                    val mic = compose.onNodeWithContentDescription(context.getString(R.string.capture_record_voice))
                    mic.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                    compose.onNodeWithContentDescription(context.getString(R.string.composer_voice)).assertDoesNotExist()
                    saveEvidence("capture-compact-write.png")

                    mic.performClick()
                    compose.onNodeWithText(context.getString(R.string.voice_microphone_denied)).assertIsDisplayed()
                    compose.runOnIdle {
                        allowed = true
                        notice.value = R.string.voice_microphone_ready
                    }
                    compose.onNodeWithText(context.getString(R.string.voice_microphone_ready)).assertIsDisplayed()
                    assertEquals(VoiceCaptureView(), capture.state.value)
                    compose.onNode(hasSetTextAction()).assertDoesNotExist()

                    fun record() {
                        mic.performClick()
                        val stop = context.getString(R.string.voice_stop)
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(stop).fetchSemanticsNodes().isNotEmpty()
                        }
                        mic.assertDoesNotExist()
                        compose.onNode(hasSetTextAction()).assertIsNotFocused()
                        compose.onNodeWithText(stop).performScrollTo().performClick()
                    }

                    record()
                    compose.onNodeWithText(context.getString(android.R.string.cancel)).performScrollTo().performClick()
                    mic.assertIsDisplayed()
                    assertEquals(
                        emptyList<String>(),
                        runBlocking {
                            entries
                                .recover(DraftSlot.New)
                                ?.stamp
                                ?.mediaIds
                                .orEmpty()
                        },
                    )

                    record()
                    compose.onNodeWithText(context.getString(R.string.voice_keep)).performScrollTo().performClick()
                    compose.waitUntil(8_000) { controller.state.value.mediaIds.size == 1 }
                    write.assertDoesNotExist()
                    val retained = runBlocking { checkNotNull(entries.recover(DraftSlot.New)) }
                    val mediaId = retained.stamp.mediaIds.single()
                    assertEquals("", retained.payload.body)
                    val resume = compose.onNodeWithText(context.getString(R.string.composer_resume))
                    resume.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                    mic.assertIsDisplayed()
                    saveEvidence("capture-compact-resume.png")
                    resume.performTouchInput { click(center) }
                    val field = compose.onNode(hasSetTextAction())
                    compose.waitUntil(8_000) {
                        runCatching { field.assertIsDisplayed().assertIsFocused() }.isSuccess
                    }
                    field.assertIsDisplayed().assertIsFocused()
                    saveEvidence("capture-resume-focused.png")
                    val body = "A synthetic voice note with a written follow-up."
                    field.performTextInput(body)
                    compose.waitUntil(8_000) {
                        controller.state.value.payload
                            ?.body == body
                    }
                    compose
                        .onNodeWithContentDescription(context.getString(R.string.composer_save))
                        .performScrollTo()
                        .assertIsDisplayed()
                        .assertIsEnabled()
                        .performClick()
                    compose.waitUntil(8_000) { runBlocking { entries.readPage(2).size == 1 } }
                    runBlocking {
                        val saved = entries.readPage(2).single()
                        assertEquals(body, saved.body)
                        assertEquals(listOf(mediaId), database.mediaDao().getEntryMedia(saved.id).map { it.mediaId })
                        assertEquals(mapOf(mediaId to 760L), database.media.voiceDurations(listOf(mediaId)))
                        assertNull(entries.recover(DraftSlot.New))
                    }
                } finally {
                    compose.runOnIdle { visible.value = false }
                    compose.waitForIdle()
                    scope.cancel()
                }
            }
        }
    }

    private class TestRecording(
        private var take: VoiceTake?,
    ) : VoiceRecording {
        @Synchronized override fun read() = if (take != null) VoiceRecording.Read.IDLE else VoiceRecording.Read.ENDED

        @Synchronized override fun durationMs() = take?.durationMs ?: 0

        @Synchronized override fun finish(keep: Boolean): VoiceTake? {
            val result = take.also { take = null }
            if (keep) return result
            result?.close()
            return null
        }
    }
}
