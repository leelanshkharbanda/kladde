package com.kladde.app.importer

import android.content.Context
import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.KladdeScreenSurface
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.restore.ReplacementResult
import com.kladde.app.restore.ReplacementReview
import com.kladde.app.restore.RestoreReplacementConfirmation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private val detachedCleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)

internal fun closeDetachedPreview(preview: RestoreOutcome.Preview?) {
    if (preview != null) detachedCleanup.launch { runCatching { preview.close() } }
}

internal fun sweepDetachedRestore(context: Context) {
    val app = context.applicationContext
    detachedCleanup.launch { runCatching { DetachedRestoreContext.sweepAbandoned(app) } }
}

internal class RestoreReplacementActions(
    val firstJournal: Boolean,
    val backUpFirst: (() -> Unit)?,
    val prepare: suspend (RestoreOutcome.Preview) -> ReplacementReview?,
    val confirm: (ReplacementReview) -> Boolean,
)

@Composable
internal fun RestorePreviewScreen(
    document: RestoreDocument?,
    choose: () -> Boolean,
    close: () -> Unit,
    isCurrent: () -> Boolean,
    authenticationError: Boolean = false,
    replacement: RestoreReplacementActions? = null,
) {
    val context = LocalContext.current.applicationContext
    val current by rememberUpdatedState(isCurrent)
    var password by remember(document) { mutableStateOf("") }
    var running by remember { mutableStateOf<Job?>(null) }
    var preview by remember { mutableStateOf<RestoreOutcome.Preview?>(null) }
    var error by remember { mutableStateOf<RestoreIssue?>(null) }
    var reviewing by remember(document) { mutableStateOf(false) }
    var review by remember(document) { mutableStateOf<ReplacementReview?>(null) }
    var submitted by remember(document) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val validator =
        remember(context) {
            ValidateRestore({ RoomRestoreStage.open(context) }, 3..KladdeDatabase.CURRENT_VERSION)
        }
    DisposableEffect(document) {
        onDispose {
            if (!submitted) closeDetachedPreview(preview)
            preview = null
        }
    }
    BackHandler {
        if (submitted) return@BackHandler
        if (reviewing) {
            reviewing = false
        } else if (running?.isActive == true) {
            running?.cancel()
        } else {
            close()
        }
    }
    val complete = preview
    val prepared = review
    if (reviewing && complete != null && replacement != null) {
        RestoreReplacementConfirmation(
            firstJournal = replacement.firstJournal,
            running = submitted,
            result = if (prepared == null) ReplacementResult.NOT_APPLIED else null,
            onConfirm = {
                if (current() && !submitted && prepared != null) {
                    submitted = true
                    if (!replacement.confirm(prepared)) submitted = false
                }
            },
            backUpFirst = replacement.backUpFirst,
            onBack = { reviewing = false },
        )
        return
    }
    val color = KladdeTheme.colors
    KladdeScreenSurface {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = KladdeSpacing.screenGutter, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FloatingIconButton({
                if (running?.isActive == true) running?.cancel() else close()
            }, stringResource(R.string.action_back)) { DesignGlyph(DesignIcon.Back) }
            Text(
                stringResource(R.string.restore_inspect_title),
                Modifier.semantics { heading() },
                color = color.mainText,
                style = KladdeTheme.typography.hero,
            )
            Text(stringResource(R.string.restore_inspect_body), color = color.secondaryText)
            if (authenticationError) {
                Text(stringResource(R.string.restore_inspect_auth), color = color.secondaryText)
            }
            val selected = document
            when {
                running?.isActive == true -> {
                    Text(stringResource(R.string.restore_inspect_reading), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    KladdeSecondaryButton(stringResource(R.string.action_cancel), { running?.cancel() })
                }

                complete != null -> {
                    val data = complete.summary
                    val language = LocalConfiguration.current.locales[0]
                    Text(
                        stringResource(R.string.restore_inspect_verified),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = color.mainText,
                    )
                    Text(
                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, language).format(Date(data.utcMillis)),
                        color = color.secondaryText,
                    )
                    Text(pluralStringResource(R.plurals.restore_inspect_entries, data.entries, data.entries))
                    Text(pluralStringResource(R.plurals.restore_inspect_drafts, data.drafts, data.drafts))
                    Text(pluralStringResource(R.plurals.restore_inspect_people, data.people, data.people))
                    Text(pluralStringResource(R.plurals.restore_inspect_notes, data.notes, data.notes))
                    Text(pluralStringResource(R.plurals.restore_inspect_tags, data.tags, data.tags))
                    Text(pluralStringResource(R.plurals.restore_inspect_originals, data.originals, data.originals))
                    if (replacement != null) {
                        KladdeSecondaryButton(stringResource(R.string.restore_install_review), { reviewing = true })
                    }
                    KladdeSecondaryButton(stringResource(R.string.action_close), close)
                }

                selected != null -> {
                    OutlinedTextField(
                        password,
                        { if (it.length <= 256) password = it },
                        Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.backup_passphrase)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    KladdeSecondaryButton(
                        stringResource(R.string.restore_inspect_validate),
                        {
                            if (current() && running?.isActive != true) {
                                val chars = password.toCharArray()
                                password = ""
                                error = null
                                running =
                                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                        try {
                                            when (val result = validator.read(selected::open, chars)) {
                                                is RestoreOutcome.Preview -> {
                                                    if (!current()) {
                                                        closeDetachedPreview(result)
                                                    } else {
                                                        preview = result
                                                        review = replacement?.prepare?.invoke(result)
                                                    }
                                                }

                                                is RestoreOutcome.Rejected -> {
                                                    if (current()) error = result.issue
                                                }
                                            }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } finally {
                                            chars.fill('\u0000')
                                            running = null
                                        }
                                    }
                            }
                        },
                        enabled = password.isNotEmpty(),
                    )
                    KladdeSecondaryButton(stringResource(R.string.restore_inspect_choose), {
                        error = if (choose()) null else RestoreIssue.UNREADABLE
                    })
                }

                else -> {
                    KladdeSecondaryButton(stringResource(R.string.restore_inspect_choose), {
                        error = if (choose()) null else RestoreIssue.UNREADABLE
                    })
                }
            }
            error?.let {
                val message =
                    when (it) {
                        RestoreIssue.UNSUPPORTED_VERSION -> R.string.restore_inspect_version
                        RestoreIssue.INVALID_CONTENT -> R.string.restore_inspect_invalid
                        RestoreIssue.UNREADABLE -> R.string.restore_inspect_failed
                        RestoreIssue.NO_STAGING_SPACE -> R.string.restore_inspect_space
                    }
                Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = color.secondaryText)
            }
        }
    }
}
