package com.kladde.app.feed

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.composer.journalShelfVerticalInset
import com.kladde.app.design.KladdeChooserSheet
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalSheetDepth
import com.kladde.app.design.LocalSheetFraction
import com.kladde.app.design.sheetBackdropDepth
import com.kladde.app.tagging.EntryTagEditSheet
import com.kladde.app.tagging.TaggingRepository
import kotlinx.coroutines.launch

@Immutable
internal data class FeedActions(
    val profile: () -> Unit,
    val search: (() -> Unit)? = null,
    val calendar: (() -> Unit)? = null,
    val compose: (() -> Unit)? = null,
    val openEntry: ((String) -> Unit)? = null,
    val openDay: ((String) -> Unit)? = null,
    val addOnDay: ((String) -> Unit)? = null,
    val mapDay: ((String) -> Unit)? = null,
    val openMood: ((entryId: String, savedDay: String) -> Unit)? = null,
    val openDayMood: ((savedDay: String) -> Unit)? = null,
    val openTag: ((String) -> Unit)? = null,
)

@Stable
private class FeedShelfState {
    var height by mutableIntStateOf(0)
    var collapsed by mutableStateOf(false)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FeedScreen(
    repository: FeedRepository,
    position: FeedPosition,
    generation: String,
    owner: String,
    avatar: ImageBitmap?,
    actions: FeedActions,
    use24Hours: Boolean? = null,
    moodOverlay: (@Composable () -> Unit)? = null,
    editor: (@Composable (collapsed: Boolean, availableHeight: Dp) -> Unit)? = null,
    tagging: TaggingRepository? = null,
    showEmptyWelcome: Boolean = true,
) {
    val controller = remember(repository) { FeedController(repository) }
    val state by controller.state.collectAsState()
    val picker by controller.picker.collectAsState()
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val clock = rememberFeedClock(use24Hours)
    val window = state.window
    val content = remember(window) { window?.items().orEmpty() }
    var visibleRevision by remember(controller) { mutableIntStateOf(-1) }
    val today = clock.today.toString()
    val pull = rememberDayPull(list, today)
    val canPull = window?.hasNewer == false && (content.firstOrNull() as? FeedItem.Header)?.day?.day == today
    val reduced = KladdeTheme.reducedMotion
    val timeline = if (editor == null || window == null || KladdeTheme.preferSolidPanels) null else rememberGraphicsLayer()
    val depth = remember { mutableStateOf(false) }
    val fraction = remember { mutableFloatStateOf(Float.NaN) }
    val shelf = remember(generation) { FeedShelfState() }
    var tagEntryId by remember(repository, generation) { mutableStateOf<String?>(null) }
    val density = LocalDensity.current
    val travel = remember(generation, density) { JournalDragTravel(with(density) { 24.dp.toPx() }) }
    val shelfScroll =
        remember(shelf, pull, travel) {
            object : NestedScrollConnection {
                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (source == NestedScrollSource.UserInput) {
                        val drag = consumed.y.takeUnless { it == 0f } ?: available.y.coerceAtLeast(0f)
                        if (pull.offset > 0f && drag < 0f) {
                            travel.end()
                        } else {
                            travel.move(drag)?.let { shelf.collapsed = it }
                        }
                    }
                    return Offset.Zero
                }

                override suspend fun onPostFling(
                    consumed: Velocity,
                    available: Velocity,
                ): Velocity {
                    travel.end()
                    return Velocity.Zero
                }
            }
        }

    fun currentAnchor(): FeedAnchor? {
        val current = controller.state.value
        if (current.scrollRevision != visibleRevision) {
            return if (current.window == null) position.read(generation) else current.anchor
        }
        return content.visibleAnchor(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
    }

    // A local function reference compares equal even when its captured content changes.
    val latestAnchor by rememberUpdatedState { currentAnchor() }

    fun leaveWithAnchor(navigate: () -> Unit) {
        position.save(generation, latestAnchor())
        navigate()
    }

    val openEntry =
        remember(actions.openEntry) {
            actions.openEntry?.let { open -> { id: String -> leaveWithAnchor { open(id) } } }
        }
    val openMood =
        remember(actions.openMood) {
            actions.openMood?.let { open -> { id: String, day: String -> leaveWithAnchor { open(id, day) } } }
        }
    val openDayMood =
        remember(actions.openDayMood) {
            actions.openDayMood?.let { open -> { day: String -> leaveWithAnchor { open(day) } } }
        }
    val openJump =
        remember(scope, controller) {
            {
                scope.launch { controller.openPicker() }
                Unit
            }
        }
    val toolbarActions =
        remember(actions) {
            actions.copy(
                profile = { leaveWithAnchor(actions.profile) },
                search = actions.search?.let { search -> { leaveWithAnchor(search) } },
                calendar = actions.calendar?.let { calendar -> { leaveWithAnchor(calendar) } },
            )
        }
    val headerActions = remember(actions, openDayMood) { actions.copy(openDayMood = openDayMood) }
    val onEditTags = remember(tagging) { if (tagging != null) { id: String -> tagEntryId = id } else null }

    fun request(event: FeedRequest) {
        scope.launch { controller.load(event, ::currentAnchor) }
    }

    LaunchedEffect(controller, generation) {
        repository.changes.collect { controller.load(FeedRequest.Refresh, latestAnchor) }
    }
    LaunchedEffect(state.scrollRevision, list) {
        if (window != null) {
            val index = content.indexOfAnchor(state.anchor)
            list.scrollToItem(index, state.anchor?.offset ?: 0)
            visibleRevision = state.scrollRevision
        }
    }
    LaunchedEffect(content, state.scrollRevision, visibleRevision, generation) {
        if (visibleRevision != state.scrollRevision) return@LaunchedEffect
        snapshotFlow {
            content.visibleAnchor(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        }.collect { position.save(generation, it) }
    }
    val older = window?.edge(FeedDirection.Older)
    LaunchedEffect(older, content.size, state.failed, visibleRevision) {
        if (older == null || state.failed != null || visibleRevision != state.scrollRevision) return@LaunchedEffect
        snapshotFlow {
            list.layoutInfo.visibleItemsInfo
                .lastOrNull()
                ?.index ?: -1
        }.collect { last ->
            if (last >= content.lastIndex - 3) {
                controller.load(FeedRequest.Extend(FeedDirection.Older, older), latestAnchor)
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .sheetBackdropDepth(depth.value, fraction)
            .background(KladdeTheme.colors.canvas)
            .safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FeedToolbar(
            owner,
            avatar,
            toolbarActions,
            onJump = openJump,
        )
        Box(
            Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (window == null) {
                if (state.failed != null) {
                    KladdeSecondaryButton(
                        stringResource(R.string.feed_retry),
                        { request(FeedRequest.Refresh) },
                        Modifier.align(Alignment.Center),
                    )
                } else {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
            } else {
                LazyColumn(
                    state = list,
                    modifier =
                        Modifier
                            .widthIn(max = KladdeSpacing.maxContentWidth)
                            .fillMaxSize()
                            .recordTimeline(timeline)
                            .then(if (editor != null) Modifier.nestedScroll(shelfScroll) else Modifier)
                            .then(if (canPull) Modifier.nestedScroll(pull) else Modifier)
                            .graphicsLayer { translationY = if (canPull && !reduced) pull.offset else 0f }
                            .testTag("journal-feed"),
                    contentPadding =
                        PaddingValues(
                            start = KladdeSpacing.screenGutter,
                            end = KladdeSpacing.screenGutter,
                            bottom = 8.dp,
                        ),
                ) {
                    content.forEachIndexed { index, item ->
                        when (item) {
                            FeedItem.Newer -> {
                                item(item.key, contentType = "page") {
                                    val edge = window.edge(FeedDirection.Newer)
                                    FeedHistoryActions(
                                        onNewer = { edge?.let { request(FeedRequest.Extend(FeedDirection.Newer, it)) } },
                                        onLatest = { edge?.let { request(FeedRequest.Latest(it)) } },
                                        enabled = state.pending == null && edge != null,
                                    )
                                }
                            }

                            is FeedItem.Header -> {
                                stickyHeader(item.key, contentType = "header") {
                                    FeedDayHeader(
                                        item.day,
                                        clock,
                                        headerActions,
                                        openJump,
                                        pull.takeIf { canPull && item.day.day == today },
                                    )
                                }
                            }

                            is FeedItem.Post -> {
                                item(item.key, contentType = "post") {
                                    FeedEntryRow(
                                        item.row,
                                        clock,
                                        openEntry,
                                        continuesDay = content.getOrNull(index + 1) is FeedItem.Post,
                                        parentQuote = window.parentQuotes[item.row.id],
                                        onOpenMood = openMood,
                                        tags = window.tags[item.row.id].orEmpty(),
                                        attachments = window.attachments[item.row.id],
                                        photoPreview = {
                                            window.photoPreviews[item.row.id]?.let { reference ->
                                                FeedPhotoThumbnail(repository.media, reference)
                                            }
                                        },
                                        onOpenTag = actions.openTag,
                                        onEditTags = onEditTags,
                                    )
                                }
                            }
                        }
                    }
                    if (window.rows.isEmpty() && showEmptyWelcome) {
                        item("empty") {
                            FeedEmpty()
                        }
                    }
                    if (state.pending is FeedRequest.Extend) {
                        item("loading-more") {
                            CircularProgressIndicator(Modifier.padding(12.dp))
                        }
                    }
                    if (editor != null) {
                        item("composer-spacer", contentType = "spacer") {
                            Spacer(
                                Modifier.fillMaxWidth().layout { measurable, constraints ->
                                    val height = shelf.height.coerceIn(0, constraints.maxHeight)
                                    val child = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                                    layout(child.width, height) { child.placeRelative(0, 0) }
                                },
                            )
                        }
                    }
                }
            }
            if (editor != null) {
                CompositionLocalProvider(
                    LocalSheetDepth provides depth,
                    LocalSheetFraction provides fraction,
                    LocalFeedLayer provides timeline,
                ) {
                    FeedComposerOverlay(
                        shelf = shelf,
                        editor = editor,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        val failure = state.failed
        if (window != null && failure != null) {
            KladdeSecondaryButton(stringResource(R.string.feed_retry), { request(failure) })
        }
        if (editor == null) actions.compose?.let { FeedComposerEntryPoint(it) }
    }

    if (moodOverlay != null) {
        CompositionLocalProvider(LocalSheetDepth provides depth, LocalSheetFraction provides fraction) {
            moodOverlay()
        }
    }
    val tagTarget = tagEntryId
    if (tagTarget != null && tagging != null) {
        CompositionLocalProvider(
            LocalSheetDepth provides depth,
            LocalSheetFraction provides fraction,
        ) {
            EntryTagEditSheet(tagTarget, tagging) { tagEntryId = null }
        }
    }

    picker?.let { value ->
        FeedDayPicker(
            value,
            clock,
            state.pending is FeedRequest.Jump,
            onClose = { if (state.pending !is FeedRequest.Jump) controller.picker.value = null },
            onRetry = { scope.launch { controller.openPicker() } },
            onDay = {
                shelf.collapsed = false
                travel.end()
                request(FeedRequest.Jump(it))
            },
        )
    }
}

@Composable
private fun FeedComposerOverlay(
    shelf: FeedShelfState,
    editor: @Composable (collapsed: Boolean, availableHeight: Dp) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.onSizeChanged { shelf.height = it.height }) {
        val height = (maxHeight - journalShelfVerticalInset * 2).coerceAtLeast(0.dp)
        editor(shelf.collapsed, height)
    }
}

@Composable
private fun FeedDayPicker(
    picker: FeedPicker,
    clock: FeedClock,
    jumping: Boolean,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onDay: (String) -> Unit,
) {
    KladdeChooserSheet(title = stringResource(R.string.feed_jump), onCancel = onClose) {
        when (picker) {
            is FeedPicker.Loading -> {
                CircularProgressIndicator()
            }

            FeedPicker.Failed -> {
                KladdeSecondaryButton(stringResource(R.string.feed_retry), onRetry)
            }

            is FeedPicker.Ready -> {
                if (picker.days.isEmpty()) {
                    Text(stringResource(R.string.feed_no_days))
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(picker.days, key = { it }) { day ->
                            KladdeSecondaryButton(clock.date(day), { onDay(day) }, Modifier.fillMaxWidth(), enabled = !jumping)
                        }
                    }
                }
            }
        }
    }
}
