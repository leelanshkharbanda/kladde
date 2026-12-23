package com.kladde.app.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.Button
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.kladde.app.R

internal const val WIDE_WIDGET_DP = 256

internal fun protectedSlotCount(
    widthDp: Float,
    fontScale: Float,
): Int = if (widthDp >= WIDE_WIDGET_DP && fontScale < 1.5f) 2 else 1

private val compact = DpSize(176.dp, 132.dp)
private val wide = DpSize(WIDE_WIDGET_DP.dp, 144.dp)

class RecentEntriesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = RecentEntriesWidget()
}

class RecentEntriesWidget : GlanceAppWidget() {
    override val stateDefinition = null
    override val sizeMode = SizeMode.Responsive(setOf(compact, wide))

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        provideContent { GlanceTheme { ProtectedRecentEntries() } }
    }
}

@OptIn(ExperimentalGlanceApi::class)
@Composable
private fun ProtectedRecentEntries() {
    val context = LocalContext.current
    val fontScale = context.resources.configuration.fontScale
    val enlarged = fontScale >= 1.5f
    val recent = actionStartActivity(CaptureSurface.RECENT_ENTRIES.intent(context))
    val create = actionStartActivity(CaptureSurface.NEW_ENTRY.intent(context))
    Column(
        modifier =
            GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .background(GlanceTheme.colors.widgetBackground)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!enlarged) {
            Text(
                context.getString(R.string.widget_recent_title),
                style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Medium),
                maxLines = 1,
            )
            Spacer(GlanceModifier.height(4.dp))
        }
        val slots = protectedSlotCount(LocalSize.current.width.value, fontScale)
        Row(GlanceModifier.fillMaxWidth()) {
            repeat(slots) { index ->
                if (index != 0) Spacer(GlanceModifier.width(6.dp))
                ProtectedSlot(if (enlarged) null else index + 1, recent, GlanceModifier.defaultWeight())
            }
        }
        Spacer(GlanceModifier.height(4.dp))
        Button(
            context.getString(R.string.shortcut_new_entry_short),
            onClick = create,
            modifier = GlanceModifier.fillMaxWidth().height(if (enlarged) 54.dp else 48.dp),
            maxLines = 2,
        )
    }
}

@Composable
private fun ProtectedSlot(
    slot: Int?,
    open: Action,
    modifier: GlanceModifier,
) {
    val context = LocalContext.current
    Box(
        modifier
            .height(
                if (slot ==
                    null
                ) {
                    56.dp
                } else {
                    48.dp
                },
            ).cornerRadius(12.dp)
            .background(GlanceTheme.colors.surfaceVariant)
            .clickable(open),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (slot == null) context.getString(R.string.widget_recent_title) else context.getString(R.string.widget_protected_slot, slot),
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                ),
            maxLines = 2,
        )
    }
}
