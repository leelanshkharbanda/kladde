package com.kladde.app

import android.app.Activity.RESULT_OK
import android.content.Intent
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.kladde.app.composer.ComposerLaunch
import com.kladde.app.database.ProfileEntity
import com.kladde.app.feed.rememberFeedClock
import com.kladde.app.gallery.MediaStoreDayGallery
import com.kladde.app.media.MediaOwner
import com.kladde.app.memories.Anniversary
import com.kladde.app.memories.AnniversaryDateDialog
import com.kladde.app.memories.AnniversaryPostRow
import com.kladde.app.memories.MemoriesRepository
import com.kladde.app.memories.MemoriesScreen
import com.kladde.app.memories.groupMemories
import com.kladde.app.memories.rememberAnniversaryPhotos
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.people.PeopleDirectoryScreen
import com.kladde.app.people.PeopleRepository
import com.kladde.app.people.PersonDetailScreen
import com.kladde.app.profile.ProfileMonth
import com.kladde.app.profile.ProfileOverview
import com.kladde.app.profile.ProfileRepository
import com.kladde.app.profile.StatisticsPosition
import com.kladde.app.profile.StatisticsScreen
import com.kladde.app.search.SearchDates
import com.kladde.app.search.SearchFilters
import com.kladde.app.settings.JournalSettings
import com.kladde.app.settings.OwnerIdentitySetupScreen
import com.kladde.app.settings.OwnerProfileScreen
import com.kladde.app.settings.OwnerSettingsSession
import com.kladde.app.settings.OwnerSettingsState
import com.kladde.app.settings.importOwnerPhoto
import com.kladde.app.settings.ownerAvatar
import com.kladde.app.social.BookmarksScreen
import com.kladde.app.social.SocialRepository
import com.kladde.app.tags.AlbumTagActions
import com.kladde.app.tags.AlbumTagDetailRoute
import com.kladde.app.tags.AlbumTagId
import com.kladde.app.tags.AlbumTagLibraryRoute
import com.kladde.app.tags.AlbumTagNavigationState
import com.kladde.app.tags.TagsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.MonthDay
import java.time.YearMonth

@Composable
internal fun MainActivity.ProfileRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    data: OwnerSettingsState,
    config: JournalSettings,
    owner: ProfileEntity,
    defaultName: String,
    profileScroll: ScrollState,
    openSavedHistory: (SearchFilters) -> Unit,
    openStoredMood: (String?, String) -> Unit,
    moodOverlay: @Composable () -> Unit,
) {
    val avatar by ownerAvatar(binding.database.media, owner.avatarId)
    val profile = remember(binding) { ProfileRepository(binding.database) }
    val civilDay = rememberFeedClock(config.portable.use24HourClockOverride).today
    val month = YearMonth.from(civilDay)
    val profileScope = rememberCoroutineScope()
    var editingIdentity by remember(binding, route) { mutableStateOf<Any?>(null) }
    val currentEditor = editingIdentity
    if (currentEditor != null) {
        fun currentEdit() = profileScope.isActive && isCurrentEntryRoute(binding, route) && editingIdentity === currentEditor
        BackHandler { editingIdentity = null }
        OwnerIdentitySetupScreen(
            owner,
            avatar,
            data.saving,
            data.error ?: R.string.settings_photo_failed.takeIf { photoPickerUnavailable },
            onComplete = { name ->
                if (currentEdit()) {
                    editSettings(afterSaving = { if (currentEdit()) editingIdentity = null }) {
                        it.repository.ensureOwnerProfile(name, defaultName)
                    }
                }
            },
            onChoosePhoto = {
                if (currentEdit()) {
                    photoPickerUnavailable = false
                    val picker = Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                    val launched =
                        openPrivatePicker(picker) { result ->
                            val uri = result.data?.data
                            if (result.resultCode == RESULT_OK && uri != null && currentEdit()) {
                                editSettings(failure = R.string.settings_photo_failed) { active ->
                                    active.database.media.importOwnerPhoto(contentResolver, uri)
                                }
                            }
                        }
                    if (!launched) photoPickerUnavailable = true
                }
            },
            onRemovePhoto = {
                if (currentEdit()) {
                    owner.avatarId?.let { id ->
                        editSettings(failure = R.string.settings_photo_failed) { active ->
                            active.database.media.unlink(MediaOwner.Profile, id)
                        }
                    }
                }
            },
            onClose = { editingIdentity = null },
        )
        return
    }
    val monthActivity by key(binding, month) {
        produceState<ProfileMonth?>(null) {
            try {
                profile.observeMonth(month).collect { value = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                value = null
            }
        }
    }
    val activity by key(binding, civilDay) {
        produceState<Result<ProfileOverview>?>(null) {
            try {
                profile.observeOverview(civilDay).collect { value = Result.success(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: Exception) {
                value = Result.failure(problem)
            }
        }
    }
    OwnerProfileScreen(
        owner,
        avatar,
        onSettings = { navigation.navigate(KladdeRoute.Settings) },
        onClose = navigation::back,
        onBookmarks = { navigation.navigate(KladdeRoute.Bookmarks) },
        scrollState = profileScroll,
        activity = activity,
        frequency = monthActivity?.graph().orEmpty(),
        onActivityDay = { day -> openSavedHistory(SearchFilters(dates = SearchDates(day, day))) },
        onEditIdentity = {
            if (isCurrentEntryRoute(binding, route)) {
                editingIdentity = Any()
                photoPickerUnavailable = false
            }
        },
        onStatistics = {
            if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.Statistics)
        },
        onMemories = {
            if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.OnThisDay)
        },
        onPeople = { navigation.navigate(KladdeRoute.PeopleDirectory) },
        onTags = {
            if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.TagDirectory)
        },
        onMap = {
            if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.MapView("journal"))
        },
    )
    return
}

@Composable
internal fun MainActivity.OnThisDayRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    config: JournalSettings,
) {
    val current = { isCurrentEntryRoute(binding, route) }
    val clock = rememberFeedClock(config.portable.use24HourClockOverride)
    val selected by binding.anniversaryDate.collectAsState()
    var choosing by remember(binding) { mutableStateOf(false) }
    val selectedDay = selected ?: clock.today
    val target = Anniversary(MonthDay.from(selectedDay), clock.today, clock.zone)
    val repo = remember(binding) { MemoriesRepository(binding.database, binding.vault) }
    val posts by key(binding, target) {
        produceState<Result<List<AnniversaryPostRow>>?>(null) {
            try {
                repo.observe(target).collect { if (current()) value = Result.success(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (current()) value = Result.failure(failure)
            }
        }
    }
    val gallery = remember(binding) { MediaStoreDayGallery(this, binding.sourceConsent) }
    val photos = rememberAnniversaryPhotos(gallery, target, current)
    val groups =
        remember(target, posts, photos.days) {
            groupMemories(target, posts?.getOrNull().orEmpty(), photos.days)
        }

    fun open(next: KladdeRoute) {
        if (current()) navigation.navigate(next)
    }
    MemoriesScreen(
        target,
        clock,
        groups,
        posts == null || photos.isLoading,
        posts?.isFailure == true,
        gallery,
        photos.revision,
        onBack = { if (current()) navigation.back() },
        onChooseDate = { if (current()) choosing = true },
        onToday = { if (current()) binding.anniversaryDate.value = null },
        onCalendar = { open(KladdeRoute.Calendar) },
        onOpenDay = { open(KladdeRoute.DayDetail(it.toString())) },
        onOpenEntry = { open(KladdeRoute.EntryDetail(it)) },
    )
    if (choosing) {
        AnniversaryDateDialog(selectedDay, clock.today, { choosing = false }) {
            if (current()) binding.anniversaryDate.value = it
            choosing = false
        }
    }
    return
}

@Composable
internal fun MainActivity.StatisticsRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    config: JournalSettings,
    statisticsPosition: StatisticsPosition,
    openSavedHistory: (SearchFilters) -> Unit,
) {
    val profile = remember(binding) { ProfileRepository(binding.database) }
    val initial = YearMonth.from(rememberFeedClock(config.portable.use24HourClockOverride).today)
    val month = statisticsPosition.month ?: initial
    val scope = rememberCoroutineScope()
    var retry by remember(binding, month) { mutableStateOf(0) }
    val stats by key(binding, month, retry) {
        produceState<Result<ProfileMonth>?>(null) {
            try {
                profile.observeMonth(month).collect { value = Result.success(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                value = Result.failure(failure)
            }
        }
    }
    StatisticsScreen(
        month,
        stats,
        statisticsPosition,
        onMonth = { picked ->
            if (isCurrentEntryRoute(binding, route) && picked.year in 1..9999) {
                statisticsPosition.month = picked
                scope.launch { statisticsPosition.scroll.scrollToItem(0) }
            }
        },
        onDay = { day -> openSavedHistory(SearchFilters(dates = SearchDates(day, day))) },
        onGroup = { filters ->
            openSavedHistory(filters.copy(dates = SearchDates(month.atDay(1), month.atEndOfMonth())))
        },
        onOpenMap = { pickedMonth ->
            if (isCurrentEntryRoute(binding, route)) {
                navigation.navigate(KladdeRoute.MapView("month", pickedMonth.toString()))
            }
        },
        onRetry = { retry++ },
        onBack = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
    )
    return
}

@Composable
internal fun MainActivity.PeopleDirectoryRouteHost(binding: OwnerSettingsSession) {
    key(binding) {
        val people = remember(binding) { PeopleRepository(binding.database) }
        PeopleDirectoryScreen(
            repository = people,
            media = binding.database.media,
            onOpenPerson = { id -> navigation.navigate(KladdeRoute.PersonDetail(id)) },
            onClose = navigation::back,
        )
    }
    return
}

@Composable
internal fun MainActivity.PersonDetailRouteHost(
    route: KladdeRoute.PersonDetail,
    binding: OwnerSettingsSession,
    config: JournalSettings,
    openStoredMood: (String?, String) -> Unit,
    moodOverlay: @Composable () -> Unit,
) {
    key(binding, route) {
        val people = remember(binding) { PeopleRepository(binding.database, binding.database.notes) }
        PersonDetailScreen(
            personId = route.personId,
            repository = people,
            media = binding.database.media,
            pendingPhoto = pendingPersonPhoto,
            onClearPendingPhoto = { pendingPersonPhoto = null },
            onPickPhoto = ::openPersonPhotoPicker,
            onOpenPerson = { id -> navigation.navigate(KladdeRoute.PersonDetail(id)) },
            onOpenEntry = { id -> navigation.navigate(KladdeRoute.EntryDetail(id)) },
            onAddPost = { person ->
                pendingComposerLaunch = ComposerLaunch.Mention(person.id, person.handle, ++launchNonce)
                navigation.navigate(KladdeRoute.Home)
            },
            use24Hours = config.portable.use24HourClockOverride,
            privateNotes = binding.database.notes,
            onClose = navigation::back,
        )
    }
    return
}

@Composable
internal fun MainActivity.TagDirectoryRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    tagNavigation: AlbumTagNavigationState,
) {
    key(binding) {
        val tags = remember(binding) { TagsRepository(binding.database) }
        AlbumTagLibraryRoute(
            repository = tags,
            state = tagNavigation.directory,
            onBack = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
            onOpenTag = { id ->
                if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.TagDetail(id.value))
            },
        )
    }
    return
}

@Composable
internal fun MainActivity.TagDetailRouteHost(
    route: KladdeRoute.TagDetail,
    binding: OwnerSettingsSession,
    config: JournalSettings,
    owner: ProfileEntity,
    tagNavigation: AlbumTagNavigationState,
    openStoredMood: (String?, String) -> Unit,
    moodOverlay: @Composable () -> Unit,
) {
    key(binding, route) {
        val tags = remember(binding) { TagsRepository(binding.database) }
        val tagId = AlbumTagId(route.tagId)
        val activity = remember(binding, route) { tagNavigation.detail(tagId) }
        val scope = rememberEntryComposerScope(binding, route)
        AlbumTagDetailRoute(
            repository = tags,
            tagId = tagId,
            today = LocalDate.now(),
            state = activity,
            actions =
                AlbumTagActions(
                    back = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
                    openPost = { id ->
                        if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.EntryDetail(id))
                    },
                    write = { post ->
                        if (post.tag == tagId && isCurrentEntryRoute(binding, route)) {
                            scope.launch {
                                val tag = tags.get(tagId.value)
                                if (tag != null && isCurrentEntryRoute(binding, route)) {
                                    pendingComposerLaunch = ComposerLaunch.Tag(tag, post.day, ++launchNonce)
                                    navigation.navigate(KladdeRoute.Home)
                                }
                            }
                        }
                    },
                ),
        )
    }
    return
}

@Composable
internal fun MainActivity.BookmarksRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    config: JournalSettings,
    owner: ProfileEntity,
    openStoredMood: (String?, String) -> Unit,
    moodOverlay: @Composable () -> Unit,
) {
    key(binding) {
        val bookmarks = remember(binding) { SocialRepository(binding.database).observeBookmarks() }
        val scope = rememberCoroutineScope()
        BookmarksScreen(
            bookmarks,
            onClose = {
                if (scope.isActive && isCurrentEntryRoute(binding, route)) navigation.back()
            },
            onOpenEntry = { id ->
                if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                    navigation.navigate(KladdeRoute.EntryDetail(id))
                }
            },
            use24Hours = config.portable.use24HourClockOverride,
        )
    }
    return
}
