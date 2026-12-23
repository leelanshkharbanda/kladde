package com.kladde.app.feed

internal class JournalDragTravel(
    private val thresholdPx: Float,
) {
    private var travel = 0f

    fun move(pixels: Float): Boolean? {
        if (pixels == 0f) return null
        if (travel * pixels < 0f) travel = 0f
        travel = (travel + pixels).coerceIn(-thresholdPx, thresholdPx)
        return when {
            travel <= -thresholdPx -> true
            travel >= thresholdPx -> false
            else -> null
        }
    }

    fun end() {
        travel = 0f
    }
}
