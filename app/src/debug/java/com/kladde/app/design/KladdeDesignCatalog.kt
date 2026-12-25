package com.kladde.app.design

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

class DesignCatalogActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            KladdeTheme(preferSolidPanels = intent.getBooleanExtra("solid", false)) {
                KladdeDesignCatalog(onClose = ::finish)
            }
        }
    }
}

@Composable
fun KladdeDesignCatalog(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KladdeTheme.colors
    Box(
        modifier
            .fillMaxSize()
            .background(colors.canvas)
            .notebookDotGrid()
            .safeDrawingPadding(),
    ) {
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = KladdeSpacing.maxContentWidth)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            SheetHeader(stringResource(R.string.k06_catalog), onClose)
            Column(
                Modifier.padding(horizontal = KladdeSpacing.screenGutter, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(KladdeSpacing.section),
            ) {
                FeedSample()
                KladdeHairline()
                MoodSample()
                KladdeHairline()
                PersonSample()
                KladdeHairline()
                CalendarSample()
                KladdeHairline()
                KladdeEmptyState(
                    title = stringResource(R.string.app_name),
                    body = stringResource(R.string.k06_empty),
                    actionLabel = stringResource(R.string.action_done),
                    onAction = onClose,
                )
            }
        }
    }
}

@Composable
private fun FeedSample() {
    var action by rememberSaveable { mutableStateOf<Int?>(null) }
    var dayExpanded by rememberSaveable { mutableStateOf(false) }
    val colors = KladdeTheme.colors
    val profile = stringResource(R.string.k06_profile)
    val title = stringResource(R.string.label_today)
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val markSize = 20.dp
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FloatingIconButton({ action = R.string.k06_profile }, profile) {
                DesignGlyph(DesignIcon.Profile)
            }
            FloatingPanel(shape = CircleShape) {
                Row {
                    SampleAction(DesignIcon.Search, R.string.k06_search) { action = R.string.k06_search }
                    SampleAction(DesignIcon.Calendar, R.string.k06_calendar) { action = R.string.k06_calendar }
                }
            }
        }
        if (maxWidth >= KladdeSpacing.minTouchTarget * 4 + markSize) KladdeMark(size = markSize)
    }
    DaySummaryPill(
        dayLabel = title,
        entryCount = 3,
        stepsLabel = "780",
        photoCount = 6,
        eventCount = 1,
        workoutCount = 1,
        peopleLabels = listOf("A", "L", "M"),
        peoplePortraits =
            listOf(
                painterResource(R.drawable.k06_portrait_a),
                painterResource(R.drawable.k06_portrait_l),
                painterResource(R.drawable.k06_portrait_m),
            ),
        accessibleSummary = stringResource(R.string.k06_day_summary, title),
        isHeading = true,
        onLongClickLabel = stringResource(R.string.feed_day_options),
        onLongClick = { action = R.string.feed_day_options },
        onClick = { dayExpanded = !dayExpanded },
    )
    if (dayExpanded) WeekStampSample()
    Row(horizontalArrangement = Arrangement.spacedBy(KladdeSpacing.avatarGap)) {
        AvatarBadge(label = "R", modifier = Modifier.clearAndSetSemantics {})
        Column(verticalArrangement = Arrangement.spacedBy(KladdeSpacing.compact)) {
            BasicText("Robin", style = KladdeTheme.typography.rowTitle.copy(color = colors.mainText))
            BasicText(
                stringResource(R.string.k06_sample_entry),
                style = KladdeTheme.typography.body.copy(color = colors.mainText),
            )
            MetadataPill(stringResource(R.string.mood_good), leading = { MoodFace(4, size = 14.dp, announce = false) }) {
                action = R.string.mood_good
            }
        }
    }
    Box(Modifier.fillMaxWidth().matteGlass(frosted = true)) {
        Column(Modifier.padding(8.dp)) {
            BasicText(
                stringResource(R.string.composer_placeholder),
                modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 8.dp),
                style = KladdeTheme.typography.body.copy(color = colors.secondaryText),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Row {
                    SampleAction(DesignIcon.Add, R.string.k06_add) { action = R.string.k06_add }
                    SampleAction(DesignIcon.Mood, R.string.k06_mood) { action = R.string.k06_mood }
                    SampleAction(DesignIcon.Tag, R.string.k06_tags) { action = R.string.k06_tags }
                }
                Row {
                    SampleAction(DesignIcon.Voice, R.string.k06_voice) { action = R.string.k06_voice }
                    SampleAction(DesignIcon.Save, R.string.action_save, enabled = false) { }
                }
            }
        }
    }
    action?.let {
        BasicText(
            stringResource(it),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
        )
    }
}

@Composable
private fun SampleAction(
    icon: DesignIcon,
    label: Int,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val description = stringResource(label)
    Box(
        Modifier
            .sizeIn(minWidth = KladdeSpacing.minTouchTarget, minHeight = KladdeSpacing.minTouchTarget)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            if (enabled) Modifier else Modifier.size(34.dp).background(colors.chipBackground, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            DesignGlyph(icon, color = if (enabled) colors.mainText else colors.secondaryText)
        }
    }
}

@Composable
private fun MoodSample() {
    var committed by rememberSaveable { mutableStateOf<Int?>(null) }
    var open by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.k06_mood)
    TextButton(onClick = { open = true }) {
        Text("$title: ${stringResource(moodLabelRes(committed))}")
    }
    if (open) {
        var staged by rememberSaveable { mutableStateOf(committed) }
        MoodChoiceSheet(
            title = title,
            stagedMood = staged,
            onStage = { staged = it },
            canConfirm = staged != null || committed != null,
            onDone = {
                committed = staged
                open = false
            },
            onCancel = { open = false },
        )
    }
}

@Composable
private fun WeekStampSample() {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val anchor = LocalDate.of(2026, 12, 20)
    val fullDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)
    WeekMoodStampStrip(
        (6 downTo 0).map { offset ->
            val date = anchor.minusDays(offset.toLong())
            WeekStampItem(
                label = date.dayOfWeek.getDisplayName(TextStyle.NARROW_STANDALONE, locale),
                dayNumber = date.dayOfMonth.toString(),
                spokenDate = fullDate.format(date),
                mark =
                    when (offset) {
                        0 -> WeekStampMark.Rated(4)
                        2 -> WeekStampMark.Unrated
                        6 -> WeekStampMark.Unknown
                        else -> WeekStampMark.Empty
                    },
                isActive = offset == 0,
            )
        },
    )
}

@Composable
private fun CalendarSample() {
    var date by rememberSaveable { mutableStateOf<Int?>(null) }
    val colors = KladdeTheme.colors
    SheetHeader(stringResource(R.string.k06_calendar), onClose = { date = null }, closeAtEnd = true)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val rows = (18..24).chunked((maxWidth / KladdeSpacing.minTouchTarget).toInt().coerceAtLeast(1))
        Column {
            rows.forEach { days ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    days.forEach { day ->
                        val today = day == 21
                        val description =
                            stringResource(
                                if (today) R.string.k06_day_today else R.string.k06_day,
                                day,
                            )
                        Box(
                            Modifier
                                .size(KladdeSpacing.minTouchTarget)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { date = day }
                                .semantics { contentDescription = description },
                            contentAlignment = Alignment.Center,
                        ) {
                            MoodRing(
                                morningMood = 4.takeIf { day != 20 },
                                middayMood = 5.takeIf { day < 20 },
                                eveningMood = null,
                                isToday = today,
                                hasActivityWithoutMood = day == 20,
                            )
                            val style = if (today) KladdeTheme.typography.rowTitle else KladdeTheme.typography.chip
                            BasicText(
                                day.toString(),
                                Modifier.clearAndSetSemantics {},
                                style.copy(color = if (day == date) colors.accent else colors.mainText),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonSample() {
    val colors = KladdeTheme.colors
    Box(
        Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(listOf(colors.pillWeatherBg, colors.canvas)),
            ).padding(vertical = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        KladdeMark(
            Modifier.align(Alignment.TopStart).padding(start = 24.dp),
            size = 32.dp,
            tint = colors.pillWeatherFg.copy(alpha = 0.05f),
            glyphColor = colors.pillWeatherFg.copy(alpha = 0.16f),
        )
        KladdeMark(
            Modifier.align(Alignment.BottomEnd).padding(end = 32.dp),
            size = 26.dp,
            tint = colors.pillStepsFg.copy(alpha = 0.06f),
            glyphColor = colors.pillStepsFg.copy(alpha = 0.16f),
        )
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(KladdeSpacing.avatarGap),
        ) {
            AvatarBadge(
                label = "M",
                modifier = Modifier.clearAndSetSemantics {},
                size = KladdeSpacing.heroAvatar,
                backgroundColor = colors.pillStepsBg,
                textColor = colors.pillStepsFg,
            )
            BasicText("Mira", style = KladdeTheme.typography.hero.copy(color = colors.mainText))
        }
    }
}
