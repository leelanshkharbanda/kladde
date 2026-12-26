package com.kladde.app.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeMark
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeScreenContainer
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.notebookDotGrid
import com.kladde.app.settings.RestoreBackupEntry
import com.kladde.app.settings.WelcomeScreen
import com.kladde.app.vault.RecoveryReason
import com.kladde.app.vault.VaultError
import com.kladde.app.vault.VaultState

@Composable
internal fun KladdeGuardHost(
    vaultState: VaultState,
    present: Boolean,
    privateRoute: KladdeRoute?,
    presentationFailed: Boolean,
    onStart: () -> Unit,
    onUnlock: () -> Unit,
    onRetry: () -> Unit,
    onSecuritySettings: () -> Unit,
    showRestore: Boolean = false,
    onOpenRestore: () -> Unit = {},
    onCloseRestore: () -> Unit = {},
    restoreDestination: @Composable () -> Unit = {
        key("guard_restore") {
            KladdeScreenContainer(title = stringResource(R.string.guard_restore)) {
                RestoreBackupEntry(onCloseRestore)
            }
        }
    },
    privateDestination: @Composable (KladdeRoute) -> Unit,
) {
    when {
        !present -> {
            PrivacyCurtain()
        }

        presentationFailed -> {
            key("guard_presentation_failed") {
                KladdeScreenContainer(title = stringResource(R.string.guard_recovery)) {
                    CredentialLayout(stringResource(R.string.guard_recovery)) {
                        Notice(stringResource(R.string.guard_open_failed))
                        KladdePrimaryButton(label = stringResource(R.string.action_retry), onClick = onRetry)
                    }
                }
            }
        }

        showRestore && (vaultState is VaultState.New || vaultState is VaultState.RecoveryRequired) -> {
            restoreDestination()
        }

        vaultState is VaultState.New -> {
            key("guard_welcome") {
                KladdeScreenContainer(title = stringResource(R.string.guard_welcome_pane_title)) {
                    WelcomeScreen(onStart, onOpenRestore)
                }
            }
        }

        vaultState is VaultState.Locked -> {
            key("guard_locked") {
                KladdeScreenContainer(title = stringResource(R.string.guard_locked_pane_title)) {
                    LockScreen(vaultState.lastError, onUnlock)
                }
            }
        }

        vaultState is VaultState.RecoveryRequired -> {
            key("guard_recovery") {
                KladdeScreenContainer(title = stringResource(R.string.guard_recovery)) {
                    RecoveryScreen(
                        vaultState.reason,
                        vaultState.canRetry,
                        onRetry,
                        onSecuritySettings,
                        onOpenRestore,
                    )
                }
            }
        }

        vaultState is VaultState.Open && privateRoute != null -> {
            privateDestination(privateRoute)
        }

        else -> {
            PrivacyCurtain()
        }
    }
}

@Composable
private fun PrivacyCurtain() {
    Box(
        Modifier.fillMaxSize().background(KladdeTheme.colors.canvas),
        contentAlignment = Alignment.Center,
    ) {
        KladdeMark(size = 48.dp)
    }
}

@Composable
private fun LockScreen(
    error: VaultError?,
    onUnlock: () -> Unit,
) {
    CredentialLayout(stringResource(R.string.app_name)) {
        if (error != null) {
            Notice(
                stringResource(
                    when (error) {
                        VaultError.AUTH_CANCELLED -> R.string.guard_auth_cancelled
                        VaultError.AUTH_FAILED -> R.string.guard_auth_failed
                    },
                ),
            )
        }
        KladdePrimaryButton(label = stringResource(R.string.action_unlock), onClick = onUnlock)
    }
}

@Composable
private fun RecoveryScreen(
    reason: RecoveryReason,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onOpenSecuritySettings: () -> Unit,
    onOpenRestore: () -> Unit,
) {
    val securitySetup =
        reason == RecoveryReason.DEVICE_CREDENTIAL_REQUIRED ||
            reason == RecoveryReason.DEVICE_CREDENTIAL_REMOVED
    CredentialLayout(stringResource(R.string.guard_recovery)) {
        Notice(
            stringResource(
                when (reason) {
                    RecoveryReason.DEVICE_CREDENTIAL_REQUIRED,
                    RecoveryReason.DEVICE_CREDENTIAL_REMOVED,
                    -> R.string.guard_require_credential

                    RecoveryReason.AUTHENTICATION_UNAVAILABLE -> R.string.guard_auth_unavailable

                    RecoveryReason.KEY_INVALIDATED -> R.string.guard_key_unavailable

                    RecoveryReason.DATABASE_UPDATE_REQUIRED -> R.string.guard_database_update

                    RecoveryReason.METADATA_CORRUPT,
                    RecoveryReason.SETUP_INTERRUPTED,
                    RecoveryReason.DATA_FILE_MISSING,
                    RecoveryReason.OPEN_FAILED,
                    -> R.string.guard_open_failed
                },
            ),
        )
        if (securitySetup) {
            KladdePrimaryButton(label = stringResource(R.string.guard_security_settings), onClick = onOpenSecuritySettings)
        } else if (canRetry) {
            KladdePrimaryButton(label = stringResource(R.string.action_retry), onClick = onRetry)
        }
        KladdeSecondaryButton(stringResource(R.string.guard_restore), onOpenRestore)
    }
}

@Composable
private fun CredentialLayout(
    title: String,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(KladdeTheme.colors.canvas)
            .notebookDotGrid()
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(KladdeSpacing.screenGutter),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            KladdeMark(size = 56.dp)
            BasicText(
                text = title,
                modifier = Modifier.semantics { heading() },
                style = KladdeTheme.typography.section.copy(color = KladdeTheme.colors.mainText, textAlign = TextAlign.Center),
            )
            content()
        }
    }
}

@Composable
private fun Notice(text: String) {
    BasicText(
        text = text,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText, textAlign = TextAlign.Center),
    )
}

@Composable
internal fun UnavailableRouteScreen(
    route: KladdeRoute,
    onBack: () -> Unit,
) {
    val label =
        when (route) {
            KladdeRoute.Composer -> R.string.guard_composer
            is KladdeRoute.EntryDetail, is KladdeRoute.EntryRecording -> R.string.guard_entry
            is KladdeRoute.DayDetail -> R.string.guard_day
            else -> R.string.app_name
        }
    CredentialLayout(stringResource(label)) {
        Notice(stringResource(R.string.guard_destination_unavailable))
        KladdeSecondaryButton(label = stringResource(R.string.action_back), onClick = onBack)
    }
}
