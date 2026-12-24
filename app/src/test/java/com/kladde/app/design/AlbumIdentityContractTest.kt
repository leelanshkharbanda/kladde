package com.kladde.app.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class AlbumIdentityContractTest {
    @Test
    fun journalInksAndControlOutlinesStayReadableOnEveryAlbumSurface() {
        for (palette in listOf(KladdeLightColors, KladdeDarkColors)) {
            with(palette) {
                val float = floatingPanel(useTranslucent = true)
                val surfaces =
                    listOf(
                        canvas,
                        raisedPanel,
                        chipBackground,
                        wash,
                        float.compositeOver(Color.Black),
                        float.compositeOver(Color.White),
                    )
                for (base in listOf(canvas, raisedPanel)) {
                    assertContrast(accent, base, 4.5f)
                    assertContrast(destructive, base, 4.5f)
                }
                for (surface in surfaces) {
                    for (ink in listOf(mainText, secondaryText, tertiaryText, accentInk, destructiveInk)) {
                        assertContrast(ink, surface, 4.5f)
                    }
                    assertContrast(boundaryInk, surface, 3f)
                    for (level in 0..5) assertContrast(moodRingColor(level), surface, 3f)
                }
                for (level in 1..5) assertContrast(moodInk, moodFill(level), 4.5f)
            }
        }
    }

    @Test
    fun adaptiveIconAndStandaloneMarkUseTheSameInkAndStitches() {
        val root = File(System.getProperty("kladde.projectRoot") ?: "..")
        val reader = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()

        fun read(path: String) = reader.parse(File(root, path)).documentElement
        val svg = read("assets/icon.svg")
        val drawable = "app/src/main/res/drawable"
        val foreground = read("$drawable/ic_launcher_foreground.xml")
        val backing = read("$drawable/ic_launcher_background.xml")
        val ink = svg.childrenNamed("g").single()
        val strokes = foreground.childrenNamed("path")
        val standalone = ink.childrenNamed("path")
        assertTrue(strokes.isNotEmpty())
        assertEquals(standalone.size, strokes.size)
        assertEquals(svg.childrenNamed("rect").single().getAttribute("fill"), backing.childrenNamed("path").single().android("fillColor"))
        assertEquals("0 0 ${foreground.android("viewportWidth")} ${foreground.android("viewportHeight")}", svg.getAttribute("viewBox"))
        standalone.zip(strokes).forEach { (path, vector) ->
            assertEquals(path.getAttribute("d"), vector.android("pathData"))
            assertEquals(path.getAttribute("stroke-width"), vector.android("strokeWidth"))
            assertEquals(ink.getAttribute("stroke"), vector.android("strokeColor"))
            assertEquals(ink.getAttribute("stroke-linecap"), vector.android("strokeLineCap"))
            assertEquals(ink.getAttribute("stroke-linejoin"), vector.android("strokeLineJoin"))
        }
        for (node in svg.childrenNamed("*")) {
            assertTrue("Unexpected SVG element ${node.tagName}", node.localName in setOf("title", "rect", "g", "path"))
            for (i in 0 until node.attributes.length) {
                val attr = node.attributes.item(i)
                assertTrue("SVG must be self-contained", attr.localName != "href" && !attr.nodeValue.contains("url("))
            }
        }
    }

    private fun assertContrast(
        ink: Color,
        backing: Color,
        minimum: Float,
    ) {
        val a = ink.luminance()
        val b = backing.luminance()
        val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        assertTrue("$ink against $backing: $ratio, expected at least $minimum", ratio >= minimum)
    }

    private fun Element.android(name: String) = getAttributeNS("http://schemas.android.com/apk/res/android", name)

    private fun Element.childrenNamed(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }
}
