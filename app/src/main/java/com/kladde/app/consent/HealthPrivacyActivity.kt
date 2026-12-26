package com.kladde.app.consent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.kladde.app.R
import com.kladde.app.design.KladdeScreenContainer
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.SheetHeader

class HealthPrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            KladdeTheme {
                val title = stringResource(R.string.source_health_privacy_title)
                KladdeScreenContainer(title = title) {
                    Column(Modifier.fillMaxSize().background(KladdeTheme.colors.canvas).safeDrawingPadding()) {
                        SheetHeader(title, ::finish)
                        HealthPrivacyText()
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthPrivacyText() {
    BasicText(
        stringResource(R.string.source_health_privacy),
        Modifier.verticalScroll(rememberScrollState()).padding(KladdeSpacing.screenGutter),
        style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.mainText),
    )
}
