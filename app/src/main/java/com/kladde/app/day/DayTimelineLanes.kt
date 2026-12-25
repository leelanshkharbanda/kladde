package com.kladde.app.day

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The visible route owns one timeline; a provider can only change its exact pending lane. */
internal class DayTimelineLanes(
    initial: DayTimeline,
) {
    val request = initial.request
    private val monitor = Any()
    private val current = MutableStateFlow(initial)
    private val latest = mutableMapOf<DaySource, DaySourceRequest>()
    val timeline = current.asStateFlow()

    fun load(source: DaySource): DaySourceRequest =
        synchronized(monitor) {
            val (loading, ticket) = current.value.load(source)
            latest[source] = ticket
            current.value = loading
            ticket
        }

    fun publish(
        ticket: DaySourceRequest,
        result: DaySourceState.Complete,
    ): Boolean =
        synchronized(monitor) {
            val before = current.value
            val finished = before.finish(ticket, result)
            if (finished === before) return@synchronized false
            current.value = finished
            true
        }

    fun invalidate(ticket: DaySourceRequest): Boolean =
        synchronized(monitor) {
            if (latest[ticket.source] != ticket) return@synchronized false
            latest.remove(ticket.source)
            current.value = current.value.disable(ticket.source)
            true
        }

    fun disable(source: DaySource) =
        synchronized(monitor) {
            latest.remove(source)
            current.value = current.value.disable(source)
        }

    fun deny(source: DaySource) =
        synchronized(monitor) {
            latest.remove(source)
            current.value = current.value.deny(source)
        }
}
