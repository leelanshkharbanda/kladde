package com.kladde.app.links

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextStyle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class LinkPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun confirmedOfflineLinkHandsExactUriToAndroidWithoutPreviewConsent() {
        val outbound = mutableListOf<Intent>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val blocker =
            object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                    if (intent.action != Intent.ACTION_VIEW) return null
                    outbound += Intent(intent)
                    return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                }
            }
        instrumentation.addMonitor(blocker)
        try {
            val frozen = "https://fixture.example.invalid/story?q=sample#section"
            val body = "Private fixture ($frozen)."
            compose.setContent {
                val context = LocalContext.current
                KladdeTheme {
                    JournalEntryLinks(body, 1, TextStyle.Default, Color.Unspecified, true, previews = null) {
                        openJournalBrowser(context, it)
                    }
                }
            }
            compose.onNodeWithText(body).assertIsDisplayed()
            compose.onNodeWithText("View destination").performClick()
            compose.onNodeWithText(frozen).assertIsDisplayed()
            compose.runOnIdle { assertTrue(outbound.isEmpty()) }
            compose.onNodeWithText("Cancel").performClick()
            compose.runOnIdle { assertTrue(outbound.isEmpty()) }
            compose.onNodeWithText("View destination").performClick()
            compose.onNodeWithText("Open in browser").performClick()
            compose.runOnIdle {
                val request = outbound.single()
                assertEquals(Intent.ACTION_VIEW, request.action)
                assertEquals(frozen, request.dataString)
                assertEquals(setOf(Intent.CATEGORY_BROWSABLE), request.categories)
                assertNull(request.component)
                assertNull(request.extras)
            }
            compose.onNodeWithText(body).assertIsDisplayed()
        } finally {
            instrumentation.removeMonitor(blocker)
        }
    }

    @Test
    fun disablingThePreviewSourceRemovesShownCardWithoutDisablingTheOriginalLink() {
        val source = JournalSource.LINK_PREVIEWS
        val gate =
            runBlocking {
                SourceConsentGate.open(
                    object : SourceConsentStore {
                        override suspend fun enabled() = setOf(source)

                        override suspend fun write(
                            source: JournalSource,
                            enabled: Boolean,
                        ) = Unit
                    },
                ) { SourceAccess.READY }
            }
        gate.setForeground(true)
        val endpoint = "https://fixture.example.invalid/story"
        val title = "Displayed synthetic preview"
        val sent = AtomicInteger()
        val fixture =
            PreviewTransport { url, _, _ ->
                assertEquals(endpoint, url.toString())
                sent.incrementAndGet()
                PreviewResponse(200, mime = "text/html", bytes = "<title>$title</title>".encodeToByteArray())
            }
        val session = LinkPreviewSession(gate, LinkPreviewClient(fixture, decodeImage = { null }))
        try {
            compose.setContent {
                KladdeTheme {
                    JournalEntryLinks("Only synthetic: $endpoint", 1, TextStyle.Default, Color.Unspecified, true, session) {
                        error("This case must not dispatch an external intent")
                    }
                }
            }
            compose.onNodeWithText("Fetch preview").assertIsDisplayed()
            assertEquals(0, sent.get())
            compose.onNodeWithText("Fetch preview").performClick()
            assertEquals(0, sent.get())
            compose.onNode(hasText("Fetch preview") and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(title).assertIsDisplayed()
            assertEquals(1, sent.get())

            runBlocking { assertTrue(gate.setEnabled(source, false)) }
            compose.onNodeWithText(title).assertDoesNotExist()
            compose.onNodeWithText("Fetch preview").assertDoesNotExist()
            compose.onNodeWithText("View destination").performClick()
            compose.onNodeWithText(endpoint).assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            assertEquals(1, sent.get())
        } finally {
            gate.close()
        }
    }
}
