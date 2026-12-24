package com.kladde.app.tags

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.tagging.TagOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@JvmInline
internal value class AlbumTagId(
    val value: String,
)

internal data class AlbumTaggedPost(
    val tag: AlbumTagId,
    val day: LocalDate?,
)

internal data class AlbumTagActions(
    val back: () -> Unit,
    val openPost: (String) -> Unit,
    val write: (AlbumTaggedPost) -> Unit,
)

// Keep these states in the unlocked route owner only, never in instance state.
internal class AlbumTagDirectoryState {
    var query by mutableStateOf("")
    val scroll = LazyListState()
    var returnTo: AlbumTagId? = null
}

internal class AlbumTagDetailState {
    var month by mutableStateOf<YearMonth?>(null)
    var day by mutableStateOf<LocalDate?>(null)
        private set
    var pages by mutableStateOf(emptyList<TagHistoryCursor>())
        private set
    val scroll = LazyListState()
    var returnTo: TagHistoryAnchor? = null
    var scrollToHistory by mutableStateOf(false)

    fun chooseDay(date: LocalDate?) {
        day = date
        pages = emptyList()
    }

    fun older(before: TagHistoryCursor) {
        pages = pages + before
    }

    fun newer() {
        pages = pages.dropLast(1)
    }
}

internal sealed interface TagHistoryAnchor {
    data class Post(
        val id: String,
    ) : TagHistoryAnchor

    data object Write : TagHistoryAnchor
}

internal class AlbumTagNavigationState {
    val directory = AlbumTagDirectoryState()
    private val details = linkedMapOf<AlbumTagId, AlbumTagDetailState>()

    fun detail(tag: AlbumTagId): AlbumTagDetailState {
        val state = details.remove(tag) ?: AlbumTagDetailState()
        details[tag] = state
        if (details.size > 64) details.remove(details.keys.first())
        return state
    }
}

private sealed interface TagLoad<out T> {
    data object Loading : TagLoad<Nothing>

    data object Failed : TagLoad<Nothing>

    data class Ready<T>(
        val value: T,
    ) : TagLoad<T>
}

@Composable
private fun <T> observeAlbumTags(
    source: Flow<T>,
    attempt: Int,
): State<TagLoad<T>> {
    val result = remember(source, attempt) { mutableStateOf<TagLoad<T>>(TagLoad.Loading) }
    LaunchedEffect(result) {
        try {
            source.collect { result.value = TagLoad.Ready(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            result.value = TagLoad.Failed
        }
    }
    return result
}

@Composable
internal fun AlbumTagLibraryRoute(
    repository: TagsRepository,
    state: AlbumTagDirectoryState,
    onBack: () -> Unit,
    onOpenTag: (AlbumTagId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val source = remember(repository) { repository.observeDirectory() }
    var attempt by remember(repository) { mutableStateOf(0) }
    val loaded by observeAlbumTags(source, attempt)
    var adding by remember(repository) { mutableStateOf(false) }
    var returningFromAdd by remember(repository) { mutableStateOf(false) }
    var navigated by remember(repository) { mutableStateOf(false) }
    val returnTo = remember(repository, state) { state.returnTo }
    val addFocus = remember { FocusRequester() }

    fun open(tag: AlbumTagId) {
        if (navigated) return
        navigated = true
        state.returnTo = tag
        onOpenTag(tag)
    }

    BackHandler(!adding, onBack)
    TagPage(modifier) {
        TagPageHeader(stringResource(R.string.album_tags_library), onBack)
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            state = state.scroll,
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item("directory-header") {
                Column(Modifier.padding(top = 8.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = { state.query = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { TagText(stringResource(R.string.album_tags_search)) },
                        leadingIcon = { DesignGlyph(DesignIcon.Search, size = 18.dp, color = KladdeTheme.colors.secondaryText) },
                        trailingIcon =
                            if (state.query.isNotEmpty()) {
                                { TextButton(onClick = { state.query = "" }) { TagText(stringResource(R.string.action_clear)) } }
                            } else {
                                null
                            },
                        shape = RoundedCornerShape(18.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    )
                    KladdeSecondaryButton(
                        stringResource(R.string.album_tags_add),
                        { adding = true },
                        Modifier.focusRequester(addFocus),
                    )
                    RestoreTagFocus(addFocus, returningFromAdd) { returningFromAdd = false }
                }
            }
            when (val value = loaded) {
                TagLoad.Loading -> {
                    item { TagProgress() }
                }

                TagLoad.Failed -> {
                    item { TagRetry { attempt++ } }
                }

                is TagLoad.Ready -> {
                    val matches = value.value.filter { it.matches(state.query) }
                    if (matches.isEmpty()) {
                        item {
                            val title = if (value.value.isEmpty()) R.string.album_tags_empty else R.string.album_tags_no_matches
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                TagText(stringResource(title), Modifier.tagAnnouncement(), KladdeTheme.typography.section)
                                if (value.value.isEmpty()) TagText(stringResource(R.string.album_tags_empty_help), muted = true)
                            }
                        }
                    } else {
                        items(matches, key = { it.tag.id }) { row ->
                            val id = AlbumTagId(row.tag.id)
                            val focus = remember { FocusRequester() }
                            TagDirectoryRow(row, focus) { open(id) }
                            RestoreTagFocus(focus, returnTo == id && state.returnTo == id) { state.returnTo = null }
                        }
                    }
                }
            }
        }
    }
    if (adding) {
        TagEditor(repository, TagEditPanel.Add, onClose = {
            adding = false
            returningFromAdd = true
        }, onOpenTag = { option ->
            adding = false
            open(AlbumTagId(option.id))
        })
    }
}

@Composable
private fun TagDirectoryRow(
    row: TagDirectoryItem,
    focus: FocusRequester,
    onOpen: () -> Unit,
) {
    Column {
        KladdeHairline()
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = KladdeSpacing.minTouchTarget)
                .focusRequester(focus)
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TagBadge(row.tag.emoji, 38.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TagText(row.tag.name, style = KladdeTheme.typography.rowTitle)
                TagText(tagPostCount(row.postCount), style = KladdeTheme.typography.secondary, muted = true)
            }
            DesignGlyph(DesignIcon.Chevron, color = KladdeTheme.colors.secondaryText)
        }
    }
}

@Composable
internal fun AlbumTagDetailRoute(
    repository: TagsRepository,
    tagId: AlbumTagId,
    today: LocalDate,
    state: AlbumTagDetailState,
    actions: AlbumTagActions,
    modifier: Modifier = Modifier,
) {
    val month = state.month ?: YearMonth.from(today)
    val range = remember(month) { tagWindow(month) }
    val before = state.pages.lastOrNull()
    val source =
        remember(repository, tagId, range, state.day, before) {
            repository.observeDetail(tagId.value, range, selectedDay = state.day, before = before)
        }
    var attempt by remember(repository, tagId) { mutableStateOf(0) }
    val loaded by observeAlbumTags(source, attempt)
    val detail = (loaded as? TagLoad.Ready)?.value
    val locale = LocalConfiguration.current.locales[0]
    val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale) }
    val timeFormat = remember(locale) { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale) }
    var panel by remember(repository, tagId) { mutableStateOf<TagEditPanel?>(null) }
    var datesOpen by remember(repository, tagId) { mutableStateOf(false) }
    val dateFocus = remember { FocusRequester() }
    val menuFocus = remember { FocusRequester() }
    val writeFocus = remember { FocusRequester() }
    var restoreDates by remember(repository, tagId) { mutableStateOf(false) }
    var restoreMenu by remember(repository, tagId) { mutableStateOf(false) }
    val returnTo = remember(repository, tagId, state) { state.returnTo }

    LaunchedEffect(detail, state.month) {
        if (detail != null && state.month == null) {
            val latest =
                detail.entries
                    .firstOrNull()
                    ?.localDay
                    ?.let(LocalDate::parse)
            state.month = initialTagMonth(today, latest)
        }
    }
    LaunchedEffect(detail, state.scrollToHistory) {
        if (detail != null && state.scrollToHistory) {
            state.scroll.scrollToItem(2)
            state.scrollToHistory = false
        }
    }

    fun chooseDay(day: LocalDate?) {
        if (day != state.day) state.scrollToHistory = true
        state.chooseDay(day)
        datesOpen = false
        restoreDates = !state.scrollToHistory
    }

    BackHandler(panel == null && !datesOpen, actions.back)
    TagPage(modifier) {
        TagPageHeader(stringResource(R.string.album_tags_detail), actions.back) {
            detail?.tag?.let { tag ->
                TagManagementMenu(tag, menuFocus) { panel = it }
                RestoreTagFocus(menuFocus, restoreMenu) { restoreMenu = false }
            }
        }
        when {
            loaded == TagLoad.Loading -> {
                TagProgress()
            }

            loaded == TagLoad.Failed -> {
                TagRetry { attempt++ }
            }

            detail == null -> {
                Column(
                    Modifier.padding(top = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TagText(stringResource(R.string.album_tags_missing), Modifier.tagAnnouncement(), KladdeTheme.typography.section)
                    TagText(stringResource(R.string.album_tags_missing_help), muted = true)
                }
            }

            else -> {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f),
                    state = state.scroll,
                    contentPadding = PaddingValues(bottom = 32.dp),
                ) {
                    item("tag-hero") { TagAlbumHero(detail.tag) }
                    item("tag-activity") {
                        TagActivityStrip(
                            month,
                            range,
                            detail.days,
                            state.day,
                            dateFocus,
                            onMonth = { state.month = it },
                            onChooseDay = { datesOpen = true },
                        )
                        RestoreTagFocus(dateFocus, restoreDates && detail.days.isNotEmpty()) { restoreDates = false }
                    }
                    item("tag-history") {
                        Column(Modifier.padding(top = 20.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            KladdeHairline()
                            TagText(
                                stringResource(R.string.album_tags_posts),
                                Modifier.semantics { heading() },
                                KladdeTheme.typography.section,
                            )
                            state.day?.let { day ->
                                TagText(dateFormat.format(day), Modifier.tagAnnouncement(), muted = true)
                                KladdeSecondaryButton(stringResource(R.string.album_tags_all_posts), { chooseDay(null) })
                            }
                            KladdePrimaryButton(
                                stringResource(R.string.album_tags_write),
                                {
                                    state.returnTo = TagHistoryAnchor.Write
                                    actions.write(AlbumTaggedPost(tagId, state.day))
                                },
                                Modifier.focusRequester(writeFocus),
                            )
                            RestoreTagFocus(
                                writeFocus,
                                returnTo == TagHistoryAnchor.Write && state.returnTo == returnTo,
                            ) {
                                state.returnTo = null
                            }
                            if (detail.entries.isEmpty() && before == null) {
                                val empty =
                                    if (state.day == null) {
                                        R.string.album_tags_no_posts
                                    } else {
                                        R.string.album_tags_no_posts_day
                                    }
                                TagText(stringResource(empty), Modifier.tagAnnouncement(), muted = true)
                            }
                        }
                    }
                    items(detail.entries, key = { it.id }) { post ->
                        val focus = remember { FocusRequester() }
                        val anchor = TagHistoryAnchor.Post(post.id)
                        TagHistoryRow(
                            post,
                            dateFormat.format(LocalDate.parse(post.localDay)),
                            timeFormat.format(LocalTime.ofSecondOfDay(post.minute.toLong() * 60)),
                            focus,
                        ) {
                            state.returnTo = anchor
                            actions.openPost(post.id)
                        }
                        RestoreTagFocus(focus, returnTo == anchor && state.returnTo == anchor) { state.returnTo = null }
                    }
                    if (before != null || detail.nextPage != null) {
                        item("tag-pagination") {
                            FlowRow(
                                Modifier.padding(top = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (before != null) {
                                    KladdeSecondaryButton(stringResource(R.string.album_tags_newer_posts), {
                                        state.scrollToHistory = true
                                        state.newer()
                                    })
                                }
                                detail.nextPage?.let { cursor ->
                                    KladdeSecondaryButton(stringResource(R.string.album_tags_older_posts), {
                                        state.scrollToHistory = true
                                        state.older(cursor)
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (datesOpen && detail != null) {
        TagDatePicker(detail.days, state.day, dateFormat, ::chooseDay) {
            datesOpen = false
            restoreDates = true
        }
    }
    val edit = panel
    if (edit != null && !(loaded is TagLoad.Ready && detail == null)) {
        val close = {
            panel = null
            restoreMenu = true
        }
        if (edit is TagEditPanel.Remove) {
            TagRemoveDialog(repository, edit.tag, onClose = close) {
                panel = null
                actions.back()
            }
        } else {
            TagEditor(repository, edit, onClose = close, onOpenTag = { close() })
        }
    }
}

@Composable
private fun TagHistoryRow(
    post: EntryEntity,
    day: String,
    time: String,
    focus: FocusRequester,
    onOpen: () -> Unit,
) {
    Column {
        KladdeHairline()
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = KladdeSpacing.minTouchTarget)
                .focusRequester(focus)
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.album_tags_open_post),
                    onClick = onOpen,
                ).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            TagText(stringResource(R.string.album_tags_post_date_time, day, time), style = KladdeTheme.typography.secondary, muted = true)
            BasicText(
                post.body.ifBlank { stringResource(R.string.album_tags_open_post) },
                style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.mainText),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TagPage(
    modifier: Modifier,
    body: @Composable ColumnScope.() -> Unit,
) {
    Box(
        modifier
            .fillMaxSize()
            .background(KladdeTheme.colors.canvas)
            .safeDrawingPadding()
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.widthIn(max = KladdeSpacing.maxContentWidth).fillMaxSize().padding(horizontal = KladdeSpacing.screenGutter),
            content = body,
        )
    }
}

@Composable
private fun TagPageHeader(
    title: String,
    onBack: () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FloatingIconButton(onBack, stringResource(R.string.album_tags_back)) {
            DesignGlyph(DesignIcon.Back)
        }
        TagText(title, Modifier.weight(1f).semantics { heading() }, KladdeTheme.typography.section)
        trailing()
    }
}

@Composable
private fun TagProgress() {
    Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
private fun TagRetry(onRetry: () -> Unit) {
    Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TagText(stringResource(R.string.album_tags_unavailable), Modifier.tagAnnouncement())
        KladdeSecondaryButton(stringResource(R.string.album_tags_retry), onRetry)
    }
}

@Composable
private fun RestoreTagFocus(
    focus: FocusRequester,
    restore: Boolean,
    consumed: () -> Unit,
) {
    if (restore) {
        LaunchedEffect(focus) {
            withFrameNanos { }
            focus.requestFocus()
            consumed()
        }
    }
}

internal fun Modifier.tagAnnouncement() = semantics { liveRegion = LiveRegionMode.Polite }

@Composable
internal fun TagText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = KladdeTheme.typography.body,
    muted: Boolean = false,
) = BasicText(
    text,
    modifier,
    style = style.copy(color = if (muted) KladdeTheme.colors.secondaryText else KladdeTheme.colors.mainText),
)

@Composable
internal fun tagPostCount(count: Int) = pluralStringResource(R.plurals.album_tags_post_count, count, count)
