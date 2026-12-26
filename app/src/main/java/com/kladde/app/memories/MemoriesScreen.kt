package com.kladde.app.memories

import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import com.kladde.app.feed.FeedClock
import com.kladde.app.gallery.MediaStoreDayGallery
import com.kladde.app.gallery.rememberLibraryImage
import com.kladde.app.photos.LoadedPhoto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemoriesScreen(
    anniversary: Anniversary,
    clock: FeedClock,
    postsFlow: Flow<List<AnniversaryPostRow>>,
    gallery: MediaStoreDayGallery,
    isCurrent: () -> Boolean,
    onBack: () -> Unit,
    onChooseDate: () -> Unit,
    onToday: () -> Unit,
    onCalendar: () -> Unit,
    onOpenDay: (LocalDate) -> Unit,
    onOpenEntry: (String) -> Unit,
    returnPosition: MemoriesReturnPosition? = null,
) {
    val current by rememberUpdatedState(isCurrent)
    var retry by remember(anniversary, postsFlow) { mutableIntStateOf(0) }
    val posts by key(anniversary, postsFlow, retry) {
        produceState<Result<List<AnniversaryPostRow>>?>(null) {
            try {
                postsFlow.collect { if (current()) value = Result.success(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (current()) value = Result.failure(failure)
            }
        }
    }
    val photos = rememberAnniversaryPhotos(gallery, anniversary, isCurrent)
    val groups =
        remember(anniversary, posts, photos.days) {
            groupMemories(anniversary, posts?.getOrNull().orEmpty(), photos.days)
        }
    MemoriesContent(
        anniversary,
        clock,
        groups,
        loading = posts == null || photos.isLoading,
        journalFailed = posts?.isFailure == true,
        gallery = gallery,
        revision = photos.revision,
        onRetry = { if (current()) retry++ },
        onBack = onBack,
        onChooseDate = onChooseDate,
        onToday = onToday,
        onCalendar = onCalendar,
        onOpenDay = onOpenDay,
        onOpenEntry = onOpenEntry,
        returnPosition = returnPosition,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemoriesContent(
    anniversary: Anniversary,
    clock: FeedClock,
    groups: List<MemoryYear>,
    loading: Boolean,
    journalFailed: Boolean,
    gallery: MediaStoreDayGallery,
    revision: Long,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onChooseDate: () -> Unit,
    onToday: () -> Unit,
    onCalendar: () -> Unit,
    onOpenDay: (LocalDate) -> Unit,
    onOpenEntry: (String) -> Unit,
    returnPosition: MemoriesReturnPosition? = null,
) {
    val colors = KladdeTheme.colors
    val monthDay =
        anniversary.day.atYear(2000).format(
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(clock.locale, "MMMMd"), clock.locale),
        )
    val anchor = remember(anniversary, returnPosition) { returnPosition?.anchor }
    val target = anchor?.target(groups.map { it.date }, journalFailed, loading)
    var initialized by remember(anniversary, returnPosition) { mutableStateOf(anchor == null) }
    val ready = initialized || target != null
    SideEffect { if (ready) initialized = true }
    val listState =
        key(anniversary, returnPosition, ready) {
            // A header-only loading frame must not clamp the saved lower-year anchor.
            val initial = remember { target ?: MemoriesScrollTarget(0, 0) }
            rememberLazyListState(initial.index, initial.offsetPx)
        }
    DisposableEffect(listState, returnPosition, ready) {
        onDispose {
            if (ready && returnPosition != null) {
                val first = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }
                (first?.key as? String)?.let { returnPosition.capture(it, listState.firstVisibleItemScrollOffset) }
            }
        }
    }
    LazyColumn(
        Modifier.fillMaxSize().background(colors.canvas).safeDrawingPadding(),
        state = listState,
        contentPadding = PaddingValues(horizontal = KladdeSpacing.screenGutter, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item("header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FloatingIconButton(onBack, stringResource(R.string.action_back)) { DesignGlyph(DesignIcon.Back) }
                BasicText(
                    stringResource(R.string.memories_title),
                    Modifier.semantics { heading() },
                    KladdeTheme.typography.hero.copy(color = colors.mainText),
                )
                BasicText(monthDay, style = KladdeTheme.typography.body.copy(color = colors.secondaryText))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KladdeSecondaryButton(stringResource(R.string.memories_choose_date), onChooseDate)
                    if (anniversary.day != java.time.MonthDay.from(clock.today)) {
                        KladdeSecondaryButton(stringResource(R.string.label_today), onToday)
                    }
                }
            }
        }
        if (journalFailed) {
            item("journal-error") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.memories_journal_unavailable),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = colors.secondaryText,
                    )
                    KladdeSecondaryButton(stringResource(R.string.action_retry), onRetry)
                }
            }
        }
        // Until a returning year is available, retain the ordinary header/loading state.
        items(if (ready) groups else emptyList(), key = { it.date.toString() }) { group ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val title = clock.date(group.date.toString())
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = KladdeSpacing.minTouchTarget)
                        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.memories_open_day)) {
                            onOpenDay(group.date)
                        },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        title,
                        Modifier.weight(1f).semantics { heading() },
                        style = KladdeTheme.typography.rowTitle,
                        color = colors.mainText,
                    )
                    DesignGlyph(DesignIcon.Chevron)
                }
                if (group.postCount > 0) {
                    MetadataPill(
                        pluralStringResource(R.plurals.profile_activity_posts, group.postCount, group.postCount),
                        backgroundColor = colors.pillEntriesBg,
                    )
                    for (post in group.posts) {
                        key(post.id) {
                            Text(
                                post.preview.ifBlank { stringResource(R.string.memories_post) },
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = KladdeSpacing.minTouchTarget)
                                    .clickable(role = Role.Button) { onOpenEntry(post.id) }
                                    .padding(vertical = 7.dp),
                                style = KladdeTheme.typography.body,
                                color = colors.mainText,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                val page = group.photos
                if (page != null && gallery.status().revision == revision) {
                    Text(
                        stringResource(R.string.day_source_library),
                        style = KladdeTheme.typography.secondary,
                        color = colors.secondaryText,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (photo in page.photos) {
                            key(page.day, photo) {
                                val bitmap = rememberLibraryImage(gallery, page.day, revision, photo, preview = false)
                                if (bitmap is LoadedPhoto.Ready) {
                                    Image(
                                        bitmap.bitmap,
                                        stringResource(R.string.day_source_library),
                                        Modifier
                                            .size(58.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.memories_open_day)) {
                                                onOpenDay(group.date)
                                            },
                                        contentScale = ContentScale.Crop,
                                    )
                                } else if (bitmap == LoadedPhoto.Loading) {
                                    Box(Modifier.size(58.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    }
                                }
                            }
                        }
                    }
                    if (page.hasMore) {
                        TextButton(onClick = { onOpenDay(group.date) }) { Text(stringResource(R.string.memories_open_day)) }
                    }
                }
                KladdeHairline()
            }
        }
        if (loading) {
            item("loading") { CircularProgressIndicator() }
        } else if (groups.isEmpty() && !journalFailed) {
            item("empty") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.memories_empty), color = colors.secondaryText)
                    KladdeSecondaryButton(stringResource(R.string.memories_calendar), onCalendar)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AnniversaryDateDialog(
    date: LocalDate,
    today: LocalDate,
    close: () -> Unit,
    choose: (LocalDate) -> Unit,
) {
    val state =
        rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            yearRange = minOf(date.year, 1900)..maxOf(date.year, today.year),
            initialDisplayMode = if (LocalDensity.current.fontScale > 1.3f) DisplayMode.Input else DisplayMode.Picker,
        )
    val selection = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate() }
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.Inherit),
    ) {
        Surface(
            Modifier.padding(horizontal = 12.dp, vertical = 16.dp).widthIn(max = 420.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(Modifier.heightIn(max = 680.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    DatePicker(state, title = {
                        Text(stringResource(R.string.memories_choose_date), Modifier.padding(start = 18.dp, top = 12.dp))
                    })
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) }
                    TextButton(onClick = { selection?.let(choose) }, enabled = selection != null) {
                        Text(stringResource(R.string.composer_apply))
                    }
                }
            }
        }
    }
}
