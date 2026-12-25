package com.kladde.app.events

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.database.VaultPreferenceDao
import com.kladde.app.database.VaultPreferenceEntity
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal fun CalendarSelection.visibleAmong(calendars: List<VisibleCalendar>) =
    CalendarSelection(
        calendars
            .asSequence()
            .map(VisibleCalendar::id)
            .filter(ids::contains)
            .toSet(),
    )

internal class CalendarSelections(
    initial: CalendarSelection,
    private val persist: suspend (CalendarSelection) -> Unit,
    private val invalidate: () -> Unit,
) {
    private val writes = Mutex()
    private val current = MutableStateFlow(CalendarSelection(initial.ids.toSet()))
    val selected = current.asStateFlow()

    suspend fun replace(
        selection: CalendarSelection,
        isCurrent: () -> Boolean,
    ): Boolean =
        writes.withLock {
            if (!isCurrent()) return@withLock false
            val next = CalendarSelection(selection.ids.toSet())
            if (current.value == next) return@withLock true
            // Once the preference commits, retire the previous lane even if Settings closes.
            withContext(NonCancellable) {
                persist(next)
                current.value = next
                invalidate()
            }
            true
        }
}

internal suspend fun openCalendarSelections(
    dao: VaultPreferenceDao,
    consent: SourceConsentGate,
): CalendarSelections =
    CalendarSelections(parseCalendarSelections(dao.get(CALENDAR_SELECTION_KEY)), { selection ->
        val value =
            selection.ids
                .map(CalendarId::value)
                .sorted()
                .joinToString(",")
        if (value.isEmpty()) {
            dao.delete(CALENDAR_SELECTION_KEY)
        } else {
            dao.put(VaultPreferenceEntity(CALENDAR_SELECTION_KEY, value))
        }
    }, { consent.invalidate(JournalSource.CALENDAR) })

internal fun parseCalendarSelections(value: String?): CalendarSelection {
    if (value.isNullOrBlank()) return CalendarSelection(emptySet())
    val ids =
        value.split(',').map { part ->
            val id = part.toLongOrNull()
            if (id == null || id <= 0L || id.toString() != part) return CalendarSelection(emptySet())
            CalendarId(id)
        }
    return CalendarSelection(ids.toSet())
}

// Device-provider IDs are not part of the portable preferences whitelist.
private const val CALENDAR_SELECTION_KEY = "calendar_selected_ids_v1"
