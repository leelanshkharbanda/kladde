package com.kladde.app.speech

import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
        val tempRoot =
            File(context.cacheDir, "k36-consent-ui-test").apply {
                deleteRecursively()
                mkdirs()
            }
        val badZip =
            File(tempRoot, "wrong.zip").apply {
                writeBytes(
                    ByteArrayOutputStream()
                        .also { out ->
                            ZipOutputStream(out).use { zip ->
                                zip.putNextEntry(ZipEntry("unexpected.txt"))
                                zip.write("not a vosk model".toByteArray())
                                zip.closeEntry()
                            }
                        }.toByteArray(),
                )
            }
        try {
            var launchedMimeTypes: Array<String>? = null
            var nextUri: Uri? = null
            var installed = false
            var dismissed = false
            val owner =
                object : ActivityResultRegistryOwner {
                    override val activityResultRegistry =
                        object : ActivityResultRegistry() {
                            override fun <I, O> onLaunch(
                                requestCode: Int,
                                contract: ActivityResultContract<I, O>,
                                input: I,
                                options: ActivityOptionsCompat?,
                            ) {
                                @Suppress("UNCHECKED_CAST")
                                launchedMimeTypes = input as Array<String>
                                dispatchResult(requestCode, nextUri)
                            }
                        }
                }

            compose.setContent {
                KladdeTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                        OfflineModelConsent(
                            audit = english,
                            importer = VoskModelImport(File(tempRoot, "models")),
                            stillCurrent = { true },
                            onInstalled = { installed = true },
                            onDismiss = { dismissed = true },
                        )
                    }
                }
            }

            val language = context.getString(R.string.speech_english)
            compose.onNodeWithText(context.getString(R.string.speech_model_consent_title, language)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.speech_model_consent_body, sizeMb)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.speech_model_open_download)).assertIsDisplayed()

            // Cancel from picker keeps consent dialog open and does not install.
            nextUri = null
            compose.onNodeWithText(context.getString(R.string.speech_model_select_zip)).performClick()
            assertArrayEquals(
                arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"),
                launchedMimeTypes,
            )
            assertFalse(installed)
            assertFalse(dismissed)

            // Selecting an unapproved ZIP shows mismatch error and does not install.
            nextUri = Uri.fromFile(badZip)
            compose.onNodeWithText(context.getString(R.string.speech_model_select_zip)).performClick()
            compose.waitUntil(timeoutMillis = 5_000) {
                try {
                    compose.onNodeWithText(context.getString(R.string.speech_zip_mismatch)).assertIsDisplayed()
                    true
                } catch (_: AssertionError) {
                    false
                }
            }
            assertFalse(installed)

            compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
            assertTrue(dismissed)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
