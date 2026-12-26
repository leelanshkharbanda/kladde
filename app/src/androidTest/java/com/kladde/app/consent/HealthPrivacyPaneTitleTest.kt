package com.kladde.app.consent

import android.content.ComponentName
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HealthPrivacyPaneTitleTest {
    @get:Rule
    val compose = createAndroidComposeRule<HealthPrivacyActivity>()

    @Test
    fun healthPrivacyActivityExposesPaneTitleAndManifestLabel() {
        val expectedTitle = compose.activity.getString(R.string.source_health_privacy_title)
        compose
            .onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, expectedTitle))
            .assertIsDisplayed()

        val pm = compose.activity.packageManager
        val info =
            pm.getActivityInfo(
                ComponentName(compose.activity, HealthPrivacyActivity::class.java),
                0,
            )
        assertEquals(expectedTitle, info.loadLabel(pm).toString())
    }
}
