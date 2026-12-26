package com.kladde.app.entries

import com.kladde.app.database.JournalRules
import com.kladde.app.database.PlaceSource
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

@Serializable
data class EntryMoment(
    val occurredMs: Long,
    val zoneId: String,
    val offsetSec: Int,
    val localDay: String,
    val minute: Int,
) {
    init {
        JournalRules.validateMoment(localDay, minute, zoneId, offsetSec)
        val recorded = Instant.ofEpochMilli(occurredMs).atOffset(ZoneOffset.ofTotalSeconds(offsetSec))
        require(recorded.toLocalDate().toString() == localDay && recorded.hour * 60 + recorded.minute == minute) {
            "Saved day and minute must match the recorded offset"
        }
    }

    companion object {
        fun fromInstant(
            instant: Instant,
            zone: ZoneId,
        ): EntryMoment = recorded(instant, zone, zone.rules.getOffset(instant))

        fun fromLocal(
            date: LocalDate,
            time: LocalTime,
            zone: ZoneId,
            chosenOffset: ZoneOffset? = null,
        ): EntryMoment? {
            val local = date.atTime(time)
            val offsets = zone.rules.getValidOffsets(local)
            val offset = (chosenOffset ?: offsets.singleOrNull())?.takeIf { it in offsets } ?: return null
            return recorded(local.toInstant(offset), zone, offset)
        }

        private fun recorded(
            instant: Instant,
            zone: ZoneId,
            offset: ZoneOffset,
        ): EntryMoment {
            val wall = instant.atOffset(offset)
            return EntryMoment(
                instant.toEpochMilli(),
                zone.id,
                offset.totalSeconds,
                wall.toLocalDate().toString(),
                wall.hour * 60 + wall.minute,
            )
        }
    }
}

sealed interface DraftSlot {
    data object New : DraftSlot

    data class Edit(
        val entryId: String,
    ) : DraftSlot

    data class Reply(
        val rootId: String,
    ) : DraftSlot
}

@JvmInline
value class DraftId(
    val value: String,
)

data class DraftStamp(
    val id: DraftId,
    val revision: Int,
    val mediaIds: List<String>,
)

data class JournalDraft(
    val stamp: DraftStamp,
    val payload: DraftPayload,
)

@Serializable
data class TextSelection(
    val anchor: Int = 0,
    val focus: Int = 0,
) {
    fun validate(body: String) {
        for (index in listOf(anchor, focus)) {
            require(index in 0..body.length) { "Selection is outside the draft body" }
            require(
                index == 0 || index == body.length ||
                    !body[index].isLowSurrogate() || !body[index - 1].isHighSurrogate(),
            ) { "Selection splits a UTF-16 surrogate pair" }
        }
    }
}

@Serializable
data class TextSpan(
    val start: Int,
    val end: Int,
)

@Serializable
sealed interface DraftIdentity {
    @Serializable
    @SerialName("existing")
    data class Existing(
        val id: String,
    ) : DraftIdentity

    @Serializable
    @SerialName("pending")
    data class Pending(
        val name: String,
    ) : DraftIdentity
}

@Serializable
data class DraftMention(
    val identity: DraftIdentity,
    val span: TextSpan,
)

@Serializable
data class DraftTag(
    val identity: DraftIdentity,
    val picked: Boolean,
    val spans: List<TextSpan> = emptyList(),
    val emoji: String? = null,
)

@Serializable
data class DraftPlace(
    val latE7: Int?,
    val lonE7: Int?,
    val source: String,
    val label: String? = null,
    val accuracyM: Float? = null,
) {
    init {
        require(PlaceSource.entries.any { it.code == source }) { "Invalid place source" }
        require((latE7 == null) == (lonE7 == null)) { "Coordinates must be supplied as a pair" }
        if (latE7 != null && lonE7 != null) {
            JournalRules.validateCoordinates(latE7, lonE7, accuracyM)
        } else {
            require(!label.isNullOrBlank() && accuracyM == null) { "A place without coordinates needs a label" }
        }
    }
}

@Serializable
data class DraftPayload(
    val moment: EntryMoment,
    val body: String = "",
    val mood: Int? = null,
    val place: DraftPlace? = null,
    val selection: TextSelection = TextSelection(),
    val mentions: List<DraftMention> = emptyList(),
    val tags: List<DraftTag> = emptyList(),
    val manualTime: Boolean = false,
    val manualPlace: Boolean = false,
) {
    init {
        selection.validate(body)
        JournalRules.validateMood(mood)
    }

    fun hasPublishableContent(readyMediaCount: Int): Boolean = JournalRules.canPublishEntry(body, mood, readyMediaCount)
}

internal fun DraftPayload.hasRecoverableContent(hasMedia: Boolean): Boolean =
    body.isNotEmpty() || mood != null || tags.isNotEmpty() || place != null || manualTime || manualPlace || hasMedia

// The caller can pass mutable lists. Detach them before validating, encoding and returning the same revision.
internal fun DraftPayload.autosaveSnapshot(): DraftPayload =
    copy(
        mentions = mentions.toList(),
        tags = tags.map { it.copy(spans = it.spans.toList()) },
    )

sealed interface PublishResult {
    data class Published(
        val entryId: String,
        val localDay: String,
    ) : PublishResult

    data object Empty : PublishResult

    data object DraftChanged : PublishResult

    data object DraftClosed : PublishResult

    data object AttachmentUnavailable : PublishResult

    data class EditConflict(
        val entryId: String,
        val currentRevision: Int,
    ) : PublishResult
}

@ConsistentCopyVisibility
data class DeletionImpact internal constructor(
    val entryId: String,
    internal val entryRevision: Int,
    internal val replyIds: List<String>,
    internal val drafts: List<DraftStamp>,
    internal val mediaIds: List<String>,
) {
    val survivingReplyCount: Int get() = replyIds.size
    val affectedDraftCount: Int get() = drafts.size
    val attachmentCount: Int get() = mediaIds.size
}

enum class DeleteResult { DELETED, NOT_FOUND, CONFIRM_AGAIN }
