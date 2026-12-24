package com.kladde.app.photos

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.hypot

/** Synthetic actual production viewer: reports pixel-centroid drift before/after a two-finger native gesture. */
class PhotoFocalEvidenceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private data class Landmark(
        val x: Float,
        val y: Float,
        val count: Int,
    )

    private fun landmark(bitmap: Bitmap): Landmark {
        var totalX = 0L
        var totalY = 0L
        var count = 0
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            row.forEachIndexed { x, value ->
                if (Color.green(value) >= 210 && Color.red(value) <= 45 && Color.blue(value) <= 70) {
                    totalX += x
                    totalY += y
                    count++
                }
            }
        }
        assertTrue("Synthetic green landmark must be visible", count > 50)
        return Landmark(totalX.toFloat() / count, totalY.toFloat() / count, count)
    }

    @Test fun actualViewerOffCenterPinchReportsCentroidDrift() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
        Canvas(fixture).apply {
            drawColor(Color.rgb(24, 36, 55))
            val paint =
                Paint().apply {
                    color = Color.rgb(0, 242, 12)
                    isAntiAlias = false
                }
            drawCircle(396f, 440f, 12f, paint)
        }
        rule.setContent {
            KladdeTheme(reducedMotion = true) {
                PhotoViewerSurface(count = 1, initialIndex = 0, onClose = {}) {
                    LoadedPhoto.Ready(fixture.asImageBitmap())
                }
            }
        }
        val label = instrumentation.targetContext.getString(R.string.photo_viewer_item_label, 1, 1)
        val viewer = rule.onNodeWithContentDescription(label)
        rule.waitForIdle()
        val beforeImage = viewer.captureToImage().asAndroidBitmap()
        val before = landmark(beforeImage)
        val center = Offset(before.x, before.y)
        val radius = Offset(45f, 0f)
        assertTrue("Fixture must be off-center", kotlin.math.abs(before.x - beforeImage.width / 2f) > 30f)
        viewer.performTouchInput {
            down(0, center - radius)
            down(1, center + radius)
            updatePointerTo(0, center - radius * 1.9f)
            updatePointerTo(1, center + radius * 1.9f)
            move()
            up(1)
            up(0)
        }
        rule.waitForIdle()
        val afterImage = viewer.captureToImage().asAndroidBitmap()
        val after = landmark(afterImage)
        val drift = hypot((after.x - before.x).toDouble(), (after.y - before.y).toDouble())
        val folder = File(instrumentation.targetContext.filesDir, "interface_photo_focal_fixture").apply { mkdirs() }
        File(folder, "before.png").outputStream().use { beforeImage.compress(Bitmap.CompressFormat.PNG, 100, it) }
        File(folder, "after.png").outputStream().use { afterImage.compress(Bitmap.CompressFormat.PNG, 100, it) }
        File(folder, "measurement.txt").writeText(
            "viewport=${beforeImage.width}x${beforeImage.height}\n" +
                "finger_centroid=${before.x},${before.y}\n" +
                "initial_radius_px=45; final_radius_px=85.5\n" +
                "landmark_before=${before.x},${before.y}; area=${before.count}\n" +
                "landmark_after=${after.x},${after.y}; area=${after.count}\n" +
                "drift_px=$drift\n",
        )
        assertTrue("Meaningful actual zoom must enlarge landmark; ${before.count} → ${after.count}", after.count >= before.count * 2)
        if (InstrumentationRegistry.getArguments().getString("expectPhotoAnchor") != "false") {
            assertTrue("Off-center landmark drift $drift px exceeds 5 px", drift <= 5.0)
        }
    }
}
