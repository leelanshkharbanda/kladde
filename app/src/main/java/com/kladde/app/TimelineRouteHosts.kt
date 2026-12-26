package com.kladde.app

import android.content.ActivityNotFoundException
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.kladde.app.calendar.SearchFilteredCalendar
import com.kladde.app.composer.ComposerLaunch
import com.kladde.app.consent.JournalSource
import com.kladde.app.database.ProfileEntity
import com.kladde.app.day.DayDetailScreen
import com.kladde.app.day.DayJournal
import com.kladde.app.day.DayRepository
import com.kladde.app.day.DayReturnPositions
import com.kladde.app.day.DaySource
import com.kladde.app.day.DayTimeline
import com.kladde.app.day.DayTimelineLanes
import com.kladde.app.events.AndroidCalendarProvider
import com.kladde.app.events.asReadOnlyIntent
import com.kladde.app.events.rememberDayCalendarOpener
import com.kladde.app.feed.rememberFeedClock
import com.kladde.app.gallery.DayGalleryViewer
import com.kladde.app.gallery.DayLibraryCount
import com.kladde.app.gallery.DayLibraryPhotoRow
import com.kladde.app.gallery.DayPhotoPaging
import com.kladde.app.gallery.GalleryAttachment
import com.kladde.app.gallery.MediaStoreDayGallery
import com.kladde.app.gallery.rememberDayPhotoLane
import com.kladde.app.health.AndroidHealthConnect
import com.kladde.app.health.DayHealthRow
import com.kladde.app.health.HealthAvailabilityNotices
import com.kladde.app.health.rememberDayHealthLane
import com.kladde.app.maps.DayMapHeader
import com.kladde.app.maps.MapCameraStore
import com.kladde.app.maps.MapRepository
import com.kladde.app.maps.MapScope
import com.kladde.app.maps.MapScreen
import com.kladde.app.maps.MapTileSession
import com.kladde.app.maps.NamedPlaceCursor
import com.kladde.app.maps.observeDayMapPreview
import com.kladde.app.memories.MemoriesReturnPositions
import com.kladde.app.mooddetail.MoodRepository
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.photos.PhotoIntake
import com.kladde.app.photos.PhotoItem
import com.kladde.app.photos.PhotoSource
import com.kladde.app.search.SearchActions
import com.kladde.app.search.SearchFilters
import com.kladde.app.search.SearchScreen
import com.kladde.app.settings.JournalSettings
import com.kladde.app.settings.OwnerSettingsSession
import com.kladde.app.settings.TemperatureUnit
import com.kladde.app.visits.VisitCollectionStatus
import com.kladde.app.visits.observeVisitDayLane
import com.kladde.app.weather.DayWeather
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import java.time.LocalDate

/** Vault-local transient state shared by history and its map destinations. */
internal data class TimelineRouteState(
    val mapCameras: MapCameraStore,
    val mapTiles: MapTileSession?,
    val dayPositions: DayReturnPositions,
    val memoriesPositions: MemoriesReturnPositions,
)

@Composable
internal fun rememberTimelineRouteState(
    binding: OwnerSettingsSession?,
    navigation: KladdeNavigationState,
    privateRoute: KladdeRoute?,
): TimelineRouteState {
    val mapCameras = remember(binding) { MapCameraStore() }
    val mapTiles = remember(binding) { binding?.let { MapTileSession(it.sourceConsent) } }
    DisposableEffect(mapTiles) { onDispose { mapTiles?.close() } }
    val dayPositions = remember(binding) { DayReturnPositions() }
    val memoriesPositions = remember(binding) { MemoriesReturnPositions() }
    DisposableEffect(dayPositions, memoriesPositions) {
        onDispose {
            dayPositions.clear()
            memoriesPositions.clear()
        }
    }
    LaunchedEffect(dayPositions, memoriesPositions, privateRoute) {
        // A temporary curtain must not discard the still-unlocked visit.
        // A new/closed vault binding gets a fresh store above.
        if (privateRoute != null) {
            dayPositions.retain(navigation.activeDayRoutes())
            memoriesPositions.retain(navigation.hasActiveMemoriesRoute())
        }
    }
    return remember(mapCameras, mapTiles, dayPositions, memoriesPositions) {
        TimelineRouteState(mapCameras, mapTiles, dayPositions, memoriesPositions)
    }
}

@Composable
internal fun MainActivity.CalendarRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    config: JournalSettings,
    openSavedHistory: (SearchFilters) -> Unit,
) {
    val moods = remember(binding) { MoodRepository(binding.database.moodDao()) }
    SearchFilteredCalendar(
        moods,
        binding.searchRepository,
        binding.calendarFilters,
        binding.calendar,
        rememberFeedClock(config.portable.use24HourClockOverride).today,
        onOpenDay = { day ->
            if (isCurrentEntryRoute(binding, route)) {
                navigation.navigate(KladdeRoute.DayDetail(day.toString()))
            }
        },
        onClose = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
    )
    return
}

@Composable
internal fun MainActivity.DayDetailRouteHost(
    route: KladdeRoute.DayDetail,
    binding: OwnerSettingsSession,
    config: JournalSettings,
    owner: ProfileEntity,
    mapTiles: MapTileSession?,
    openStoredMood: (String?, String) -> Unit,
    moodOverlay: @Composable () -> Unit,
    dayPositions: DayReturnPositions,
) {
    val returnPosition = remember(binding, route, dayPositions) { dayPositions.position(route) }
    val date = LocalDate.parse(route.localDay)
    val clock = rememberFeedClock(config.portable.use24HourClockOverride)
    val initial = remember(binding, route, clock.zone) { DayTimeline.open(date, clock.zone) }
    val sources = remember(initial.request) { DayTimelineLanes(initial) }
    val dayRepository = remember(binding) { DayRepository(binding.database, binding.vault) }
    val calendarProvider = remember(binding) { AndroidCalendarProvider(contentResolver) }
    val healthConnect = remember(binding) { AndroidHealthConnect(applicationContext, binding.sourceConsent) }
    var retry by remember(initial.request) { mutableStateOf(0) }
    val journal by key(initial.request, retry) {
        produceState<Result<DayJournal>?>(null) {
            try {
                dayRepository.observe(initial.request).collect { value = Result.success(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                value = Result.failure(failure)
            }
        }
    }

    fun open(destination: KladdeRoute) {
        if (isCurrentEntryRoute(binding, route)) navigation.navigate(destination)
    }

    fun step(to: LocalDate) {
        if (isCurrentEntryRoute(binding, route)) {
            navigation.moveDay(route, KladdeRoute.DayDetail(to.toString()))
        }
    }
    val current = { isCurrentEntryRoute(binding, route) }
    val openCalendarRow =
        rememberDayCalendarOpener(
            consent = binding.sourceConsent,
            provider = calendarProvider,
            sources = sources,
            retry = retry,
            isCurrent = current,
            selectedCalendars = binding.calendarSelections.selected,
            onOpenView = { request ->
                try {
                    startActivity(request.asReadOnlyIntent())
                } catch (_: ActivityNotFoundException) {
                    // No viewer installed; keep Day Detail open.
                }
            },
        )
    val gallery = remember(binding) { MediaStoreDayGallery(this, binding.sourceConsent) }
    val photos = rememberDayPhotoLane(gallery, sources, current)
    val healthSnapshot =
        rememberDayHealthLane(
            consent = binding.sourceConsent,
            readHealth = healthConnect::read,
            sources = sources,
            retry = retry,
            providerAvailable = healthConnect::isAvailable,
        )
    LaunchedEffect(binding, sources) {
        observeVisitDayLane(
            binding.sourceConsent,
            binding.visits::visitChanges,
            binding.visits,
            newTicket = { sources.load(DaySource.VISITS) },
            publish = { ticket, result -> if (current()) sources.publish(ticket, result) },
            invalidate = { ticket -> sources.invalidate(ticket) },
        )
    }
    val timeline by sources.timeline.collectAsState()
    val dayMapPreview =
        remember(binding, route.localDay, mapTiles) {
            mapTiles?.let { tiles ->
                observeDayMapPreview(tiles.status) {
                    MapRepository(binding.database, binding.vault).observePoints(MapScope.Day(route.localDay))
                }
            } ?: flowOf(emptyList())
        }
    val dayMapPoints by key(dayMapPreview) { dayMapPreview.collectAsState(initial = emptyList()) }
    val openDayMap = { open(KladdeRoute.MapView("day", route.localDay)) }
    DayDetailScreen(
        timeline = journal?.getOrNull()?.let(timeline::updateJournal) ?: timeline,
        returnPosition = returnPosition,
        failed = journal?.isFailure == true,
        clock = clock,
        author = owner.name,
        // Day rows no longer show the repeated self-avatar; don't read/decrypt it.
        authorPortrait = null,
        media = binding.database.media,
        useFahrenheit = config.portable.resolvedTemperatureUnit() == TemperatureUnit.FAHRENHEIT,
        onBack = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
        onPreviousDay = date.minusDays(1).takeIf { it.year >= 1 }?.let { before -> { step(before) } },
        onNextDay = date.plusDays(1).takeIf { date < clock.today }?.let { after -> { step(after) } },
        onAdd = {
            if (isCurrentEntryRoute(binding, route)) {
                pendingComposerLaunch = ComposerLaunch.OnDay(date)
                navigation.navigate(KladdeRoute.Home)
            }
        },
        onOpenEntry = { id -> open(KladdeRoute.EntryDetail(id)) },
        onOpenPerson = { id -> open(KladdeRoute.PersonDetail(id)) },
        onOpenTag = { id -> open(KladdeRoute.TagDetail(id)) },
        onOpenMood = openStoredMood,
        onRetry = { retry++ },
        onOpenMap = openDayMap,
        mapHeader =
            if (dayMapPoints.isNotEmpty()) {
                {
                    DayMapHeader(
                        points = dayMapPoints,
                        tileSession = mapTiles,
                        onOpenFullMap = openDayMap,
                    )
                }
            } else {
                null
            },
        onOpenSource = openCalendarRow,
        libraryCount = { DayLibraryCount(photos) },
        libraryPhoto = { row, time -> DayLibraryPhotoRow(gallery, photos, row, time) },
        libraryPaging = { DayPhotoPaging(photos, gallery, current) },
        healthRow = { row ->
            DayHealthRow(row, healthSnapshot, clock.zone, config.portable.use24HourClockOverride)
        },
        healthNotices = {
            HealthAvailabilityNotices(
                snapshot = healthSnapshot,
                onOpenHealthSettings = { _ -> open(KladdeRoute.SourcesSettings) },
            )
        },
        weatherContent = { saved ->
            DayWeather(
                day = initial.request,
                places = saved.weatherPlaces,
                consent = binding.sourceConsent,
                unit = config.portable.resolvedTemperatureUnit(),
                routeIsCurrent = current,
                sharedSession = binding.weather,
            )
        },
    )
    DayGalleryViewer(
        gallery,
        photos,
        current,
        attach = { photo, viewerCurrent ->
            gallery.withCurrentReference(initial.request, photo) { uri ->
                binding.newComposer.attachGalleryPhoto(date, viewerCurrent) { draft ->
                    val intake = PhotoIntake(binding.database, binding.vault)
                    val request = intake.begin(draft, PhotoSource.PICKER) ?: return@attachGalleryPhoto false
                    try {
                        intake.attachSelected(request, contentResolver, listOf(uri)).singleOrNull() is PhotoItem.Attached
                    } finally {
                        request.cancel()
                    }
                }
            } ?: GalleryAttachment.UNAVAILABLE
        },
        onAttached = { open(KladdeRoute.Composer) },
    )
    moodOverlay()
    return
}

@Composable
internal fun MainActivity.SearchRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    config: JournalSettings,
) {
    fun open(destination: KladdeRoute) {
        if (isCurrentEntryRoute(binding, route)) navigation.navigate(destination)
    }
    SearchScreen(
        binding.searchRepository,
        binding.search,
        SearchActions(
            openEntry = { open(KladdeRoute.EntryDetail(it)) },
            openPerson = { open(KladdeRoute.PersonDetail(it)) },
            openTag = { open(KladdeRoute.TagDetail(it)) },
            openRecording = { entryId, mediaId -> open(KladdeRoute.EntryRecording(entryId, mediaId)) },
            close = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
        ),
    )
    return
}

@Composable
internal fun MainActivity.MapRouteHost(
    route: KladdeRoute.MapView,
    binding: OwnerSettingsSession,
    config: JournalSettings,
    mapCameras: MapCameraStore,
    mapTiles: MapTileSession?,
) {
    key(binding, route) {
        val mapScope = MapScope.fromRoute(route)
        val repository = remember(binding) { MapRepository(binding.database, binding.vault) }
        val pointsFlow = remember(repository, mapScope) { repository.observePoints(mapScope) }
        val namedPages =
            remember(repository, mapScope) {
                { cursor: NamedPlaceCursor? -> repository.observeNamedPlaces(mapScope, cursor) }
            }
        val visitCollectionState by binding.visitStatus.collectAsState()
        MapScreen(
            scope = mapScope,
            pointsFlow = pointsFlow,
            tileSession = mapTiles,
            cameraStore = mapCameras,
            onClose = {
                if (isCurrentEntryRoute(binding, route)) navigation.back()
            },
            onOpenEntry = { id ->
                if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.EntryDetail(id))
            },
            onOpenPhoto = { entryId, mediaId ->
                if (isCurrentEntryRoute(binding, route)) {
                    navigation.navigate(KladdeRoute.EntryPhoto(entryId, mediaId))
                }
            },
            onOpenSources = {
                if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.SourcesSettings)
            },
            visitCollectionActive = visitCollectionState == VisitCollectionStatus.PASSIVE_ONLY,
            onStopVisits = { changeSource(JournalSource.VISITS, false) },
            onClearVisits = ::clearSavedVisits,
            namedPages = namedPages,
        )
    }
    return
}
