package com.kladde.app.day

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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.AvatarBadge
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import com.kladde.app.design.MoodFaceReactive
import com.kladde.app.design.moodLabelRes
import com.kladde.app.feed.FeedClock
import com.kladde.app.feed.FeedEntryRow
import com.kladde.app.media.MediaRepository
import com.kladde.app.mooddetail.DailyMood
import com.kladde.app.mooddetail.MoodPost
import com.kladde.app.settings.ownerAvatar
import java.text.NumberFormat
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DayDetailScreen(
    timeline: DayTimeline,
    failed: Boolean,
    clock: FeedClock,
    author: String,
    authorPortrait: ImageBitmap?,
    media: MediaRepository,
    useFahrenheit: Boolean,
    onBack: () -> Unit,
    onPreviousDay: (() -> Unit)?,
    onNextDay: (() -> Unit)?,
    onAdd: () -> Unit,
    onOpenEntry: (String) -> Unit,
    onOpenPerson: (String) -> Unit,
    onOpenTag: (String) -> Unit,
    onOpenMood: (String?, String) -> Unit,
    onRetry: () -> Unit,
    onOpenMap: (() -> Unit)? = null,
    mapHeader: (@Composable () -> Unit)? = null,
    onOpenSource: ((DaySourceRow) -> Unit)? = null,
    libraryCount: (@Composable () -> Unit)? = null,
    libraryPhoto: (@Composable (DaySourceRow, String) -> Unit)? = null,
    libraryPaging: (@Composable () -> Unit)? = null,
    healthRow: (@Composable (DaySourceRow) -> Unit)? = null,
    healthNotices: (@Composable () -> Unit)? = null,
    weatherContent: (@Composable (DayJournal) -> Unit)? = null,
    returnPosition: DayReturnPosition? = null,
) {
    val colors = KladdeTheme.colors
    val request = timeline.request
    val saved = timeline.journal
    val rows = remember(timeline) { timeline.timed() }
    val allDay = remember(timeline) { timeline.allDay() }
    val date =
        remember(request.date, clock.locale) {
            request.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(clock.locale))
        }
    val isToday = request.date == clock.today
    val journalReady = saved != null && !failed
    val listState =
        key(request.date, returnPosition, journalReady) {
            // Never attach the saved anchor to the loading/failed placeholder list;
            // wait for real saved rows, then initialize the first layout at the key.
            val target =
                remember {
                    if (journalReady && returnPosition?.hasAnchor == true) {
                        returnPosition.restore(
                            buildList {
                                add("day-hero")
                                if (healthNotices != null) add("health-notices")
                                if (rows.isEmpty() && allDay.isEmpty()) add("empty")
                                allDay.forEach { add("all-${it.id.stableKey()}") }
                                rows.forEach { add(dayRowKey(it)) }
                                if (libraryPaging != null) add("day-library-paging")
                            },
                        )
                    } else {
                        DayScrollTarget(0, 0)
                    }
                }
            rememberLazyListState(target.index, target.offsetPx)
        }
    DisposableEffect(listState, returnPosition, journalReady) {
        onDispose {
            if (journalReady && returnPosition != null) {
                val visible = listState.layoutInfo.visibleItemsInfo
                val first = visible.firstOrNull { it.index == listState.firstVisibleItemIndex }
                val firstKey = first?.key as? String
                if (firstKey != null) {
                    val post = visible.firstOrNull { (it.key as? String)?.startsWith("post-") == true }
                    returnPosition.capture(
                        DayScrollAnchor(firstKey, listState.firstVisibleItemScrollOffset),
                        post?.let { DayScrollAnchor(it.key as String, (-it.offset).coerceAtLeast(0)) },
                    )
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().background(colors.canvas).safeDrawingPadding()) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding =
                PaddingValues(
                    start = KladdeSpacing.screenGutter,
                    end = KladdeSpacing.screenGutter,
                    bottom = 12.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item("day-hero") {
                Column(
                    Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (mapHeader != null) {
                        Box(Modifier.fillMaxWidth()) {
                            mapHeader()
                            Box(Modifier.padding(8.dp)) {
                                FloatingIconButton(onBack, stringResource(R.string.action_back)) { DesignGlyph(DesignIcon.Back) }
                            }
                        }
                        DayHeading(date, isToday)
                    } else {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FloatingIconButton(onBack, stringResource(R.string.action_back)) { DesignGlyph(DesignIcon.Back) }
                            DayHeading(date, isToday, Modifier.weight(1f))
                        }
                    }
                    if (saved != null) {
                        if (saved.people.isNotEmpty()) DayPeople(saved.people, media, onOpenPerson)
                        DaySummary(
                            timeline,
                            saved,
                            clock,
                            useFahrenheit,
                            libraryCount,
                            suppressHealthHints = healthNotices != null,
                        ) { onOpenMood(null, request.date.toString()) }
                        weatherContent?.invoke(saved)
                    }
                }
            }
            if (healthNotices != null) {
                item("health-notices") {
                    healthNotices()
                }
            }
            if (failed) {
                item("retry") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        DayHint(stringResource(R.string.day_unavailable))
                        KladdeSecondaryButton(stringResource(R.string.action_retry), onRetry)
                    }
                }
            } else if (saved == null) {
                item("loading") {
                    CircularProgressIndicator()
                }
            } else if (rows.isEmpty() && allDay.isEmpty()) {
                item("empty") {
                    DayHint(stringResource(R.string.day_no_posts))
                }
            }
            items(allDay, key = { "all-${it.id.stableKey()}" }) { row ->
                DayExternalRow(row, stringResource(R.string.day_all_day), onOpenSource)
            }
            items(rows, key = ::dayRowKey) { row ->
                when (row) {
                    is DayRow.Post -> {
                        FeedEntryRow(
                            row.entry,
                            clock,
                            onOpenEntry,
                            continuesDay = false,
                            onOpenMood = { id, day -> onOpenMood(id, day) },
                            tags = saved?.tags?.get(row.entry.id).orEmpty(),
                            onOpenTag = onOpenTag,
                            attachments = saved?.attachments?.get(row.entry.id),
                        )
                    }

                    is DayRow.External -> {
                        val time = row.source.displayTime(clock, request)
                        when {
                            row.source.id.source == DaySource.LIBRARY_PHOTOS && libraryPhoto != null -> {
                                libraryPhoto(row.source, time)
                            }

                            (row.source.id.source == DaySource.SLEEP || row.source.id.source == DaySource.WORKOUTS) &&
                                healthRow != null -> {
                                healthRow(row.source)
                            }

                            else -> {
                                DayExternalRow(row.source, time, onOpenSource)
                            }
                        }
                    }
                }
            }
            if (libraryPaging != null) item("day-library-paging") { libraryPaging() }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = KladdeSpacing.screenGutter, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            KladdePrimaryButton(stringResource(R.string.day_add), onAdd)
            onOpenMap?.let { open ->
                TextButton(open, Modifier.heightIn(min = KladdeSpacing.minTouchTarget)) {
                    Text(stringResource(R.string.day_map), color = colors.mainText)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FloatingIconButton(
                    onPreviousDay ?: {},
                    stringResource(R.string.day_previous),
                    enabled = onPreviousDay != null,
                ) { DesignGlyph(DesignIcon.Back) }
                FloatingIconButton(
                    onNextDay ?: {},
                    stringResource(R.string.day_next),
                    enabled = onNextDay != null,
                ) { DesignGlyph(DesignIcon.Chevron) }
            }
        }
    }
}

private fun dayRowKey(row: DayRow): String =
    when (row) {
        is DayRow.Post -> "post-${row.entry.id}"
        is DayRow.External -> "source-${row.source.id.stableKey()}"
    }

@Composable
private fun DayHeading(
    date: String,
    isToday: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        BasicText(
            if (isToday) stringResource(R.string.label_today) else date,
            Modifier.semantics { heading() },
            KladdeTheme.typography.section.copy(color = KladdeTheme.colors.mainText),
        )
        if (isToday) DayHint(date)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DayPeople(
    people: List<DayPerson>,
    media: MediaRepository,
    open: (String) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (person in people) {
            key(person.id) {
                val label = person.displayName?.takeIf(String::isNotBlank) ?: "@${person.handle}"
                val portrait by ownerAvatar(media, person.avatarId)
                Box(
                    Modifier
                        .sizeIn(minWidth = KladdeSpacing.minTouchTarget, minHeight = KladdeSpacing.minTouchTarget)
                        .clickable(role = Role.Button) { open(person.id) }
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    AvatarBadge(
                        label,
                        Modifier.clearAndSetSemantics {},
                        size = 36.dp,
                        portrait = portrait?.let { remember(it) { BitmapPainter(it) } },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DaySummary(
    timeline: DayTimeline,
    saved: DayJournal,
    clock: FeedClock,
    useFahrenheit: Boolean,
    libraryCount: (@Composable () -> Unit)?,
    suppressHealthHints: Boolean,
    onMood: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val mood =
        remember(saved) {
            DailyMood.fromPosts(
                saved.request.date,
                saved.rows.map {
                    MoodPost(it.localDay, it.id, it.occurredMs, it.offsetSec, it.minute, it.mood)
                },
            )
        }
    val number = remember(clock.locale) { NumberFormat.getNumberInstance(clock.locale).apply { maximumFractionDigits = 0 } }

    fun ready(source: DaySource) = (timeline.sourceState(source) as? DaySourceState.Ready)?.value
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        (ready(DaySource.WEATHER) as? DaySourceValue.Weather)?.let {
            val low = number.format(if (useFahrenheit) it.lowC * 1.8 + 32 else it.lowC)
            val high = number.format(if (useFahrenheit) it.highC * 1.8 + 32 else it.highC)
            MetadataPill(stringResource(R.string.day_weather_range, low, high), backgroundColor = colors.pillWeatherBg)
        }
        (ready(DaySource.STEPS) as? DaySourceValue.Steps)?.let {
            MetadataPill(stringResource(R.string.day_steps, number.format(it.count)), backgroundColor = colors.pillStepsBg)
        }
        MetadataPill(
            pluralStringResource(R.plurals.profile_activity_posts, saved.rows.size, saved.rows.size),
            backgroundColor = colors.pillEntriesBg,
        )
        if (saved.ownedPhotoCount > 0) {
            MetadataPill(
                pluralStringResource(R.plurals.day_owned_photos, saved.ownedPhotoCount, saved.ownedPhotoCount),
                backgroundColor = colors.pillPhotosBg,
            )
        }
        libraryCount?.invoke()
        listOf(DaySource.CALENDAR, DaySource.WORKOUTS).forEach { source ->
            (ready(source) as? DaySourceValue.Rows)?.rows?.size?.takeIf { it > 0 }?.let { count ->
                val label = if (source == DaySource.CALENDAR) R.plurals.day_events else R.plurals.day_workouts
                val background = if (source == DaySource.WORKOUTS) colors.pillWorkoutBg else colors.chipBackground
                MetadataPill(pluralStringResource(label, count, count), backgroundColor = background)
            }
        }
        mood.daily.score?.let { score ->
            MetadataPill(
                stringResource(moodLabelRes(score)),
                leading = { MoodFaceReactive(score, size = 16.dp, announce = false) },
                onClick = onMood,
            )
        }
    }
    DaySource.entries.forEach { source ->
        val state = timeline.sourceState(source)
        val isHealth = source == DaySource.STEPS || source == DaySource.SLEEP || source == DaySource.WORKOUTS
        if (suppressHealthHints && isHealth && (state is DaySourceState.Denied || state is DaySourceState.Unavailable)) {
            return@forEach
        }
        val hint =
            when (state) {
                DaySourceState.Loading -> {
                    R.string.day_source_loading
                }

                DaySourceState.Denied -> {
                    R.string.day_source_denied
                }

                is DaySourceState.Unavailable -> {
                    if (state.reason == DaySourceState.Reason.HISTORY_UNAVAILABLE) {
                        R.string.day_source_history_unavailable
                    } else {
                        R.string.day_source_unavailable
                    }
                }

                else -> {
                    null
                }
            }
        if (hint != null) DayHint(stringResource(hint, stringResource(source.title())))
    }
}

@Composable
private fun DayExternalRow(
    row: DaySourceRow,
    time: String,
    open: ((DaySourceRow) -> Unit)?,
) {
    val colors = KladdeTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .then(if (open == null) Modifier else Modifier.clickable(role = Role.Button) { open(row) })
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BasicText(row.label ?: stringResource(row.id.source.title()), style = KladdeTheme.typography.rowTitle.copy(color = colors.mainText))
        DayHint(stringResource(R.string.day_external_subtitle, stringResource(row.id.source.title()), time))
        KladdeHairline()
    }
}

@Composable
private fun DayHint(text: String) {
    BasicText(text, style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText))
}

private fun DaySourceId.stableKey(): String = "${source.name}:${namespace.length}:$namespace:$item"

private fun DaySource.title(): Int =
    when (this) {
        DaySource.LIBRARY_PHOTOS -> R.string.day_source_library
        DaySource.CALENDAR -> R.string.day_source_calendar
        DaySource.STEPS -> R.string.day_source_steps
        DaySource.SLEEP -> R.string.day_source_sleep
        DaySource.WORKOUTS -> R.string.day_source_workouts
        DaySource.VISITS -> R.string.day_source_visits
        DaySource.WEATHER -> R.string.day_source_weather
    }

private fun DaySourceRow.displayTime(
    clock: FeedClock,
    request: DayRequest,
): String {
    fun format(instant: Instant): String {
        val local = instant.atZone(request.zone)
        val time = clock.time(local.hour * 60 + local.minute)
        return if (local.toLocalDate() == request.date) time else "${clock.date(local.toLocalDate().toString())} $time"
    }
    return when (val event = time) {
        is DayEventTime.At -> format(event.instant)
        is DayEventTime.Span -> "${format(event.start)} – ${format(event.endExclusive)}"
        is DayEventTime.Dates -> error("All day rows are not part of the timed section")
    }
}
