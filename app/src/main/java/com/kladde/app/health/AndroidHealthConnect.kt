package com.kladde.app.health

import android.content.Context
import android.content.pm.PackageManager
import android.health.connect.AggregateRecordsRequest
import android.health.connect.AggregateRecordsResponse
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.HealthPermissions
import android.health.connect.ReadRecordsRequestUsingFilters
import android.health.connect.ReadRecordsResponse
import android.health.connect.TimeInstantRangeFilter
import android.health.connect.datatypes.ExerciseSessionRecord
import android.health.connect.datatypes.Record
import android.health.connect.datatypes.SleepSessionRecord
import android.health.connect.datatypes.SleepSessionRecord.StageType
import android.health.connect.datatypes.StepsRecord
import android.os.OutcomeReceiver
import com.kladde.app.consent.SourceConsentGate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class AndroidHealthConnect(
    context: Context,
    private val grants: Flow<HealthGrant>,
    currentGrant: () -> HealthGrant,
) {
    constructor(context: Context, grants: StateFlow<HealthGrant>) : this(context, grants, { grants.value })

    constructor(context: Context, consentGate: SourceConsentGate) : this(
        context = context,
        grants = consentGate.states.map { it.toHealthGrant() },
        currentGrant = { consentGate.states.value.toHealthGrant() },
    )

    private val gateway = PlatformHealthGateway(context)
    private val reader = HealthDayReader(gateway, grant = currentGrant)

    fun isAvailable(): Boolean = gateway.available()

    fun observe(
        kind: HealthKind,
        window: HealthDayWindow,
    ): Flow<HealthResult> = reader.observe(kind, window, grants)

    fun observeDay(window: HealthDayWindow): Flow<HealthDaySnapshot> = reader.observeDay(window, grants)

    suspend fun read(
        kind: HealthKind,
        window: HealthDayWindow,
    ): HealthResult = reader.read(kind, window)
}

private class PlatformHealthGateway(
    context: Context,
) : HealthGateway {
    private val app = context.applicationContext

    override fun available(): Boolean = app.getSystemService(HealthConnectManager::class.java) != null

    override fun granted(kind: HealthKind): Boolean =
        granted(
            when (kind) {
                HealthKind.STEPS -> HealthPermissions.READ_STEPS
                HealthKind.SLEEP -> HealthPermissions.READ_SLEEP
                HealthKind.WORKOUTS -> HealthPermissions.READ_EXERCISE
            },
        )

    override fun historyGranted(): Boolean = granted(HealthPermissions.READ_HEALTH_DATA_HISTORY)

    override suspend fun steps(interval: HealthInterval): Long? {
        val count = StepsRecord.STEPS_COUNT_TOTAL
        return call<AggregateRecordsResponse<Long>> { manager, outcome ->
            manager.aggregate(stepsRequest(interval), callbackExecutor, outcome)
        }.get(count)
    }

    override suspend fun sleep(
        interval: HealthInterval,
        ensureGranted: () -> Unit,
    ): List<SleepRecord> =
        pages(SleepSessionRecord::class.java, interval, ensureGranted) { record ->
            SleepRecord(
                record.metadata.id,
                HealthInterval(record.startTime, record.endTime),
                record.stages.map { SleepStage(HealthInterval(it.startTime, it.endTime), sleepKind(it.type)) },
            )
        }

    override suspend fun workouts(
        interval: HealthInterval,
        ensureGranted: () -> Unit,
    ): List<WorkoutRecord> =
        pages(ExerciseSessionRecord::class.java, interval, ensureGranted) { record ->
            WorkoutRecord(record.metadata.id, HealthInterval(record.startTime, record.endTime), record.exerciseType)
        }

    private suspend fun <T : Record, R> pages(
        type: Class<T>,
        interval: HealthInterval,
        ensureGranted: () -> Unit,
        convert: (T) -> R,
    ): List<R> {
        val rows = mutableListOf<R>()
        var token = -1L
        repeat(32) {
            currentCoroutineContext().ensureActive()
            ensureGranted()
            val request = intervalRequest(type, interval, token)
            val response =
                call<ReadRecordsResponse<T>> { manager, outcome ->
                    manager.readRecords(request, callbackExecutor, outcome)
                }
            ensureGranted()
            rows += response.records.map(convert)
            token = response.nextPageToken
            if (token == -1L) return rows
        }
        throw HealthFailure(HealthProblem.SERVICE_UNAVAILABLE)
    }

    private fun granted(permission: String): Boolean = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private suspend fun <T : Any> call(execute: (HealthConnectManager, OutcomeReceiver<T, HealthConnectException>) -> Unit): T {
        val manager =
            app.getSystemService(HealthConnectManager::class.java)
                ?: throw HealthFailure(HealthProblem.UNSUPPORTED)
        return suspendCancellableCoroutine { continuation ->
            val receiver =
                object : OutcomeReceiver<T, HealthConnectException> {
                    override fun onResult(result: T) {
                        if (continuation.isActive) continuation.resume(result)
                    }

                    override fun onError(error: HealthConnectException) {
                        if (continuation.isActive) continuation.resumeWithException(HealthFailure(error.problem()))
                    }
                }
            try {
                execute(manager, receiver)
            } catch (error: HealthConnectException) {
                if (continuation.isActive) continuation.resumeWithException(HealthFailure(error.problem()))
            } catch (error: SecurityException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            } catch (_: IllegalStateException) {
                if (continuation.isActive) continuation.resumeWithException(HealthFailure(HealthProblem.SERVICE_UNAVAILABLE))
            }
        }
    }
}

private val callbackExecutor = Executor { it.run() }

internal fun stepsRequest(interval: HealthInterval): AggregateRecordsRequest<Long> =
    AggregateRecordsRequest
        .Builder<Long>(interval.filter())
        .addAggregationType(StepsRecord.STEPS_COUNT_TOTAL)
        .build()

internal fun <T : Record> intervalRequest(
    type: Class<T>,
    interval: HealthInterval,
    token: Long,
): ReadRecordsRequestUsingFilters<T> =
    ReadRecordsRequestUsingFilters
        .Builder(type)
        .setTimeRangeFilter(interval.filter())
        .setPageSize(250)
        .apply { if (token != -1L) setPageToken(token) }
        .build()

private fun HealthInterval.filter() =
    TimeInstantRangeFilter
        .Builder()
        .setStartTime(start)
        .setEndTime(end)
        .build()

private fun HealthConnectException.problem() =
    when (errorCode) {
        HealthConnectException.ERROR_SECURITY -> HealthProblem.DENIED
        HealthConnectException.ERROR_UNSUPPORTED_OPERATION -> HealthProblem.UNSUPPORTED
        HealthConnectException.ERROR_INVALID_ARGUMENT -> HealthProblem.INVALID_RESPONSE
        else -> HealthProblem.SERVICE_UNAVAILABLE
    }

internal fun sleepKind(type: Int) =
    when (type) {
        StageType.STAGE_TYPE_AWAKE,
        StageType.STAGE_TYPE_AWAKE_IN_BED,
        StageType.STAGE_TYPE_AWAKE_OUT_OF_BED,
        -> SleepKind.AWAKE

        StageType.STAGE_TYPE_SLEEPING -> SleepKind.ASLEEP

        StageType.STAGE_TYPE_SLEEPING_LIGHT -> SleepKind.LIGHT

        StageType.STAGE_TYPE_SLEEPING_DEEP -> SleepKind.DEEP

        StageType.STAGE_TYPE_SLEEPING_REM -> SleepKind.REM

        else -> SleepKind.UNKNOWN
    }
