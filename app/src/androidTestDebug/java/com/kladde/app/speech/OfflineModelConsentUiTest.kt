package com.kladde.app.speech

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineModelConsentUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun auditedManifestsPresentAndConsentDialogDisclosesSizeAndLaunchesZipPicker() {
        val audits = VoskAuditCatalog(context.assets).auditedModels()
        assertEquals(setOf(VoskPack.English, VoskPack.German), audits.map { it.pack }.toSet())
        val english = audits.first { it.pack == VoskPack.English }
        val sizeMb = ((english.bytes + 999_999L) / 1_000_000).toInt()
        val tempRoot = File(context.cacheDir, "k36-consent-ui-test").apply {
            deleteRecursively()
            mkdirs()
        }
        val badZip = File(tempRoot, "wrong.zip").apply {
            writeBytes(ByteArrayOutputStream().also { out ->
                ZipOutputStream(out).use { zip ->
                    zip.putNextEntry(ZipEntry("unexpected.txt"))
                    zip.write("not a vosk model".toByteArray())
                    zip.closeEntry()
                }
            }.toByteArray())
        }
        try {
            var launchCalls = 0
            var launchSucceeds = false
            var showDialog by mutableStateOf(true)
            var pickedUri by mutableStateOf<Uri?>(null)
            var consumeCalls = 0
            var installed = false
            var dismissed = false

            compose.setContent {
                KladdeTheme {
                    if (showDialog) {
                        OfflineModelConsent(
                            audit = english,
                            importer = VoskModelImport(File(tempRoot, "models")),
                            stillCurrent = { true },
                            onChooseZip = {
                                launchCalls++
                                launchSucceeds
                            },
                            onInstalled = { installed = true },
                            onDismiss = { dismissed = true },
                            pickedUri = pickedUri,
                            onConsumePickedUri = {
                                consumeCalls++
                                pickedUri = null
                            },
                        )
                    }
                }
            }

            val language = context.getString(R.string.speech_english)
            compose.onNodeWithText(context.getString(R.string.speech_model_consent_title, language)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.speech_model_consent_body, sizeMb)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.speech_model_open_download)).assertIsDisplayed()

            // Launch failure reports storage unavailable and does not install.
            compose.onNodeWithText(context.getString(R.string.speech_model_select_zip)).performClick()
            assertEquals(1, launchCalls)
            compose.onNodeWithText(context.getString(R.string.speech_model_storage_unavailable)).assertIsDisplayed()
            assertFalse(installed)
            assertFalse(dismissed)

            // Cancel from picker across dialog disposal keeps consent dialog open and does not install.
            launchSucceeds = true
            compose.onNodeWithText(context.getString(R.string.speech_model_select_zip)).performClick()
            assertEquals(2, launchCalls)
            compose.runOnIdle { showDialog = false }
            compose.waitForIdle()
            compose.runOnIdle {
                pickedUri = null
                showDialog = true
            }
            compose.waitForIdle()
            compose.onNodeWithText(context.getString(R.string.speech_model_consent_title, language)).assertIsDisplayed()
            assertEquals(0, consumeCalls)
            assertFalse(installed)
            assertFalse(dismissed)

            // Selecting an unapproved ZIP after dialog disposal and re-entry shows mismatch error and does not install.
            compose.onNodeWithText(context.getString(R.string.speech_model_select_zip)).performClick()
            assertEquals(3, launchCalls)
            compose.runOnIdle { showDialog = false }
            compose.waitForIdle()
            compose.runOnIdle {
                pickedUri = Uri.fromFile(badZip)
                showDialog = true
            }
            compose.waitUntil(timeoutMillis = 5_000) {
                try {
                    compose.onNodeWithText(context.getString(R.string.speech_zip_mismatch)).assertIsDisplayed()
                    true
                } catch (_: AssertionError) {
                    false
                }
            }
            assertEquals(1, consumeCalls)
            assertNull(pickedUri)
            assertFalse(installed)

            compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
            assertTrue(dismissed)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun pickedValidArchiveSurvivesDialogDisposalAndInstalls() {
        val tempRoot = File(context.cacheDir, "k36-consent-reentry-test").apply {
            deleteRecursively()
            mkdirs()
        }
        val payload = "tiny-audited-vosk-file".toByteArray()
        val zipBytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("${VoskPack.English.release}/conf/model.conf"))
                zip.write(payload)
                zip.closeEntry()
            }
        }.toByteArray()
        val validZip = File(tempRoot, "valid.zip").apply { writeBytes(zipBytes) }
        val audit = AuditedVoskArchive(
            pack = VoskPack.English,
            bytes = zipBytes.size.toLong(),
            sha256 = sha256Hex(zipBytes),
            files = mapOf("conf/model.conf" to ApprovedModelFile(payload.size.toLong(), sha256Hex(payload))),
        )
        try {
            var showDialog by mutableStateOf(true)
            var pickedUri by mutableStateOf<Uri?>(null)
            var consumeCalls = 0
            var installed = false

            compose.setContent {
                KladdeTheme {
                    if (showDialog) {
                        OfflineModelConsent(
                            audit = audit,
                            importer = VoskModelImport(File(tempRoot, "models")),
                            stillCurrent = { true },
                            onChooseZip = { true },
                            onInstalled = { installed = true },
                            onDismiss = {},
                            pickedUri = pickedUri,
                            onConsumePickedUri = {
                                consumeCalls++
                                pickedUri = null
                            },
                        )
                    }
                }
            }

            compose.onNodeWithText(context.getString(R.string.speech_model_select_zip)).performClick()
            // Simulate onStop() -> PrivacyCurtain() disposing the dialog before the picker returns.
            compose.runOnIdle { showDialog = false }
            compose.waitForIdle()
            compose.runOnIdle {
                pickedUri = Uri.fromFile(validZip)
                showDialog = true
            }
            compose.waitUntil(timeoutMillis = 5_000) { installed }
            assertEquals(1, consumeCalls)
            assertNull(pickedUri)
            assertTrue(installed)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
