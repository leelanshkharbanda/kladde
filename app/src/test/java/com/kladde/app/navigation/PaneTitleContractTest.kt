package com.kladde.app.navigation

import com.kladde.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class PaneTitleContractTest {
    private val projectRoot: File
        get() = File(System.getProperty("kladde.projectRoot") ?: "..").canonicalFile

    @Test
    fun allTwentySixRoutesMapToExpectedLocalizedStringResources() {
        val sampleId = "12345678-1234-1234-1234-123456789abc"
        val expected =
            listOf(
                KladdeRoute.Home to R.string.pane_title_home,
                KladdeRoute.Composer to R.string.guard_composer,
                KladdeRoute.EntryDetail(sampleId) to R.string.guard_entry,
                KladdeRoute.EntryRecording(sampleId, sampleId) to R.string.composer_voice,
                KladdeRoute.EntryPhoto(sampleId, sampleId) to R.string.pane_title_entry_photo,
                KladdeRoute.EntryEdit(sampleId) to R.string.detail_edit,
                KladdeRoute.EntryReply(sampleId) to R.string.social_reply,
                KladdeRoute.DayDetail("2026-10-21") to R.string.guard_day,
                KladdeRoute.Search to R.string.search_title,
                KladdeRoute.Calendar to R.string.calendar_title,
                KladdeRoute.Profile to R.string.guard_profile,
                KladdeRoute.PeopleDirectory to R.string.people_title,
                KladdeRoute.PersonDetail(sampleId) to R.string.pane_title_person_detail,
                KladdeRoute.TagDirectory to R.string.album_tags_library,
                KladdeRoute.TagDetail(sampleId) to R.string.album_tags_detail,
                KladdeRoute.Bookmarks to R.string.social_bookmarks,
                KladdeRoute.Statistics to R.string.profile_statistics,
                KladdeRoute.MapView("journal") to R.string.maps_title_journal,
                KladdeRoute.MapView("month", "2026-10") to R.string.maps_title_journal,
                KladdeRoute.MapView("day", "2026-10-21") to R.string.maps_title_journal,
                KladdeRoute.MapView("entry", sampleId) to R.string.maps_title_entry,
                KladdeRoute.OnThisDay to R.string.memories_title,
                KladdeRoute.Settings to R.string.guard_settings,
                KladdeRoute.SourcesSettings to R.string.source_title,
                KladdeRoute.RemindersSettings to R.string.reminder_title,
                KladdeRoute.Export to R.string.export_title,
                KladdeRoute.Backup to R.string.backup_title,
                KladdeRoute.Restore to R.string.restore_inspect_title,
                KladdeRoute.DesignCatalog to R.string.pane_title_design_catalog,
            )

        val uniqueRouteClasses = expected.map { it.first::class }.toSet()
        assertEquals(26, uniqueRouteClasses.size)
        for ((route, expectedRes) in expected) {
            val actualRes = route.paneTitleRes()
            assertNotEquals("Route $route must map to a valid string resource", 0, actualRes)
            assertEquals("Unexpected paneTitleRes for $route", expectedRes, actualRes)
        }
    }

    @Test
    fun allPaneTitleStringResourcesArePresentAndNonEmptyInAllSupportedLocales() {
        val requiredNames =
            listOf(
                "pane_title_home",
                "guard_composer",
                "guard_entry",
                "composer_voice",
                "pane_title_entry_photo",
                "detail_edit",
                "social_reply",
                "guard_day",
                "search_title",
                "calendar_title",
                "guard_profile",
                "people_title",
                "pane_title_person_detail",
                "album_tags_library",
                "album_tags_detail",
                "social_bookmarks",
                "profile_statistics",
                "maps_title_journal",
                "maps_title_entry",
                "memories_title",
                "guard_settings",
                "source_title",
                "reminder_title",
                "export_title",
                "backup_title",
                "restore_inspect_title",
                "pane_title_design_catalog",
                "guard_welcome_pane_title",
                "guard_locked_pane_title",
                "guard_recovery",
                "guard_restore",
                "settings_identity_title",
                "profile_edit_identity",
                "source_health_privacy_title",
            )

        val resDir = File(projectRoot, "app/src/main/res")
        for (localeDir in listOf("values", "values-de", "values-es")) {
            val strings = loadStrings(File(resDir, localeDir))
            for (name in requiredNames) {
                val value = strings[name]
                assertTrue(
                    "Missing or blank string resource '$name' in $localeDir",
                    !value.isNullOrBlank(),
                )
            }
        }
    }

    @Test
    fun healthPrivacyActivityDeclaresLocalizedManifestLabel() {
        val manifestFile = File(projectRoot, "app/src/main/AndroidManifest.xml")
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
        val activities = document.getElementsByTagName("activity")
        var label: String? = null
        for (index in 0 until activities.length) {
            val element = activities.item(index) as Element
            if (element.getAttribute("android:name") == ".consent.HealthPrivacyActivity") {
                label = element.getAttribute("android:label")
                break
            }
        }
        assertEquals("@string/source_health_privacy_title", label)
    }

    private fun loadStrings(directory: File): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val xmlFiles = directory.listFiles { file -> file.isFile && file.extension == "xml" }.orEmpty()
        for (file in xmlFiles) {
            val document = builder.parse(file)
            val nodes = document.getElementsByTagName("string")
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as Element
                val name = element.getAttribute("name")
                if (name.isNotEmpty()) {
                    result[name] = element.textContent.orEmpty()
                }
            }
        }
        return result
    }
}
