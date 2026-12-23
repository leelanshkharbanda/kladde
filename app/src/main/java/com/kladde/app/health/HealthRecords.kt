package com.kladde.app.health

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class HealthDayWindow(
    val date: LocalDate,
    val zone: ZoneId,
) {
    val start: Instant = date.atStartOfDay(zone).toInstant()
    val endExclusive: Instant = date.plusDays(1).atStartOfDay(zone).toInstant()

    fun contains(instant: Instant): Boolean = !instant.isBefore(start) && instant.isBefore(endExclusive)

    fun overlaps(
        from: Instant,
        to: Instant,
    ): Boolean = from < endExclusive && to > start
}

internal data class HealthInterval(
    val start: Instant,
    val end: Instant,
) {
    init {
        require(start < end)
    }

    val duration: Duration get() = Duration.between(start, end)

    fun overlap(other: HealthInterval): HealthInterval? {
        val left = maxOf(start, other.start)
        val right = minOf(end, other.end)
        return if (left < right) HealthInterval(left, right) else null
    }
}

internal enum class SleepKind(
    val asleep: Boolean = false,
) {
    UNKNOWN,
    AWAKE,
    ASLEEP(true),
    LIGHT(true),
    DEEP(true),
    REM(true),
}

internal data class SleepStage(
    val time: HealthInterval,
    val kind: SleepKind,
)

internal data class SleepRecord(
    val id: String,
    val time: HealthInterval,
    val stages: List<SleepStage>,
)

internal data class SleepSummary(
    val id: String,
    val time: HealthInterval,
    val stages: List<SleepStage>,
) {
    val wakeTime: Instant get() = time.end
    val unknownDuration: Duration = durationOf(SleepKind.UNKNOWN)
    val recordedAsleep: Duration =
        stages.filter { it.kind.asleep }.fold(Duration.ZERO) { total, stage -> total + stage.time.duration }
    val totalAsleep: Duration? get() = recordedAsleep.takeIf { unknownDuration.isZero }

    private fun durationOf(kind: SleepKind): Duration =
        stages.filter { it.kind == kind }.fold(Duration.ZERO) { total, stage -> total + stage.time.duration }
}

internal data class WorkoutRecord(
    val id: String,
    val time: HealthInterval,
    val exerciseType: Int,
)

internal fun Iterable<SleepRecord>.sleepFor(window: HealthDayWindow): List<SleepSummary> {
    val candidates =
        asSequence()
            .filter { it.id.isNotBlank() && window.contains(it.time.end) }
            .map { SleepSummary(it.id, it.time, normalizeStages(it)) }
            .sortedWith(
                compareByDescending<SleepSummary> { it.time.duration - it.unknownDuration }
                    .thenByDescending { it.recordedAsleep }
                    .thenByDescending { it.time.duration }
                    .thenBy { it.time.start }
                    .thenBy { it.id },
            ).toList()
    val chosen = mutableListOf<SleepSummary>()
    for (record in candidates) {
        if (chosen.none { it.id == record.id || it.time.overlap(record.time) != null }) {
            chosen += record
        }
    }
    return chosen.sortedBy { it.time.end }
}

private fun normalizeStages(record: SleepRecord): List<SleepStage> {
    val edges =
        sortedMapOf(
            record.time.start to IntArray(SleepKind.entries.size),
            record.time.end to IntArray(SleepKind.entries.size),
        )
    for (stage in record.stages) {
        val time = stage.time.overlap(record.time) ?: continue
        edges.getOrPut(time.start) { IntArray(SleepKind.entries.size) }[stage.kind.ordinal]++
        edges.getOrPut(time.end) { IntArray(SleepKind.entries.size) }[stage.kind.ordinal]--
    }

    return buildList {
        val active = IntArray(SleepKind.entries.size)
        for ((left, right) in edges.keys.zipWithNext()) {
            val delta = edges.getValue(left)
            for (i in active.indices) active[i] += delta[i]
            val kind =
                when {
                    active[SleepKind.AWAKE.ordinal] > 0 -> {
                        SleepKind.AWAKE
                    }

                    active[SleepKind.UNKNOWN.ordinal] > 0 -> {
                        SleepKind.UNKNOWN
                    }

                    else -> {
                        val asleep = SleepKind.entries.filter { it.asleep && active[it.ordinal] > 0 }
                        asleep.singleOrNull() ?: if (asleep.isEmpty()) SleepKind.UNKNOWN else SleepKind.ASLEEP
                    }
                }
            val previous = lastOrNull()
            if (previous?.kind == kind) {
                this[lastIndex] = SleepStage(HealthInterval(previous.time.start, right), kind)
            } else {
                add(SleepStage(HealthInterval(left, right), kind))
            }
        }
    }
}

internal fun Iterable<WorkoutRecord>.workoutsFor(window: HealthDayWindow): List<WorkoutRecord> =
    asSequence()
        .filter { it.id.isNotBlank() && window.overlaps(it.time.start, it.time.end) }
        .sortedWith(compareBy<WorkoutRecord> { it.time.start }.thenBy { it.id })
        .distinctBy(WorkoutRecord::id)
        .distinctBy { it.time to it.exerciseType }
        .toList()
