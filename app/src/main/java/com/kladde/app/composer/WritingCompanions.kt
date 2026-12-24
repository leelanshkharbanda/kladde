package com.kladde.app.composer

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeChooserSheet
import com.kladde.app.design.KladdeTheme

internal enum class WritingCompanion(
    val displayName: String,
    @StringRes val angle: Int,
    val thread: Color,
    @DrawableRes val resting: Int?,
    @DrawableRes val looking: Int?,
    private val prompts: IntArray,
) {
    Pip("Pip", R.string.companion_notice, Color(0xFF408DE6), R.drawable.companion_pip, R.drawable.companion_pip_look,
        intArrayOf(0, 1, 2, 4, 7, 11)),
    Mallow("Mallow", R.string.companion_make, Color(0xFFE69B34), R.drawable.companion_mallow, R.drawable.companion_mallow_look,
        intArrayOf(3, 6, 9, 10, 13)),
    Loop("Loop", R.string.companion_recall, Color(0xFFA385DB), R.drawable.companion_loop, R.drawable.companion_loop_look,
        intArrayOf(5, 8, 10, 11, 12)),
    Tuck("Tuck", R.string.companion_mix, Color(0xFFDA7086), null, null, IntArray(14) { it });

    fun question(day: Long, after: Int? = null): Int {
        val next = if (after == null) Math.floorMod(day, prompts.size.toLong()).toInt()
        else (prompts.indexOf(after) + 1) % prompts.size
        return prompts[next]
    }
}

@Composable
internal fun CompanionPortrait(companion: WritingCompanion, looking: (() -> Float)?, modifier: Modifier) {
    val resting = companion.resting
    val glance = companion.looking
    if (resting == null || glance == null) {
        TuckMark(looking ?: { 0f }, modifier)
        return
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(modifier.graphicsLayer { scaleX = if (rtl) -1f else 1f }) {
        Image(painterResource(resting), contentDescription = null, modifier = Modifier.matchParentSize())
        if (looking != null) {
            Image(painterResource(glance), contentDescription = null,
                modifier = Modifier.matchParentSize().graphicsLayer { alpha = looking() })
        }
    }
}

@Composable
internal fun CompanionPicker(selected: WritingCompanion, onPick: (WritingCompanion) -> Unit, onCancel: () -> Unit) {
    val colors = KladdeTheme.colors
    KladdeChooserSheet(title = stringResource(R.string.companion_choose), onCancel = onCancel) {
        BasicText(stringResource(R.string.companion_session), Modifier.padding(start = 4.dp, end = 4.dp, bottom = 10.dp),
            style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText))
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            WritingCompanion.entries.forEach { character ->
                val chosen = character == selected
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                        .background(if (chosen) character.thread.copy(alpha = .12f) else Color.Transparent)
                        .selectable(selected = chosen, role = Role.RadioButton, onClick = { onPick(character) })
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CompanionPortrait(character, null, Modifier.size(78.dp))
                    Column(Modifier.weight(1f)) {
                        BasicText(character.displayName, style = KladdeTheme.typography.rowTitle.copy(color = colors.mainText))
                        BasicText(stringResource(character.angle),
                            style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText))
                    }
                    if (chosen) {
                        Box(Modifier.padding(end = 8.dp).size(10.dp).clip(RoundedCornerShape(50))
                            .background(character.thread))
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
