package com.kladde.app.navigation

import androidx.annotation.StringRes
import com.kladde.app.R

/**
 * Exhaustive, content-free localized pane title resource for every [KladdeRoute].
 * Never includes journal text, person names, or private identifiers.
 */
@StringRes
internal fun KladdeRoute.paneTitleRes(): Int =
    when (this) {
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
