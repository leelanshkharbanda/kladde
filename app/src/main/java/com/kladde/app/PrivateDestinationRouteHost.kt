package com.kladde.app

import android.widget.Toast
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import com.kladde.app.design.KladdeScreenContainer
import com.kladde.app.feed.FeedPosition
import com.kladde.app.importer.RestoreReplacementActions
import com.kladde.app.importer.closeDetachedPreview
import com.kladde.app.media.MediaOwner
import com.kladde.app.mooddetail.MoodRepository
import com.kladde.app.mooddetail.SavedMoodPanel
import com.kladde.app.mooddetail.SavedMoodPanelSheet
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.navigation.UnavailableRouteScreen
import com.kladde.app.navigation.paneTitleRes
import com.kladde.app.people.PeopleNavigationState
import com.kladde.app.profile.StatisticsPosition
import com.kladde.app.restore.ReplacementResult
import com.kladde.app.restore.ReplacementReview
import com.kladde.app.search.SearchFilters
import com.kladde.app.settings.OwnerIdentitySetupScreen
import com.kladde.app.settings.OwnerSettingsSession
import com.kladde.app.settings.OwnerSettingsState
import com.kladde.app.settings.ownerAvatar
import com.kladde.app.tags.AlbumTagNavigationState
import com.kladde.app.vault.AndroidDeviceCredential
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.VaultState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate

internal class ProfileIdentityEditorState(
    private val isCurrentRoute: () -> Boolean,
) {
    var activeToken: Any? by mutableStateOf(null)
        private set

    fun open(): Boolean {
        if (!isCurrentRoute() || activeToken != null) return false
        activeToken = Any()
        return true
    }

    fun isCurrent(token: Any): Boolean = isCurrentRoute() && activeToken === token

    fun close(token: Any): Boolean {
        if (!isCurrent(token)) return false
        activeToken = null
        return true
    }
}

@Composable
internal fun MainActivity.PrivateDestination(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    data: OwnerSettingsState,
    feedPosition: FeedPosition,
    profileScroll: ScrollState,
    tagNavigation: AlbumTagNavigationState,
    statisticsPosition: StatisticsPosition,
    timelineState: TimelineRouteState,
    peopleNavigation: PeopleNavigationState,
) {
    val config = data.settings
    val owner = config.owner
    val defaultName = stringResource(R.string.label_me)
    if (config.needsIdentity || owner == null) {
        key(binding, "owner_identity_setup") {
            KladdeScreenContainer(title = stringResource(R.string.settings_identity_title)) {
                val avatar by ownerAvatar(binding.database.media, owner?.avatarId)
                OwnerIdentitySetupScreen(
                    owner,
                    avatar,
                    data.saving,
                    data.error ?: R.string.settings_photo_failed.takeIf { photoPickerUnavailable },
                    onComplete = { name -> editSettings { it.repository.completeOnboarding(name, defaultName) } },
                    onChoosePhoto = ::chooseOwnerPhoto,
                    onRemovePhoto = {
                        owner?.avatarId?.let { id ->
                            editSettings(failure = R.string.settings_photo_failed) { it.database.media.unlink(MediaOwner.Profile, id) }
                        }
                    },
                )
            }
        }
        return
    }
    val profileEditor =
        remember(binding, route) {
            ProfileIdentityEditorState { isCurrentEntryRoute(binding, route) }
        }
    val isEditingProfile = route == KladdeRoute.Profile && profileEditor.activeToken != null
    val paneKey: Any = if (isEditingProfile) "profile_edit_identity" else route
    val paneTitleRes = if (isEditingProfile) R.string.profile_edit_identity else route.paneTitleRes()
    key(binding, paneKey) {
        KladdeScreenContainer(title = stringResource(paneTitleRes)) {
            fun openSavedHistory(filters: SearchFilters) {
                if (!isCurrentEntryRoute(binding, route)) return
                binding.search.openWithFilters(filters)
                navigation.navigate(KladdeRoute.Search)
            }
            var moodPanel by remember(binding, route, feedPosition) { mutableStateOf<SavedMoodPanel?>(null) }
            val moodScope = rememberCoroutineScope()

            fun canUseMood() = moodScope.isActive && isCurrentEntryRoute(binding, route)

            fun openStoredMood(
                entryId: String?,
                savedDay: String,
            ) {
                if (!canUseMood() || moodPanel != null) return
                val day = runCatching { LocalDate.parse(savedDay) }.getOrNull() ?: return
                moodPanel = if (entryId == null) SavedMoodPanel.Day(day) else SavedMoodPanel.Recorded(day, entryId)
            }
            val moodOverlay: @Composable () -> Unit = {
                moodPanel?.let { shown ->
                    val moods = remember(binding) { MoodRepository(binding.database.moodDao()) }
                    SavedMoodPanelSheet(
                        shown,
                        moods,
                        config.portable.use24HourClockOverride,
                        onOpenEntry = { id ->
                            if (canUseMood() && moodPanel === shown) {
                                moodPanel = null
                                if (route != KladdeRoute.EntryDetail(id)) navigation.navigate(KladdeRoute.EntryDetail(id))
                            }
                        },
                        onOpenDay = { day ->
                            if (canUseMood() && moodPanel === shown && shown is SavedMoodPanel.Recorded && day == shown.day) {
                                moodPanel = SavedMoodPanel.Day(day, backTo = shown)
                            }
                        },
                        onClose = {
                            if (canUseMood() && moodPanel === shown) moodPanel = (shown as? SavedMoodPanel.Day)?.backTo
                        },
                    )
                }
            }
            when (route) {
                KladdeRoute.Home, KladdeRoute.Composer -> {
                    HomeComposerRouteHost(
                        route,
                        binding,
                        config,
                        owner,
                        feedPosition,
                        timelineState.mapTiles,
                        ::openStoredMood,
                        moodOverlay,
                    )
                }

                KladdeRoute.Calendar -> {
                    CalendarRouteHost(route, binding, config, ::openSavedHistory)
                }

                is KladdeRoute.DayDetail -> {
                    DayDetailRouteHost(
                        route,
                        binding,
                        config,
                        owner,
                        timelineState.mapTiles,
                        ::openStoredMood,
                        moodOverlay,
                        timelineState.dayPositions,
                    )
                }

                KladdeRoute.Search -> {
                    SearchRouteHost(route, binding, config)
                }

                is KladdeRoute.EntryDetail, is KladdeRoute.EntryRecording -> {
                    EntryDetailRouteHost(route, binding, config, owner, timelineState.mapTiles, ::openStoredMood, moodOverlay)
                }

                is KladdeRoute.EntryEdit -> {
                    key(binding, route) { EditDestination(route, binding, config.portable, timelineState.mapTiles) }
                }

                is KladdeRoute.EntryReply -> {
                    key(binding, route) { ReplyDestination(route, binding, config.portable, timelineState.mapTiles) }
                }

                KladdeRoute.Settings -> {
                    SettingsRouteHost(route, binding, data, config)
                }

                KladdeRoute.Backup -> {
                    BackupRouteHost(route, binding, config)
                }

                KladdeRoute.Export -> {
                    ExportRouteHost(binding, config)
                }

                KladdeRoute.RemindersSettings -> {
                    RemindersRouteHost(binding, config)
                }

                KladdeRoute.SourcesSettings -> {
                    SourcesSettingsRouteHost(binding, data)
                }

                KladdeRoute.Profile -> {
                    ProfileRouteHost(
                        route,
                        binding,
                        data,
                        config,
                        owner,
                        defaultName,
                        profileScroll,
                        ::openSavedHistory,
                        ::openStoredMood,
                        moodOverlay,
                        profileEditor,
                    )
                }

                KladdeRoute.OnThisDay -> {
                    OnThisDayRouteHost(route, binding, config, timelineState.memoriesPositions)
                }

                KladdeRoute.Statistics -> {
                    StatisticsRouteHost(route, binding, config, statisticsPosition, ::openSavedHistory)
                }

                KladdeRoute.PeopleDirectory -> {
                    PeopleDirectoryRouteHost(binding, peopleNavigation)
                }

                is KladdeRoute.PersonDetail -> {
                    PersonDetailRouteHost(route, binding, config, peopleNavigation, ::openStoredMood, moodOverlay)
                }

                KladdeRoute.TagDirectory -> {
                    TagDirectoryRouteHost(route, binding, tagNavigation)
                }

                is KladdeRoute.TagDetail -> {
                    TagDetailRouteHost(route, binding, config, owner, tagNavigation, ::openStoredMood, moodOverlay)
                }

                KladdeRoute.Bookmarks -> {
                    BookmarksRouteHost(route, binding, config, owner, ::openStoredMood, moodOverlay)
                }

                is KladdeRoute.MapView -> {
                    MapRouteHost(route, binding, config, timelineState.mapCameras, timelineState.mapTiles)
                }

                is KladdeRoute.EntryPhoto -> {
                    EntryPhotoRouteHost(route, binding)
                }

                KladdeRoute.Restore -> {
                    RestoreRouteHost(route, binding)
                }

                else -> {
                    UnavailableRouteScreen(route, navigation::back)
                }
            }
        }
    }
}

internal fun MainActivity.publicRestoreState(): VaultState? {
    if (!initialized || !publicRestore || presentationFailed) return null
    return vaultController.state.value.takeIf { it is VaultState.New || it is VaultState.RecoveryRequired }
}

internal fun MainActivity.finishPublicRestoreSelection() {
    if (!foregroundReady) return
    val state = publicRestoreState() ?: return
    authorizedPublicRestore?.let {
        authorizedPublicRestore = null
        if (it.first == state) restoreDocument = it.second
    }
    val document = waitingPublicRestore ?: return
    waitingPublicRestore = null
    restoreAuthentication =
        lifecycleScope.launch {
            val result =
                AndroidDeviceCredential.authenticate(
                    activity = this@finishPublicRestoreSelection,
                    title = getString(R.string.guard_restore),
                    subtitle = getString(R.string.action_unlock),
                )
            if (publicRestoreState() == state) {
                if (result == AuthResult.Success) {
                    authorizedPublicRestore = state to document
                } else {
                    restoreAuthenticationError = true
                }
            }
            finishPublicRestoreSelection()
        }
}

internal fun MainActivity.closePublicRestore() {
    restoreAuthentication?.cancel()
    waitingPublicRestore = null
    authorizedPublicRestore = null
    restoreDocument = null
    restoreAuthenticationError = false
    publicRestorePickerPending = false
    publicRestore = false
}

internal fun MainActivity.restoreActions(
    firstJournal: Boolean,
    backUpFirst: (() -> Unit)? = null,
) = RestoreReplacementActions(firstJournal, backUpFirst, restoreCoordinator::review, ::submitReplacement)

private fun MainActivity.submitReplacement(review: ReplacementReview): Boolean {
    if (restoringReplacement?.isActive == true || authJob?.isActive == true || !foregroundReady) return false
    val previous = review.previous?.generationId
    if (previous == null && publicRestoreState() != VaultState.New) return false
    if (previous != null && (
            navigation.visible.value.route != KladdeRoute.Restore ||
                ownerSettings.get()?.vault?.generationId != previous
        )
    ) {
        return false
    }

    fun current(): Boolean {
        if (isDestroyed || !foregroundReady || presentationFailed) return false
        return when (val vault = vaultController.state.value) {
            VaultState.New -> {
                previous == null && publicRestore
            }

            is VaultState.Open -> {
                vault.session.generationId == previous &&
                    navigation.visible.value.route == KladdeRoute.Restore
            }

            is VaultState.Locked -> {
                vault.generationId == previous
            }

            else -> {
                false
            }
        }
    }
    restoringReplacement =
        lifecycleScope.launch {
            try {
                val result =
                    restoreCoordinator.install(review, ::current) {
                        val answer =
                            AndroidDeviceCredential.authenticate(
                                activity = this@submitReplacement,
                                title =
                                    getString(
                                        if (previous == null) {
                                            R.string.restore_install_confirm_new
                                        } else {
                                            R.string.restore_install_confirm_replace
                                        },
                                    ),
                                subtitle = getString(R.string.action_unlock),
                            )
                        if (answer != AuthResult.Success) {
                            answer
                        } else {
                            withTimeoutOrNull(15_000) {
                                snapshotFlow { foregroundReady && !presentationFailed }.first { it }
                                answer
                            } ?: AuthResult.Cancelled
                        }
                    }
                if (result != ReplacementResult.NOT_APPLIED) {
                    restoreDocument = null
                    closePublicRestore()
                    navigation.resetAfterRestore()
                    refreshNavigation()
                }
                val message =
                    when (result) {
                        ReplacementResult.NOT_APPLIED -> R.string.restore_install_unchanged
                        ReplacementResult.SELECTED_AWAITING_COLD_OPEN -> R.string.restore_install_unlock_to_verify
                        ReplacementResult.NEEDS_RECOVERY -> R.string.restore_install_check_selection
                    }
                Toast.makeText(this@submitReplacement, message, Toast.LENGTH_LONG).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(this@submitReplacement, R.string.restore_install_check_selection, Toast.LENGTH_LONG).show()
            } finally {
                closeDetachedPreview(review.preview)
                restoreDocument = null
            }
        }
    return true
}
