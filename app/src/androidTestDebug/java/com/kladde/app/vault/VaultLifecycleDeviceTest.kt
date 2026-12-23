package com.kladde.app.vault

import android.os.Bundle
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File

@RunWith(AndroidJUnit4::class)
class VaultLifecycleDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun create() =
        runFixture { controller, activity, fixture ->
            requireCredential()
            assertEquals(VaultState.New, controller.initialize())
            val opened = controller.createVault { authenticate(activity) } as VaultState.Open
            val database = fixture.database(opened.session.generationId)
            assertTrue(database.isFile)
            controller.lock()
            assertFalse(opened.session.isOpen)
            assertFalse(database.readBytes().toString(Charsets.ISO_8859_1).contains(MARKER))
        }

    @Test
    fun reopen() =
        runFixture { controller, activity, fixture ->
            requireCredential()
            val locked = controller.initialize() as VaultState.Locked
            val previous = fixture.snapshot(locked.generationId)
            val opened = reopenWithTiming(controller, activity)
            assertEquals(locked.generationId, opened.session.generationId)
            controller.lock()
            assertEquals(locked, controller.state.value)
            fixture.assertUnchanged(locked.generationId, previous)
        }

    @Test
    fun cancelUnlock() =
        runFixture { controller, activity, fixture ->
            requireCredential()
            val locked = controller.initialize() as VaultState.Locked
            val previous = fixture.snapshot(locked.generationId)
            assertEquals(locked.copy(lastError = VaultError.AUTH_CANCELLED), controller.unlock { authenticate(activity) })
            fixture.assertUnchanged(locked.generationId, previous)
        }

    @Test
    fun credentialRemoved() =
        runFixture { controller, _, fixture ->
            assertEquals(DeviceCredentialStatus.NOT_CONFIGURED, AndroidDeviceCredential.status(context))
            val locked = controller.initialize() as VaultState.Locked
            val previous = fixture.snapshot(locked.generationId)
            assertEquals(
                VaultState.RecoveryRequired(RecoveryReason.DEVICE_CREDENTIAL_REMOVED, locked.generationId, true),
                controller.unlock { error("Missing screen lock must not start authentication") },
            )
            fixture.assertUnchanged(locked.generationId, previous)
        }

    @Test
    fun invalidatedKey() =
        runFixture { controller, activity, fixture ->
            requireCredential()
            val locked = controller.initialize() as VaultState.Locked
            val previous = fixture.snapshot(locked.generationId)
            assertEquals(
                VaultState.RecoveryRequired(RecoveryReason.KEY_INVALIDATED, locked.generationId, false),
                controller.unlock { authenticate(activity) },
            )
            fixture.assertUnchanged(locked.generationId, previous)
        }

    @Test
    fun startInterruptedSetup() =
        runFixture(
            interrupted = true,
            beforeVerify = {
                instrumentation.sendStatus(0, Bundle().apply { putString("stream", "K03 setup staged; waiting for process stop\n") })
                awaitCancellation()
            },
        ) { controller, activity, _ ->
            requireCredential()
            assertEquals(VaultState.New, controller.initialize())
            controller.createVault { authenticate(activity) }
            error("Expected a process stop while setup was staged")
        }

    @Test
    fun verifyInterruptedSetup() =
        runFixture(interrupted = true) { controller, _, fixture ->
            val state = controller.initialize() as VaultState.RecoveryRequired
            assertEquals(RecoveryReason.SETUP_INTERRUPTED, state.reason)
            val generation = checkNotNull(state.generationId)
            val previous = fixture.snapshot(generation)
            assertEquals(state, controller.createVault { error("Setup must not replace the staged generation") })
            fixture.assertUnchanged(generation, previous)
        }

    private fun runFixture(
        interrupted: Boolean = false,
        beforeVerify: suspend () -> Unit = {},
        check: suspend (VaultController, VaultFixtureActivity, Fixture) -> Unit,
    ) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("kladdeVaultFixture") == "disposable")
        assertEquals("com.kladde.app.debug", context.packageName)
        System.loadLibrary("sqlcipher")
        val suffix = if (interrupted) "interrupted" else "stable"
        val fixture = Fixture(File(context.noBackupFilesDir, "k03-device-test/$suffix").apply { mkdirs() })
        ActivityScenario.launch(VaultFixtureActivity::class.java).use { scenario ->
            lateinit var activity: VaultFixtureActivity
            scenario.onActivity { activity = it }
            val controller =
                VaultController(
                    metadataStore = FileVaultMetadataStore(fixture.metadata),
                    keyWrapper = AndroidKeystoreKeyWrapper(),
                    credentialStatusProvider = { AndroidDeviceCredential.status(context) },
                    openGeneration = { session, mode ->
                        fixture.open(session, mode)
                        beforeVerify()
                    },
                )
            try {
                runBlocking(Dispatchers.IO) { check(controller, activity, fixture) }
            } finally {
                controller.lock()
            }
        }
    }

    private suspend fun reopenWithTiming(
        controller: VaultController,
        activity: VaultFixtureActivity,
    ) = coroutineScope {
        val firstProgress =
            async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                controller.state.first { it is VaultState.Opening }
                SystemClock.elapsedRealtimeNanos()
            }
        var authenticatedAt = 0L
        val opened =
            controller.unlock {
                authenticate(activity).also { authenticatedAt = SystemClock.elapsedRealtimeNanos() }
            } as VaultState.Open
        val completedAt = SystemClock.elapsedRealtimeNanos()
        val progressAt = withTimeout(2_000) { firstProgress.await() }
        check(authenticatedAt > 0 && progressAt in authenticatedAt..completedAt)
        instrumentation.sendStatus(
            0,
            Bundle().apply {
                putString("stream", "K03_PROGRESS_NS=${progressAt - authenticatedAt} K03_OPEN_NS=${completedAt - authenticatedAt}\n")
            },
        )
        opened
    }

    private suspend fun authenticate(activity: VaultFixtureActivity) =
        withContext(Dispatchers.Main) {
            withTimeout(90_000) { AndroidDeviceCredential.authenticate(activity, "Kladde test vault", "Disposable fixture") }
        }

    private fun requireCredential() {
        assertEquals(DeviceCredentialStatus.AVAILABLE, AndroidDeviceCredential.status(context))
    }

    private class Fixture(
        private val directory: File,
    ) {
        val metadata = File(directory, "metadata.json")

        fun database(generation: String) = File(directory, "$generation.db")

        fun snapshot(generation: String) = listOf(metadata.readBytes(), database(generation).readBytes())

        fun assertUnchanged(
            generation: String,
            previous: List<ByteArray>,
        ) {
            assertTrue(
                "Fixture metadata or database contents changed",
                snapshot(generation).zip(previous).all { (actual, expected) ->
                    actual.contentEquals(expected)
                },
            )
        }

        fun open(
            session: VaultSession,
            mode: VaultOpenMode,
        ) {
            val file = database(session.generationId)
            val flags =
                if (mode == VaultOpenMode.CREATE) {
                    check(!file.exists())
                    SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY
                } else {
                    if (!file.isFile) throw VaultDataMissingException()
                    SQLiteDatabase.OPEN_READONLY
                }
            val key = session.copyDbKey()
            val db =
                try {
                    SQLiteDatabase.openDatabase(file.path, key, null, flags, null)
                } finally {
                    key.fill(0)
                }
            session.registerResource(Closeable(db::close))
            if (mode == VaultOpenMode.CREATE) {
                db.execSQL("CREATE TABLE marker (value TEXT NOT NULL)")
                db.execSQL("INSERT INTO marker VALUES (?)", arrayOf(MARKER))
            }
            db.rawQuery("SELECT value FROM marker", emptyArray<String>()).use {
                check(it.moveToFirst() && it.getString(0) == MARKER && !it.moveToNext())
            }
        }
    }

    companion object {
        private const val MARKER = "K03 disposable journal fixture"
    }
}
