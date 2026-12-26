package com.kladde.app.day

import com.kladde.app.database.EntryEntity
import com.kladde.app.database.FeedAttachmentCounts
import com.kladde.app.feed.FeedTag
import com.kladde.app.weather.WeatherPlace

internal data class DayPerson(
    val id: String,
    val handle: String,
    val displayName: String?,
    val avatarId: String?,
)

internal data class DayMention(
    val entryId: String,
    val personId: String,
    val start: Int,
    val end: Int,
    val handle: String,
    val displayName: String?,
    val avatarId: String? = null,
) {
    val person get() = DayPerson(personId, handle, displayName, avatarId)
}

internal data class DaySavedEntries(
    val rows: List<EntryEntity>,
    val mentions: Map<String, List<DayMention>>,
    val ownedPhotoCount: Int,
    val tags: Map<String, List<FeedTag>> = emptyMap(),
    val weatherPlaces: List<WeatherPlace> = emptyList(),
    val attachments: Map<String, FeedAttachmentCounts> = emptyMap(),
)

internal data class DayJournal(
    val request: DayRequest,
    val rows: List<EntryEntity>,
    val mentions: Map<String, List<DayMention>>,
    val people: List<DayPerson>,
    val ownedPhotoCount: Int,
    val tags: Map<String, List<FeedTag>>,
    val weatherPlaces: List<WeatherPlace> = emptyList(),
    val attachments: Map<String, FeedAttachmentCounts> = emptyMap(),
) {
    val moodRows: List<EntryEntity> get() = rows.filter { it.mood != null }

    companion object {
        fun fromSaved(
            request: DayRequest,
            saved: DaySavedEntries,
        ): DayJournal {
            val savedDay = request.date.toString()
            val rows =
                saved.rows
                    .filter { it.localDay == savedDay }
                    .sortedWith(compareBy(EntryEntity::occurredMs, EntryEntity::id))
            val mentions =
                rows.associate { row ->
                    row.id to
                        saved.mentions[row.id]
                            .orEmpty()
                            .filter { it.entryId == row.id }
                            .sortedBy(DayMention::start)
                }
            val people =
                mentions.values
                    .flatten()
                    .distinctBy(DayMention::personId)
                    .map(DayMention::person)
            val tags = rows.associate { row -> row.id to saved.tags[row.id].orEmpty() }
            val attachments =
                rows
                    .mapNotNull { row ->
                        saved.attachments[row.id]?.takeIf { it.entryId == row.id }?.let { row.id to it }
                    }.toMap()
            return DayJournal(request, rows, mentions, people, saved.ownedPhotoCount, tags, saved.weatherPlaces, attachments)
        }
    }
}
