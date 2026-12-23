package com.kladde.app.reminders

import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime

internal object ReminderSchedulerLogic {
    /**
     * Computes the next valid trigger instant strictly after [now] for a reminder
     * at [minuteOfDay] (0..1439) on weekdays represented by [weekdaysMask]
     * (Monday = bit 0 .. Sunday = bit 6).
     *
     * DST rules (per docs/data.md):
     * - Repeated hour (fall-back): fires once on the selected local date using
     *   the earlier offset. If [now] is already at or past that first occurrence,
     *   that local date is skipped and the next matching date is returned.
     * - Skipped hour (spring-forward): advances to the next valid instant after
     *   the transition gap.
     */
    fun nextTriggerInstant(
        now: ZonedDateTime,
        minuteOfDay: Int,
        weekdaysMask: Int,
    ): ZonedDateTime? {
        if (!ReminderRules.isValidMinute(minuteOfDay) || !ReminderRules.isValidWeekdays(weekdaysMask)) {
            return null
        }

        val zone = now.zone
        val rules = zone.rules
        val targetTime = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
        val startDate = now.toLocalDate()
        val nowInstant = now.toInstant()

        for (dayOffset in 0L..7L) {
            val candidateDate = startDate.plusDays(dayOffset)
            val dayBit = ReminderRules.bitForDay(candidateDate.dayOfWeek)
            if ((weekdaysMask and dayBit) == 0) continue

            val localDateTime = LocalDateTime.of(candidateDate, targetTime)
            val transition = rules.getTransition(localDateTime)
            val candidate =
                if (transition != null && transition.isGap) {
                    transition.dateTimeAfter.atZone(zone)
                } else {
                    // With preferredOffset = null, ofLocal selects the earlier offset on overlaps.
                    ZonedDateTime.ofLocal(localDateTime, zone, null)
                }

            if (candidate.toInstant().isAfter(nowInstant)) {
                return candidate
            }
        }
        return null
    }
}
