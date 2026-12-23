package com.kladde.app.widget

import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.compose
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class WidgetRenderTest {
    @Test fun hostRendersOnlyGenericLabelsAtTwoWidgetSizes() =
        runBlocking {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val app = instrumentation.targetContext
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply { fontScale = 1f })
            val component = ComponentName(app, RecentEntriesWidgetReceiver::class.java)
            val provider = AppWidgetManager.getInstance(app).installedProviders.single { it.provider == component }
            val widget = RecentEntriesWidget()
            val compact = withTimeout(12_000) { widget.compose(context, size = DpSize(184.dp, 136.dp)) }
            val wide = withTimeout(12_000) { widget.compose(context, size = DpSize(264.dp, 150.dp)) }

            instrumentation.runOnMainSync {
                val host = AppWidgetHostView(context)
                host.setAppWidget(0, provider)
                host.setPadding(0, 0, 0, 0)
                val title = app.getString(R.string.widget_recent_title)
                val create = app.getString(R.string.shortcut_new_entry_short)
                val first = app.getString(R.string.widget_protected_slot, 1)
                val second = app.getString(R.string.widget_protected_slot, 2)

                host.layoutDp(184, 136)
                host.updateAppWidget(compact)
                host.layoutDp(184, 136)
                assertEquals(listOf(title, first, create), host.labels())
                assertTrue(
                    host.children().filterIsInstance<TextView>().any {
                        it.text.toString() == create && it.height > 0 && it.width > 0
                    },
                )

                host.layoutDp(264, 150)
                host.updateAppWidget(wide)
                host.layoutDp(264, 150)
                assertEquals(listOf(title, first, second, create), host.labels())
            }
        }

    private fun AppWidgetHostView.layoutDp(
        width: Int,
        height: Int,
    ) {
        val density = resources.displayMetrics.density
        val widthPx = (width * density).roundToInt()
        val heightPx = (height * density).roundToInt()
        measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, widthPx, heightPx)
    }

    private fun View.labels(): List<String> =
        children()
            .filterIsInstance<TextView>()
            .filter { it.visibility == View.VISIBLE }
            .map { it.text.toString() }
            .filter { it.isNotBlank() }
            .toList()

    private fun View.children(): Sequence<View> =
        sequence {
            yield(this@children)
            val group = this@children as? ViewGroup ?: return@sequence
            for (index in 0 until group.childCount) yieldAll(group.getChildAt(index).children())
        }
}
