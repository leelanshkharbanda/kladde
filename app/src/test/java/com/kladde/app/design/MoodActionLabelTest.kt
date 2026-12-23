package com.kladde.app.design

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class MoodActionLabelTest {
    @Test fun allFiveNamedActionsIncludeTheirTranslatedChoiceExactlyOnce() {
        val root = File(System.getProperty("kladde.projectRoot"), "app/src/main/res")
        val moodKeys = listOf("very_bad", "bad", "okay", "good", "very_good")
        for (dir in listOf("values", "values-de", "values-es")) {
            val xml =
                DocumentBuilderFactory
                    .newInstance()
                    .newDocumentBuilder()
                    .parse(File(root, "$dir/strings.xml"))
                    .getElementsByTagName("string")
            val strings =
                (0 until xml.length)
                    .map { xml.item(it) as Element }
                    .associate { it.getAttribute("name") to it.textContent }
            val pattern = strings.getValue("choose_mood_action")
            assertEquals(dir, 1, pattern.windowed(4).count { it == "%1\$s" })
            val names = moodKeys.map { pattern.format(strings.getValue("mood_$it")) }
            assertEquals(dir, 5, names.toSet().size)
        }
    }
}
