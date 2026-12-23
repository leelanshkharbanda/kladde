package com.kladde.app.moods

import com.kladde.app.database.JournalRules

internal data class MoodSelection(
    val session: Session,
    val level: Int? = session.initialLevel,
) {
    class Session(
        val initialLevel: Int?,
    )

    val canConfirm get() = level != null || session.initialLevel != null

    fun stage(level: Int?): MoodSelection =
        if (level == null || level in JournalRules.MIN_MOOD..JournalRules.MAX_MOOD) copy(level = level) else this
}
