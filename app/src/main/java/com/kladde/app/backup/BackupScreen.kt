package com.kladde.app.backup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.notebookDotGrid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private const val MIN_PASSPHRASE = 16
private const val MAX_PASSPHRASE = 256
private const val PROGRESS_UPDATE_BYTES = 1024L * 1024

@Composable
internal fun BackupScreen(
    previousBackup: Long?,
    pending: Int?,
    document: AndroidBackupDocument?,
    onChoose: () -> Boolean,
    onForgetDocument: () -> Unit,
    onResolvePending: suspend () -> Unit,
    write: suspend (AndroidBackupDocument, CharArray, (BackupProgress) -> Unit) -> BackupOutcome,
    onBack: () -> Unit,
) {
    val operation by rememberUpdatedState(write)
    var secret by remember(document) { mutableStateOf("") }
    var repeated by remember(document) { mutableStateOf("") }
    var active by remember { mutableStateOf<Job?>(null) }
    var resolving by remember { mutableStateOf(false) }
    var cleaning by remember { mutableStateOf(false) }
    var finishing by remember { mutableStateOf<AndroidBackupDocument?>(null) }
    var progress by remember { mutableStateOf<BackupProgress?>(null) }
    var incomplete by remember { mutableStateOf<AndroidBackupDocument?>(null) }
    var result by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val visibleDocument = document ?: finishing ?: incomplete
    val filename by key(visibleDocument) {
        produceState<String?>(null) {
            if (visibleDocument != null) {
                try {
                    value = withContext(Dispatchers.IO) { visibleDocument.displayName() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    value = null
                }
            }
        }
    }

    fun back() {
        val running = active
        if (running?.isActive == true) {
            running.cancel()
        } else {
            onForgetDocument()
            onBack()
        }
    }
    BackHandler(enabled = true, onBack = ::back)

    val colors = KladdeTheme.colors
    CompositionLocalProvider(LocalContentColor provides colors.mainText) {
        Column(
            Modifier
                .fillMaxSize()
                .background(colors.canvas)
                .notebookDotGrid()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = KladdeSpacing.screenGutter, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FloatingIconButton(::back, stringResource(R.string.action_back)) { DesignGlyph(DesignIcon.Back) }
            Text(
                stringResource(R.string.backup_title),
                Modifier.semantics { heading() },
                style = KladdeTheme.typography.hero,
                color = colors.mainText,
            )
            Text(stringResource(R.string.backup_contents), color = colors.mainText)
            Text(stringResource(R.string.backup_snapshot_boundary), color = colors.secondaryText)
            Text(stringResource(R.string.backup_cloud_warning), color = colors.secondaryText)
            Text(stringResource(R.string.backup_passphrase_warning), color = colors.secondaryText)
            val locale = LocalConfiguration.current.locales[0]
            Text(
                if (previousBackup == null) {
                    stringResource(R.string.backup_never_verified)
                } else {
                    stringResource(
                        R.string.backup_last_verified,
                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(previousBackup)),
                    )
                },
                color = colors.mainText,
            )

            if (pending == null) {
                Text(stringResource(R.string.backup_pending_check_unavailable), color = colors.secondaryText)
            } else if (pending > 0) {
                Text(pluralStringResource(R.plurals.backup_pending_count, pending, pending), color = colors.secondaryText)
                KladdeSecondaryButton(
                    stringResource(R.string.backup_resolve_pending),
                    {
                        resolving = true
                        scope.launch {
                            try {
                                onResolvePending()
                            } catch (
                                cancelled: CancellationException,
                            ) {
                                throw cancelled
                            } catch (
                                _: Exception,
                            ) {
                                result = R.string.backup_pending_check_unavailable
                            } finally {
                                resolving = false
                            }
                        }
                    },
                    enabled = !resolving,
                )
            }

            val phase = progress
            if (phase != null) {
                val label =
                    when (phase) {
                        BackupProgress.Preparing -> R.string.backup_preparing
                        is BackupProgress.Writing -> R.string.backup_writing
                        BackupProgress.Verifying -> R.string.backup_verifying
                    }
                Text(stringResource(label), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.mainText)
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (phase is BackupProgress.Writing) {
                    Text(stringResource(R.string.backup_written_mib, phase.bytes / PROGRESS_UPDATE_BYTES), color = colors.secondaryText)
                }
                KladdeSecondaryButton(stringResource(R.string.action_cancel), { active?.cancel() })
            } else if (pending == 0 && incomplete == null && finishing == null) {
                if (document == null) {
                    KladdeSecondaryButton(stringResource(R.string.backup_choose_new_file), {
                        result = null
                        if (!onChoose()) result = R.string.backup_failed
                    })
                } else {
                    Text(stringResource(R.string.backup_destination_selected), color = colors.mainText)
                    filename?.let { Text(stringResource(R.string.backup_file_name, it), color = colors.secondaryText) }
                    OutlinedTextField(
                        secret,
                        { if (it.length <= MAX_PASSPHRASE) secret = it },
                        Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.backup_passphrase)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    )
                    OutlinedTextField(
                        repeated,
                        { if (it.length <= MAX_PASSPHRASE) repeated = it },
                        Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.backup_repeat_passphrase)) },
                        singleLine = true,
                        isError = repeated.isNotEmpty() && repeated != secret,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    )
                    val valid = secret.length >= MIN_PASSPHRASE && secret.isNotBlank() && secret == repeated
                    KladdeSecondaryButton(stringResource(R.string.backup_create), {
                        if (active?.isActive != true && valid && finishing == null) {
                            val chars = secret.toCharArray()
                            secret = ""
                            repeated = ""
                            result = null
                            finishing = document
                            onForgetDocument()
                            progress = BackupProgress.Preparing
                            active =
                                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    var latestStage: BackupProgress = BackupProgress.Preparing
                                    try {
                                        when (
                                            val outcome =
                                                operation(document, chars) { new ->
                                                    latestStage = new
                                                    val old = progress
                                                    if (new !is BackupProgress.Writing || old !is BackupProgress.Writing ||
                                                        new.bytes / PROGRESS_UPDATE_BYTES > old.bytes / PROGRESS_UPDATE_BYTES
                                                    ) {
                                                        progress = new
                                                    }
                                                }
                                        ) {
                                            is BackupOutcome.Verified -> {
                                                result = R.string.backup_verified
                                            }

                                            is BackupOutcome.Failed -> {
                                                if (outcome.mayContainIncompleteOutput) {
                                                    incomplete = document
                                                } else {
                                                    result = R.string.backup_failed
                                                }
                                            }
                                        }
                                    } catch (cancelled: CancellationException) {
                                        if (latestStage != BackupProgress.Preparing) {
                                            incomplete = document
                                        } else {
                                            result = R.string.backup_cancelled
                                        }
                                        throw cancelled
                                    } finally {
                                        chars.fill('\u0000')
                                        finishing = null
                                        progress = null
                                    }
                                }
                        }
                    }, enabled = valid)
                }
            }

            val unfinished = incomplete
            if (unfinished != null) {
                Text(
                    stringResource(R.string.backup_incomplete),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = colors.mainText,
                )
                filename?.let { Text(stringResource(R.string.backup_file_name, it), color = colors.secondaryText) }
                KladdeSecondaryButton(stringResource(R.string.backup_delete_incomplete), {
                    cleaning = true
                    scope.launch {
                        try {
                            val removed = withContext(Dispatchers.IO) { unfinished.removeIncomplete() }
                            result = if (removed) R.string.backup_incomplete_removed else R.string.backup_remove_manually
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            result = R.string.backup_remove_manually
                        } finally {
                            cleaning = false
                            incomplete = null
                        }
                    }
                }, enabled = !cleaning)
                KladdeSecondaryButton(stringResource(R.string.backup_leave_incomplete), { incomplete = null }, enabled = !cleaning)
            }
            result?.let { status ->
                Text(stringResource(status), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.mainText)
            }
        }
    }
}
