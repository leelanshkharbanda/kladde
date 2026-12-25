package com.kladde.app.health

import com.kladde.app.day.DayEventTime
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceGate
import com.kladde.app.day.DaySourceId
import com.kladde.app.day.DaySourceProvider
import com.kladde.app.day.DaySourceRequest
import com.kladde.app.day.DaySourceRow
import com.kladde.app.day.DaySourceState
import com.kladde.app.day.DaySourceValue

internal const val HEALTH_CONNECT_NAMESPACE = "health_connect"

internal fun HealthKind.toDaySource(): DaySource =
    when (this) {
        HealthKind.STEPS -> DaySource.STEPS
        HealthKind.SLEEP -> DaySource.SLEEP
        HealthKind.WORKOUTS -> DaySource.WORKOUTS
    }

internal fun DaySource.toHealthKind(): HealthKind? =
    when (this) {
        DaySource.STEPS -> HealthKind.STEPS
        DaySource.SLEEP -> HealthKind.SLEEP
        DaySource.WORKOUTS -> HealthKind.WORKOUTS
        else -> null
    }

internal fun HealthDaySnapshot.withResult(
    kind: HealthKind,
    result: HealthResult,
): HealthDaySnapshot =
    when (kind) {
        HealthKind.STEPS -> copy(steps = result)
        HealthKind.SLEEP -> copy(sleep = result)
        HealthKind.WORKOUTS -> copy(workouts = result)
    }

internal fun HealthResult.toDaySourceState(source: DaySource): DaySourceState.Complete? =
    when (this) {
        HealthResult.Disabled, HealthResult.Loading -> {
            null
        }

        HealthResult.Missing -> {
            DaySourceState.Empty
        }

        is HealthResult.Unavailable -> {
            when (problem) {
                HealthProblem.DENIED -> DaySourceState.Denied
                HealthProblem.UNSUPPORTED -> DaySourceState.Unavailable(DaySourceState.Reason.UNSUPPORTED)
                HealthProblem.HISTORY_UNAVAILABLE -> DaySourceState.Unavailable(DaySourceState.Reason.HISTORY_UNAVAILABLE)
                HealthProblem.INVALID_RESPONSE -> DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE)
                HealthProblem.SERVICE_UNAVAILABLE -> DaySourceState.Unavailable(DaySourceState.Reason.FAILED)
            }
        }

        is HealthResult.Ready -> {
            when (val value = value) {
                is HealthValue.Steps -> {
                    if (source == DaySource.STEPS && value.count >= 0L) {
                        DaySourceState.Ready(DaySourceValue.Steps(value.count))
                    } else {
                        DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE)
                    }
                }

                is HealthValue.Sleep -> {
                    if (source == DaySource.SLEEP) {
                        DaySourceState.Ready(
                            DaySourceValue.Rows(
                                value.sessions.map { summary ->
                                    DaySourceRow(
                                        id = DaySourceId(DaySource.SLEEP, HEALTH_CONNECT_NAMESPACE, summary.id),
                                        time = DayEventTime.At(summary.wakeTime),
                                    )
                                },
                            ),
                        )
                    } else {
                        DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE)
                    }
                }

                is HealthValue.Workouts -> {
                    if (source == DaySource.WORKOUTS) {
                        DaySourceState.Ready(
                            DaySourceValue.Rows(
                                value.sessions.map { record ->
                                    DaySourceRow(
                                        id = DaySourceId(DaySource.WORKOUTS, HEALTH_CONNECT_NAMESPACE, record.id),
                                        time = DayEventTime.Span(record.time.start, record.time.end),
                                    )
                                },
                            ),
                        )
                    } else {
                        DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE)
                    }
                }
            }
        }
    }

internal class HealthDaySourceProvider(
    private val readHealth: suspend (HealthKind, HealthDayWindow) -> HealthResult,
    private val onCaptured: (HealthResult) -> Unit = {},
) : DaySourceProvider {
    override suspend fun read(request: DaySourceRequest): DaySourceState.Complete {
        val kind =
            request.source.toHealthKind()
                ?: return DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE)
        val window = HealthDayWindow(request.day.date, request.day.zone)
        val result = readHealth(kind, window)
        onCaptured(result)
        return result.toDaySourceState(request.source)
            ?: DaySourceState.Unavailable(DaySourceState.Reason.FAILED)
    }
}

internal suspend fun loadHealthDay(
    gate: DaySourceGate,
    readHealth: suspend (HealthKind, HealthDayWindow) -> HealthResult,
    ticket: DaySourceRequest,
    publish: (DaySourceRequest, HealthResult, DaySourceState.Complete) -> Unit,
): Boolean {
    if (ticket.source.toHealthKind() == null) return false
    var captured: HealthResult = HealthResult.Disabled
    val provider = HealthDaySourceProvider(readHealth) { result -> captured = result }
    return gate.read(ticket, provider) { issued, state ->
        publish(issued, captured, state)
    }
}
