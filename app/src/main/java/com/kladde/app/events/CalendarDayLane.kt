package com.kladde.app.events

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceGate
import com.kladde.app.day.DaySourceRow
import com.kladde.app.day.DayTimelineLanes
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

@Composable
internal fun rememberDayCalendarOpener(
    consent: SourceConsentGate,
    provider: CalendarProvider,
    sources: DayTimelineLanes,
    retry: Int,
    isCurrent: () -> Boolean,
    selectedCalendars: StateFlow<CalendarSelection>,
    onOpenView: (CalendarViewRequest) -> Unit,
): (DaySourceRow) -> Unit {
    val current by rememberUpdatedState(isCurrent)
    val openView by rememberUpdatedState(onOpenView)
    val sourceGate = remember(consent) { DaySourceGate(consent) }
    val controller = remember(consent, provider) { CalendarController(consent, provider) }
    val calendarStatus by remember(consent) {
        consent.observe(JournalSource.CALENDAR)
    }.collectAsState(initial = consent.status(JournalSource.CALENDAR))
    val selection by selectedCalendars.collectAsState()
    val sourceScope = rememberCoroutineScope()
    val openSourceJob = remember(consent, sources) { AtomicReference<Job?>(null) }

    DisposableEffect(sourceGate, sources) {
        val handle =
            sourceGate.onInvalidate(DaySource.CALENDAR) {
                openSourceJob.getAndSet(null)?.cancel()
                sources.disable(DaySource.CALENDAR)
            }
        onDispose {
            openSourceJob.getAndSet(null)?.cancel()
            handle.close()
        }
    }

    LaunchedEffect(
        sourceGate,
        provider,
        sources,
        calendarStatus.enabled,
        calendarStatus.access,
        calendarStatus.revision,
        selection,
        retry,
    ) {
        if (!calendarStatus.enabled || calendarStatus.access == SourceAccess.DISABLED ||
            calendarStatus.access == SourceAccess.REQUESTING
        ) {
            openSourceJob.getAndSet(null)?.cancel()
            sources.disable(DaySource.CALENDAR)
            return@LaunchedEffect
        }
        if (!calendarStatus.access.allowsRead(JournalSource.CALENDAR)) {
            openSourceJob.getAndSet(null)?.cancel()
            sources.deny(DaySource.CALENDAR)
            return@LaunchedEffect
        }
        val activeTicket = sources.load(DaySource.CALENDAR)
        val requestedSelection = selection
        val published =
            loadCalendarDay(sourceGate, provider, activeTicket, requestedSelection) { req, state ->
                if (selectedCalendars.value == requestedSelection) {
                    sources.publish(req, state)
                } else {
                    sources.invalidate(req)
                }
            }
        if (!published) {
            val after = consent.status(JournalSource.CALENDAR)
            when {
                !after.enabled || after.access == SourceAccess.DISABLED -> sources.disable(DaySource.CALENDAR)
                !after.access.allowsRead(JournalSource.CALENDAR) -> sources.deny(DaySource.CALENDAR)
                else -> sources.invalidate(activeTicket)
            }
        }
    }

    return remember(controller, sources, selectedCalendars) {
        { row: DaySourceRow ->
            if (row.id.source == DaySource.CALENDAR && current() && openSourceJob.get()?.isActive != true) {
                val requestedSelection = selectedCalendars.value
                var launched: Job? = null
                launched =
                    sourceScope.launch {
                        try {
                            openCalendarOccurrence(controller, sources.request, row, requestedSelection) { result ->
                                val request = (result as? CalendarResult.Available)?.value ?: return@openCalendarOccurrence
                                if (!current() || selectedCalendars.value != requestedSelection) return@openCalendarOccurrence
                                openView(request)
                            }
                        } finally {
                            openSourceJob.compareAndSet(launched, null)
                        }
                    }
                openSourceJob.set(launched)
            }
        }
    }
}
