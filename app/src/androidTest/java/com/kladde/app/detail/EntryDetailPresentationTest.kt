package com.kladde.app.detail

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.MediaKind
import com.kladde.app.design.KladdeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EntryDetailPresentationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun archivalPageKeepsTheLiteralBodyAndOnlyShowsLinkedAttachments() {
        val body = "A rain-soaked walk home. #unresolved"
        val savedAt = 1796922600000L
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture =
            DetailEntry(
                entry =
                    EntryEntity(
                        id = "synthetic-entry",
                        body = body,
                        occurredMs = savedAt,
                        zoneId = "Europe/Berlin",
                        offsetSec = 3600,
                        localDay = "2026-12-10",
                        minute = 1090,
                        mood = 4,
                        createdMs = savedAt,
                        updatedMs = savedAt,
                    ),
                placeLabel = "Old town",
                attachments = listOf(DetailAttachment("synthetic-image", MediaKind.IMAGE.code)),
            )
        compose.setContent {
            KladdeTheme(darkTheme = true, reducedMotion = true) {
                EntryDetailContent(fixture, use24Hours = true)
            }
        }

        compose.onNodeWithText(body).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.mood_good)).assertIsDisplayed()
        compose.onNodeWithText("Old town", substring = true).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.detail_photo_slot, 1)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.detail_photo_slot, 2)).assertDoesNotExist()
    }
}
