package com.kladde.app.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R

/** The calling screen stays mounted. Back, outside taps and swipe dismissal only cancel. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KladdeChooserSheet(
    title: String,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    expressivePaper: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val depth = LocalSheetDepth.current
    val fraction = LocalSheetFraction.current
    val reduced = KladdeTheme.reducedMotion
    DisposableEffect(depth, fraction, reduced) {
        // Claim live tracking at 0f before depth flips true so the backdrop rises with the sheet.
        if (!reduced) fraction?.floatValue = 0f
        depth?.value = true
        onDispose {
            fraction?.floatValue = Float.NaN
            depth?.value = false
        }
    }
    ModalBottomSheet(
        onDismissRequest = onCancel,
        modifier = modifier.semantics { paneTitle = title },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = KladdeSpacing.sheetCorner, topEnd = KladdeSpacing.sheetCorner),
        containerColor = if (expressivePaper) KladdeTheme.colors.canvas else KladdeTheme.colors.raisedPanel,
        contentColor = KladdeTheme.colors.mainText,
        dragHandle = {
            Box(
                Modifier.heightIn(min = KladdeSpacing.minTouchTarget),
                contentAlignment = Alignment.Center,
            ) { BottomSheetDefaults.DragHandle(color = KladdeTheme.colors.controlOutline) }
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .trackSheetFraction()
                .then(if (expressivePaper) Modifier.notebookDotGrid() else Modifier),
        ) {
            SheetHeader(title = title, onClose = onCancel, closeLabel = stringResource(R.string.action_cancel))
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = KladdeSpacing.screenGutter, vertical = KladdeSpacing.control),
                verticalArrangement = Arrangement.spacedBy(KladdeSpacing.rowGroup),
                content = content,
            )
        }
    }
}

/**
 * Reports the visible fraction of a Material3 ModalBottomSheet to [LocalSheetFraction].
 * Attach to the direct child of the sheet's content ColumnScope so [parentLayoutCoordinates]
 * is the sheet's own Column, whose height stays fixed across drag and threshold crossings.
 */
@Composable
internal fun Modifier.trackSheetFraction(): Modifier {
    val fraction = LocalSheetFraction.current
    val reduced = KladdeTheme.reducedMotion
    if (reduced || fraction == null) return this
    return onGloballyPositioned { coords ->
        if (!coords.isAttached) return@onGloballyPositioned
        val sheetCoords = coords.parentLayoutCoordinates?.takeIf { it.isAttached } ?: return@onGloballyPositioned
        val rootHeight =
            coords
                .findRootCoordinates()
                .size.height
                .toFloat()
        val sheetHeight = sheetCoords.size.height.toFloat()
        if (rootHeight <= 0f || sheetHeight <= 0f) return@onGloballyPositioned
        val visibleHeight = (rootHeight - sheetCoords.positionInRoot().y).coerceAtLeast(0f)
        fraction.floatValue = (visibleHeight / sheetHeight).coerceIn(0f, 1f)
    }
}

/** [onStage] changes the open picker only; only [onDone] accepts that draft. */
@Composable
fun MoodChoiceSheet(
    title: String,
    stagedMood: Int?,
    onStage: (Int?) -> Unit,
    canConfirm: Boolean,
    onDone: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    clearLabel: String? = stringResource(R.string.action_clear),
    promptActions: @Composable () -> Unit = {},
) {
    KladdeChooserSheet(title, onCancel, modifier, expressivePaper = true) {
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            MoodChoices(stagedMood, onStage)
        }
        promptActions()
        FlowRow(
            Modifier.fillMaxWidth().padding(bottom = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (clearLabel != null) {
                KladdeSecondaryButton(
                    label = clearLabel,
                    onClick = { onStage(null) },
                    enabled = stagedMood != null,
                )
            }
            KladdePrimaryButton(
                label = stringResource(R.string.action_done),
                onClick = onDone,
                enabled = canConfirm,
            )
        }
    }
}
