package com.kladde.app.people

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import com.kladde.app.design.MoodFaceReactive
import com.kladde.app.design.moodLabelRes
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
    position: PersonDetailPosition = remember(personId) { PersonDetailPosition() },
) {
    val selectedDay = position.selectedDay
    val tab = position.tab
    val activityPanel = position.activityPanel
    var editing by remember(personId) { mutableStateOf(false) }
    var attempt by remember(personId) { mutableStateOf(0) }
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

                val historyDateFormatter =
                    remember(locale) {
                        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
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
                        if (grid.activeDays.isNotEmpty() || selectedDay != null) {
                            PersonActivityGridSection(
                                grid = grid,
                                person = person,
                                avatar = avatar,
                                bg = avatarBg,
                                fg = avatarFg,
                                selectedDay = selectedDay,
                                dateFormatter = dateFormatter,
                                panel = activityPanel,
                                onTogglePanel = { choice -> position.activityPanel = choice.takeUnless { it == position.activityPanel } },
                                onSelectDay = { day ->
                                    position.tab = PersonDetailTab.ENTRIES
                                    position.selectedDay = if (position.selectedDay == day) null else day
                                    position.activityPanel = null
                                },
                            )
                        }
                    }
                    item("tabs") {
                        PersonDetailTabs(
                            selected = tab,
                            onSelect = { position.tab = it },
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
                            onEntries = { position.tab = PersonDetailTab.ENTRIES },
                            modifier = Modifier.weight(1f).testTag("person-profile-list"),
                            header = profileHeader,
                        )
                    } else {
                        PersonHistory(
                            repository,
                            person.id,
                            selectedDay,
                            position,
                            historyDateFormatter,
                            use24Hours,
                            onOpenEntry,
                            Modifier.weight(1f),
                            profileHeader,
                        )
                    }
                    KladdeHairline(Modifier.padding(horizontal = KladdeSpacing.screenGutter))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = KladdeSpacing.screenGutter, vertical = 8.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val addSource = remember { MutableInteractionSource() }
                        val addLabel =
                            if (activeNotes != null) {
                                stringResource(R.string.private_notes_new)
                            } else {
                                stringResource(R.string.people_new_post, person.handle)
                            }
                        Row(
                            Modifier
                                .weight(1f, fill = false)
                                .heightIn(min = KladdeSpacing.minTouchTarget)
                                .pressScale(addSource, tick = true)
                                .clip(CircleShape)
                                .clickable(interactionSource = addSource, role = Role.Button) {
                                    if (activeNotes != null) notesPane.addRequested = true else onAddPost(person)
                                }.semantics { contentDescription = addLabel }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            DesignGlyph(DesignIcon.Add, size = 18.dp, color = colors.mainText)
                            BasicText(
                                stringResource(if (activeNotes != null) R.string.private_notes_new else R.string.people_write_entry),
                                Modifier.weight(1f, fill = false).clearAndSetSemantics {},
                                style = KladdeTheme.typography.rowTitle.copy(color = colors.mainText),
                            )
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
    val painter = avatar?.let { remember(it) { BitmapPainter(it) } }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = KladdeSpacing.screenGutter, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarBadge(
            label = person.preferredLabel(),
            modifier = Modifier.clearAndSetSemantics {},
            size = 44.dp,
            backgroundColor = bg,
            textColor = fg,
            portrait = painter,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                person.preferredLabel(),
                Modifier.semantics { heading() },
                style = KladdeTheme.typography.section.copy(color = colors.mainText),
            )
            if (!person.displayName.isNullOrBlank()) {
                BasicText(
                    "@${person.handle}",
                    style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText),
                )
            }
        }
        val closeSource = remember { MutableInteractionSource() }
        val closeLabel = stringResource(R.string.action_close)
        Box(
            Modifier
                .size(KladdeSpacing.minTouchTarget)
                .pressScale(closeSource, tick = true)
                .clip(CircleShape)
                .clickable(interactionSource = closeSource, role = Role.Button, onClick = onClose)
                .semantics { contentDescription = closeLabel },
            contentAlignment = Alignment.Center,
        ) { DesignGlyph(DesignIcon.Close, size = 18.dp) }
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
    panel: PersonActivityPanel?,
    onTogglePanel: (PersonActivityPanel) -> Unit,
    onSelectDay: (LocalDate) -> Unit,
) {
    val colors = KladdeTheme.colors
    val rowState = rememberLazyListState(initialFirstVisibleItemIndex = grid.weeks.lastIndex.coerceAtLeast(0))
    val monthByWeek = remember(grid.monthLabels) { grid.monthLabels.associate { it.weekIndex to it.label } }
    val painter = avatar?.let { remember(it) { BitmapPainter(it) } }
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = KladdeSpacing.screenGutter),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (grid.activeDays.isNotEmpty()) {
                val datesOpen = panel == PersonActivityPanel.DATES
                val gridOpen = panel == PersonActivityPanel.GRID
                TextButton(
                    onClick = { onTogglePanel(PersonActivityPanel.DATES) },
                    modifier = Modifier.heightIn(min = KladdeSpacing.minTouchTarget).semantics { selected = datesOpen },
                ) {
                    Text(
                        stringResource(if (datesOpen) R.string.people_hide_activity_dates else R.string.people_activity_dates),
                        style = KladdeTheme.typography.secondary,
                        color = if (datesOpen) colors.mainText else colors.secondaryText,
                    )
                }
                TextButton(
                    onClick = { onTogglePanel(PersonActivityPanel.GRID) },
                    modifier = Modifier.heightIn(min = KladdeSpacing.minTouchTarget).semantics { selected = gridOpen },
                ) {
                    Text(
                        stringResource(if (gridOpen) R.string.people_hide_activity_grid else R.string.people_show_activity_grid),
                        style = KladdeTheme.typography.secondary,
                        color = if (gridOpen) colors.mainText else colors.secondaryText,
                    )
                }
            }
            selectedDay?.let { day ->
                MetadataPill(
                    label = stringResource(R.string.people_filtered_day, day.format(dateFormatter)),
                    backgroundColor = colors.accent.copy(alpha = 0.14f),
                    contentColor = colors.accentInk,
                    leading = { DesignGlyph(DesignIcon.Close, size = 14.dp, color = colors.accentInk) },
                    onClick = { onSelectDay(day) },
                )
            }
        }
        if (panel == PersonActivityPanel.GRID) {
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
        }
        if (panel == PersonActivityPanel.DATES && grid.activeDays.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = KladdeSpacing.screenGutter)) {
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
                                Modifier.weight(1f),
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
                            KladdeHairline()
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
        modifier.fillMaxWidth(),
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
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(if (active) 2.dp else 1.dp)
                        .background(if (active) colors.mainText else colors.hairline),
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
    position: PersonDetailPosition,
    dateFormatter: DateTimeFormatter,
    use24Hours: Boolean?,
    onOpenEntry: (String) -> Unit,
    modifier: Modifier,
    header: LazyListScope.() -> Unit,
) {
    val list = position.entriesScroll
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
            contentPadding = PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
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

private val PersonHistoryShape = RoundedCornerShape(10.dp)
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
    Column(
        modifier
            .fillMaxWidth()
            .pressScale(source, tick = true)
            .clip(PersonHistoryShape)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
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
