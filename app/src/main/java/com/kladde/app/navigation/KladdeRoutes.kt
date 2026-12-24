package com.kladde.app.navigation

import androidx.annotation.StringRes
import com.kladde.app.R
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.serialization.Serializable

/**
 * Safe, content-free route identifiers.
 * Routes never hold journal text, person names, URIs, credentials, or keys.
 */
@Serializable
sealed interface KladdeRoute {
    @Serializable
    data object Home : KladdeRoute

    @Serializable
    data object Composer : KladdeRoute

    @Serializable
    data class EntryDetail(val entryId: String) : KladdeRoute

    @Serializable
    data class EntryRecording(val entryId: String, val mediaId: String) : KladdeRoute

    @Serializable
    data class EntryPhoto(val entryId: String, val mediaId: String) : KladdeRoute

    @Serializable
    data class EntryEdit(val entryId: String) : KladdeRoute

    @Serializable
    data class EntryReply(val rootId: String) : KladdeRoute

    @Serializable
    data class DayDetail(val localDay: String) : KladdeRoute

    @Serializable
    data object Search : KladdeRoute

    @Serializable
    data object Calendar : KladdeRoute

    @Serializable
    data object Profile : KladdeRoute

    @Serializable
    data object PeopleDirectory : KladdeRoute

    @Serializable
    data class PersonDetail(val personId: String) : KladdeRoute

    @Serializable
    data object TagDirectory : KladdeRoute

    @Serializable
    data class TagDetail(val tagId: String) : KladdeRoute

    @Serializable
    data object Bookmarks : KladdeRoute

    @Serializable
    data object Statistics : KladdeRoute

    @Serializable
    data class MapView(val scope: String = "journal", val targetId: String? = null) : KladdeRoute

    @Serializable
    data object OnThisDay : KladdeRoute

    @Serializable
    data object Settings : KladdeRoute

    @Serializable
    data object SourcesSettings : KladdeRoute

    @Serializable
    data object RemindersSettings : KladdeRoute

    @Serializable
    data object Export : KladdeRoute

    @Serializable
    data object Backup : KladdeRoute

    @Serializable
    data object Restore : KladdeRoute

    @Serializable
    data object DesignCatalog : KladdeRoute
}

/**
 * Exhaustive, content-free localized pane title resource for every [KladdeRoute].
 * Never includes journal text, person names, or private identifiers.
 */
@StringRes
internal fun KladdeRoute.paneTitleRes(): Int = when (this) {
    KladdeRoute.Home -> R.string.pane_title_home
    KladdeRoute.Composer -> R.string.guard_composer
    is KladdeRoute.EntryDetail -> R.string.guard_entry
    is KladdeRoute.EntryRecording -> R.string.composer_voice
    is KladdeRoute.EntryPhoto -> R.string.pane_title_entry_photo
    is KladdeRoute.EntryEdit -> R.string.detail_edit
    is KladdeRoute.EntryReply -> R.string.social_reply
    is KladdeRoute.DayDetail -> R.string.guard_day
    KladdeRoute.Search -> R.string.search_title
    KladdeRoute.Calendar -> R.string.calendar_title
    KladdeRoute.Profile -> R.string.guard_profile
    KladdeRoute.PeopleDirectory -> R.string.people_title
    is KladdeRoute.PersonDetail -> R.string.pane_title_person_detail
    KladdeRoute.TagDirectory -> R.string.album_tags_library
    is KladdeRoute.TagDetail -> R.string.album_tags_detail
    KladdeRoute.Bookmarks -> R.string.social_bookmarks
    KladdeRoute.Statistics -> R.string.profile_statistics
    is KladdeRoute.MapView -> if (scope == "entry") R.string.maps_title_entry else R.string.maps_title_journal
    KladdeRoute.OnThisDay -> R.string.memories_title
    KladdeRoute.Settings -> R.string.guard_settings
    KladdeRoute.SourcesSettings -> R.string.source_title
    KladdeRoute.RemindersSettings -> R.string.reminder_title
    KladdeRoute.Export -> R.string.export_title
    KladdeRoute.Backup -> R.string.backup_title
    KladdeRoute.Restore -> R.string.restore_inspect_title
    KladdeRoute.DesignCatalog -> R.string.pane_title_design_catalog
}

internal fun KladdeRoute?.blocksScreenshots(allowJournalScreenshots: Boolean): Boolean = when (this) {
    null, KladdeRoute.Backup, KladdeRoute.Restore -> true
    else -> !allowJournalScreenshots
}

internal object ExternalJournalAction {
    const val NEW_ENTRY = "com.kladde.app.action.NEW_ENTRY"
    const val RECENT_ENTRIES = "com.kladde.app.action.RECENT_ENTRIES"
}

internal object RouteSanitizer {
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val isoDay = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private val isoMonth = Regex("[0-9]{4}-[0-9]{2}")

    fun fromExternalAction(action: String?, id: String?): KladdeRoute? = when (action) {
        ExternalJournalAction.NEW_ENTRY -> KladdeRoute.Composer
        ExternalJournalAction.RECENT_ENTRIES -> KladdeRoute.Home
        "com.kladde.app.action.OPEN_DAY" -> id?.let { KladdeRoute.DayDetail(it) }?.takeIf(::isValid)
        "com.kladde.app.action.OPEN_ENTRY" -> id?.let { KladdeRoute.EntryDetail(it.lowercase()) }?.takeIf(::isValid)
        else -> null
    }

    fun isValid(route: KladdeRoute): Boolean = when (route) {
        is KladdeRoute.EntryDetail -> uuid.matches(route.entryId)
        is KladdeRoute.EntryRecording -> uuid.matches(route.entryId) && uuid.matches(route.mediaId)
        is KladdeRoute.EntryPhoto -> uuid.matches(route.entryId) && uuid.matches(route.mediaId)
        is KladdeRoute.EntryEdit -> uuid.matches(route.entryId)
        is KladdeRoute.EntryReply -> uuid.matches(route.rootId)
        is KladdeRoute.PersonDetail -> uuid.matches(route.personId)
        is KladdeRoute.TagDetail -> uuid.matches(route.tagId)
        is KladdeRoute.DayDetail -> isDay(route.localDay)
        is KladdeRoute.MapView -> when (route.scope) {
            "journal" -> route.targetId == null
            "month" -> route.targetId?.let { isoMonth.matches(it) && runCatching { YearMonth.parse(it) }.isSuccess } == true
            "day" -> route.targetId?.let(::isDay) == true
            "entry" -> route.targetId?.let(uuid::matches) == true
            else -> false
        }
        else -> true
    }

    private fun isDay(value: String): Boolean =
        isoDay.matches(value) && runCatching { LocalDate.parse(value) }.isSuccess
}
