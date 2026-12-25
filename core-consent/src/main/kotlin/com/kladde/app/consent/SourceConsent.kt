package com.kladde.app.consent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable

enum class JournalSource(
    val setting: String,
    val perRequest: Boolean = false,
    val allowedNetworkHosts: Set<String> = emptySet(),
    val allowsDynamicPublicHttps: Boolean = false,
) {
    PHOTOS("library_photos"),
    CALENDAR("calendar"),
    HEALTH_STEPS("health_steps"),
    HEALTH_SLEEP("health_sleep"),
    HEALTH_WORKOUTS("health_workouts"),
    HEALTH_HISTORY("health_history"),
    VISITS("visits"),
    MAPS("online_maps_openstreetmap_v1", allowedNetworkHosts = setOf("tile.openstreetmap.org")),
    WEATHER("weather_open_meteo_v1", allowedNetworkHosts = setOf("archive-api.open-meteo.com", "api.open-meteo.com")),
    LINK_PREVIEWS("link_previews_direct_https_v1", perRequest = true, allowsDynamicPublicHttps = true),
    CLOUD_TRANSCRIPTION("cloud_transcription_openai_v1", perRequest = true, allowedNetworkHosts = setOf("api.openai.com")),
}

/**
 * Single source of truth coupling each external network [JournalSource] to its versioned consent
 * key and allowed HTTPS host policy. Switching a provider host without minting a new consent key
 * fails host validation immediately.
 */
object NetworkConsentPolicy {
    fun isNetworkSource(source: JournalSource): Boolean = source.allowedNetworkHosts.isNotEmpty() || source.allowsDynamicPublicHttps

    fun isHostAllowed(
        source: JournalSource,
        host: String,
    ): Boolean {
        val normalized = host.trim().lowercase()
        if (normalized.isEmpty()) return false
        if (source.allowsDynamicPublicHttps) return true
        return normalized in source.allowedNetworkHosts
    }
}

enum class SourceAccess {
    DISABLED,
    REQUESTING,
    PARTIAL,
    READY,
    UNAVAILABLE,
    REVOKED,
    ;

    fun allowsRead(source: JournalSource) = this == READY || (this == PARTIAL && source == JournalSource.PHOTOS)
}

data class SourceStatus(
    val enabled: Boolean,
    val access: SourceAccess,
    val revision: Long,
)

interface SourceConsentStore {
    suspend fun enabled(): Set<JournalSource>

    suspend fun write(
        source: JournalSource,
        enabled: Boolean,
    )
}

class SourceConsentGate private constructor(
    private val store: SourceConsentStore,
    enabled: Set<JournalSource>,
    private val checkAccess: (JournalSource) -> SourceAccess,
) : Closeable {
    private class Lane(
        var enabled: Boolean,
    ) {
        var access = SourceAccess.DISABLED
        var everReadable = false
        var denied = false
        var revision = 0L
        var latestWrite = 0L
        var persistedWrite = 0L
        var clearing = 0
        val writes = Mutex()
        val jobs = mutableSetOf<Job>()
        val listeners = mutableSetOf<() -> Unit>()
    }

    private data class Invalidation(
        val lane: Lane,
        val jobs: List<Job>,
        val listeners: List<() -> Unit>,
    )

    class AccessChange internal constructor(
        val source: JournalSource,
    )

    class Confirmation internal constructor(
        internal val gate: SourceConsentGate,
        val source: JournalSource,
        val requestId: String,
        internal val revision: Long,
    ) {
        internal var used = false
    }

    private val lanes = JournalSource.entries.associateWith { Lane(it in enabled) }
    private val monitor = Any()
    private val invalidations = ArrayDeque<Invalidation>()
    private var draining = false
    private var foreground = false
    private var closed = false
    private var request: AccessChange? = null
    private val current = MutableStateFlow(statuses())
    val states = current.asStateFlow()

    fun status(source: JournalSource) = states.value.getValue(source)

    fun observe(source: JournalSource) = states.map { it.getValue(source) }.distinctUntilChanged()

    fun setForeground(active: Boolean) =
        mutate {
            if (closed || foreground == active) return@mutate
            foreground = active
            lanes.forEach { (source, lane) ->
                if (active) lane.denied = false
                recheck(source, lane)
            }
        }

    fun refresh() =
        mutate {
            if (closed || !foreground) return@mutate
            lanes.forEach { (source, lane) ->
                lane.denied = false
                recheck(source, lane)
            }
        }

    suspend fun setEnabled(
        source: JournalSource,
        enabled: Boolean,
    ): Boolean {
        val lane = lanes.getValue(source)
        val turn =
            mutate {
                if (closed) return@mutate null
                val next = ++lane.latestWrite
                if (!enabled) {
                    lane.enabled = false
                    lane.denied = false
                    lane.everReadable = false
                    if (request?.source == source) request = null
                    recheck(source, lane)
                }
                next
            } ?: return false

        suspend fun persist(): Boolean =
            lane.writes.withLock {
                val stillValid =
                    synchronized(monitor) {
                        !closed && turn > lane.persistedWrite && (!enabled || turn == lane.latestWrite)
                    }
                if (!stillValid) return@withLock false
                withContext(NonCancellable) {
                    store.write(source, enabled)
                    mutate {
                        lane.persistedWrite = turn
                        if (closed || turn != lane.latestWrite) return@mutate false
                        lane.enabled = enabled
                        recheck(source, lane)
                        true
                    }
                }
            }
        return if (enabled) persist() else withContext(NonCancellable) { persist() }
    }

    fun beginAccessChange(source: JournalSource): AccessChange? =
        mutate {
            val lane = lanes.getValue(source)
            if (closed || !foreground || !lane.enabled || request != null) return@mutate null
            AccessChange(source).also {
                request = it
                recheck(source, lane)
            }
        }

    fun finishAccessChange(change: AccessChange): Boolean =
        mutate {
            if (closed || request !== change) return@mutate false
            request = null
            val lane = lanes.getValue(change.source)
            lane.denied = false
            recheck(change.source, lane)
            true
        }

    fun invalidate(source: JournalSource) =
        mutate {
            val lane = lanes.getValue(source)
            if (!closed && lane.enabled) revoke(lane)
        }

    fun onInvalidate(
        source: JournalSource,
        clear: () -> Unit,
    ): Closeable {
        val lane = lanes.getValue(source)
        mutate {
            if (closed) {
                lane.clearing++
                invalidations.addLast(Invalidation(lane, emptyList(), listOf(clear)))
            } else {
                lane.listeners.add(clear)
            }
        }
        return Closeable { synchronized(monitor) { lane.listeners.remove(clear) } }
    }

    fun confirm(
        source: JournalSource,
        requestId: String,
    ): Confirmation? =
        mutate {
            val lane = lanes.getValue(source)
            if (!source.perRequest || requestId.isBlank() || !recheck(source, lane).allowsRead(source)) {
                return@mutate null
            }
            Confirmation(this, source, requestId, lane.revision)
        }

    suspend fun <T> read(
        source: JournalSource,
        confirmation: Confirmation? = null,
        requestId: String? = null,
        load: suspend (access: SourceAccess) -> T,
        publish: (T) -> Unit,
    ): Boolean =
        coroutineScope {
            val lane = lanes.getValue(source)
            val worker =
                mutate {
                    if (!recheck(source, lane).allowsRead(source)) return@mutate null
                    val revision = lane.revision
                    if (source.perRequest) {
                        if (confirmation == null || confirmation.gate !== this@SourceConsentGate ||
                            confirmation.source != source || confirmation.requestId != requestId ||
                            confirmation.revision != revision || confirmation.used
                        ) {
                            return@mutate null
                        }
                        confirmation.used = true
                    }
                    async(start = CoroutineStart.LAZY) {
                        val access = mutate { allowed(source, lane, revision) } ?: return@async false
                        val result =
                            try {
                                ensureActive()
                                load(access)
                            } catch (_: SecurityException) {
                                mutate {
                                    if (!closed && lane.revision == revision) {
                                        lane.denied = true
                                        recheck(source, lane)
                                    }
                                }
                                return@async false
                            }
                        mutate {
                            if (allowed(source, lane, revision) == null) return@mutate false
                            publish(result)
                            true
                        }
                    }.also { lane.jobs.add(it) }
                } ?: return@coroutineScope false
            try {
                worker.await()
            } catch (cancelled: CancellationException) {
                ensureActive()
                if (synchronized(monitor) { worker in lane.jobs }) throw cancelled
                false
            } finally {
                synchronized(monitor) { lane.jobs.remove(worker) }
            }
        }

    override fun close() =
        mutate {
            if (closed) return@mutate
            closed = true
            foreground = false
            request = null
            lanes.values.forEach { lane ->
                lane.enabled = false
                lane.access = SourceAccess.DISABLED
                revoke(lane)
                lane.listeners.clear()
            }
        }

    private fun allowed(
        source: JournalSource,
        lane: Lane,
        revision: Long,
    ): SourceAccess? = recheck(source, lane).takeIf { lane.revision == revision && lane.clearing == 0 && it.allowsRead(source) }

    private fun recheck(
        source: JournalSource,
        lane: Lane,
    ): SourceAccess {
        val next =
            when {
                closed || !foreground || !lane.enabled -> {
                    SourceAccess.DISABLED
                }

                request?.source == source -> {
                    SourceAccess.REQUESTING
                }

                lane.denied -> {
                    SourceAccess.REVOKED
                }

                else -> {
                    try {
                        checkAccess(source)
                    } catch (_: SecurityException) {
                        SourceAccess.REVOKED
                    }
                }
            }
        val observed = if (next == SourceAccess.UNAVAILABLE && lane.everReadable) SourceAccess.REVOKED else next
        if (observed.allowsRead(source)) lane.everReadable = true
        if (observed != lane.access) {
            lane.access = observed
            revoke(lane)
        }
        return observed
    }

    private fun revoke(lane: Lane) {
        lane.revision++
        if (lane.jobs.isEmpty() && lane.listeners.isEmpty()) return
        lane.clearing++
        invalidations.addLast(Invalidation(lane, lane.jobs.toList(), lane.listeners.toList()))
        lane.jobs.clear()
    }

    private fun statuses() = lanes.mapValues { (_, lane) -> SourceStatus(lane.enabled, lane.access, lane.revision) }

    private fun statusChanged(): Boolean {
        val snapshot = current.value
        for ((source, lane) in lanes) {
            val prev = snapshot[source] ?: return true
            if (prev.enabled != lane.enabled || prev.access != lane.access || prev.revision != lane.revision) {
                return true
            }
        }
        return false
    }

    private inline fun <T> mutate(change: () -> T): T =
        try {
            synchronized(monitor) {
                change().also {
                    if (statusChanged()) current.value = statuses()
                }
            }
        } finally {
            drainInvalidations()
        }

    private fun drainInvalidations() {
        if (Thread.holdsLock(monitor)) return
        synchronized(monitor) {
            if (draining || invalidations.isEmpty()) return
            draining = true
        }
        while (true) {
            val obsolete =
                synchronized(monitor) {
                    invalidations.removeFirstOrNull() ?: run {
                        draining = false
                        return
                    }
                }
            try {
                obsolete.jobs.forEach { job -> runCatching { job.cancel() } }
                obsolete.listeners.forEach { clear -> runCatching(clear) }
            } finally {
                synchronized(monitor) { obsolete.lane.clearing-- }
            }
        }
    }

    companion object {
        suspend fun open(
            store: SourceConsentStore,
            checkAccess: (JournalSource) -> SourceAccess,
        ) = SourceConsentGate(store, store.enabled(), checkAccess)
    }
}
