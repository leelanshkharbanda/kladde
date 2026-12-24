package com.kladde.app.composer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.KladdeTheme

@Composable
internal fun WritingPrompt(
    companion: WritingCompanion,
    offer: Boolean,
    question: String?,
    onTurn: () -> Unit,
    onChooseCompanion: () -> Unit,
    onHide: () -> Unit,
    field: @Composable () -> Unit,
) {
    val colors = KladdeTheme.colors
    Column {
        if (question != null) {
            val thread = if (colors.isDark) lerp(companion.thread, Color.White, .12f) else lerp(companion.thread, Color.Black, .18f)
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Row(
                Modifier.padding(horizontal = 4.dp, vertical = 3.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(thread.copy(alpha = if (colors.isDark) .10f else .055f))
                    .drawBehind {
                        val x = if (rtl) size.width - 2.dp.toPx() else 2.dp.toPx()
                        drawLine(thread, Offset(x, 11.dp.toPx()), Offset(x, size.height - 11.dp.toPx()),
                            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    question, Modifier.weight(1f).padding(start = 12.dp, top = 5.dp, bottom = 5.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    style = KladdeTheme.typography.body.copy(color = colors.mainText),
                )
                val hide = stringResource(R.string.tuck_hide)
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClick = onHide)
                        .semantics { contentDescription = hide },
                    contentAlignment = Alignment.Center,
                ) { DesignGlyph(DesignIcon.Close, 15.dp, colors.secondaryText) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { field() }
            if (offer) CompanionButton(companion, question != null, onTurn, onChooseCompanion)
        }
    }
}

@Composable
private fun CompanionButton(companion: WritingCompanion, turned: Boolean, onTurn: () -> Unit, onChoose: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val reduced = KladdeTheme.reducedMotion
    val pressure = animateFloatAsState(
        if (pressed && !reduced) 1f else 0f,
        animationSpec = if (reduced) snap() else spring(dampingRatio = .88f, stiffness = 1250f), label = "Companion press",
    )
    val opening = animateFloatAsState(
        if (turned) 1f else 0f,
        animationSpec = if (reduced) snap() else spring(dampingRatio = .93f, stiffness = 580f), label = "Companion glance",
    )
    val ask = stringResource(R.string.tuck_ask)
    val next = stringResource(R.string.tuck_another)
    val choose = stringResource(R.string.companion_choose)
    val arrowRotation = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -90f else 90f
    val colors = KladdeTheme.colors
    val action = Modifier.clip(RoundedCornerShape(14.dp))
    fun Modifier.button(label: String, click: () -> Unit) = then(action)
        .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = click)
        .semantics { contentDescription = label }
    Row(
        Modifier.heightIn(min = 48.dp).then(if (!turned) Modifier.button(ask, onTurn) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(if (turned) 52.dp else 44.dp, 48.dp)
            .then(if (turned) Modifier.button(choose, onChoose) else Modifier), contentAlignment = Alignment.CenterStart) {
            CompanionPortrait(companion, { opening.value }, Modifier.size(40.dp).graphicsLayer {
                val p = pressure.value
                transformOrigin = TransformOrigin(.5f, .85f)
                scaleX = 1f + .065f * p
                scaleY = 1f - .12f * p
                rotationZ = -3f * p - if (companion == WritingCompanion.Tuck || reduced) 0f else 3.5f * opening.value
            })
            if (turned) Box(Modifier.align(Alignment.CenterEnd).padding(end = 1.dp).graphicsLayer { rotationZ = arrowRotation }) {
                DesignGlyph(DesignIcon.Chevron, 10.dp, colors.secondaryText)
            }
        }
        Box(Modifier.heightIn(min = 48.dp)
            .then(if (turned) Modifier.widthIn(min = 48.dp).button(next, onTurn) else Modifier)
            .padding(start = 1.dp, end = 7.dp), contentAlignment = Alignment.Center) {
            BasicText(
                stringResource(if (turned) R.string.tuck_another_button else R.string.tuck_prompt_button),
                Modifier.clearAndSetSemantics {},
                style = KladdeTheme.typography.chip.copy(color = colors.secondaryText),
            )
        }
    }
}
