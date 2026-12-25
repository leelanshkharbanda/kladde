package com.kladde.app.reminders

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class ReminderSchedule(
    val id: String,
    val minute: Int,
    val weekdays: Int,
    val enabled: Boolean,
    val revision: Int,
    val createdMs: Long,
    val updatedMs: Long,
)

internal object ReminderRules {
    const val MINUTES_PER_DAY = 24 * 60
    const val MAX_MINUTE = MINUTES_PER_DAY - 1
    const val ALL_WEEKDAYS = 0x7F

    /**
     * Inline notification reply is backed by K31's canonical encrypted capture inbox.
     */
    const val INLINE_CAPTURE_AVAILABLE = true

    fun bitForDay(dayOfWeek: DayOfWeek): Int = 1 shl (dayOfWeek.value - 1)

    fun isValidMinute(minute: Int): Boolean = minute in 0..MAX_MINUTE

    fun isValidWeekdays(weekdays: Int): Boolean = weekdays in 1..ALL_WEEKDAYS

    fun validate(
        minute: Int,
        weekdays: Int,
    ) {
        require(isValidMinute(minute)) { "Reminder minute must be in 0..$MAX_MINUTE" }
        require(isValidWeekdays(weekdays)) { "Reminder must select at least one weekday" }
    }

    fun nextRevision(current: Int): Int = current + 1

    fun shouldFire(
        schedule: ReminderSchedule?,
        id: String,
        revision: Int,
    ): Boolean =
        schedule != null &&
            schedule.enabled &&
            schedule.id == id &&
            schedule.revision == revision &&
            isValidMinute(schedule.minute) &&
            isValidWeekdays(schedule.weekdays)

    fun requestCode(
        id: String,
        revision: Int,
    ): Int {
        var result = 17
        result = 31 * result + id.hashCode()
        result = 31 * result + revision
        return result
    }

    fun notificationId(id: String): Int = id.hashCode() and 0x7FFF_FFFF

    fun formatLocalTime(
        minute: Int,
        locale: Locale = Locale.getDefault(),
    ): String {
        val safeMinute = minute.coerceIn(0, MAX_MINUTE)
        val time = LocalTime.of(safeMinute / 60, safeMinute % 60)
        return time.format(DateTimeFormatter.ofPattern("HH:mm", locale))
    }

    fun selectedDayIndices(weekdays: Int): List<Int> = (0..6).filter { (weekdays and (1 shl it)) != 0 }

    fun toggleDay(
        weekdays: Int,
        dayIndex: Int,
    ): Int {
        require(dayIndex in 0..6) { "Day index must be in 0..6" }
        return weekdays xor (1 shl dayIndex)
    }
}

/** The delivered alarm was one-shot. Ignoring a stale revision must not cancel any newer alarm. */
internal fun deliverCurrentReminder(
    id: String,
    revision: Int,
    current: () -> ReminderSchedule?,
    canNotify: () -> Boolean,
    deliver: (ReminderSchedule) -> Unit,
) {
    val schedule = current() ?: return
    if (ReminderRules.shouldFire(schedule, id, revision) && canNotify()) deliver(schedule)
}
