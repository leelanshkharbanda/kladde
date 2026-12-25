package com.kladde.app.vault

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class VaultContractTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class InMemoryKeyWrapper : KeyWrapper {
        private val keys = mutableMapOf<String, SecretKey>()
        private val invalidated = mutableSetOf<String>()

        override fun hasKey(alias: String): Boolean = keys.containsKey(alias)

        override fun ensureKey(alias: String) {
            if (keys.containsKey(alias)) return
            val gen = KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }
            keys[alias] = gen.generateKey()
        }

        override fun wrap(
            alias: String,
            plaintext: ByteArray,
        ): WrappedSecret {
            if (alias in invalidated) throw KeyInvalidatedException()
            val key = keys[alias] ?: throw KeyInvalidatedException()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return WrappedSecret(
                ciphertextBase64 = Base64.getEncoder().encodeToString(cipher.doFinal(plaintext)),
                ivBase64 = Base64.getEncoder().encodeToString(cipher.iv),
            )
        }

        override fun unwrap(
            alias: String,
            wrapped: WrappedSecret,
        ): ByteArray {
            if (alias in invalidated) throw KeyInvalidatedException()
            val key = keys[alias] ?: throw KeyInvalidatedException()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(128, Base64.getDecoder().decode(wrapped.ivBase64)),
            )
            return cipher.doFinal(Base64.getDecoder().decode(wrapped.ciphertextBase64))
        }

        fun invalidate(alias: String) {
            invalidated.add(alias)
        }
    }

    private val file by lazy { File(temp.root, "vault/metadata.json") }
    private val wrapper = InMemoryKeyWrapper()
    private var credential = DeviceCredentialStatus.AVAILABLE
    private var elapsed = 1000L

    private fun controller(
        afterAuthenticated: suspend () -> Boolean = { true },
        open: suspend (VaultSession, VaultOpenMode) -> Unit = { _, _ -> },
    ) = VaultController(
        metadataStore = FileVaultMetadataStore(file),
        keyWrapper = wrapper,
        credentialStatusProvider = { credential },
        openGeneration = open,
        elapsedRealtimeMs = { elapsed },
        ioDispatcher = Dispatchers.Unconfined,
        afterAuthenticatedExistingSelection = afterAuthenticated,
    )

    @Test
    fun authenticatedRecoveryReopensOnlyTheCommittedSelection() =
        runTest {
            val starting = controller()
            val original = (starting.createVault { AuthResult.Success } as VaultState.Open).session.generationId
            starting.lock()
            val selected =
                java.util.UUID
                    .randomUUID()
                    .toString()
            val key = ByteArray(32)
            val alias = WrappedVaultMetadata.alias(selected)
            wrapper.ensureKey(alias)
            val next =
                try {
                    WrappedVaultMetadata(selected, wrapper.wrap(alias, key), setupComplete = true)
                } finally {
                    key.fill(0)
                }
            var checked = 0
            val opened = mutableListOf<String>()
            val verifier =
                controller(afterAuthenticated = {
                    checked++
                    FileVaultMetadataStore(file).writeAtomic(next)
                    true
                }) { session, _ -> opened += session.generationId }

            assertEquals(VaultState.Locked(original, VaultError.AUTH_CANCELLED), verifier.unlock { AuthResult.Cancelled })
            assertEquals(0, checked)
            assertTrue(opened.isEmpty())
            assertEquals(selected, (verifier.unlock { AuthResult.Success } as VaultState.Open).session.generationId)
            assertEquals(1, checked)
            assertEquals(listOf(selected), opened)
            verifier.lock()
        }

    @Test
    fun freshControllersReopenSameGenerationAndLockClosesResources() =
        runTest {
            var createCalls = 0
            val first =
                controller { _, mode ->
                    assertEquals(VaultOpenMode.CREATE, mode)
                    createCalls++
                }
            assertEquals(VaultState.New, first.initialize())
            val created = (first.createVault { AuthResult.Success } as VaultState.Open).session
            val generation = created.generationId
            val expected = created.copyDbKey()
            try {
                assertEquals(1, createCalls)
                assertFalse(file.readText().contains(Base64.getEncoder().encodeToString(expected)))
                var closed = 0
                created.registerResource(Closeable { closed++ })
                first.lock()
                first.lock()
                assertEquals(1, closed)
                assertFalse(created.scope.isActive)
                assertTrue(first.curtainVisible.value)
                assertThrows(IllegalStateException::class.java) { created.copyDbKey() }
                created.registerResource(Closeable { closed++ })
                assertEquals(2, closed)

                repeat(2) {
                    val next = controller { _, mode -> assertEquals(VaultOpenMode.EXISTING, mode) }
                    assertEquals(VaultState.Locked(generation), next.initialize())
                    assertEquals(VaultState.Locked(generation, VaultError.AUTH_CANCELLED), next.unlock { AuthResult.Cancelled })
                    val opened = (next.unlock { AuthResult.Success } as VaultState.Open).session
                    assertEquals(generation, opened.generationId)
                    val actual = opened.copyDbKey()
                    try {
                        assertTrue("Existing database key changed", expected.contentEquals(actual))
                    } finally {
                        actual.fill(0)
                        next.lock()
                    }
                }
            } finally {
                expected.fill(0)
            }
        }

    @Test
    fun credentialLossAndInvalidationDoNotReplaceExistingMetadata() =
        runTest {
            val vault = controller()
            credential = DeviceCredentialStatus.NOT_CONFIGURED
            assertEquals(
                VaultState.RecoveryRequired(RecoveryReason.DEVICE_CREDENTIAL_REQUIRED, null, true),
                vault.createVault { error("No credential prompt expected") },
            )
            assertFalse(file.exists())
            credential = DeviceCredentialStatus.AVAILABLE
            assertEquals(VaultState.New, vault.createVault { AuthResult.Cancelled })

            val generation = (vault.createVault { AuthResult.Success } as VaultState.Open).session.generationId
            vault.lock()
            val committed = file.readBytes()
            credential = DeviceCredentialStatus.NOT_CONFIGURED
            assertEquals(
                VaultState.RecoveryRequired(RecoveryReason.DEVICE_CREDENTIAL_REMOVED, generation, true),
                vault.unlock { error("No credential prompt expected") },
            )
            assertTrue(committed.contentEquals(file.readBytes()))

            credential = DeviceCredentialStatus.AVAILABLE
            assertEquals(VaultState.Locked(generation, VaultError.AUTH_FAILED), vault.unlock { AuthResult.Failed })
            assertTrue(committed.contentEquals(file.readBytes()))
            assertTrue(vault.unlock { AuthResult.Success } is VaultState.Open)
            vault.lock()

            wrapper.invalidate(WrappedVaultMetadata.alias(generation))
            val recovery = VaultState.RecoveryRequired(RecoveryReason.KEY_INVALIDATED, generation, false)
            assertEquals(recovery, vault.unlock { AuthResult.Success })
            assertEquals(recovery, vault.createVault { error("No replacement prompt expected") })
            assertTrue(committed.contentEquals(file.readBytes()))
            assertTrue(vault.curtainVisible.value)
        }

    @Test
    fun cancelledSetupLeavesOneRecoverableGeneration() =
        runTest {
            val entered = CompletableDeferred<VaultSession>()
            val hold = CompletableDeferred<Unit>()
            val creating =
                controller { session, _ ->
                    entered.complete(session)
                    hold.await()
                }
            val task = launch { creating.createVault { AuthResult.Success } }
            val partial = entered.await()
            val pending = file.readBytes()
            task.cancelAndJoin()
            assertFalse(partial.isOpen)
            assertFalse(partial.scope.isActive)

            val reopened = controller { _, _ -> error("Incomplete setup must not open") }
            val recovery = VaultState.RecoveryRequired(RecoveryReason.SETUP_INTERRUPTED, partial.generationId, false)
            assertEquals(recovery, reopened.initialize())
            assertEquals(recovery, reopened.createVault { error("Incomplete setup must not start over") })
            assertTrue(pending.contentEquals(file.readBytes()))
        }

    @Test
    fun missingDataAndDamagedMetadataAreNotNewVaults() =
        runTest {
            val vault = controller()
            val generation = (vault.createVault { AuthResult.Success } as VaultState.Open).session.generationId
            vault.lock()
            val committed = file.readBytes()
            val damaged =
                controller { _, mode ->
                    assertEquals(VaultOpenMode.EXISTING, mode)
                    throw VaultDataMissingException()
                }
            assertEquals(
                VaultState.RecoveryRequired(RecoveryReason.DATA_FILE_MISSING, generation, false),
                damaged.unlock { AuthResult.Success },
            )
            assertTrue(committed.contentEquals(file.readBytes()))

            val badMetadata = "incomplete synthetic fixture"
            file.writeText(badMetadata)
            val recovery = VaultState.RecoveryRequired(RecoveryReason.METADATA_CORRUPT, null, false)
            assertEquals(recovery, damaged.initialize())
            assertEquals(recovery, damaged.createVault { error("Damaged vault must not start over") })
            assertEquals(badMetadata, file.readText())

            assertTrue(file.delete())
            assertEquals(recovery, damaged.initialize())
            assertEquals(recovery, damaged.createVault { error("Missing metadata for a known vault must not start over") })
            assertFalse(file.exists())
        }

    @Test
    fun screenLockClosesAnOpeningSessionBeforeItCanPublish() =
        runTest {
            val seed = controller()
            val generation = (seed.createVault { AuthResult.Success } as VaultState.Open).session.generationId
            seed.lock()
            val entered = CompletableDeferred<VaultSession>()
            val hold = CompletableDeferred<Unit>()
            val vault =
                controller { session, _ ->
                    entered.complete(session)
                    hold.await()
                }
            val task = launch { assertEquals(VaultState.Locked(generation), vault.unlock { AuthResult.Success }) }
            val opening = entered.await()
            vault.onScreenLocked()
            assertFalse(opening.isOpen)
            hold.complete(Unit)
            task.join()
            assertEquals(VaultState.Locked(generation), vault.state.value)
            assertTrue(vault.curtainVisible.value)
        }

    @Test
    fun backgroundLockAndGraceDoNotCountAsFreshAuthentication() =
        runTest {
            val vault = controller()
            val firstSession = (vault.createVault { AuthResult.Success } as VaultState.Open).session
            val generation = firstSession.generationId
            vault.onAppBackgrounded()
            assertFalse(firstSession.isOpen)
            assertEquals(VaultState.Locked(generation), vault.onAppForegrounded())
            vault.setLockTimeout(LockTimeout.ONE_MINUTE)
            val secondSession = (vault.unlock { AuthResult.Success } as VaultState.Open).session
            vault.onAppBackgrounded()
            elapsed += 10_000
            assertTrue(vault.curtainVisible.value)
            assertEquals(VaultState.Open(secondSession), vault.onAppForegrounded())
            vault.onAppBackgrounded()
            elapsed += 70_000
            assertEquals(VaultState.Locked(generation), vault.onAppForegrounded())
            assertFalse(secondSession.isOpen)
        }

    @Test
    fun temporaryPermissionGraceKeepsVaultOpenForQuickReturnButStillLocksOnExpiryOrScreenOff() =
        runTest {
            val vault = controller()
            val first = (vault.createVault { AuthResult.Success } as VaultState.Open).session
            val generation = first.generationId

            // Even with IMMEDIATE default timeout, an active permission flow keeps the vault open
            // behind the curtain for a quick return while the device remains unlocked.
            vault.onAppBackgrounded(minimumGraceMs = 120_000)
            assertTrue(vault.curtainVisible.value)
            assertTrue(first.isOpen)
            elapsed += 15_000
            assertEquals(VaultState.Open(first), vault.onAppForegrounded(deviceIsKeyguardLocked = false))
            assertFalse(vault.curtainVisible.value)

            // Normal backgrounding (minimumGraceMs = 0) still locks immediately.
            vault.onAppBackgrounded()
            assertFalse(first.isOpen)
            assertEquals(VaultState.Locked(generation), vault.onAppForegrounded())

            // Exceeding the temporary permission grace still locks on return.
            val second = (vault.unlock { AuthResult.Success } as VaultState.Open).session
            vault.onAppBackgrounded(minimumGraceMs = 120_000)
            elapsed += 120_000
            assertEquals(VaultState.Locked(generation), vault.onAppForegrounded(deviceIsKeyguardLocked = false))
            assertFalse(second.isOpen)

            // Screen lock always overrides temporary permission grace immediately.
            val third = (vault.unlock { AuthResult.Success } as VaultState.Open).session
            vault.onAppBackgrounded(minimumGraceMs = 120_000)
            vault.onScreenLocked()
            assertFalse(third.isOpen)
            assertEquals(VaultState.Locked(generation), vault.onAppForegrounded(deviceIsKeyguardLocked = false))
        }

    @Test
    fun lockAndBackgroundFlipStateImmediatelyAndCloseAsynchronously() =
        runTest {
            var openCount = 0
            val vault =
                VaultController(
                    metadataStore = FileVaultMetadataStore(file),
                    keyWrapper = wrapper,
                    credentialStatusProvider = { credential },
                    openGeneration = { _, _ -> openCount++ },
                    elapsedRealtimeMs = { elapsed },
                    ioDispatcher = Dispatchers.IO,
                )
            val first = (vault.createVault { AuthResult.Success } as VaultState.Open).session
            val generation = first.generationId
            val closeStarted = CountDownLatch(1)
            val releaseClose = CountDownLatch(1)
            val closeFinished = AtomicBoolean(false)
            first.registerResource(
                Closeable {
                    closeStarted.countDown()
                    check(releaseClose.await(5, TimeUnit.SECONDS))
                    closeFinished.set(true)
                },
            )

            vault.lock()
            assertEquals(VaultState.Locked(generation), vault.state.value)
            assertTrue(vault.curtainVisible.value)
            assertFalse(first.isOpen)
            assertFalse(closeFinished.get())
            assertTrue(closeStarted.await(5, TimeUnit.SECONDS))
            releaseClose.countDown()

            val second = (vault.unlock { AuthResult.Success } as VaultState.Open).session
            assertTrue(closeFinished.get())
            assertEquals(2, openCount)

            val bgStarted = CountDownLatch(1)
            val releaseBg = CountDownLatch(1)
            val bgFinished = AtomicBoolean(false)
            second.registerResource(
                Closeable {
                    bgStarted.countDown()
                    check(releaseBg.await(5, TimeUnit.SECONDS))
                    bgFinished.set(true)
                },
            )
            vault.onAppBackgrounded()
            assertEquals(VaultState.Locked(generation), vault.state.value)
            assertTrue(vault.curtainVisible.value)
            assertFalse(second.isOpen)
            assertFalse(bgFinished.get())
            assertTrue(bgStarted.await(5, TimeUnit.SECONDS))
            releaseBg.countDown()
            assertEquals(VaultState.Locked(generation), vault.onAppForegrounded())
            assertTrue(vault.unlock { AuthResult.Success } is VaultState.Open)
            assertTrue(bgFinished.get())
            vault.lock()
        }

    @Test
    fun closeFailureOnceDoesNotWedgeSubsequentVaultLifecycle() =
        runTest {
            val direct = VaultSession("gen-1", ByteArray(32))
            val directResourceClosed = AtomicInteger(0)
            direct.registerDatabase(Closeable { throw IllegalStateException("simulated close failure") })
            direct.registerResource(Closeable { directResourceClosed.incrementAndGet() })
            val firstFailure = assertThrows(IllegalStateException::class.java) { direct.close() }
            assertEquals("simulated close failure", firstFailure.message)
            assertEquals(1, directResourceClosed.get())
            direct.close()

            var failOnce = true
            val vault =
                controller { session, _ ->
                    session.registerDatabase(
                        Closeable {
                            if (failOnce) {
                                failOnce = false
                                throw IllegalStateException("simulated close failure")
                            }
                        },
                    )
                }
            val first = (vault.createVault { AuthResult.Success } as VaultState.Open).session
            val generation = first.generationId
            vault.lock()
            assertEquals(VaultState.Locked(generation), vault.state.value)
            assertFalse(first.isOpen)

            val reopened = vault.unlock { AuthResult.Success }
            assertTrue(reopened is VaultState.Open)
            vault.onAppBackgrounded()
            assertEquals(VaultState.Locked(generation), vault.onAppForegrounded())
            vault.lock()
            assertEquals(VaultState.Locked(generation), vault.state.value)
        }
}
