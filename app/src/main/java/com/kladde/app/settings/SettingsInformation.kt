package com.kladde.app.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.kladde.app.R
import com.kladde.app.design.KladdeChooserSheet
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.zip.ZipFile

internal enum class SettingsInformation(
    @param:StringRes @get:StringRes val title: Int,
) {
    Shortcuts(R.string.settings_shortcut_help),
    Credits(R.string.settings_licenses_credits),
}

private enum class LicenseNotice(
    @param:StringRes @get:StringRes val title: Int,
    val asset: String? = null,
) {
    Geist(R.string.settings_notice_geist, "licenses/Geist-OFL.txt"),
    SqlCipher(R.string.settings_notice_sqlcipher, "licenses/SQLCipher-Android-LICENSE.txt"),
    Packaged(R.string.settings_notice_packaged),
}

@Composable
internal fun SettingsInformationSheet(
    information: SettingsInformation,
    onClose: () -> Unit,
) {
    var notice by remember(information) { mutableStateOf<LicenseNotice?>(null) }
    val openNotice = notice
    // A dismissed Material sheet stays hidden; each destination owns its own sheet state.
    key(information, openNotice) {
        KladdeChooserSheet(
            stringResource(openNotice?.title ?: information.title),
            onCancel = { if (openNotice == null) onClose() else notice = null },
        ) {
            when {
                openNotice != null -> {
                    NoticeText(openNotice)
                }

                information == SettingsInformation.Shortcuts -> {
                    val newEntry = stringResource(R.string.shortcut_new_entry_short)
                    InformationText(stringResource(R.string.settings_shortcut_widget, stringResource(R.string.widget_recent_title)))
                    InformationText(stringResource(R.string.settings_shortcut_launcher, newEntry))
                    InformationText(stringResource(R.string.settings_shortcut_unlock, newEntry))
                }

                else -> {
                    InformationText(stringResource(R.string.settings_provider_credits))
                    for (document in LicenseNotice.entries) {
                        KladdeSecondaryButton(stringResource(document.title), onClick = { notice = document })
                    }
                }
            }
        }
    }
}

@Composable
private fun NoticeText(notice: LicenseNotice) {
    val context = LocalContext.current.applicationContext
    val text by produceState<String?>(null, notice) {
        value =
            withContext(Dispatchers.IO) {
                try {
                    readNotice(context, notice)
                } catch (_: IOException) {
                    ""
                }
            }
    }
    InformationText(
        when (val read = text) {
            null -> stringResource(R.string.settings_notice_loading)
            "" -> stringResource(R.string.settings_notice_missing)
            else -> read
        },
    )
}

@Composable
private fun InformationText(text: String) {
    BasicText(text, style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.mainText))
}

private val packagedNoticeFiles =
    listOf(
        "META-INF/LICENSE",
        "META-INF/LICENSE.md",
        "META-INF/LICENSE.txt",
        "META-INF/NOTICE",
        "META-INF/NOTICE.md",
        "META-INF/NOTICE.txt",
    )

private fun readNotice(
    context: Context,
    notice: LicenseNotice,
): String {
    notice.asset?.let { asset ->
        return context.assets
            .open(asset)
            .bufferedReader()
            .use { it.readText() }
    }
    // These are Java resources bundled by Gradle into this app, not a user-selected archive.
    return ZipFile(context.applicationInfo.sourceDir).use { apk ->
        packagedNoticeFiles
            .mapNotNull { name ->
                apk
                    .getEntry(name)
                    ?.takeIf { !it.isDirectory && it.size in 1L..65_536L }
                    ?.let { entry ->
                        apk
                            .getInputStream(entry)
                            .bufferedReader()
                            .use { it.readText() }
                            .trim()
                    }?.takeIf { it.isNotBlank() }
            }.joinToString("\n\n")
    }
}
