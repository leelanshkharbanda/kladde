package com.kladde.app.health

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import java.time.Duration
import java.time.Instant

internal enum class HealthKind(
    val source: JournalSource,
) {
    STEPS(JournalSource.HEALTH_STEPS),
    SLEEP(JournalSource.HEALTH_SLEEP),
    WORKOUTS(JournalSource.HEALTH_WORKOUTS),
}

internal data class HealthGrant(
    val foreground: Boolean,
    val enabled: Set<HealthKind>,
    val historyEnabled: Boolean,
    val revision: Long,
    val kindEpochs: Map<HealthKind, Long> = emptyMap(),
    val historyEpoch: Long = 0,
) {
    fun forKind(kind: HealthKind) =
        copy(
            enabled = if (kind in enabled) setOf(kind) else emptySet(),
            kindEpochs = mapOf(kind to (kindEpochs[kind] ?: 0)),
        )
}

internal fun Map<JournalSource, SourceStatus>.toHealthGrant(): HealthGrant {
    fun SourceStatus?.isForegroundActive(): Boolean =
        this != null && enabled && access != SourceAccess.DISABLED && access != SourceAccess.REQUESTING

    val activeKinds = HealthKind.entries.filterTo(mutableSetOf()) { get(it.source).isForegroundActive() }
    val history = get(JournalSource.HEALTH_HISTORY)
    val foreground =
        activeKinds.isNotEmpty() || history.isForegroundActive() ||
            values.any { it.access != SourceAccess.DISABLED }
    return HealthGrant(
        foreground = foreground,
        enabled = activeKinds,
        historyEnabled = history.isForegroundActive(),
        revision = 0L,
        kindEpochs = HealthKind.entries.associateWith { get(it.source)?.revision ?: 0L },
        historyEpoch = history?.revision ?: 0L,
    )
}

internal enum class HealthProblem {
    UNSUPPORTED,
    DENIED,
    HISTORY_UNAVAILABLE,
    SERVICE_UNAVAILABLE,
    INVALID_RESPONSE,
}

internal sealed interface HealthValue {
    data class Steps(
        val count: Long,
    ) : HealthValue

    data class Sleep(
        val sessions: List<SleepSummary>,
    ) : HealthValue

    data class Workouts(
        val sessions: List<WorkoutRecord>,
    ) : HealthValue
}

internal sealed interface HealthResult {
    data object Disabled : HealthResult

    data object Loading : HealthResult

    data object Missing : HealthResult

    data class Unavailable(
        val problem: HealthProblem,
    ) : HealthResult

    data class Ready(
        val value: HealthValue,
    ) : HealthResult
}

internal data class HealthDaySnapshot(
    val steps: HealthResult = HealthResult.Disabled,
    val sleep: HealthResult = HealthResult.Disabled,
    val workouts: HealthResult = HealthResult.Disabled,
)

internal interface HealthGateway {
    fun available(): Boolean

    fun granted(kind: HealthKind): Boolean

    fun historyGranted(): Boolean

    suspend fun steps(interval: HealthInterval): Long?

    suspend fun sleep(
        interval: HealthInterval,
        ensureGranted: () -> Unit,
    ): List<SleepRecord>

    suspend fun workouts(
        interval: HealthInterval,
        ensureGranted: () -> Unit,
    ): List<WorkoutRecord>
}

internal class HealthFailure(
    val problem: HealthProblem,
) : RuntimeException()

private class ScopeChanged : RuntimeException()

internal class HealthDayReader(
    private val gateway: HealthGateway,
    private val grant: () -> HealthGrant,
    private val now: () -> Instant = Instant::now,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(
        kind: HealthKind,
        window: HealthDayWindow,
        grants: Flow<HealthGrant>,
    ): Flow<HealthResult> =
        grants.map { it.forKind(kind) }.distinctUntilChanged().transformLatest { scope ->
            if (!scope.foreground || kind !in scope.enabled) {
                emit(HealthResult.Disabled)
            } else {
                emit(HealthResult.Loading)
                emit(read(kind, window))
            }
        }

    fun observeDay(
        window: HealthDayWindow,
        grants: Flow<HealthGrant>,
    ): Flow<HealthDaySnapshot> =
        combine(
            observe(HealthKind.STEPS, window, grants),
            observe(HealthKind.SLEEP, window, grants),
            observe(HealthKind.WORKOUTS, window, grants),
            ::HealthDaySnapshot,
        )

    suspend fun read(
        kind: HealthKind,
        window: HealthDayWindow,
    ): HealthResult {
        val initial = grant().forKind(kind)
        if (!initial.foreground || kind !in initial.enabled) return HealthResult.Disabled
        if (window.start >= window.endExclusive) return HealthResult.Missing
        val lookback =
            when (kind) {
                HealthKind.STEPS -> {
                    window.start
                }

                else -> {
                    window.date
                        .minusDays(1)
                        .atStartOfDay(window.zone)
                        .toInstant()
                }
            }

        fun scopeChanged() = grant().forKind(kind) != initial

        fun historyAllowed() = initial.historyEnabled && gateway.historyGranted()

        fun checkAccess(needsHistory: Boolean = false) {
            if (scopeChanged()) throw ScopeChanged()
            if (!gateway.available()) throw HealthFailure(HealthProblem.UNSUPPORTED)
            if (!gateway.granted(kind)) throw HealthFailure(HealthProblem.DENIED)
            if (needsHistory && !historyAllowed()) throw HealthFailure(HealthProblem.HISTORY_UNAVAILABLE)
        }

        fun unavailable(problem: HealthProblem) = if (scopeChanged()) HealthResult.Disabled else HealthResult.Unavailable(problem)

        return try {
            currentCoroutineContext().ensureActive()
            checkAccess()
            // The first grant date is not exposed. Now minus 30 days is a conservative floor.
            val recentFrom = now().minus(Duration.ofDays(30))
            val start =
                when {
                    lookback >= recentFrom || historyAllowed() -> lookback
                    window.start >= recentFrom -> recentFrom
                    else -> throw HealthFailure(HealthProblem.HISTORY_UNAVAILABLE)
                }
            val needsHistory = start < recentFrom
            val interval = HealthInterval(start, window.endExclusive)

            fun checkReadAccess() = checkAccess(needsHistory)

            fun readable(time: HealthInterval) = needsHistory || time.start >= recentFrom

            val value =
                when (kind) {
                    HealthKind.STEPS -> {
                        gateway.steps(interval)?.let {
                            if (it < 0) throw HealthFailure(HealthProblem.INVALID_RESPONSE)
                            HealthValue.Steps(it)
                        }
                    }

                    HealthKind.SLEEP -> {
                        gateway
                            .sleep(interval, ::checkReadAccess)
                            .filter { readable(it.time) }
                            .sleepFor(window)
                            .takeIf { it.isNotEmpty() }
                            ?.let { HealthValue.Sleep(it) }
                    }

                    HealthKind.WORKOUTS -> {
                        gateway
                            .workouts(interval, ::checkReadAccess)
                            .filter { readable(it.time) }
                            .workoutsFor(window)
                            .takeIf { it.isNotEmpty() }
                            ?.let { HealthValue.Workouts(it) }
                    }
                }
            currentCoroutineContext().ensureActive()
            checkReadAccess()
            value?.let { HealthResult.Ready(it) } ?: HealthResult.Missing
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ScopeChanged) {
            HealthResult.Disabled
        } catch (failure: HealthFailure) {
            unavailable(failure.problem)
        } catch (_: SecurityException) {
            unavailable(HealthProblem.DENIED)
        } catch (_: IllegalArgumentException) {
            unavailable(HealthProblem.INVALID_RESPONSE)
        } catch (_: IllegalStateException) {
            unavailable(HealthProblem.SERVICE_UNAVAILABLE)
        }
    }
}
