package com.kladde.app.people

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.PersonEntity
import com.kladde.app.design.AvatarBadge
import com.kladde.app.design.CompactCountBadge
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.FloatingPanel
import com.kladde.app.design.KladdeDottedRule
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import com.kladde.app.design.MoodFaceReactive
import com.kladde.app.design.moodLabelRes
import com.kladde.app.design.notebookDotGrid
import com.kladde.app.design.pressScale
import com.kladde.app.feed.FeedClock
import com.kladde.app.feed.rememberFeedClock
import com.kladde.app.media.MediaRepository
import com.kladde.app.notes.NotesPaneState
import com.kladde.app.notes.NotesRepository
import com.kladde.app.notes.PrivateNotesScreen
import com.kladde.app.settings.ownerAvatar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private enum class PersonDetailTab { ENTRIES, NOTES }

private sealed interface PersonDetailLoad {
    data object Loading : PersonDetailLoad

    data object Missing : PersonDetailLoad

    data object Failed : PersonDetailLoad

    data class Ready(
        val profile: PersonProfile,
    ) : PersonDetailLoad
}

@Composable
internal fun PersonDetailScreen(
    personId: String,
    repository: PeopleRepository,
    media: MediaRepository,
    pendingPhoto: PendingAvatarCrop?,
    onClearPendingPhoto: () -> Unit,
    onPickPhoto: (String) -> Unit,
    onOpenPerson: (String) -> Unit,
    onOpenEntry: (String) -> Unit,
    onAddPost: (PersonEntity) -> Unit,
    use24Hours: Boolean? = null,
    privateNotes: NotesRepository,
    onClose: () -> Unit,
) {
    var selectedDay by remember(personId) { mutableStateOf<LocalDate?>(null) }
    var tab by remember(personId) { mutableStateOf(PersonDetailTab.ENTRIES) }
    var showDateList by remember(personId) { mutableStateOf(false) }
    var editing by remember(personId) { mutableStateOf(false) }
    var attempt by remember(personId) { mutableStateOf(0) }
    val entriesScroll = rememberLazyListState()
    val notesPane = remember(privateNotes, personId) { NotesPaneState() }
    val load by key(repository, personId, attempt) {
        produceState<PersonDetailLoad>(PersonDetailLoad.Loading) {
            try {
                repository.observeProfile(personId).collect { profile ->
                    value = profile?.let { PersonDetailLoad.Ready(it) } ?: PersonDetailLoad.Missing
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                value = PersonDetailLoad.Failed
            }
        }
    }

    LaunchedEffect(pendingPhoto, personId) {
        if (pendingPhoto != null && pendingPhoto.personId == personId) {
            editing = true
        }
    }

    val colors = KladdeTheme.colors
    val ready = (load as? PersonDetailLoad.Ready)?.profile
    val avatar by ownerAvatar(media, ready?.person?.avatarId)
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val today = remember { LocalDate.now() }
    val grid =
        remember(ready?.activity, today, locale) {
            buildPersonActivityGrid(ready?.activity.orEmpty(), today, weekCount = 16, locale = locale)
        }

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .notebookDotGrid()
            .safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        when (val state = load) {
            PersonDetailLoad.Loading -> {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }

            PersonDetailLoad.Missing -> {
                Column(
                    Modifier
                        .widthIn(max = KladdeSpacing.maxContentWidth)
                        .fillMaxWidth()
                        .padding(KladdeSpacing.screenGutter),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.fillMaxWidth()) {
                        FloatingIconButton(
                            onClick = onClose,
                            contentDescription = stringResource(R.string.action_close),
                            modifier = Modifier.align(Alignment.CenterEnd),
                        ) { DesignGlyph(DesignIcon.Close) }
                    }
                    BasicText(
                        stringResource(R.string.people_not_found),
                        style = KladdeTheme.typography.section.copy(color = colors.mainText),
                    )
                }
            }

            PersonDetailLoad.Failed -> {
                Column(
                    Modifier
                        .widthIn(max = KladdeSpacing.maxContentWidth)
                        .fillMaxWidth()
                        .padding(KladdeSpacing.screenGutter),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.fillMaxWidth()) {
                        FloatingIconButton(
                            onClick = onClose,
                            contentDescription = stringResource(R.string.action_close),
                            modifier = Modifier.align(Alignment.CenterEnd),
                        ) { DesignGlyph(DesignIcon.Close) }
                    }
                    BasicText(
                        stringResource(R.string.people_load_error),
                        style = KladdeTheme.typography.section.copy(color = colors.mainText),
                    )
                    TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.action_retry)) }
                }
            }

            is PersonDetailLoad.Ready -> {
                val profile = state.profile
                val person = profile.person
                val (avatarBg, avatarFg) = remember(person.id) { personAvatarColors(person.id) }
                val dateFormatter =
                    remember(locale) {
                        DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)
                    }

                val profileHeader: LazyListScope.() -> Unit = {
                    item("hero") {
                        PersonHeroHeader(
                            person = person,
                            avatar = avatar,
                            bg = avatarBg,
                            fg = avatarFg,
                            onClose = onClose,
                        )
                    }
                    item("grid") {
                        PersonActivityGridSection(
                            grid = grid,
                            person = person,
                            avatar = avatar,
                            bg = avatarBg,
                            fg = avatarFg,
                            selectedDay = selectedDay,
                            dateFormatter = dateFormatter,
                            showDateList = showDateList,
                            onToggleDateList = { showDateList = !showDateList },
                            onSelectDay = { day ->
                                if (tab == PersonDetailTab.NOTES) tab = PersonDetailTab.ENTRIES
                                selectedDay = if (selectedDay == day) null else day
                            },
                        )
                    }
                    item("tabs") {
                        PersonDetailTabs(
                            selected = tab,
                            onSelect = { tab = it },
                            modifier = Modifier.padding(horizontal = KladdeSpacing.screenGutter),
                        )
                    }
                }
                val activeNotes = privateNotes.takeIf { tab == PersonDetailTab.NOTES }
                Column(Modifier.widthIn(max = KladdeSpacing.maxContentWidth).fillMaxSize()) {
                    if (activeNotes != null) {
                        PrivateNotesScreen(
                            repository = activeNotes,
                            personId = person.id,
                            state = notesPane,
                            onEntries = { tab = PersonDetailTab.ENTRIES },
                            modifier = Modifier.weight(1f).testTag("person-profile-list"),
                            header = profileHeader,
                        )
                    } else {
                        PersonHistory(
                            repository,
                            person.id,
                            selectedDay,
                            entriesScroll,
                            dateFormatter,
                            use24Hours,
                            onOpenEntry,
                            Modifier.weight(1f),
                            profileHeader,
                        )
                    }
                }

                FloatingPanel(
                    modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = KladdeSpacing.screenGutter, bottom = 20.dp),
                    shape = CircleShape,
                    elevation = 4.dp,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val addSource = remember { MutableInteractionSource() }
                        val addLabel =
                            if (activeNotes != null) {
                                stringResource(R.string.private_notes_new)
                            } else {
                                stringResource(R.string.people_new_post, person.handle)
                            }
                        Box(
                            Modifier
                                .size(KladdeSpacing.minTouchTarget)
                                .pressScale(addSource, tick = true)
                                .clip(CircleShape)
                                .clickable(interactionSource = addSource, role = Role.Button) {
                                    if (activeNotes != null) notesPane.addRequested = true else onAddPost(person)
                                }.semantics { contentDescription = addLabel },
                            contentAlignment = Alignment.Center,
                        ) {
                            DesignGlyph(DesignIcon.Add, size = 20.dp, color = colors.mainText)
                        }
                        val editSource = remember { MutableInteractionSource() }
                        val editLabel = stringResource(R.string.people_edit_title)
                        Box(
                            Modifier
                                .size(KladdeSpacing.minTouchTarget)
                                .pressScale(editSource, tick = true)
                                .clip(CircleShape)
                                .clickable(interactionSource = editSource, role = Role.Button) {
                                    editing = true
                                }.semantics { contentDescription = editLabel },
                            contentAlignment = Alignment.Center,
                        ) {
                            DesignGlyph(DesignIcon.Edit, size = 18.dp, color = colors.mainText)
                        }
                    }
                }

                if (editing) {
                    PersonEditorDialog(
                        repository = repository,
                        existing = person,
                        currentAvatar = avatar,
                        pendingPhoto = pendingPhoto,
                        onClearPendingPhoto = onClearPendingPhoto,
                        onPickPhoto = onPickPhoto,
                        onOpenExisting = { existingId ->
                            editing = false
                            if (existingId != person.id) onOpenPerson(existingId)
                        },
                        onSaved = { editing = false },
                        onDeleted = {
                            editing = false
                            onClose()
                        },
                        onDismiss = { editing = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun PersonHeroHeader(
    person: PersonEntity,
    avatar: ImageBitmap?,
    bg: Color,
    fg: Color,
    onClose: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val tint = if (colors.isDark) bg.copy(alpha = 0.14f) else bg.copy(alpha = 0.34f)
    val painter = avatar?.let { remember(it) { BitmapPainter(it) } }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(KladdeSpacing.sheetCorner))
            .background(tint)
            .padding(horizontal = 16.dp, vertical = 18.dp),
    ) {
        Box(
            Modifier
                .align(Alignment.Center)
                .size(220.dp, 150.dp)
                .clearAndSetSemantics {},
        ) {
            AvatarBadge(
                person.preferredLabel(),
                Modifier
                    .align(Alignment.Center)
                    .offset(x = (-78).dp, y = (-34).dp)
                    .alpha(0.28f),
                size = 30.dp,
                backgroundColor = bg,
                textColor = fg,
                portrait = painter,
            )
            AvatarBadge(
                person.preferredLabel(),
                Modifier
                    .align(Alignment.Center)
                    .offset(x = 80.dp, y = (-18).dp)
                    .alpha(0.24f),
                size = 24.dp,
                backgroundColor = bg,
                textColor = fg,
                portrait = painter,
            )
            AvatarBadge(
                person.preferredLabel(),
                Modifier
                    .align(Alignment.Center)
                    .offset(x = 64.dp, y = 44.dp)
                    .alpha(0.20f),
                size = 20.dp,
                backgroundColor = bg,
                textColor = fg,
                portrait = painter,
            )
        }
        FloatingIconButton(
            onClick = onClose,
            contentDescription = stringResource(R.string.action_close),
            modifier = Modifier.align(Alignment.TopEnd),
        ) {
            DesignGlyph(DesignIcon.Close)
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 28.dp, bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .size(KladdeSpacing.heroAvatar + 8.dp)
                    .clip(CircleShape)
                    .background(colors.raisedPanel.copy(alpha = 0.7f))
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                AvatarBadge(
                    label = person.preferredLabel(),
                    size = KladdeSpacing.heroAvatar,
                    backgroundColor = bg,
                    textColor = fg,
                    portrait = painter,
                )
            }
            BasicText(
                text = person.preferredLabel(),
                modifier = Modifier.semantics { heading() },
                style =
                    KladdeTheme.typography.hero.copy(
                        color = colors.mainText,
                        textAlign = TextAlign.Center,
                    ),
            )
            if (!person.displayName.isNullOrBlank()) {
                BasicText(
                    text = "@${person.handle}",
                    style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText),
                )
            }
        }
    }
}

@Composable
private fun PersonActivityGridSection(
    grid: PersonActivityGrid,
    person: PersonEntity,
    avatar: ImageBitmap?,
    bg: Color,
    fg: Color,
    selectedDay: LocalDate?,
    dateFormatter: DateTimeFormatter,
    showDateList: Boolean,
    onToggleDateList: () -> Unit,
    onSelectDay: (LocalDate) -> Unit,
) {
    val colors = KladdeTheme.colors
    val rowState = rememberLazyListState()
    val monthByWeek = remember(grid.monthLabels) { grid.monthLabels.associate { it.weekIndex to it.label } }
    val painter = avatar?.let { remember(it) { BitmapPainter(it) } }
    LaunchedEffect(grid.weeks.size) {
        if (grid.weeks.isNotEmpty()) rowState.scrollToItem(grid.weeks.lastIndex)
    }

    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LazyRow(
            state = rowState,
            contentPadding = PaddingValues(horizontal = KladdeSpacing.screenGutter),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            itemsIndexed(grid.weeks, key = { _, week -> week.start.toString() }) { index, week ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    week.days.forEach { cell ->
                        if (!cell.inRange) {
                            Spacer(Modifier.size(26.dp))
                        } else if (cell.entryCount > 0) {
                            val isSelected = cell.date == selectedDay
                            val countText =
                                pluralStringResource(
                                    R.plurals.people_entry_count,
                                    cell.entryCount,
                                    cell.entryCount,
                                )
                            val formattedDate = remember(cell.date, dateFormatter) { cell.date.format(dateFormatter) }
                            val label =
                                stringResource(
                                    R.string.people_activity_day_description,
                                    formattedDate,
                                    countText,
                                )
                            Box(
                                Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .then(
                                        if (isSelected) {
                                            Modifier.border(2.dp, colors.accent, CircleShape)
                                        } else {
                                            Modifier
                                        },
                                    ).clickable(role = Role.Button) { onSelectDay(cell.date) }
                                    .semantics {
                                        contentDescription = label
                                        selected = isSelected
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                AvatarBadge(
                                    label = person.preferredLabel(),
                                    size = if (isSelected) 22.dp else 26.dp,
                                    backgroundColor = bg,
                                    textColor = fg,
                                    portrait = painter,
                                )
                            }
                        } else {
                            Box(
                                Modifier
                                    .size(26.dp)
                                    .clip(EmptyActivityDayShape)
                                    .background(colors.chipBackground),
                            )
                        }
                    }
                    Box(Modifier.widthIn(min = 30.dp).heightIn(min = 18.dp), contentAlignment = Alignment.Center) {
                        monthByWeek[index]?.let { month ->
                            BasicText(
                                month,
                                style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = KladdeSpacing.screenGutter),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (grid.activeDays.isNotEmpty()) {
                TextButton(onClick = onToggleDateList) {
                    Text(stringResource(R.string.people_activity_dates))
                }
            }
            selectedDay?.let { day ->
                MetadataPill(
                    label = stringResource(R.string.people_filtered_day, day.format(dateFormatter)),
                    backgroundColor = colors.accent.copy(alpha = 0.14f),
                    contentColor = colors.accentInk,
                    onClick = { onSelectDay(day) },
                )
            }
        }
        if (showDateList && grid.activeDays.isNotEmpty()) {
            FloatingPanel(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = KladdeSpacing.screenGutter),
                shape = RoundedCornerShape(18.dp),
                elevation = 2.dp,
            ) {
                Column(Modifier.fillMaxWidth()) {
                    grid.activeDays.forEachIndexed { idx, item ->
                        val parsed = remember(item.day) { runCatching { LocalDate.parse(item.day) }.getOrNull() }
                        if (parsed != null) {
                            val isSelected = parsed == selectedDay
                            val countText =
                                pluralStringResource(
                                    R.plurals.people_entry_count,
                                    item.entryCount,
                                    item.entryCount,
                                )
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = KladdeSpacing.minTouchTarget)
                                    .clickable(role = Role.Button) { onSelectDay(parsed) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                                    .semantics { selected = isSelected },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BasicText(
                                    parsed.format(dateFormatter),
                                    style =
                                        KladdeTheme.typography.body.copy(
                                            color = if (isSelected) colors.accentInk else colors.mainText,
                                        ),
                                )
                                CompactCountBadge(
                                    countText,
                                    backgroundColor = if (isSelected) colors.accent.copy(alpha = 0.14f) else colors.chipBackground,
                                    contentColor = if (isSelected) colors.accentInk else colors.mainText,
                                )
                            }
                            if (idx < grid.activeDays.lastIndex) {
                                KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonDetailTabs(
    selected: PersonDetailTab,
    onSelect: (PersonDetailTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KladdeTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(colors.chipBackground)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        listOf(
            PersonDetailTab.ENTRIES to R.string.people_tab_entries,
            PersonDetailTab.NOTES to R.string.people_tab_notes,
        ).forEach { (tab, labelRes) ->
            val active = selected == tab
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = KladdeSpacing.minTouchTarget)
                    .clip(CircleShape)
                    .background(if (active) colors.raisedPanel else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(tab) }
                    .semantics { this.selected = active },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(labelRes),
                    style =
                        KladdeTheme.typography.rowTitle.copy(
                            color = if (active) colors.mainText else colors.secondaryText,
                        ),
                )
            }
        }
    }
}

private const val PERSON_HISTORY_KEY = "person-entry:"

@Composable
private fun PersonHistory(
    repository: PeopleRepository,
    personId: String,
    day: LocalDate?,
    list: LazyListState,
    dateFormatter: DateTimeFormatter,
    use24Hours: Boolean?,
    onOpenEntry: (String) -> Unit,
    modifier: Modifier,
    header: LazyListScope.() -> Unit,
) {
    var retry by remember(repository, personId, day) { mutableStateOf(0) }
    val result by key(repository, personId, day, retry) {
        produceState<Result<List<PersonHistoryEntry>>?>(null) {
            repository
                .observeHistory(personId, day)
                .catch { error -> value = Result.failure(error) }
                .collect { value = Result.success(it) }
        }
    }
    var bodies by remember(repository, personId, day) { mutableStateOf(emptyMap<String, String>()) }
    var bodyReadFailed by remember(repository, personId, day) { mutableStateOf(false) }
    var bodyRetry by remember(repository, personId, day) { mutableStateOf(0) }
    LaunchedEffect(repository, personId, day, list, bodyRetry) {
        bodyReadFailed = false
        snapshotFlow {
            list.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                (item.key as? String)?.takeIf { it.startsWith(PERSON_HISTORY_KEY) }?.removePrefix(PERSON_HISTORY_KEY)
            }
        }.collectLatest { ids ->
            if (bodyReadFailed) return@collectLatest
            bodies = bodies.filterKeys { it in ids }
            repository
                .observeHistoryBodies(personId, day, ids)
                .catch {
                    bodies = emptyMap()
                    bodyReadFailed = true
                }.collect { bodies = it }
        }
    }

    val entries = result?.getOrNull()
    val clock = rememberFeedClock(use24Hours)
    Column(modifier.fillMaxWidth()) {
        if (bodyReadFailed) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.people_load_error), Modifier.weight(1f))
                TextButton(onClick = { bodyRetry++ }) { Text(stringResource(R.string.action_retry)) }
            }
        }
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("person-profile-list"),
            contentPadding = PaddingValues(bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            header()
            when {
                result == null -> {
                    item("loading-entries") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                }

                entries == null -> {
                    item("failed-entries") {
                        Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(R.string.people_load_error))
                            TextButton(onClick = { retry++ }) { Text(stringResource(R.string.action_retry)) }
                        }
                    }
                }

                entries.isEmpty() -> {
                    item("empty-entries") {
                        BasicText(
                            stringResource(R.string.people_activity_empty),
                            style =
                                KladdeTheme.typography.secondary.copy(
                                    color = KladdeTheme.colors.secondaryText,
                                    textAlign = TextAlign.Center,
                                ),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp),
                        )
                    }
                }

                else -> {
                    items(entries, key = { PERSON_HISTORY_KEY + it.id }, contentType = { "entry" }) { entry ->
                        PersonEntryCard(
                            entry = entry,
                            body = bodies[entry.id],
                            dateFormatter = dateFormatter,
                            clock = clock,
                            onClick = { onOpenEntry(entry.id) },
                            modifier = Modifier.padding(horizontal = KladdeSpacing.screenGutter),
                        )
                    }
                }
            }
        }
    }
}

private val PersonCardShape = RoundedCornerShape(20.dp)
private val EmptyActivityDayShape = RoundedCornerShape(7.dp)

@Composable
private fun PersonEntryCard(
    entry: PersonHistoryEntry,
    body: String?,
    dateFormatter: DateTimeFormatter,
    clock: FeedClock,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KladdeTheme.colors
    val dayText =
        remember(entry.localDay, dateFormatter) {
            runCatching { LocalDate.parse(entry.localDay).format(dateFormatter) }.getOrDefault(entry.localDay)
        }
    val source = remember { MutableInteractionSource() }
    FloatingPanel(
        modifier =
            modifier
                .fillMaxWidth()
                .pressScale(source, tick = true)
                .clip(PersonCardShape)
                .clickable(interactionSource = source, role = Role.Button, onClick = onClick),
        shape = PersonCardShape,
        elevation = 2.dp,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText(
                "$dayText · ${clock.time(entry.minute)}",
                style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText),
            )
            if (body != null && body.isNotBlank()) {
                BasicText(
                    body,
                    style = KladdeTheme.typography.body.copy(color = colors.mainText),
                )
            }
            entry.mood?.let { mood ->
                MetadataPill(
                    label = stringResource(moodLabelRes(mood)),
                    backgroundColor = colors.moodFill(mood).copy(alpha = 0.20f),
                    borderTint = colors.moodFill(mood).copy(alpha = 0.52f),
                    leading = { MoodFaceReactive(mood, size = 16.dp, announce = false) },
                )
            }
        }
    }
}
