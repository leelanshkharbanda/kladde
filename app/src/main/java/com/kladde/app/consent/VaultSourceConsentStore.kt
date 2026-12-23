package com.kladde.app.consent

import androidx.room.withTransaction
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.VaultPreferenceEntity
import com.kladde.app.vault.VaultSession

internal class VaultSourceConsentStore(
    private val database: KladdeDatabase,
    private val session: VaultSession,
) : SourceConsentStore {
    private val preferences = database.preferenceDao()

    override suspend fun enabled(): Set<JournalSource> =
        database.withTransaction {
            check(session.isOpen)
            val enabledKeys = preferences.keysWithValue("on").toSet()
            JournalSource.entries.filterTo(mutableSetOf()) { key(it) in enabledKeys }
        }

    override suspend fun write(
        source: JournalSource,
        enabled: Boolean,
    ) {
        database.withTransaction {
            check(session.isOpen)
            preferences.put(VaultPreferenceEntity(key(source), if (enabled) "on" else "off"))
        }
    }

    private fun key(source: JournalSource) = "source_consent_v1_${source.setting}"
}
