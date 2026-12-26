package com.kladde.app

import android.content.ActivityNotFoundException
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.kladde.app.audio.VoiceComposerControls
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.ComposerLaunch
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.database.ProfileEntity
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.detail.EntryEditScreen
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.feed.FeedActions
import com.kladde.app.feed.FeedPosition
import com.kladde.app.feed.FeedRepository
import com.kladde.app.feed.FeedScreen
import com.kladde.app.links.LinkPreviewSession
import com.kladde.app.links.openJournalBrowser
import com.kladde.app.maps.MapTileSession
import com.kladde.app.mentions.MentionPerson
import com.kladde.app.mentions.observeMentionPeople
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.navigation.UnavailableRouteScreen
import com.kladde.app.photos.CameraConsentDialog
import com.kladde.app.photos.PhotoIntake
import com.kladde.app.photos.PhotoMetadata
import com.kladde.app.photos.PhotoViewerDialog
import com.kladde.app.photos.mergePhotoMetadata
import com.kladde.app.placement.CurrentLocationAccess
import com.kladde.app.placement.CurrentLocationResult
import com.kladde.app.settings.JournalSettings
import com.kladde.app.settings.OwnerSettingsSession
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.settings.decodeAvatarBitmap
import com.kladde.app.settings.ownerAvatar
import com.kladde.app.social.EntryPhotoShareHost
import com.kladde.app.social.EntryReplyScreen
import com.kladde.app.social.EntryTextShareHost
import com.kladde.app.social.PhotoShareConfirmation
import com.kladde.app.social.PreparedSharePhoto
import com.kladde.app.social.SharedPhotoProvider
import com.kladde.app.social.SocialRepository
import com.kladde.app.social.entryPhotoChooser
import com.kladde.app.social.entryTextChooser
import com.kladde.app.speech.OFFLINE_MODEL_MIME_TYPES
import com.kladde.app.speech.PickedOfflineModel
import com.kladde.app.speech.VoskPack
import com.kladde.app.speech.canDeliverOfflineModelPick
import com.kladde.app.tagging.TaggingRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicReference

@Composable
internal fun MainActivity.HomeComposerRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    config: JournalSettings,
    owner: ProfileEntity,
    feedPosition: FeedPosition,
    mapTiles: MapTileSession?,
    openStoredMood: (String?, String) -> Unit,
    moodOverlay: @Composable () -> Unit,
) {
    key(binding, route, feedPosition) {
        val repository = remember { FeedRepository(binding.database) }
        val tagging = remember(binding) { TaggingRepository(binding.database) }
        val avatar by ownerAvatar(binding.database.media, owner.avatarId)
        val people by produceState(emptyList<MentionPerson>(), binding) {
            observeMentionPeople(binding.database.peopleDao()).collect { value = it }
        }
        val loadAvatar =
            remember(binding) {
                val media = binding.database.media
                media::decodeAvatarBitmap
            }
        val composer = binding.newComposer
        val showEmptyWelcome by remember(composer) {
            composer.state.map { it.showEmptyWelcome }.distinctUntilChanged()
        }.collectAsState(initial = false)
        FeedScreen(
            repository = repository,
            position = feedPosition,
            generation = binding.vault.generationId,
            owner = owner.name,
            avatar = avatar,
            actions =
                FeedActions(
                    profile = { navigation.navigate(KladdeRoute.Profile) },
                    search = {
                        if (isCurrentEntryRoute(binding, route)) {
                            binding.search.openJournalSearch()
                            navigation.navigate(KladdeRoute.Search)
                        }
                    },
                    calendar = {
                        if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.Calendar)
                    },
                    openEntry = { navigation.navigate(KladdeRoute.EntryDetail(it)) },
                    openMood = openStoredMood,
                    openDayMood = { day -> openStoredMood(null, day) },
                    openDay = { day ->
                        if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.DayDetail(day))
                    },
                    addOnDay =
                        if (route == KladdeRoute.Home) {
                            { day ->
                                if (isCurrentEntryRoute(binding, route)) {
                                    pendingComposerLaunch = ComposerLaunch.OnDay(LocalDate.parse(day))
                                }
                            }
                        } else {
                            null
                        },
                    openTag = { id ->
                        if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.TagDetail(id))
                    },
                    mapDay = { day ->
                        if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.MapView("day", day))
                    },
                ),
            use24Hours = config.portable.use24HourClockOverride,
            moodOverlay = moodOverlay,
            tagging = tagging,
            showEmptyWelcome = showEmptyWelcome,
            editor = { collapsed, availableHeight ->
                DeliverDraftPhotos(binding, route, composer, config.portable.usePhotoTimestamp)
                RenderDraftCamera(binding, route)
                DeliverDraftLocation(binding, route, composer)
                ComposerBar(
                    composer,
                    config.portable,
                    collapsed,
                    availableHeight,
                    launch =
                        if (route == KladdeRoute.Composer) {
                            ComposerLaunch.Quick
                        } else {
                            pendingComposerLaunch
                        },
                    onLaunchHandled = { if (pendingComposerLaunch == it) pendingComposerLaunch = null },
                    openEntry = { id ->
                        if (route == KladdeRoute.Composer) navigation.back()
                        navigation.navigate(KladdeRoute.EntryDetail(id))
                    },
                    openLibrary = { chooseDraftPhotos(binding, route, it) },
                    openCamera = { openDraftCamera(binding, route, it) },
                    media = binding.database.media,
                    voiceNotes = binding.voiceNotes,
                    cloudSpeech = binding.cloudSpeech,
                    onOpenSourceSettings = { navigation.navigate(KladdeRoute.SourcesSettings) },
                    voice =
                        VoiceComposerControls(
                            binding.voiceCapture,
                            start = { startVoice(binding, route, composer) },
                            notice =
                                voiceNotice ?: interruptedVoiceVault
                                    ?.takeIf { !it.isOpen }
                                    ?.let { R.string.voice_capture_failed },
                        ),
                    onRequestCurrentLocation = { requestDraftLocation(binding, route) },
                    onRememberLocationChange = { remember ->
                        editSettings {
                            it.repository.updatePortablePreferences { prefs ->
                                prefs.copy(rememberLocationOnPost = remember)
                            }
                        }
                    },
                    mapTiles = mapTiles,
                    tagging = tagging,
                    people = people,
                    loadAvatar = loadAvatar,
                    homeCapture = route == KladdeRoute.Home,
                )
            },
        )
    }
    return
}

@Composable
internal fun MainActivity.EntryDetailRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    config: JournalSettings,
    owner: ProfileEntity,
    mapTiles: MapTileSession?,
    openStoredMood: (String?, String) -> Unit,
    moodOverlay: @Composable () -> Unit,
) {
    val recording = route as? KladdeRoute.EntryRecording
    val entryId = recording?.entryId ?: (route as KladdeRoute.EntryDetail).entryId
    key(binding, route) {
        val entries = remember(binding) { EntriesRepository(binding.database) }
        val social = remember(binding) { SocialRepository(binding.database) }
        val tagging = remember(binding) { TaggingRepository(binding.database) }
        val scope = rememberCoroutineScope()
        val textShare =
            remember(scope, entries) {
                val isCurrent = { scope.isActive && isCurrentEntryRoute(binding, route) }
                EntryTextShareHost(isCurrent) { revision, text ->
                    if (!isCurrent()) {
                        false
                    } else {
                        val saved = entries.getEntry(entryId)
                        if (saved == null || saved.revision != revision || saved.body != text || !isCurrent()) {
                            false
                        } else {
                            startActivity(entryTextChooser(text))
                            true
                        }
                    }
                }
            }
        val photoShare =
            remember(scope, binding) {
                val isCurrent = { scope.isActive && isCurrentEntryRoute(binding, route) }
                val confirmation =
                    PhotoShareConfirmation(binding.database.mediaDao()) {
                        isCurrent() && it.entryId == entryId
                    }
                EntryPhotoShareHost(
                    isCurrent = isCurrent,
                    prepare = { entryId, mediaId ->
                        val request = confirmation.begin(entryId, mediaId) ?: return@EntryPhotoShareHost null
                        val selected =
                            confirmation.resolve(request) ?: run {
                                confirmation.cancel(request)
                                return@EntryPhotoShareHost null
                            }
                        val prepared =
                            withContext(Dispatchers.IO) {
                                val raw = binding.database.media.readSelectedPublishedPhoto(selected) ?: return@withContext null
                                try {
                                    PreparedSharePhoto.fromSelectedBytes(request, selected, raw)
                                } finally {
                                    raw.fill(0)
                                }
                            }
                        confirmation.present(request, prepared)
                    },
                    cancel = { preview ->
                        if (preview != null) confirmation.cancel(preview.request)
                    },
                    onConfirmed = { preview ->
                        val confirmed = confirmation.confirm(preview) ?: return@EntryPhotoShareHost false
                        val bytes =
                            try {
                                confirmed.copyBytes()
                            } finally {
                                confirmed.clear()
                            } ?: return@EntryPhotoShareHost false
                        val uri =
                            try {
                                SharedPhotoProvider.stage(this@EntryDetailRouteHost, bytes, confirmed.mime)
                            } finally {
                                bytes.fill(0)
                            } ?: return@EntryPhotoShareHost false
                        activeShareUri = uri
                        try {
                            shareLauncher.launch(entryPhotoChooser(uri, confirmed.mime))
                            true
                        } catch (_: ActivityNotFoundException) {
                            SharedPhotoProvider.revoke(this@EntryDetailRouteHost, uri)
                            activeShareUri = null
                            false
                        }
                    },
                    close = confirmation::close,
                )
            }
        val routeVisit by navigation.routeVisit.collectAsState()
        EntryDetailScreen(
            entryId,
            binding.detailRepository,
            entries,
            onClose = {
                if (scope.isActive && isCurrentEntryRoute(binding, route)) navigation.back()
            },
            onEdit = { id ->
                if (id == entryId && scope.isActive && isCurrentEntryRoute(binding, route)) {
                    navigation.navigate(KladdeRoute.EntryEdit(id))
                }
            },
            use24Hours = config.portable.use24HourClockOverride,
            author = owner.name,
            social = social,
            onOpenRelatedEntry = { id ->
                if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                    navigation.navigate(KladdeRoute.EntryDetail(id))
                }
            },
            onReply = { rootId ->
                if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                    navigation.navigate(KladdeRoute.EntryReply(rootId))
                }
            },
            textShare = textShare,
            photoShare = photoShare,
            media = binding.database.media,
            voiceNotes = binding.voiceNotes,
            cloudSpeech = binding.cloudSpeech,
            onOpenSourceSettings = {
                if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                    navigation.navigate(KladdeRoute.SourcesSettings)
                }
            },
            requestedRecordingId = recording?.mediaId,
            speech = binding.speech,
            pickedOfflineModel = currentOfflineModelPick(binding, route, routeVisit),
            onChooseOfflineModel = { targetEntryId, linkedRecordingId, pack ->
                scope.isActive && chooseOfflineModel(route, targetEntryId, linkedRecordingId, pack)
            },
            onClearPickedOfflineModel = offlineModelPick::clearExact,
            linkPreviews = remember(binding) { LinkPreviewSession(binding.sourceConsent) },
            onOpenLink = { link ->
                scope.isActive && isCurrentEntryRoute(binding, route) &&
                    openJournalBrowser(this@EntryDetailRouteHost, link)
            },
            tagging = tagging,
            onOpenTag = { id ->
                if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                    navigation.navigate(KladdeRoute.TagDetail(id))
                }
            },
            onOpenPerson = { personId ->
                if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                    navigation.navigate(KladdeRoute.PersonDetail(personId))
                }
            },
            onOpenMood = openStoredMood,
            onOpenDay = { savedDay ->
                if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                    navigation.navigate(KladdeRoute.DayDetail(savedDay))
                }
            },
            mapTiles = mapTiles,
            onOpenMap = {
                if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                    navigation.navigate(KladdeRoute.MapView("entry", entryId))
                }
            },
        )
        moodOverlay()
    }
    return
}

internal fun MainActivity.currentOfflineModelPick(
    binding: OwnerSettingsSession,
    route: KladdeRoute,
    observedRouteVisit: Long,
): PickedOfflineModel? =
    offlineModelPick.currentFor(
        session = binding,
        generation = binding.vault.generationId,
        routeVisit = maxOf(observedRouteVisit, navigation.routeVisit.value),
        isCurrentRoute = isCurrentEntryRoute(binding, route),
    )

internal fun MainActivity.chooseOfflineModel(
    route: KladdeRoute,
    entryId: String,
    linkedRecordingId: String,
    pack: VoskPack,
): Boolean {
    val active = ownerSettings.get() ?: return false
    if (!isCurrentEntryRoute(active, route)) return false
    val generation = active.vault.generationId
    val expectedRouteVisit = navigation.routeVisit.value
    val contract = ActivityResultContracts.OpenDocument()
    val intent = contract.createIntent(this, OFFLINE_MODEL_MIME_TYPES)
    return openPrivatePicker(intent) { result ->
        val current = ownerSettings.get() ?: return@openPrivatePicker
        if (!canDeliverOfflineModelPick(
                expectedGeneration = generation,
                currentGeneration = current.vault.generationId,
                expectedRouteVisit = expectedRouteVisit,
                currentRouteVisit = navigation.routeVisit.value,
                isCurrentRoute = isCurrentEntryRoute(current, route),
            )
        ) {
            return@openPrivatePicker
        }
        val uri = contract.parseResult(result.resultCode, result.data)
        offlineModelPick.deliver(
            expectedGeneration = generation,
            expectedRouteVisit = expectedRouteVisit,
            currentSession = current,
            currentGeneration = current.vault.generationId,
            currentRouteVisit = navigation.routeVisit.value,
            isCurrentRoute = isCurrentEntryRoute(current, route),
            entryId = entryId,
            linkedRecordingId = linkedRecordingId,
            pack = pack,
            uri = uri,
        )
    }
}

@Composable
internal fun MainActivity.EntryPhotoRouteHost(
    route: KladdeRoute.EntryPhoto,
    binding: OwnerSettingsSession,
) {
    key(binding, route) {
        val linked by produceState<com.kladde.app.database.LinkedPhotoMetadata?>(initialValue = null, binding, route) {
            value =
                try {
                    binding.database.mediaDao().findLinkedPhoto(route.entryId, route.mediaId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
        }
        val current = linked
        if (current != null) {
            PhotoViewerDialog(
                media = binding.database.media,
                mediaIds = listOf(current.mediaId),
                initialIndex = 0,
                onClose = {
                    if (isCurrentEntryRoute(binding, route)) navigation.back()
                },
            )
        } else {
            UnavailableRouteScreen(route) {
                if (isCurrentEntryRoute(binding, route)) navigation.back()
            }
        }
    }
    return
}

@Composable
internal fun MainActivity.DeliverDraftLocation(
    binding: OwnerSettingsSession,
    route: KladdeRoute,
    controller: ComposerController,
) {
    val pending = pendingDraftLocation?.takeIf { it.binding === binding && it.route == route } ?: return
    LaunchedEffect(pending, controller) {
        try {
            val ready = controller.state.first { it.work == null }
            if (!ready.editable || pendingDraftLocation !== pending || !isCurrentEntryRoute(binding, route)) {
                return@LaunchedEffect
            }
            val result =
                if (pending.granted) {
                    CurrentLocationAccess.readCurrent(this@DeliverDraftLocation)
                } else {
                    CurrentLocationResult.PermissionDenied
                }
            val current = controller.state.value
            if (!isCurrentEntryRoute(binding, route) || !current.editable || current.payload !== ready.payload) {
                return@LaunchedEffect
            }
            when (result) {
                is CurrentLocationResult.Found -> {
                    controller.applyManualPlace(result.place)
                }

                CurrentLocationResult.PermissionDenied -> {
                    controller.showPlaceWithNotice(R.string.placement_location_denied)
                }

                CurrentLocationResult.PermissionRequested -> {
                    Unit
                }

                CurrentLocationResult.ProviderUnavailable,
                CurrentLocationResult.Failed,
                -> {
                    controller.showPlaceWithNotice(R.string.placement_location_unavailable)
                }
            }
        } finally {
            if (pendingDraftLocation === pending) pendingDraftLocation = null
        }
    }
}

@Composable
internal fun MainActivity.DeliverDraftPhotos(
    binding: OwnerSettingsSession,
    route: KladdeRoute,
    controller: ComposerController,
    autoUsePhotoTimestamp: Boolean,
) {
    val result = pickedDraftPhotos?.takeIf { it.binding === binding && it.route == route }
    val routeScope = rememberCoroutineScope()
    LaunchedEffect(result, controller) {
        if (result == null || pickedDraftPhotos !== result || !isCurrentEntryRoute(binding, route)) return@LaunchedEffect
        pickedDraftPhotos = null
        val extracted = AtomicReference<PhotoMetadata?>(null)
        val import =
            controller.finishPicker(
                result.request.draftId,
                autoUsePhotoTimestamp = autoUsePhotoTimestamp,
                extractedMetadata = extracted::get,
            ) {
                val batch =
                    routeScope.async {
                        if (!isCurrentEntryRoute(binding, route)) throw CancellationException("Photo editor is no longer current")
                        try {
                            val intake = PhotoIntake(binding.database, binding.vault)
                            val zone = controller.photoMetadataZone()
                            val onMetadata: (PhotoMetadata) -> Unit = { metadata ->
                                extracted.updateAndGet { existing -> mergePhotoMetadata(existing, metadata) }
                            }
                            val items =
                                when (val input = result.input) {
                                    is MainActivity.DraftPhotoInput.Library -> {
                                        intake.attachSelected(result.request, contentResolver, input.uris, zone, onMetadata)
                                    }

                                    is MainActivity.DraftPhotoInput.Camera -> {
                                        listOf(
                                            intake.attachCamera(result.request, input.stream, zone, onMetadata)
                                                ?: throw CancellationException("Camera selection is no longer active"),
                                        )
                                    }
                                }
                            Result.success(items)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            Result.failure(failure)
                        }
                    }
                try {
                    val outcomes = batch.await().getOrThrow()
                    if (!routeScope.isActive || !isCurrentEntryRoute(binding, route)) {
                        throw CancellationException("Photo editor is no longer current")
                    }
                    outcomes
                } finally {
                    batch.cancel()
                }
            }
        import.invokeOnCompletion { result.dispose() }
    }
}

@Composable
internal fun MainActivity.RenderDraftCamera(
    binding: OwnerSettingsSession,
    route: KladdeRoute,
) {
    val active = draftCamera?.takeIf { it.binding === binding && it.route == route } ?: return
    CameraConsentDialog(
        onOpenCamera = { launchDraftCamera(active) },
        onUseLibrary = {
            draftCamera = null
            chooseDraftPhotos(binding, route, active.draft)
        },
        onDismiss = { draftCamera = null },
    )
}

@Composable
internal fun MainActivity.EditDestination(
    route: KladdeRoute.EntryEdit,
    binding: OwnerSettingsSession,
    preferences: PortablePreferences,
    mapTiles: MapTileSession?,
) {
    val entries = remember(binding) { EntriesRepository(binding.database) }
    val scope = rememberEntryComposerScope(binding, route)
    val controller =
        remember(scope, entries) {
            ComposerController(VaultComposerDrafts(entries, DraftSlot.Edit(route.entryId)), scope)
        }

    fun finish(savedId: String? = null) {
        if (!scope.isActive || !isCurrentEntryRoute(binding, route)) return
        scope.cancel()
        navigation.back()
        if (savedId != null && savedId != route.entryId) {
            navigation.navigate(KladdeRoute.EntryDetail(savedId))
        }
    }

    val people by produceState(emptyList<MentionPerson>(), binding) {
        observeMentionPeople(binding.database.peopleDao()).collect { value = it }
    }
    val loadAvatar =
        remember(binding) {
            val media = binding.database.media
            media::decodeAvatarBitmap
        }
    DeliverDraftPhotos(binding, route, controller, preferences.usePhotoTimestamp)
    RenderDraftCamera(binding, route)
    DeliverDraftLocation(binding, route, controller)
    EntryEditScreen(
        route.entryId,
        controller,
        entries,
        preferences,
        onClose = { finish() },
        onSaved = { finish(it) },
        tagging = remember(binding) { TaggingRepository(binding.database) },
        mapTiles = mapTiles,
        openLibrary = { chooseDraftPhotos(binding, route, it) },
        openCamera = { openDraftCamera(binding, route, it) },
        media = binding.database.media,
        voiceNotes = binding.voiceNotes,
        voice =
            VoiceComposerControls(
                binding.voiceCapture,
                start = { startVoice(binding, route, controller) },
                notice = voiceNotice,
                discardOnExit = true,
            ),
        cloudSpeech = binding.cloudSpeech,
        onOpenSourceSettings = {
            if (isCurrentEntryRoute(binding, route)) {
                navigation.navigate(KladdeRoute.SourcesSettings)
            }
        },
        onRequestCurrentLocation = { requestDraftLocation(binding, route) },
        onRememberLocationChange = { remember ->
            editSettings {
                it.repository.updatePortablePreferences { prefs ->
                    prefs.copy(rememberLocationOnPost = remember)
                }
            }
        },
        people = people,
        loadAvatar = loadAvatar,
    )
}

@Composable
internal fun MainActivity.ReplyDestination(
    route: KladdeRoute.EntryReply,
    binding: OwnerSettingsSession,
    preferences: PortablePreferences,
    mapTiles: MapTileSession?,
) {
    val entries = remember(binding) { EntriesRepository(binding.database) }
    EntryReplyScreen(
        route.rootId,
        entries,
        onClose = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
    ) { availableHeight ->
        val scope = rememberEntryComposerScope(binding, route)
        val controller =
            remember(scope, entries) {
                ComposerController(VaultComposerDrafts(entries, DraftSlot.Reply(route.rootId)), scope)
            }
        val state by controller.state.collectAsState()
        LaunchedEffect(state.posted) {
            val receipt = state.posted ?: return@LaunchedEffect
            if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                scope.cancel()
                navigation.back()
                navigation.navigate(KladdeRoute.EntryDetail(receipt.entryId))
            }
        }
        val people by produceState(emptyList<MentionPerson>(), binding) {
            observeMentionPeople(binding.database.peopleDao()).collect { value = it }
        }
        val loadAvatar = remember(binding) { binding.database.media::decodeAvatarBitmap }
        DeliverDraftPhotos(binding, route, controller, preferences.usePhotoTimestamp)
        RenderDraftCamera(binding, route)
        ComposerBar(
            controller,
            preferences,
            collapse = false,
            availableHeight = availableHeight,
            openLibrary = { chooseDraftPhotos(binding, route, it) },
            openCamera = { openDraftCamera(binding, route, it) },
            media = binding.database.media,
            voiceNotes = binding.voiceNotes,
            voice =
                VoiceComposerControls(
                    binding.voiceCapture,
                    start = { startVoice(binding, route, controller) },
                    notice = voiceNotice,
                    discardOnExit = true,
                ),
            people = people,
            loadAvatar = loadAvatar,
            tagging = remember(binding) { TaggingRepository(binding.database) },
            mapTiles = mapTiles,
        )
    }
}

@Composable
internal fun MainActivity.rememberEntryComposerScope(
    binding: OwnerSettingsSession,
    route: KladdeRoute,
): CoroutineScope {
    val scope =
        remember(binding, route) {
            val vaultContext = binding.vault.scope.coroutineContext
            CoroutineScope(vaultContext + SupervisorJob(vaultContext[Job]) + Dispatchers.Main.immediate)
        }
    DisposableEffect(scope) {
        onDispose { scope.cancel() }
    }
    return scope
}
