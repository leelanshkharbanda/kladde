package com.kladde.app.detail

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kladde.app.R
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.audio.VoicePlayback
import com.kladde.app.cloudspeech.CloudSpeechController
import com.kladde.app.cloudspeech.CloudTranscriptControls
import com.kladde.app.cloudspeech.VoiceTranscriptPanel
import com.kladde.app.cloudspeech.cloudTranscriptStatusText
import com.kladde.app.cloudspeech.isCloudTranscriptEngine
import com.kladde.app.database.MediaKind
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.KladdePlush
import com.kladde.app.design.KladdePlushArt
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import com.kladde.app.design.MoodFaceReactive
import com.kladde.app.design.moodLabelRes
import com.kladde.app.design.pressScale
import com.kladde.app.design.sheetBackdropDepth
import com.kladde.app.entries.DeleteResult
import com.kladde.app.entries.DeletionImpact
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.feed.rememberFeedClock
import com.kladde.app.links.JournalEntryLinks
import com.kladde.app.links.JournalLink
import com.kladde.app.links.LinkPreviewSession
import com.kladde.app.maps.EntryPlaceMapHeader
import com.kladde.app.maps.MapTileSession
import com.kladde.app.media.MediaRepository
import com.kladde.app.photos.PhotoThumbnail
import com.kladde.app.photos.PhotoViewerDialog
import com.kladde.app.social.EntryBookmarkAction
import com.kladde.app.social.EntryBookmarkMenuItem
import com.kladde.app.social.EntryPhotoShareHost
import com.kladde.app.social.EntryPhotoSharePreview
import com.kladde.app.social.EntryPhotoSharePreviewSheet
import com.kladde.app.social.EntrySharePreview
import com.kladde.app.social.EntryTextShareHost
import com.kladde.app.social.EntryTextSharePreviewSheet
import com.kladde.app.social.EntryThread
import com.kladde.app.social.ReplyThread
import com.kladde.app.social.SocialRepository
import com.kladde.app.social.TextShareConfirmation
import com.kladde.app.speech.PickedOfflineModel
import com.kladde.app.speech.PublishedClipTranscript
import com.kladde.app.speech.VaultSpeech
import com.kladde.app.speech.VoskPack
import com.kladde.app.tagging.EntryTagEditSheet
import com.kladde.app.tagging.TagOption
import com.kladde.app.tagging.TagPills
import com.kladde.app.tagging.TaggingRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private sealed interface DetailLoad {
    data object Loading : DetailLoad

    data object Missing : DetailLoad

    data object Failed : DetailLoad

    data class Ready(
        val data: DetailEntry,
        val followUpRootId: String?,
    ) : DetailLoad
}

private sealed interface DetailAction {
    data object ReadingDeletion : DetailAction

    data object Bookmarking : DetailAction

    data object Tags : DetailAction

    data object Information : DetailAction

    data class Copy(
        val text: String,
    ) : DetailAction

    data class Share(
        val gate: TextShareConfirmation,
        val revision: Int,
        val preview: EntrySharePreview,
    ) : DetailAction

    data object OpeningShare : DetailAction

    data class PhotoShare(
        val host: EntryPhotoShareHost,
        val mediaId: String,
        val preview: EntryPhotoSharePreview,
    ) : DetailAction

    data object OpeningPhotoShare : DetailAction

    data class Delete(
        val impact: DeletionImpact,
        val changed: Boolean = false,
    ) : DetailAction

    data object Deleting : DetailAction
}

@Composable
internal fun EntryDetailScreen(
    entryId: String,
    repository: DetailRepository,
    entries: EntriesRepository,
    onClose: () -> Unit,
    onEdit: (entryId: String) -> Unit,
    use24Hours: Boolean? = null,
    social: SocialRepository? = null,
    onOpenRelatedEntry: ((String) -> Unit)? = null,
    onReply: ((String) -> Unit)? = null,
    textShare: EntryTextShareHost? = null,
    photoShare: EntryPhotoShareHost? = null,
    media: MediaRepository? = null,
    tagging: TaggingRepository? = null,
    onOpenPerson: ((String) -> Unit)? = null,
    voiceNotes: VaultVoiceNotes? = null,
    cloudSpeech: CloudSpeechController? = null,
    onOpenSourceSettings: (() -> Unit)? = null,
    speech: VaultSpeech? = null,
    pickedOfflineModel: PickedOfflineModel? = null,
    onChooseOfflineModel: (entryId: String, linkedRecordingId: String, pack: VoskPack) -> Boolean = { _, _, _ -> false },
    onClearPickedOfflineModel: (PickedOfflineModel) -> Unit = {},
    onOpenMood: ((entryId: String, savedDay: String) -> Unit)? = null,
    linkPreviews: LinkPreviewSession? = null,
    onOpenLink: ((JournalLink) -> Boolean)? = null,
    onOpenTag: ((String) -> Unit)? = null,
    requestedRecordingId: String? = null,
    mapTiles: MapTileSession? = null,
    onOpenMap: (() -> Unit)? = null,
    onOpenDay: ((String) -> Unit)? = null,
    author: String? = null,
): Unit =
    key(repository, entryId) {
        var attempt by remember { mutableStateOf(0) }
        val load by key(attempt, entries, onReply != null, social != null) {
            produceState<DetailLoad>(DetailLoad.Loading) {
                try {
                    val followUp =
                        if (onReply != null && social != null) {
                            entries.observeRecoverableFollowUp(entryId).catch {
                                if (it is CancellationException) throw it
                                emit(null)
                            }
                        } else {
                            flowOf(null)
                        }
                    repository
                        .observe(entryId)
                        .combine(followUp) { data, rootId ->
                            if (data == null) {
                                DetailLoad.Missing
                            } else {
                                DetailLoad.Ready(data, rootId?.takeIf { it == (data.entry.parentId ?: data.entry.id) })
                            }
                        }.collect { value = it }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    value = DetailLoad.Failed
                }
            }
        }
        val data = (load as? DetailLoad.Ready)?.data
        val followUpRootId = (load as? DetailLoad.Ready)?.followUpRootId
        LaunchedEffect(load, pickedOfflineModel, speech, voiceNotes, entryId) {
            val pending = pickedOfflineModel ?: return@LaunchedEffect
            val unmountable =
                when (val state = load) {
                    DetailLoad.Loading -> {
                        false
                    }

                    DetailLoad.Missing, DetailLoad.Failed -> {
                        true
                    }

                    is DetailLoad.Ready -> {
                        speech == null ||
                            !speech.isOpen ||
                            voiceNotes == null ||
                            pending.entryId != entryId ||
                            state.data.attachments.none {
                                it.id == pending.linkedRecordingId && it.kind == MediaKind.AUDIO.code
                            }
                    }
                }
            if (unmountable) onClearPickedOfflineModel(pending)
        }
        val entryTags by produceState(emptyList<TagOption>(), tagging, entryId) {
            if (tagging == null) return@produceState
            try {
                tagging.observeEntryTags(entryId).collect { value = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                value = emptyList()
            }
        }
        val related by produceState<Result<ReplyThread?>?>(null, social) {
            val repo = social ?: return@produceState
            try {
                repo.observeThread(entryId).collect { value = Result.success(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                value = Result.failure(failure)
            }
        }
        val thread =
            related?.getOrNull()?.takeIf { current ->
                data?.entry?.let { it.id == current.selected.id && it.parentId == current.selected.parentId } == true
            }
        val currentContext = LocalContext.current
        val scope = rememberCoroutineScope()
        val currentShareHost by rememberUpdatedState(textShare)
        val currentPhotoShareHost by rememberUpdatedState(photoShare)
        val savedEntry by rememberUpdatedState(data?.entry)
        val shareGate =
            remember(textShare) {
                textShare?.let { host ->
                    TextShareConfirmation { scope.isActive && currentShareHost === host && host.isCurrent() }
                }
            }
        DisposableEffect(shareGate) { onDispose { shareGate?.close() } }
        DisposableEffect(photoShare) { onDispose { photoShare?.close() } }
        var menu by remember { mutableStateOf(false) }
        var action by remember { mutableStateOf<DetailAction?>(null) }
        var feedback by remember { mutableStateOf<Int?>(null) }
        var viewerIndex by remember { mutableStateOf<Int?>(null) }
        val busy =
            action == DetailAction.ReadingDeletion || action == DetailAction.Deleting ||
                action == DetailAction.Bookmarking || action == DetailAction.OpeningPhotoShare

        fun dismissShare(shown: DetailAction.Share) {
            if (action !== shown) return
            shown.gate.cancel(shown.preview)
            action = null
        }

        fun dismissPhotoShare(shown: DetailAction.PhotoShare) {
            if (action !== shown) return
            shown.host.cancel((shown.preview as? EntryPhotoSharePreview.Ready)?.confirmation)
            action = null
        }

        val photoOffer = action as? DetailAction.PhotoShare
        val photoStillLinked =
            photoOffer?.let { offer ->
                offer.host === currentPhotoShareHost && data?.attachments?.any { it.id == offer.mediaId } == true
            } ?: true
        LaunchedEffect(photoOffer, photoStillLinked) {
            if (photoOffer != null && !photoStillLinked) dismissPhotoShare(photoOffer)
        }

        fun previewPhotoShare(mediaId: String) {
            if (action != null) return
            val host = currentPhotoShareHost ?: return
            if (!host.isCurrent()) return
            feedback = null
            val loading = DetailAction.PhotoShare(host, mediaId, EntryPhotoSharePreview.Loading)
            action = loading
            scope.launch {
                try {
                    val prepared = host.prepare(entryId, mediaId)
                    if (action !== loading || !host.isCurrent()) {
                        host.cancel(prepared)
                        return@launch
                    }
                    val preview =
                        if (prepared != null) {
                            EntryPhotoSharePreview.Ready(mediaId, prepared)
                        } else {
                            EntryPhotoSharePreview.Unavailable
                        }
                    action = DetailAction.PhotoShare(host, mediaId, preview)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (action === loading) {
                        action = DetailAction.PhotoShare(host, mediaId, EntryPhotoSharePreview.Unavailable)
                    }
                }
            }
        }

        fun confirmPhotoShare(
            offer: DetailAction.PhotoShare,
            shown: EntryPhotoSharePreview.Ready,
        ) {
            if (action !== offer || shown !== offer.preview) return
            val host = currentPhotoShareHost
            if (host !== offer.host || !host.isCurrent()) {
                dismissPhotoShare(offer)
                return
            }
            feedback = null
            action = DetailAction.OpeningPhotoShare
            scope.launch {
                try {
                    if (!host.onConfirmed(shown.confirmation) && host.isCurrent()) {
                        feedback = R.string.social_photo_share_unavailable
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (host.isCurrent()) feedback = R.string.social_photo_share_unavailable
                } finally {
                    if (action == DetailAction.OpeningPhotoShare) action = null
                }
            }
        }

        val shareOffer = action as? DetailAction.Share
        val visibleShare =
            shareOffer?.takeIf {
                val text = it.preview as? EntrySharePreview.TextOnly
                val entry = savedEntry
                entry != null && it.gate === shareGate && it.revision == entry.revision &&
                    (text == null || text.text == entry.body)
            }
        LaunchedEffect(shareOffer, visibleShare) {
            if (shareOffer != null && visibleShare == null) dismissShare(shareOffer)
        }

        fun previewShare() {
            if (action != null) return
            val entry = savedEntry ?: return
            val gate = shareGate ?: return
            val request = gate.request() ?: return
            val preview = gate.present(request, entry.body) ?: EntrySharePreview.Unavailable
            action = DetailAction.Share(gate, entry.revision, preview)
        }

        fun confirmShare(
            offer: DetailAction.Share,
            shown: EntrySharePreview.TextOnly,
        ) {
            if (action !== offer || shown !== offer.preview) return
            val entry = savedEntry
            val host = currentShareHost
            if (entry == null || offer.revision != entry.revision || shown.text != entry.body || host == null) {
                dismissShare(offer)
                return
            }
            val exact = offer.gate.consume(shown)
            if (exact == null) {
                action = null
                return
            }
            feedback = null
            action = DetailAction.OpeningShare
            scope.launch {
                try {
                    if (!host.onConfirmed(offer.revision, exact) && host.isCurrent()) {
                        feedback = R.string.social_share_unavailable
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (host.isCurrent()) feedback = R.string.social_share_unavailable
                } finally {
                    if (action == DetailAction.OpeningShare) action = null
                }
            }
        }

        fun setBookmark(
            id: String,
            bookmarked: Boolean,
        ) {
            val repo = social ?: return
            if (id != entryId || action != null) return
            feedback = null
            action = DetailAction.Bookmarking
            scope.launch {
                try {
                    if (!repo.setBookmark(id, bookmarked)) feedback = R.string.detail_unavailable
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    feedback = R.string.social_bookmark_failed
                } finally {
                    if (action == DetailAction.Bookmarking) action = null
                }
            }
        }

        fun loadDeletion(confirmed: DetailAction.Delete? = null) {
            if (action !== confirmed) return
            feedback = null
            action = if (confirmed == null) DetailAction.ReadingDeletion else DetailAction.Deleting
            scope.launch {
                try {
                    if (confirmed != null) {
                        when (entries.deleteConfirmed(confirmed.impact)) {
                            DeleteResult.DELETED -> {
                                Toast.makeText(currentContext, R.string.detail_deleted, Toast.LENGTH_SHORT).show()
                                onClose()
                                return@launch
                            }

                            DeleteResult.NOT_FOUND -> {
                                action = null
                                return@launch
                            }

                            DeleteResult.CONFIRM_AGAIN -> {
                                Unit
                            }
                        }
                    }
                    val impact = entries.deletionImpact(entryId)
                    action = impact?.let { DetailAction.Delete(it, changed = confirmed != null) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    action = null
                    feedback = R.string.detail_delete_error
                }
            }
        }

        BackHandler(enabled = busy) {}
        Column(
            Modifier
                .fillMaxSize()
                .sheetBackdropDepth(action is DetailAction.Copy || action is DetailAction.Delete)
                .background(KladdeTheme.colors.canvas)
                .safeDrawingPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier
                    .widthIn(max = KladdeSpacing.maxContentWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = KladdeSpacing.screenGutter, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onClose, enabled = !busy, modifier = Modifier.heightIn(min = KladdeSpacing.minTouchTarget)) {
                        DesignGlyph(DesignIcon.Back, size = 18.dp, color = KladdeTheme.colors.mainText)
                        Text(
                            stringResource(R.string.action_back),
                            Modifier.padding(start = 6.dp),
                            style = KladdeTheme.typography.rowTitle,
                            color = KladdeTheme.colors.mainText,
                        )
                    }
                    if (data != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val editSource = remember { MutableInteractionSource() }
                            val editLabel = stringResource(R.string.detail_edit)
                            Box(
                                Modifier
                                    .size(KladdeSpacing.minTouchTarget)
                                    .pressScale(editSource, tick = true)
                                    .clip(CircleShape)
                                    .clickable(
                                        interactionSource = editSource,
                                        enabled = action == null,
                                        role = Role.Button,
                                        onClick = { onEdit(data.entry.id) },
                                    ).semantics { contentDescription = editLabel },
                                contentAlignment = Alignment.Center,
                            ) {
                                DesignGlyph(DesignIcon.Edit, size = 18.dp, color = KladdeTheme.colors.mainText)
                            }
                            Box {
                                val menuSource = remember { MutableInteractionSource() }
                                val menuLabel = stringResource(R.string.feed_entry_options)
                                Box(
                                    Modifier
                                        .size(KladdeSpacing.minTouchTarget)
                                        .pressScale(menuSource, tick = true)
                                        .clip(CircleShape)
                                        .clickable(
                                            interactionSource = menuSource,
                                            enabled = action == null,
                                            role = Role.Button,
                                            onClick = { menu = true },
                                        ).semantics { contentDescription = menuLabel },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("⋯", style = KladdeTheme.typography.section, color = KladdeTheme.colors.mainText)
                                }
                                if (menu) {
                                    DropdownMenu(expanded = true, onDismissRequest = { menu = false }, shape = RoundedCornerShape(18.dp)) {
                                        DropdownMenuItem(text = { Text(stringResource(R.string.detail_edit)) }, onClick = {
                                            menu = false
                                            onEdit(data.entry.id)
                                        })
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.composer_group_details)) },
                                            onClick = {
                                                menu = false
                                                action = DetailAction.Information
                                            },
                                        )
                                        if (tagging != null) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.tag_edit)) },
                                                onClick = {
                                                    menu = false
                                                    action = DetailAction.Tags
                                                },
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.detail_copy)) },
                                            enabled = data.copyText != null,
                                            onClick = {
                                                menu = false
                                                action = data.copyText?.let { DetailAction.Copy(it) }
                                            },
                                        )
                                        val replyRootId = followUpRootId ?: thread?.root?.id
                                        if (replyRootId != null && onReply != null) {
                                            DropdownMenuItem(
                                                text = {
                                                    val label =
                                                        if (followUpRootId != null) {
                                                            R.string.social_continue_follow_up
                                                        } else {
                                                            R.string.social_add_follow_up
                                                        }
                                                    Text(stringResource(label))
                                                },
                                                enabled = action == null,
                                                onClick = {
                                                    menu = false
                                                    onReply(replyRootId)
                                                },
                                            )
                                        }
                                        if (social != null) {
                                            EntryBookmarkMenuItem(data.entry, action == null) { id, bookmarked ->
                                                menu = false
                                                setBookmark(id, bookmarked)
                                            }
                                        }
                                        if (shareGate != null) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.social_preview_share)) },
                                                enabled = action == null,
                                                onClick = {
                                                    menu = false
                                                    previewShare()
                                                },
                                            )
                                        }
                                        DropdownMenuItem(text = { Text(stringResource(R.string.detail_delete)) }, onClick = {
                                            menu = false
                                            loadDeletion()
                                        })
                                    }
                                }
                            }
                        }
                    }
                }
                when (val state = load) {
                    DetailLoad.Loading -> {
                        CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                    }

                    DetailLoad.Missing -> {
                        DetailHeading(stringResource(R.string.detail_unavailable))
                    }

                    DetailLoad.Failed -> {
                        DetailHeading(stringResource(R.string.detail_load_error))
                        TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.action_retry)) }
                    }

                    is DetailLoad.Ready -> {
                        if (requestedRecordingId != null) {
                            val position =
                                state.data.attachments.indexOfFirst {
                                    it.id == requestedRecordingId && it.kind == MediaKind.AUDIO.code
                                }
                            val notice =
                                when {
                                    position < 0 -> stringResource(R.string.search_recording_removed)
                                    voiceNotes == null -> stringResource(R.string.search_recording_unavailable, position + 1)
                                    else -> null
                                }
                            notice?.let { Text(it, color = KladdeTheme.colors.secondaryText) }
                        }
                        val entry = state.data.entry
                        EntryDetailContent(
                            state.data,
                            use24Hours,
                            onSharePhoto = if (photoShare != null) ::previewPhotoShare else null,
                            entryActionsEnabled = action == null,
                            media = media,
                            voiceNotes = voiceNotes,
                            cloudSpeech = cloudSpeech,
                            onOpenSourceSettings = onOpenSourceSettings,
                            requestedRecordingId = requestedRecordingId,
                            speech = speech,
                            pickedOfflineModel = pickedOfflineModel,
                            onChooseOfflineModel = onChooseOfflineModel,
                            onClearPickedOfflineModel = onClearPickedOfflineModel,
                            onOpenPerson = onOpenPerson,
                            linkPreviews = linkPreviews,
                            onOpenLink = onOpenLink,
                            onInspectPhoto = if (media != null) { index -> viewerIndex = index } else null,
                            onOpenMood = onOpenMood?.takeIf { action == null }?.let { open -> { open(entry.id, entry.localDay) } },
                            mapTiles = mapTiles,
                            onOpenMap = onOpenMap?.takeIf { action == null },
                            onOpenDay = onOpenDay?.let { open -> { open(entry.localDay) } },
                            author = author,
                            onResumeFollowUp = followUpRootId?.let { rootId -> onReply?.let { reply -> { reply(rootId) } } },
                        )
                        TagPills(
                            entryTags,
                            onOpen = if (action != null) null else onOpenTag ?: tagging?.let { { _ -> action = DetailAction.Tags } },
                        )
                        if ((followUpRootId == null && thread != null && onReply != null) || social != null) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (followUpRootId == null && thread != null && onReply != null) {
                                    TextButton(
                                        onClick = { onReply(thread.root.id) },
                                        enabled = action == null,
                                        modifier = Modifier.heightIn(min = KladdeSpacing.minTouchTarget),
                                    ) {
                                        Text(
                                            stringResource(R.string.social_add_follow_up),
                                            style = KladdeTheme.typography.secondary,
                                            color = if (action == null) KladdeTheme.colors.mainText else KladdeTheme.colors.secondaryText,
                                        )
                                    }
                                }
                                if (social != null) EntryBookmarkAction(entry, action == null, ::setBookmark)
                            }
                        }
                        if (onOpenRelatedEntry != null) {
                            if (thread != null) {
                                EntryThread(thread, use24Hours, action == null, onOpenRelatedEntry)
                            } else if (related?.isFailure == true) {
                                Text(
                                    stringResource(R.string.social_thread_failed),
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        }
                    }
                }
                val status =
                    when (action) {
                        DetailAction.ReadingDeletion -> R.string.detail_checking_deletion
                        DetailAction.Deleting -> R.string.detail_deleting
                        else -> feedback
                    }
                status?.let {
                    Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
        }

        if (data != null) {
            when (val current = action) {
                DetailAction.Tags -> {
                    if (tagging != null) EntryTagEditSheet(entryId, tagging) { action = null }
                }

                DetailAction.Information -> {
                    AlertDialog(
                        onDismissRequest = { action = null },
                        title = { Text(stringResource(R.string.composer_group_details)) },
                        text = {
                            val locale = LocalConfiguration.current.locales[0]
                            val saved = data.entry
                            val fullDate =
                                LocalDate
                                    .parse(saved.localDay)
                                    .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
                            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(fullDate, style = KladdeTheme.typography.rowTitle, color = KladdeTheme.colors.mainText)
                                Text(
                                    stringResource(
                                        R.string.detail_time_and_zone,
                                        rememberFeedClock(use24Hours).time(saved.minute),
                                        saved.zoneId,
                                    ),
                                    style = KladdeTheme.typography.monoMeta,
                                    color = KladdeTheme.colors.secondaryText,
                                )
                            }
                        },
                        confirmButton = { TextButton(onClick = { action = null }) { Text(stringResource(R.string.action_close)) } },
                    )
                }

                is DetailAction.Copy -> {
                    AlertDialog(
                        onDismissRequest = { action = null },
                        title = { Text(stringResource(R.string.detail_copy)) },
                        text = { Text(current.text, Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) },
                        dismissButton = {
                            TextButton(onClick = { action = null }) { Text(stringResource(R.string.action_cancel)) }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                action = null
                                feedback =
                                    if (copyEntryText(currentContext, current.text)) {
                                        R.string.detail_copied
                                    } else {
                                        R.string.detail_copy_error
                                    }
                            }) { Text(stringResource(R.string.detail_copy_confirm)) }
                        },
                    )
                }

                is DetailAction.Share -> {
                    if (current === visibleShare) {
                        EntryTextSharePreviewSheet(
                            current.preview,
                            onCancel = { dismissShare(current) },
                            onContinue = { shown -> confirmShare(current, shown) },
                        )
                    }
                }

                is DetailAction.PhotoShare -> {
                    if (photoStillLinked) {
                        EntryPhotoSharePreviewSheet(
                            current.preview,
                            onCancel = { dismissPhotoShare(current) },
                            onContinue = { shown -> confirmPhotoShare(current, shown) },
                        )
                    }
                }

                is DetailAction.Delete -> {
                    DeleteEntryDialog(
                        current.impact,
                        current.changed,
                        dismiss = { if (action === current) action = null },
                        confirm = { loadDeletion(current) },
                    )
                }

                else -> {
                    Unit
                }
            }
        }

        val activeViewerIndex = viewerIndex
        val imageIds =
            data
                ?.attachments
                ?.filter { it.kind == MediaKind.IMAGE.code }
                ?.map { it.id }
                .orEmpty()
        if (media != null && activeViewerIndex != null && imageIds.isNotEmpty()) {
            PhotoViewerDialog(
                media = media,
                mediaIds = imageIds,
                initialIndex = activeViewerIndex,
                onClose = { viewerIndex = null },
            )
        }
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EntryDetailContent(
    data: DetailEntry,
    use24Hours: Boolean? = null,
    onSharePhoto: ((String) -> Unit)? = null,
    entryActionsEnabled: Boolean = true,
    media: MediaRepository? = null,
    onInspectPhoto: ((Int) -> Unit)? = null,
    onOpenPerson: ((String) -> Unit)? = null,
    voiceNotes: VaultVoiceNotes? = null,
    cloudSpeech: CloudSpeechController? = null,
    onOpenSourceSettings: (() -> Unit)? = null,
    requestedRecordingId: String? = null,
    speech: VaultSpeech? = null,
    pickedOfflineModel: PickedOfflineModel? = null,
    onChooseOfflineModel: (entryId: String, linkedRecordingId: String, pack: VoskPack) -> Boolean = { _, _, _ -> false },
    onClearPickedOfflineModel: (PickedOfflineModel) -> Unit = {},
    onOpenMood: (() -> Unit)? = null,
    linkPreviews: LinkPreviewSession? = null,
    onOpenLink: ((JournalLink) -> Boolean)? = null,
    mapTiles: MapTileSession? = null,
    onOpenMap: (() -> Unit)? = null,
    onOpenDay: (() -> Unit)? = null,
    author: String? = null,
    onResumeFollowUp: (() -> Unit)? = null,
) {
    val entry = data.entry
    val colors = KladdeTheme.colors
    val type = KladdeTheme.typography
    val locale = LocalConfiguration.current.locales[0]
    val savedDay = remember(entry.localDay) { LocalDate.parse(entry.localDay) }
    val date =
        remember(savedDay, locale) {
            savedDay.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
        }
    val fullDate =
        remember(savedDay, locale) {
            savedDay.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
        }
    val time = rememberFeedClock(use24Hours).time(entry.minute)
    val compactStamp = stringResource(R.string.detail_time_and_zone, date, time)
    val fullStamp =
        stringResource(
            R.string.detail_time_and_zone,
            fullDate,
            stringResource(R.string.detail_time_and_zone, time, entry.zoneId),
        )
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val openDayLabel = stringResource(R.string.memories_open_day)
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(
                        if (onOpenDay == null) {
                            Modifier
                        } else {
                            Modifier
                                .heightIn(min = KladdeSpacing.minTouchTarget)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    role = Role.Button,
                                    enabled = entryActionsEnabled,
                                    onClickLabel = openDayLabel,
                                    onClick = onOpenDay,
                                )
                        },
                    ).semantics { contentDescription = if (author == null) fullStamp else "$author, $fullStamp" },
            verticalArrangement = Arrangement.Center,
        ) {
            if (author != null) BasicText(author, style = type.rowTitle.copy(color = colors.mainText))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                BasicText(
                    compactStamp,
                    Modifier.weight(1f, fill = false),
                    style = type.secondary.copy(color = colors.secondaryText),
                )
                if (onOpenDay != null) DesignGlyph(DesignIcon.Chevron, size = 14.dp, color = colors.secondaryText)
            }
        }
        if (onResumeFollowUp != null) {
            TextButton(
                onClick = onResumeFollowUp,
                enabled = entryActionsEnabled,
                modifier = Modifier.heightIn(min = KladdeSpacing.minTouchTarget),
            ) {
                KladdePlushArt(KladdePlush.Bop, Modifier.size(24.dp))
                Text(
                    stringResource(R.string.social_continue_follow_up),
                    Modifier.padding(start = 6.dp),
                    style = type.secondary,
                    color = colors.secondaryText,
                )
            }
        }
        if (entry.body.isNotBlank()) {
            JournalEntryLinks(
                body = entry.body,
                revision = entry.revision,
                bodyStyle = type.body.copy(fontSize = 16.5.sp, lineHeight = 26.sp),
                bodyColor = colors.mainText,
                enabled = entryActionsEnabled,
                previews = linkPreviews,
                open = onOpenLink,
            )
        }
        if (data.attachments.isNotEmpty()) {
            if (media != null) {
                val imageAttachments = data.attachments.filter { it.kind == MediaKind.IMAGE.code }
                if (imageAttachments.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        imageAttachments.forEachIndexed { imageIndex, attachment ->
                            key(attachment.id) {
                                PhotoThumbnail(
                                    media = media,
                                    mediaId = attachment.id,
                                    description = stringResource(R.string.photo_open_preview, imageIndex + 1),
                                    size = 132.dp,
                                    onClick =
                                        onInspectPhoto?.let { inspect ->
                                            { if (entryActionsEnabled) inspect(imageIndex) }
                                        },
                                )
                            }
                        }
                    }
                }
            }
            if (voiceNotes != null) {
                data.attachments.forEachIndexed { slot, attachment ->
                    if (attachment.kind == MediaKind.AUDIO.code) {
                        key(attachment.id) {
                            val matched = attachment.id == requestedRecordingId
                            val target = remember { BringIntoViewRequester() }
                            LaunchedEffect(matched) {
                                if (matched) {
                                    withFrameNanos { }
                                    target.bringIntoView()
                                }
                            }
                            Column(if (matched) Modifier.bringIntoViewRequester(target) else Modifier) {
                                if (matched) {
                                    Text(
                                        stringResource(R.string.voice_search_recording_match, slot + 1),
                                        color = colors.secondaryText,
                                    )
                                }
                                VoicePlayback(
                                    attachment.id,
                                    attachment.durationMs ?: 0,
                                    open = { voiceNotes.open(attachment.id) },
                                    presentation = voiceNotes,
                                    compact = true,
                                )
                                when {
                                    speech != null && cloudSpeech != null -> {
                                        val sourceStatus by cloudSpeech.sourceStatus.collectAsState()
                                        PublishedClipTranscript(
                                            speech = speech,
                                            entryId = entry.id,
                                            linkedRecordingId = attachment.id,
                                            isExternalEngine = ::isCloudTranscriptEngine,
                                            externalStatus = { row ->
                                                cloudTranscriptStatusText(row, sourceStatus.access)
                                            },
                                            externalControls = { row, active, localActive, showControls ->
                                                CloudTranscriptControls(
                                                    mediaId = attachment.id,
                                                    clipNumber = slot + 1,
                                                    durationMs = attachment.durationMs ?: 0L,
                                                    controller = cloudSpeech,
                                                    transcript = row,
                                                    active = active,
                                                    localActive = localActive,
                                                    enabled = entryActionsEnabled,
                                                    showControls = showControls,
                                                    entryId = entry.id,
                                                    onOpenSourceSettings = onOpenSourceSettings,
                                                )
                                            },
                                            pickedOfflineModel = pickedOfflineModel,
                                            onChooseOfflineModel = onChooseOfflineModel,
                                            onClearPickedOfflineModel = onClearPickedOfflineModel,
                                        )
                                    }

                                    speech != null -> {
                                        PublishedClipTranscript(
                                            speech = speech,
                                            entryId = entry.id,
                                            linkedRecordingId = attachment.id,
                                            pickedOfflineModel = pickedOfflineModel,
                                            onChooseOfflineModel = onChooseOfflineModel,
                                            onClearPickedOfflineModel = onClearPickedOfflineModel,
                                        )
                                    }

                                    cloudSpeech != null -> {
                                        VoiceTranscriptPanel(
                                            mediaId = attachment.id,
                                            clipNumber = slot + 1,
                                            durationMs = attachment.durationMs ?: 0L,
                                            controller = cloudSpeech,
                                            compact = true,
                                            enabled = entryActionsEnabled,
                                            entryId = entry.id,
                                            onOpenSourceSettings = onOpenSourceSettings,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                data.attachments
                    .filterNot { voiceNotes != null && it.kind == MediaKind.AUDIO.code }
                    .forEachIndexed { index, attachment ->
                        val label =
                            when (attachment.kind) {
                                MediaKind.IMAGE.code -> R.string.detail_photo_slot
                                MediaKind.AUDIO.code -> R.string.detail_audio_slot
                                else -> R.string.detail_unavailable_slot
                            }
                        if (attachment.kind == MediaKind.IMAGE.code && onSharePhoto != null) {
                            val actionLabel = stringResource(R.string.social_preview_photo_slot, index + 1)
                            MetadataPill(
                                stringResource(R.string.social_share_photo_slot, index + 1),
                                modifier =
                                    Modifier
                                        .heightIn(min = KladdeSpacing.minTouchTarget)
                                        .clickable(
                                            enabled = entryActionsEnabled,
                                            role = Role.Button,
                                            onClickLabel = actionLabel,
                                        ) { onSharePhoto(attachment.id) }
                                        .semantics { contentDescription = actionLabel },
                            )
                        } else {
                            MetadataPill(stringResource(label, index + 1))
                        }
                    }
            }
        }
        if (data.mentions.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                data.mentions.forEach { mention ->
                    MetadataPill(
                        label = mention.label,
                        onClick = onOpenPerson?.let { open -> { open(mention.personId) } },
                    )
                }
            }
        }
        if (entry.mood != null || data.placeLabel != null) {
            FlowRow(
                modifier = Modifier.padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                entry.mood?.let { mood ->
                    Row(
                        modifier =
                            if (onOpenMood == null) {
                                Modifier
                            } else {
                                Modifier
                                    .heightIn(min = KladdeSpacing.minTouchTarget)
                                    .clickable(role = Role.Button, onClick = onOpenMood)
                            },
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MoodFaceReactive(mood, size = 22.dp, announce = false)
                        BasicText(
                            text = stringResource(moodLabelRes(mood)),
                            style = type.rowTitle.copy(color = colors.moodRingColor(mood)),
                        )
                    }
                }
                data.placeLabel?.let { place ->
                    val label =
                        if (data.placeApproximate) {
                            stringResource(R.string.placement_location_with_approximate, place)
                        } else {
                            place
                        }
                    BasicText(
                        text = if (entry.mood != null) "· $label" else label,
                        style = type.secondary.copy(color = colors.secondaryText),
                    )
                }
            }
        }
        if (data.placeLatE7 != null && data.placeLonE7 != null && (mapTiles != null || onOpenMap != null)) {
            EntryPlaceMapHeader(
                latE7 = data.placeLatE7,
                lonE7 = data.placeLonE7,
                label = data.placeLabel,
                tileSession = mapTiles,
                onOpenFullMap = onOpenMap,
            )
        }
    }
}

@Composable
internal fun DetailHeading(text: String) {
    Text(text, Modifier.semantics { heading() }, style = KladdeTheme.typography.section, color = KladdeTheme.colors.mainText)
}

@Composable
private fun DeleteEntryDialog(
    impact: DeletionImpact,
    changed: Boolean,
    dismiss: () -> Unit,
    confirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.detail_delete_title)) },
        text = {
            Column(
                Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(if (changed) R.string.detail_delete_changed else R.string.detail_delete_warning))
                if (impact.affectedDraftCount > 0) {
                    Text(
                        pluralStringResource(
                            R.plurals.detail_deleted_drafts,
                            impact.affectedDraftCount,
                            impact.affectedDraftCount,
                        ),
                    )
                }
                if (impact.survivingReplyCount > 0) {
                    Text(
                        pluralStringResource(
                            R.plurals.detail_surviving_replies,
                            impact.survivingReplyCount,
                            impact.survivingReplyCount,
                        ),
                    )
                }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.action_cancel)) } },
        confirmButton = { TextButton(onClick = confirm) { Text(stringResource(R.string.detail_delete)) } },
    )
}
