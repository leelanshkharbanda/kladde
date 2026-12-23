package com.kladde.app.entries

import com.kladde.app.database.DraftEntity
import com.kladde.app.tagging.tagKey

internal enum class TagDraftOperation { RENAME, REMOVE }

internal data class TagDraftChange(
    val row: DraftEntity,
    val payload: DraftPayload,
)

internal fun DraftPayload.reconcileTagWrite(
    identity: DraftIdentity.Existing,
    oldKey: String,
    operation: TagDraftOperation,
): DraftPayload? {
    val transformed =
        tags.mapNotNull { link ->
            val matches =
                when (val current = link.identity) {
                    is DraftIdentity.Existing -> operation == TagDraftOperation.REMOVE && current == identity
                    is DraftIdentity.Pending -> tagKey(current.name) == oldKey
                }
            if (!matches) {
                link
            } else {
                when (operation) {
                    TagDraftOperation.RENAME -> link.copy(identity = identity, emoji = null)
                    TagDraftOperation.REMOVE -> null
                }
            }
        }
    return if (transformed == tags) null else copy(tags = transformed)
}
