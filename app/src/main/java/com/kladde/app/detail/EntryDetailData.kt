package com.kladde.app.detail

import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.placement.formatCoordinates
import com.kladde.app.placement.isApproximatePlace
import com.kladde.app.vault.VaultAccess
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal data class DetailAttachment(
    val id: String,
    val kind: String?,
    val durationMs: Long? = null,
)

internal data class DetailMention(
    val personId: String,
    val label: String,
)

internal data class DetailEntry(
    val entry: EntryEntity,
    val placeLabel: String?,
    val attachments: List<DetailAttachment>,
    val mentions: List<DetailMention> = emptyList(),
    val placeApproximate: Boolean = false,
    val placeLatE7: Int? = null,
    val placeLonE7: Int? = null,
) {
    val copyText: String? get() = entry.body.takeIf(String::isNotBlank)
}

internal class DetailRepository(
    private val database: KladdeDatabase,
    private val vault: VaultSession? = null,
) {
    private val access = vault?.let(::VaultAccess)

    fun observe(id: String) = access?.observe { updates(id) } ?: updates(id)

    private fun updates(id: String) =
        database.invalidationTracker
            .createFlow("entry", "entry_place", "entry_media", "media", "mention", "person")
            .conflate()
            .map { read(id) }
            .distinctUntilChanged()

    internal suspend fun read(id: String): DetailEntry? {
        checkVaultOpen()
        return try {
            val rows = database.entryDao().readDetail(id)
            checkVaultOpen()
            val first = rows.firstOrNull() ?: return null
            val people = database.peopleDao()
            val mentionIds = people.getMentionsForEntry(id).map { it.personId }.distinct()
            val mentions =
                if (mentionIds.isEmpty()) {
                    emptyList()
                } else {
                    val byId = people.getPeopleByIds(mentionIds).associateBy { it.id }
                    mentionIds.mapNotNull { personId ->
                        byId[personId]?.let { person ->
                            DetailMention(person.id, person.displayName?.takeIf { it.isNotBlank() } ?: "@${person.handle}")
                        }
                    }
                }
            DetailEntry(
                first.entry,
                first.placeLabel ?: formatCoordinates(first.placeLatE7, first.placeLonE7),
                rows.mapNotNull { row ->
                    row.attachmentId?.let { DetailAttachment(it, row.attachmentKind, row.attachmentDurationMs) }
                },
                mentions = mentions,
                placeApproximate = first.placeSource?.let { isApproximatePlace(it, first.placeAccuracyM) } == true,
                placeLatE7 = first.placeLatE7,
                placeLonE7 = first.placeLonE7,
            ).also { checkVaultOpen() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            checkVaultOpen()
            throw error
        }
    }

    private fun checkVaultOpen() {
        if (vault != null && !vault.isOpen) throw CancellationException("Vault session is closed")
    }
}
