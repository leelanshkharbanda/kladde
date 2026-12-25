package com.kladde.app.health

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.day.DaySourceGate
import com.kladde.app.day.DaySourceState
import com.kladde.app.day.DayTimelineLanes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.Closeable

@Composable
internal fun rememberDayHealthLane(
    consent: SourceConsentGate,
    readHealth: suspend (HealthKind, HealthDayWindow) -> HealthResult,
    sources: DayTimelineLanes,
    retry: Int,
    providerAvailable: () -> Boolean = { true },
): HealthDaySnapshot {
    val sourceGate = remember(consent) { DaySourceGate(consent) }
    val snapshotFlow = remember(sources) { MutableStateFlow(HealthDaySnapshot()) }
    val snapshot by snapshotFlow.collectAsState()
    val healthHistoryStatus by remember(consent) {
        consent.observe(JournalSource.HEALTH_HISTORY)
    }.collectAsState(initial = consent.status(JournalSource.HEALTH_HISTORY))

    DisposableEffect(sourceGate, consent, sources) {
        val handles =
            HealthKind.entries.map { kind ->
                val daySource = kind.toDaySource()
                sourceGate.onInvalidate(daySource) {
                    sources.disable(daySource)
                    snapshotFlow.update { it.withResult(kind, HealthResult.Disabled) }
                }
            }
        onDispose {
            handles.forEach(Closeable::close)
        }
    }

    HealthKind.entries.forEach { kind ->
        val daySource = kind.toDaySource()
        val status by remember(consent, kind) {
            consent.observe(kind.source)
        }.collectAsState(initial = consent.status(kind.source))

        LaunchedEffect(
            sourceGate,
            readHealth,
            sources,
            kind,
            status.enabled,
            status.access,
            status.revision,
            healthHistoryStatus.enabled,
            healthHistoryStatus.access,
            healthHistoryStatus.revision,
            retry,
        ) {
            if (!status.enabled || status.access == SourceAccess.DISABLED ||
                status.access == SourceAccess.REQUESTING
            ) {
                sources.disable(daySource)
                snapshotFlow.update { it.withResult(kind, HealthResult.Disabled) }
                return@LaunchedEffect
            }
            if (!status.access.allowsRead(kind.source)) {
                val unsupported = status.access == SourceAccess.UNAVAILABLE && !providerAvailable()
                if (unsupported) {
                    val ticket = sources.load(daySource)
                    if (sources.publish(ticket, DaySourceState.Unavailable(DaySourceState.Reason.UNSUPPORTED))) {
                        snapshotFlow.update { it.withResult(kind, HealthResult.Unavailable(HealthProblem.UNSUPPORTED)) }
                    }
                } else {
                    sources.deny(daySource)
                    snapshotFlow.update { it.withResult(kind, HealthResult.Unavailable(HealthProblem.DENIED)) }
                }
                return@LaunchedEffect
            }
            val ticket = sources.load(daySource)
            snapshotFlow.update { it.withResult(kind, HealthResult.Loading) }
            val published =
                withContext(Dispatchers.IO) {
                    loadHealthDay(sourceGate, readHealth, ticket) { done, result, state ->
                        if (sources.publish(done, state)) {
                            snapshotFlow.update { it.withResult(kind, result) }
                        }
                    }
                }
            if (!published) {
                val after = consent.status(kind.source)
                when {
                    !after.enabled || after.access == SourceAccess.DISABLED ||
                        after.access == SourceAccess.REQUESTING -> {
                        sources.disable(daySource)
                        snapshotFlow.update { it.withResult(kind, HealthResult.Disabled) }
                    }

                    !after.access.allowsRead(kind.source) -> {
                        val unsupported = after.access == SourceAccess.UNAVAILABLE && !providerAvailable()
                        if (unsupported) {
                            val unsupportedTicket = sources.load(daySource)
                            if (sources.publish(
                                    unsupportedTicket,
                                    DaySourceState.Unavailable(DaySourceState.Reason.UNSUPPORTED),
                                )
                            ) {
                                snapshotFlow.update {
                                    it.withResult(kind, HealthResult.Unavailable(HealthProblem.UNSUPPORTED))
                                }
                            }
                        } else {
                            sources.deny(daySource)
                            snapshotFlow.update { it.withResult(kind, HealthResult.Unavailable(HealthProblem.DENIED)) }
                        }
                    }

                    else -> {
                        if (sources.invalidate(ticket)) {
                            snapshotFlow.update { it.withResult(kind, HealthResult.Disabled) }
                        }
                    }
                }
            }
        }
    }

    return snapshot
}
