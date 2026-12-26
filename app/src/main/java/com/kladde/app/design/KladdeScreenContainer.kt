package com.kladde.app.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics

/**
 * Wraps a full-screen destination with a semantic [paneTitle] so assistive technologies
 * such as TalkBack announce navigation transitions automatically.
 */
@Composable
fun KladdeScreenContainer(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .semantics { paneTitle = title },
        content = content,
    )
}
