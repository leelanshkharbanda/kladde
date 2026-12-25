package com.kladde.app.design

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.kladde.app.R

internal enum class KladdePlush {
    Nub,
    Bop,
    Nudge,
}

@Composable
internal fun KladdePlushArt(
    character: KladdePlush,
    modifier: Modifier = Modifier,
) {
    val artwork = when (character) {
        KladdePlush.Nub -> R.drawable.plush_nub
        KladdePlush.Bop -> R.drawable.plush_bop
        KladdePlush.Nudge -> R.drawable.plush_nudge
    }
    Image(
        painter = painterResource(artwork),
        contentDescription = null,
        modifier = modifier.size(40.dp),
    )
}
