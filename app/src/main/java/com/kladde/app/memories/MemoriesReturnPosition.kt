package com.kladde.app.memories

import java.time.LocalDate

internal data class MemoriesScrollTarget(
    val index: Int,
    val offsetPx: Int,
)

/** Geometry only. A missing year is unresolved until the current read finishes. */
internal data class MemoriesScrollAnchor(
    val day: LocalDate?,
    val offsetPx: Int,
) {
    fun target(
        years: List<LocalDate>,
        journalFailed: Boolean,
        loading: Boolean,
    ): MemoriesScrollTarget? {
        if (day == null) return MemoriesScrollTarget(0, offsetPx)
        val index = years.indexOf(day)
        if (index >= 0) return MemoriesScrollTarget(index + if (journalFailed) 2 else 1, offsetPx)
        return if (loading) null else MemoriesScrollTarget(0, 0)
    }
}

internal class MemoriesReturnPosition {
    var anchor: MemoriesScrollAnchor? = null
        private set

    fun capture(
        key: String,
        offsetPx: Int,
    ) {
        val day =
            when (key) {
                "header" -> null
                else -> runCatching { LocalDate.parse(key) }.getOrNull() ?: return
            }
        anchor = MemoriesScrollAnchor(day, offsetPx.coerceAtLeast(0))
    }
}

/** At most the current unlocked anniversary visit. Changing the date starts a new seat. */
internal class MemoriesReturnPositions {
    private var anniversary: Anniversary? = null
    private var position = MemoriesReturnPosition()

    fun position(target: Anniversary): MemoriesReturnPosition {
        if (anniversary != target) {
            anniversary = target
            position = MemoriesReturnPosition()
        }
        return position
    }

    fun retain(active: Boolean) {
        if (!active) clear()
    }

    fun clear() {
        anniversary = null
        position = MemoriesReturnPosition()
    }
}
