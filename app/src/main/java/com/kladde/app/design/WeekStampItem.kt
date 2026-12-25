package com.kladde.app.design

import androidx.compose.runtime.Immutable

internal sealed interface WeekStampMark {
    data object Unknown : WeekStampMark

    data object Empty : WeekStampMark

    data object Unrated : WeekStampMark

    data class Rated(
        val score: Int,
    ) : WeekStampMark
}

@Immutable
internal data class WeekStampItem(
    val label: String,
    val dayNumber: String,
    val spokenDate: String,
    val mark: WeekStampMark,
    val isActive: Boolean,
) {
    val hasEntries: Boolean get() = mark == WeekStampMark.Unrated || mark is WeekStampMark.Rated
}
