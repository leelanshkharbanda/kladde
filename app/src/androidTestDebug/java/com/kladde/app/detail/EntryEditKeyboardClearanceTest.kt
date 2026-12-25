package com.kladde.app.detail

import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSelection
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class EntryEditKeyboardClearanceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var previousTapUptime = 0L

    @Test fun editedLineClearsRealImeAndBackKeepsTheDraftAndCaret() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("kladdeK46Ime") == "disposable")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        check(
            instrumentation.targetContext.packageName == "com.kladde.app.debug" &&
                Build.HARDWARE == "ranchu" && Build.VERSION.SDK_INT == 37,
        )
        val prefix = (1..44).joinToString("\n") { "Synthetic journal line $it" } + "\n"
        val original = prefix + "A narrow trail cuts across the ridge"
        val tailStart = prefix.length
        val firstTap = tailStart + 4
        val insertAt = tailStart + 24
        // A far-right control keeps its stock cursor handle away from the first tail tap.
        val previousLineTap = original.lastIndexOf('\n', tailStart - 2) + 22
        val updated = original.replaceRange(insertAt, insertAt, "q")
        val caretAfter = insertAt + 1

        VoiceMediaDeviceTest.Fixture().use { fixture ->
            lateinit var entries: EntriesRepository
            lateinit var editSlot: DraftSlot.Edit
            val draft =
                runBlocking {
                    withTimeout(8_000) {
                        entries = EntriesRepository(fixture.open(VaultOpenMode.CREATE))
                        val fresh = checkNotNull(entries.begin(DraftSlot.New))
                        val published =
                            entries.publish(
                                checkNotNull(
                                    entries.autosave(
                                        fresh.stamp.id,
                                        1,
                                        fresh.payload.copy(body = original),
                                    ),
                                ).stamp,
                            ) as PublishResult.Published
                        editSlot = DraftSlot.Edit(published.entryId)
                        checkNotNull(entries.begin(editSlot))
                    }
                }

            val routeExits = AtomicInteger()
            lateinit var controller: ComposerController
            val host = compose.activity
            compose.runOnUiThread {
                // Match MainActivity and its manifest in the existing test Activity only.
                host.enableEdgeToEdge()
                host.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
            compose.setContent {
                val scope = rememberCoroutineScope()
                val editor = remember { ComposerController(VaultComposerDrafts(entries, editSlot), scope) }
                controller = editor
                KladdeTheme {
                    EntryEditScreen(
                        editSlot.entryId,
                        editor,
                        entries,
                        PortablePreferences(),
                        onClose = { routeExits.incrementAndGet() },
                        onSaved = { routeExits.incrementAndGet() },
                    )
                }
            }

            val field = compose.onNode(hasSetTextAction(), useUnmergedTree = true)
            compose.waitUntil("ordinary edit is editable", 5_000) {
                compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).fetchSemanticsNodes().size == 1
            }
            field.assertIsDisplayed()
            compose.waitUntil("the native keyboard starts hidden", 5_000) { window()?.keyboardHidden == true }
            field.performTouchInput { click(center) }
            field.assertIsFocused()
            compose.waitUntil("actual Android soft keyboard with a positive inset", 5_000) {
                window()?.keyboardShowing == true
            }

            assertTrue(
                "The fixture must span more than two editor heights",
                textLayout(field).size.height > 2 * field.fetchSemanticsNode().size.height,
            )

            field.performTouchInput { swipeUp(durationMillis = 500) }
            compose.waitForIdle()
            field.assertIsFocused()
            // Position the actual editor near the tail using its public selection action. This
            // only requests native Compose scrolling; none of the observed tap offsets is set here.
            field.performSemanticsAction(SemanticsActions.SetSelection) { select ->
                assertTrue(select(tailStart + 1, tailStart + 1, true))
            }
            awaitSelection("scroll anchor", field, controller, original, tailStart + 1)

            // Same field, adjacent visible earlier line: detect clamping every tap to the tail.
            val earlier = awaitTapPlan("earlier-line control", field, original, previousLineTap, requireIme = true)
            assertTrue(earlier.line < earlier.lastLine)
            tap("earlier-line control", earlier)
            awaitSelection("earlier-line control", field, controller, original, previousLineTap)

            val first = awaitTapPlan("first interior tail point", field, original, firstTap, requireIme = true)
            assertEquals(first.lastLine, first.line)
            assertEquals(tailStart, first.lineStart)
            assertTrue(
                "The first tail tap must be well outside the previous cursor's touch target",
                earlier.point.x - first.point.x >= first.separationPx,
            )
            tap("first tail", first)
            awaitSelection("first interior tail point", field, controller, original, firstTap)
            assertDurable(entries, editSlot, draft.stamp.id, original, firstTap)

            val second = awaitTapPlan("second interior tail point", field, original, insertAt, requireIme = true)
            assertEquals(second.lastLine, second.line)
            assertEquals(tailStart, second.lineStart)
            assertTrue(
                "The two taps must hit spatially separated interior glyph positions",
                second.point.x - first.point.x >= maxOf(2 * second.caretHeight, second.separationPx),
            )
            tap("second tail", second)
            awaitSelection("second interior tail point", field, controller, original, insertAt)
            assertDurable(entries, editSlot, draft.stamp.id, original, insertAt)

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_Q)
            awaitSelection("typed final line", field, controller, updated, caretAfter)
            val writtenLine = awaitTapPlan("typed final line", field, updated, caretAfter, requireIme = true)
            assertEquals(writtenLine.lastLine, writtenLine.line)

            pressBack()
            compose.waitUntil("Android Back dismissed the real keyboard", 5_000) { window()?.keyboardHidden == true }
            field.assertIsDisplayed()
            awaitSelection("same edit after Back", field, controller, updated, caretAfter)
            val restored = awaitTapPlan("same edit after Back", field, updated, caretAfter, requireIme = false)
            assertEquals(restored.lastLine, restored.line)
            assertEquals("Back must not dismiss the edit route or publish", 0, routeExits.get())
            compose.runOnIdle { assertNull("Back must not open a discard panel", controller.state.value.panel) }

            assertDurable(entries, editSlot, draft.stamp.id, updated, caretAfter)
            runBlocking {
                withTimeout(5_000) { assertEquals(original, entries.observeEntry(editSlot.entryId).first()?.body) }
            }

            instrumentation.sendStatus(
                2,
                Bundle().apply {
                    putString(
                        "stream",
                        "\nK46_IME_CLEARANCE imeBottomPx=${writtenLine.window.imeBottom} " +
                            "keyboardTopPx=${writtenLine.window.visibleBottom} caretBottomPx=${writtenLine.caretBottom} " +
                            "pointerWitness=twoDistinctInteriorOffsets earlierLineControl=true " +
                            "backHidden=true sameDraftAndCaret=true\n",
                    )
                },
            )
        }
    }

    private data class WindowObservation(
        val imeVisible: Boolean,
        val imeBottom: Int,
        val visibleBottom: Int,
        val metricsTop: Int,
        val metricsBottom: Int,
        val decorScreen: Offset,
        val decorWindow: Offset,
        val focused: Boolean,
    ) {
        val keyboardShowing get() = imeVisible && imeBottom > 0
        val keyboardHidden get() = !imeVisible && imeBottom == 0
    }

    private fun window(): WindowObservation? {
        val activity = compose.activity
        return compose.runOnUiThread {
            val decor = activity.window.decorView
            val insets = decor.rootWindowInsets ?: return@runOnUiThread null
            val imeVisible = insets.isVisible(WindowInsets.Type.ime())
            val imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
            val navigation = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            val bounds = activity.windowManager.currentWindowMetrics.bounds
            val screenLocation = IntArray(2).also(decor::getLocationOnScreen)
            val windowLocation = IntArray(2).also(decor::getLocationInWindow)
            WindowObservation(
                imeVisible,
                imeBottom,
                bounds.bottom - maxOf(imeBottom, navigation),
                bounds.top,
                bounds.bottom,
                Offset(screenLocation[0].toFloat(), screenLocation[1].toFloat()),
                Offset(windowLocation[0].toFloat(), windowLocation[1].toFloat()),
                decor.hasWindowFocus(),
            )
        }
    }

    private data class TapPlan(
        val point: Offset,
        val line: Int,
        val lineStart: Int,
        val lastLine: Int,
        val caretBottom: Float,
        val caretHeight: Float,
        val separationPx: Float,
        val window: WindowObservation,
    )

    private fun textLayout(field: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        field.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    private fun awaitSelection(
        phase: String,
        field: SemanticsNodeInteraction,
        controller: ComposerController,
        body: String,
        offset: Int,
    ) {
        var observed = TextRange.Zero
        var controllerMatches = false
        try {
            compose.waitUntil(phase, 5_000) {
                observed = field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
                controllerMatches = controller.state.value.payload?.let {
                    it.selection == TextSelection(offset, offset) && it.body == body
                } == true
                observed == TextRange(offset) && controllerMatches
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("$phase: expected=$offset observed=$observed controllerMatches=$controllerMatches", timeout)
        }
    }

    private fun awaitTapPlan(
        phase: String,
        field: SemanticsNodeInteraction,
        body: String,
        expectedOffset: Int,
        requireIme: Boolean,
    ): TapPlan {
        var plan: TapPlan? = null
        var geometry = "no layout"
        try {
            compose.waitUntil(phase, 5_000) {
                val window = window() ?: return@waitUntil false
                if (!window.focused || (if (requireIme) !window.keyboardShowing else !window.keyboardHidden)) {
                    geometry = "wrong native window state: $window"
                    return@waitUntil false
                }
                val layout = textLayout(field)
                if (layout.layoutInput.text.text != body) {
                    geometry = "layout text not yet updated"
                    return@waitUntil false
                }
                val node = field.fetchSemanticsNode()
                plan =
                    compose.runOnIdle {
                        val info = node.layoutInfo
                        val coordinates = info.coordinates
                        if (!info.isPlaced || !coordinates.isAttached) return@runOnIdle null
                        // ComposerBar decorates the text viewport with 8dp horizontal and 10dp
                        // vertical padding. At the requested final-line anchor, Compose's
                        // vertical TextField core should place the layout bottom at this
                        // viewport bottom. Treat that projection as a candidate, not proof.
                        // Real taps below must hit both distinct offsets and the earlier line.
                        val padX = with(info.density) { 8.dp.roundToPx().toFloat() }
                        val padY = with(info.density) { 10.dp.roundToPx().toFloat() }
                        val inner =
                            Rect(
                                coordinates.localToScreen(Offset(padX, padY)),
                                coordinates.localToScreen(Offset(coordinates.size.width - padX, coordinates.size.height - padY)),
                            )
                        val clipped = inner.intersect(node.boundsInWindow.translate(window.decorScreen - window.decorWindow))
                        val line = layout.getLineForOffset(expectedOffset)
                        val originY = inner.bottom - layout.size.height
                        val caret = layout.getCursorRect(expectedOffset)
                        val glyph = layout.getBoundingBox(expectedOffset)
                        val x = glyph.left + glyph.width * .2f
                        val y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2
                        val point = Offset(inner.left + x, originY + y)
                        val caretBottom = originY + caret.bottom
                        val caretTop = originY + caret.top
                        val lineBottom = originY + layout.getLineBottom(line)
                        val lineTop = originY + layout.getLineTop(line)
                        val usableBottom = minOf(clipped.bottom, window.visibleBottom.toFloat())
                        geometry = "inner=$inner clip=$clipped point=$point caretY=$caretTop..$caretBottom " +
                            "nativeBottom=${window.visibleBottom} line=$line"
                        if (clipped.isEmpty || !point.x.isFinite() || !point.y.isFinite() ||
                            lineTop < maxOf(clipped.top, window.metricsTop.toFloat()) || lineBottom > usableBottom ||
                            caretTop < clipped.top || caretBottom > usableBottom || caret.height <= 0f ||
                            point.y <= clipped.top + 2f || point.y >= usableBottom - 2f ||
                            point.x <= clipped.left + 2f || point.x >= clipped.right - 2f ||
                            expectedOffset <= layout.getLineStart(line) || expectedOffset >= layout.getLineEnd(line, visibleEnd = true) ||
                            layout.getOffsetForPosition(Offset(x, y)) != expectedOffset
                        ) {
                            return@runOnIdle null
                        }
                        TapPlan(
                            point,
                            line,
                            layout.getLineStart(line),
                            layout.lineCount - 1,
                            caretBottom,
                            caret.height,
                            with(info.density) { 48.dp.toPx() },
                            window,
                        )
                    }
                plan != null
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("$phase: no fully uncovered interior point; $geometry", timeout)
        }
        return checkNotNull(plan)
    }

    private fun tap(
        phase: String,
        plan: TapPlan,
    ) {
        // Separate physical taps are not a stock double-tap word-selection gesture.
        if (previousTapUptime > 0) {
            val remaining = previousTapUptime + ViewConfiguration.getDoubleTapTimeout() + 1 - SystemClock.uptimeMillis()
            if (remaining > 0) SystemClock.sleep(remaining)
        }
        val current = checkNotNull(window())
        assertTrue(
            "The app, keyboard and viewport must not change before a pointer tap",
            current.focused && current.keyboardShowing && current == plan.window,
        )
        val popupNodes = compose.onAllNodes(isPopup(), useUnmergedTree = true).fetchSemanticsNodes()
        val popupBounds =
            compose.runOnIdle {
                popupNodes.mapNotNull { popup ->
                    val coordinates = popup.layoutInfo.coordinates
                    if (!coordinates.isAttached) {
                        null
                    } else {
                        Rect(
                            coordinates.localToScreen(Offset.Zero),
                            coordinates.localToScreen(Offset(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())),
                        )
                    }
                }
            }
        assertTrue(
            "$phase tap must not be in any Compose popup: point=${plan.point} popups=$popupBounds",
            popupBounds.none { it.contains(plan.point) },
        )
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendStatus(
            2,
            Bundle().apply {
                putString(
                    "stream",
                    "\nK46_IME_TAP phase=$phase point=${plan.point} " +
                        "line=${plan.line} imeBottomPx=${current.imeBottom} " +
                        "keyboardTopPx=${current.visibleBottom} popups=$popupBounds\n",
                )
            },
        )
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, plan.point.x, plan.point.y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                instrumentation.sendPointerSync(event)
                if (action == MotionEvent.ACTION_UP) previousTapUptime = event.eventTime
            } finally {
                event.recycle()
            }
        }
    }

    private fun assertDurable(
        entries: EntriesRepository,
        slot: DraftSlot.Edit,
        id: DraftId,
        body: String,
        offset: Int,
    ) = runBlocking {
        withTimeout(5_000) {
            while (true) {
                val saved = entries.recover(slot)
                if (saved?.payload?.body == body && saved.payload.selection == TextSelection(offset, offset)) {
                    assertEquals(id, saved.stamp.id)
                    break
                }
                delay(20)
            }
        }
    }
}
