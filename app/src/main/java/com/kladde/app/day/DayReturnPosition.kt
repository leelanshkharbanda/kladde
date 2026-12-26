package com.kladde.app.day

import com.kladde.app.navigation.KladdeRoute
import java.util.IdentityHashMap

/** Geometry only; never caches journal rows, source content, or a Compose layout tree. */
internal data class DayScrollAnchor(
    val key: String,
    val offsetPx: Int,
)

internal data class DayScrollTarget(
    val index: Int,
    val offsetPx: Int,
)

internal class DayReturnPosition {
    private var anchor: DayScrollAnchor? = null
    private var fallback: DayScrollAnchor? = null
    val hasAnchor: Boolean get() = anchor != null

    fun capture(
        first: DayScrollAnchor,
        visiblePost: DayScrollAnchor?,
    ) {
        anchor = first
        fallback = visiblePost
    }

    fun restore(keys: List<String>): DayScrollTarget {
        fun match(value: DayScrollAnchor?): DayScrollTarget? {
            if (value == null) return null
            val index = keys.indexOf(value.key)
            return if (index >= 0) DayScrollTarget(index, value.offsetPx.coerceAtLeast(0)) else null
        }
        return match(anchor) ?: match(fallback) ?: DayScrollTarget(0, 0)
    }
}

/**
 * Lives only with the current open vault binding. Equal calendar dates can belong to
 * distinct stack visits (and Previous/Next replaces a visit), so use identity.
 */
internal class DayReturnPositions {
    private val visits = IdentityHashMap<KladdeRoute.DayDetail, DayReturnPosition>()

    fun position(route: KladdeRoute.DayDetail): DayReturnPosition = visits.getOrPut(route) { DayReturnPosition() }

    fun retain(active: List<KladdeRoute.DayDetail>) {
        visits.keys.removeAll { stored -> active.none { it === stored } }
    }

    fun clear() = visits.clear()
}
