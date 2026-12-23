package com.kladde.app.settings

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.vault.LockTimeout
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class OwnerSettingsRepositoryTest {
    @Test
    fun unfinishedOwnerSurvivesRepositoryReplacementAndCompletesOnlyOnce() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                SettingsRepository(database) { 100L }.saveIdentityDraft("  Cedar Example  ", "Me")

                val resumed = SettingsRepository(database) { 200L }
                val pending = resumed.snapshot()
                val owner = checkNotNull(pending.owner)
                assertEquals(1, owner.singleton)
                assertEquals("Cedar Example", owner.name)
                assertEquals(100L, owner.createdMs)
                assertTrue(pending.needsIdentity)
                assertEquals(LockTimeout.IMMEDIATE, pending.security.resolvedLockTimeout())
                assertTrue(pending.security.screenshotBlockingEnabled)

                resumed.completeOnboarding("Cedar Example")
                SettingsRepository(database) { 300L }.completeOnboarding("Different retry name")
                val complete = SettingsRepository(database).snapshot()
                assertEquals(owner, complete.owner)
                assertFalse(complete.needsIdentity)
                assertTrue(complete.security.onboardingCompleted)
                assertEquals(LockTimeout.IMMEDIATE, complete.security.resolvedLockTimeout())
                assertTrue(complete.security.screenshotBlockingEnabled)
            } finally {
                database.close()
            }
        }

    @Test
    fun settingsReadTheCommittedOwnerAndPreferencesBeforeAndAfterAnOrdinaryWrite(): Unit =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            try {
                VaultSession(generation, key).use { session ->
                    val database = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                    val settings = SettingsRepository(database) { 100L }
                    assertEquals(JournalSettings(PortablePreferences(), LocalSecurityPreferences(), null), settings.snapshot())
                    assertEquals(LocalSecurityPreferences(), settings.getSecurityPreferences())

                    val owner = settings.ensureOwnerProfile("Before")
                    val portable = settings.updatePortablePreferences { it.copy(themeMode = AppThemeMode.LIGHT.code) }
                    val security = LocalSecurityPreferences(onboardingCompleted = true)
                    val before = JournalSettings(portable, security, owner)
                    assertEquals(before, settings.snapshot())

                    val pending = CompletableDeferred<Unit>()
                    val commit = CompletableDeferred<Unit>()
                    val writer =
                        async(Dispatchers.IO) {
                            database.withTransaction {
                                val updated = SettingsRepository(database) { 200L }
                                updated.ensureOwnerProfile("After")
                                updated.updatePortablePreferences { it.copy(themeMode = AppThemeMode.DARK.code) }
                                updated.updateSecurityPreferences { it.copy(lastVerifiedBackupMs = 42L) }
                                pending.complete(Unit)
                                commit.await()
                            }
                        }
                    try {
                        withTimeout(5_000) { pending.await() }
                        assertEquals(before, withTimeout(5_000) { settings.snapshot() })
                        assertEquals(security, withTimeout(5_000) { settings.getSecurityPreferences() })
                    } finally {
                        commit.complete(Unit)
                        withTimeout(5_000) { writer.join() }
                    }
                    writer.await()

                    val after =
                        JournalSettings(
                            portable.copy(themeMode = AppThemeMode.DARK.code),
                            security.copy(lastVerifiedBackupMs = 42L),
                            owner.copy(name = "After", updatedMs = 200L),
                        )
                    assertEquals(after, settings.snapshot())
                    assertEquals(after.security, settings.getSecurityPreferences())
                }
            } finally {
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                context.noBackupFilesDir
                    .resolve("media")
                    .resolve(generation)
                    .deleteRecursively()
                key.fill(0)
            }
        }
}
