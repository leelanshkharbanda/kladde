package com.kladde.app.mooddetail

import com.kladde.app.database.JournalRules
import com.kladde.app.database.MoodPeriod
import java.time.LocalDate

internal data class MoodPost(
    val day: String,
    val entryId: String,
    val occurredMs: Long,
    val offsetSec: Int,
    val minute: Int,
    val rating: Int?,
)

internal data class MoodSample(
    val entryId: String,
    val occurredMs: Long,
    val offsetSec: Int,
    val minute: Int,
    val rating: Int,
) {
    val period: MoodPeriod get() = JournalRules.moodPeriod(minute)
}

internal data class MoodAverage(
    val sum: Long,
    val count: Int,
) {
    val score: Int? get() = JournalRules.roundHalfUpMean(sum, count)

    companion object {
        fun of(samples: List<MoodSample>) = MoodAverage(samples.sumOf { it.rating.toLong() }, samples.size)
    }
}

internal data class DailyMood(
    val day: LocalDate,
    val postCount: Int,
    val samples: List<MoodSample>,
) {
    val daily = MoodAverage.of(samples)
    val periods: Map<MoodPeriod, MoodAverage> =
        samples.groupBy(MoodSample::period).let { byPeriod ->
            MoodPeriod.entries.associateWith { MoodAverage.of(byPeriod[it].orEmpty()) }
        }

    companion object {
        fun fromPosts(
            day: LocalDate,
            posts: List<MoodPost>,
        ) = DailyMood(
            day,
            posts.size,
            posts.mapNotNull { post ->
                post.rating?.let { MoodSample(post.entryId, post.occurredMs, post.offsetSec, post.minute, it) }
            },
        )
    }
}
