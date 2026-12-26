package com.kladde.app.settings

import androidx.room.useReaderConnection
import androidx.room.withTransaction
import androidx.sqlite.SQLiteStatement
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.ProfileEntity
import com.kladde.app.database.VaultPreferenceEntity
import com.kladde.app.vault.LockTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class AppThemeMode(
    val code: String,
) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
}

enum class AppLanguage(
    val code: String,
) {
    SYSTEM("system"),
    EN("en"),
    DE("de"),
    ES("es"),
}

internal fun AppLanguage.platformLocaleUpdate(currentTags: String): String? =
    (if (this == AppLanguage.SYSTEM) "" else code).takeIf { it != currentTags }

enum class TemperatureUnit(
    val code: String,
) {
    CELSIUS("celsius"),
    FAHRENHEIT("fahrenheit"),
}

@Serializable
data class PortablePreferences(
    val themeMode: String = AppThemeMode.SYSTEM.code,
    val language: String = AppLanguage.SYSTEM.code,
    val temperatureUnit: String = TemperatureUnit.CELSIUS.code,
    val promptMoodOnSave: Boolean = false,
    val promptTagsOnSave: Boolean = false,
    val composerShortcutsEnabled: Boolean = true,
    val rememberLocationOnPost: Boolean = false,
    val usePhotoTimestamp: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val use24HourClockOverride: Boolean? = null,
    val preferSolidPanels: Boolean = false,
) {
    fun resolvedThemeMode(): AppThemeMode = AppThemeMode.entries.firstOrNull { it.code == themeMode } ?: AppThemeMode.SYSTEM

    fun resolvedLanguage(): AppLanguage = AppLanguage.entries.firstOrNull { it.code == language } ?: AppLanguage.SYSTEM

    fun resolvedTemperatureUnit(): TemperatureUnit =
        TemperatureUnit.entries.firstOrNull { it.code == temperatureUnit } ?: TemperatureUnit.CELSIUS
}

@Serializable
data class LocalSecurityPreferences(
    val lockTimeoutCode: String = LockTimeout.IMMEDIATE.name,
    val screenshotBlockingEnabled: Boolean = true,
    val lastVerifiedBackupMs: Long? = null,
    val onboardingCompleted: Boolean = false,
) {
    fun resolvedLockTimeout(): LockTimeout = LockTimeout.entries.firstOrNull { it.name == lockTimeoutCode } ?: LockTimeout.IMMEDIATE
}

internal data class JournalSettings(
    val portable: PortablePreferences,
    val security: LocalSecurityPreferences,
    val owner: ProfileEntity?,
) {
    val needsIdentity: Boolean get() = owner == null || !security.onboardingCompleted
}

internal object SettingsFormat {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    fun portable(raw: String?): PortablePreferences = decode(raw) ?: PortablePreferences()

    fun security(
        raw: String?,
        ownerExists: Boolean,
    ): LocalSecurityPreferences = decode(raw) ?: LocalSecurityPreferences(onboardingCompleted = ownerExists)

    fun encode(value: PortablePreferences): String = json.encodeToString(value)

    fun encode(value: LocalSecurityPreferences): String = json.encodeToString(value)

    private inline fun <reified T> decode(raw: String?): T? = raw?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }
}

class SettingsRepository(
    private val database: KladdeDatabase,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val preferences = database.preferenceDao()
    private val people = database.peopleDao()

    internal suspend fun snapshot(): JournalSettings =
        database.useReaderConnection { reader ->
            reader.usePrepared(SETTINGS_SNAPSHOT) { row ->
                row.bindText(1, KEY_PORTABLE_PREFS)
                row.bindText(2, KEY_SECURITY_PREFS)
                check(row.step())
                val owner =
                    row.textOrNull(2)?.let { name ->
                        ProfileEntity(
                            name = name,
                            avatarId = row.textOrNull(3),
                            createdMs = row.getLong(4),
                            updatedMs = row.getLong(5),
                        )
                    }
                JournalSettings(
                    SettingsFormat.portable(row.textOrNull(0)),
                    SettingsFormat.security(row.textOrNull(1), ownerExists = owner != null),
                    owner,
                )
            }
        }

    suspend fun getPortablePreferences(): PortablePreferences = SettingsFormat.portable(preferences.get(KEY_PORTABLE_PREFS))

    suspend fun updatePortablePreferences(transform: (PortablePreferences) -> PortablePreferences): PortablePreferences =
        database.withTransaction {
            val updated = transform(getPortablePreferences())
            preferences.put(VaultPreferenceEntity(KEY_PORTABLE_PREFS, SettingsFormat.encode(updated)))
            updated
        }

    suspend fun getSecurityPreferences(): LocalSecurityPreferences =
        database.useReaderConnection { reader ->
            reader.usePrepared(SECURITY_SNAPSHOT) { row ->
                row.bindText(1, KEY_SECURITY_PREFS)
                check(row.step())
                SettingsFormat.security(row.textOrNull(0), ownerExists = row.getLong(1) != 0L)
            }
        }

    suspend fun updateSecurityPreferences(transform: (LocalSecurityPreferences) -> LocalSecurityPreferences): LocalSecurityPreferences =
        database.withTransaction {
            val updated = transform(readSecurity(people.getProfile()))
            writeSecurity(updated)
            updated
        }

    suspend fun ensureOwnerProfile(
        displayName: String? = null,
        defaultName: String = "Me",
    ): ProfileEntity = database.withTransaction { writeOwner(people.getProfile(), displayName, defaultName) }

    internal suspend fun saveIdentityDraft(
        displayName: String?,
        defaultName: String,
    ) = database.withTransaction {
        val owner = people.getProfile()
        val security = readSecurity(owner)
        writeOwner(owner, displayName, defaultName)
        writeSecurity(security)
    }

    suspend fun completeOnboarding(
        displayName: String?,
        defaultName: String = "Me",
    ) {
        database.withTransaction {
            val owner = people.getProfile()
            val security = readSecurity(owner)
            if (owner == null || !security.onboardingCompleted) {
                writeOwner(owner, displayName, defaultName)
                writeSecurity(security.copy(onboardingCompleted = true))
            }
        }
    }

    private suspend fun readSecurity(owner: ProfileEntity?): LocalSecurityPreferences =
        SettingsFormat.security(preferences.get(KEY_SECURITY_PREFS), ownerExists = owner != null)

    private suspend fun writeSecurity(value: LocalSecurityPreferences) {
        preferences.put(VaultPreferenceEntity(KEY_SECURITY_PREFS, SettingsFormat.encode(value)))
    }

    private suspend fun writeOwner(
        owner: ProfileEntity?,
        displayName: String?,
        defaultName: String,
    ): ProfileEntity {
        val name = displayName?.trim()?.ifEmpty { defaultName } ?: owner?.name ?: defaultName
        if (owner != null && owner.name == name) return owner
        val now = clockMs()
        val updated =
            owner?.copy(name = name, updatedMs = now)
                ?: ProfileEntity(singleton = 1, name = name, avatarId = null, createdMs = now, updatedMs = now)
        people.upsertProfile(updated)
        return updated
    }

    companion object {
        const val KEY_PORTABLE_PREFS = "portable_preferences_v1"
        const val KEY_SECURITY_PREFS = "local_security_preferences_v1"

        private const val SETTINGS_SNAPSHOT = """
            SELECT (SELECT value FROM vault_preference WHERE key = ?),
                   (SELECT value FROM vault_preference WHERE key = ?),
                   owner.name, owner.avatar_id, owner.created_ms, owner.updated_ms
            FROM (SELECT 1 AS singleton) AS anchor
            LEFT JOIN profile AS owner ON owner.singleton = anchor.singleton
        """

        private const val SECURITY_SNAPSHOT = """
            SELECT (SELECT value FROM vault_preference WHERE key = ?),
                   EXISTS (SELECT 1 FROM profile WHERE singleton = 1)
        """
    }
}

private fun SQLiteStatement.textOrNull(index: Int): String? = if (isNull(index)) null else getText(index)
