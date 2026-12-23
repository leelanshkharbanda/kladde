package com.kladde.app.day

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal class DayOwnerToken

internal data class DayRequest(
    val date: LocalDate,
    val zone: ZoneId,
    val owner: DayOwnerToken,
    val generation: Long,
) {
    val window = DayWindow(date, zone)
}

internal data class DayWindow(
    val date: LocalDate,
    val zone: ZoneId,
) {
    val start: Instant = date.atStartOfDay(zone).toInstant()
    val endExclusive: Instant = date.plusDays(1).atStartOfDay(zone).toInstant()

    fun contains(instant: Instant): Boolean = instant >= start && instant < endExclusive

    fun overlaps(
        start: Instant,
        endExclusive: Instant,
    ): Boolean = start < endExclusive && this.start < this.endExclusive && start < this.endExclusive && endExclusive > this.start

    fun containsDates(
        first: LocalDate,
        throughExclusive: LocalDate,
    ): Boolean = date >= first && date < throughExclusive
}
