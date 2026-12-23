package com.kladde.app.people

import androidx.room.ColumnInfo
import com.kladde.app.database.PersonEntity
import com.kladde.app.notes.NoteDraftStamp

internal data class PersonProfile(
    val person: PersonEntity,
    val activity: List<PersonActivity>,
)

internal data class PersonHistoryEntry(
    val id: String,
    @ColumnInfo(name = "local_day") val localDay: String,
    val minute: Int,
    val mood: Int?,
)

internal data class PersonHistoryBody(
    val id: String,
    val body: String,
)

internal data class PersonDeletionPreview(
    val person: PersonEntity,
    val linkedEntryIds: List<String>,
    val noteCount: Int,
    val privateDraft: NoteDraftStamp?,
) {
    val entryCount: Int get() = linkedEntryIds.size
}

internal sealed interface PersonDeleteResult {
    data object Deleted : PersonDeleteResult

    data object Missing : PersonDeleteResult

    data class ReviewAgain(
        val preview: PersonDeletionPreview,
    ) : PersonDeleteResult
}

internal sealed interface PersonWriteResult {
    data class Saved(
        val personId: String,
    ) : PersonWriteResult

    data class HandleTaken(
        val existingPersonId: String,
    ) : PersonWriteResult

    data object InvalidHandle : PersonWriteResult

    data object Missing : PersonWriteResult
}
