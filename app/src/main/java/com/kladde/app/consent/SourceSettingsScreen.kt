package com.kladde.app.consent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeText
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalTactile
import com.kladde.app.design.SheetHeader
import com.kladde.app.settings.SettingsFeedback
import com.kladde.app.visits.VisitCollectionStatus

private data class SourceCopy(
    val name: Int,
    val detail: Int,
    val policy: String? = null,
)

private val copyBySource =
    mapOf(
        JournalSource.PHOTOS to SourceCopy(R.string.source_photos, R.string.source_photos_detail),
        JournalSource.CALENDAR to SourceCopy(R.string.source_calendar, R.string.source_calendar_detail),
        JournalSource.HEALTH_STEPS to SourceCopy(R.string.source_steps, R.string.source_steps_detail),
        JournalSource.HEALTH_SLEEP to SourceCopy(R.string.source_sleep, R.string.source_sleep_detail),
        JournalSource.HEALTH_WORKOUTS to SourceCopy(R.string.source_workouts, R.string.source_workouts_detail),
        JournalSource.HEALTH_HISTORY to SourceCopy(R.string.source_history, R.string.source_history_detail),
        JournalSource.VISITS to SourceCopy(R.string.source_visits, R.string.source_visits_detail),
        JournalSource.MAPS to
            SourceCopy(
                R.string.source_maps,
                R.string.source_maps_detail,
                "https://operations.osmfoundation.org/policies/tiles/",
            ),
        JournalSource.WEATHER to SourceCopy(R.string.source_weather, R.string.source_weather_detail, "https://open-meteo.com/en/terms"),
        JournalSource.LINK_PREVIEWS to SourceCopy(R.string.source_links, R.string.source_links_detail),
        JournalSource.CLOUD_TRANSCRIPTION to
            SourceCopy(
                R.string.source_cloud,
                R.string.source_cloud_detail,
                "https://openai.com/enterprise-privacy/",
            ),
    )

private enum class SourceAction { ENABLE, RESELECT, SETTINGS }

@Composable
internal fun SourceSettingsScreen(
    states: Map<JournalSource, SourceStatus>,
    saving: Boolean,
    error: Int?,
    onChange: (JournalSource, Boolean) -> Unit,
    onRequest: (JournalSource) -> Unit,
    onSettings: (JournalSource) -> Unit,
    onClose: () -> Unit,
    visitStatus: VisitCollectionStatus? = null,
    onStartVisits: (() -> Unit)? = null,
    onClearVisits: (() -> Unit)? = null,
    onChooseCalendars: (() -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    val tactile = LocalTactile.current
    var pending by remember { mutableStateOf<Pair<JournalSource, SourceAction>?>(null) }
    var confirmClearVisits by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize().background(KladdeTheme.colors.canvas).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = KladdeSpacing.maxContentWidth).fillMaxSize()) {
            SheetHeader(stringResource(R.string.source_title), onClose)
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Column(Modifier.padding(horizontal = KladdeSpacing.screenGutter)) {
                        SettingsFeedback(saving, error)
                        SourceText(R.string.source_intro)
                    }
                }
                items(JournalSource.entries, key = { it.name }) { source ->
                    val copy = copyBySource.getValue(source)
                    val status = states.getValue(source)
                    Column(Modifier.fillMaxWidth().padding(horizontal = KladdeSpacing.screenGutter)) {
                        val section =
                            when (source) {
                                JournalSource.PHOTOS -> R.string.source_group_device
                                JournalSource.HEALTH_STEPS -> R.string.source_group_health
                                JournalSource.VISITS -> R.string.source_group_location
                                JournalSource.MAPS -> R.string.source_group_online
                                else -> null
                            }
                        section?.let {
                            BasicText(
                                stringResource(it),
                                Modifier.padding(top = 14.dp, bottom = 6.dp).semantics { heading() },
                                style = KladdeTheme.typography.section.copy(color = KladdeTheme.colors.mainText),
                            )
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = KladdeSpacing.minTouchTarget)
                                .toggleable(status.enabled, enabled = !saving, role = Role.Switch) { checked ->
                                    if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    if (checked) {
                                        pending = source to SourceAction.ENABLE
                                    } else {
                                        onChange(source, false)
                                    }
                                },
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                Modifier.weight(1f).padding(vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                BasicText(
                                    stringResource(copy.name),
                                    style = KladdeTheme.typography.rowTitle.copy(color = KladdeTheme.colors.mainText),
                                )
                                BasicText(
                                    stringResource(statusLabel(source, status.access)),
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
                                )
                            }
                            Switch(checked = status.enabled, onCheckedChange = null, enabled = !saving)
                        }
                        SourceText(copy.detail)
                        val action =
                            when {
                                !status.enabled || source.isNetwork -> null

                                source == JournalSource.PHOTOS && status.access.allowsRead(source) -> SourceAction.RESELECT

                                status.access == SourceAccess.PARTIAL || status.access == SourceAccess.REVOKED ||
                                    status.access == SourceAccess.UNAVAILABLE -> SourceAction.SETTINGS

                                else -> null
                            }
                        if (action != null && !saving) {
                            val label = if (action == SourceAction.RESELECT) R.string.source_reselect else R.string.source_settings
                            KladdeSecondaryButton(stringResource(label), { pending = source to action })
                        }
                        if (source == JournalSource.CALENDAR && status.access == SourceAccess.READY && !saving) {
                            onChooseCalendars?.let { choose ->
                                KladdeSecondaryButton(stringResource(R.string.calendar_select_title), choose)
                            }
                        }
                        if (source == JournalSource.VISITS) {
                            val visitMessage =
                                when (visitStatus) {
                                    VisitCollectionStatus.PASSIVE_ONLY -> R.string.visit_status_started
                                    VisitCollectionStatus.BATTERY_RESTRICTED -> R.string.visit_status_battery
                                    VisitCollectionStatus.LOCATION_UNAVAILABLE -> R.string.visit_status_location
                                    VisitCollectionStatus.SINK_UNAVAILABLE -> R.string.visit_status_unavailable
                                    else -> null
                                }
                            visitMessage?.let { SourceText(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                            if (status.enabled && !saving) {
                                if (status.access == SourceAccess.READY && visitStatus != VisitCollectionStatus.PASSIVE_ONLY) {
                                    onStartVisits?.let { start -> KladdeSecondaryButton(stringResource(R.string.visit_start), start) }
                                }
                                KladdeSecondaryButton(stringResource(R.string.source_stop_visits), { onChange(source, false) })
                            }
                            if (!saving && onClearVisits != null) {
                                KladdeSecondaryButton(stringResource(R.string.visit_history_clear), { confirmClearVisits = true })
                            }
                        }
                        KladdeHairline(Modifier.padding(top = 10.dp, bottom = 3.dp))
                    }
                }
            }
        }
    }
    if (confirmClearVisits) {
        AlertDialog(
            onDismissRequest = { confirmClearVisits = false },
            title = {
                KladdeText(
                    stringResource(R.string.visit_history_clear_title),
                    style = KladdeTheme.typography.section,
                )
            },
            text = { SourceText(R.string.visit_history_clear_detail) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearVisits = false
                    onClearVisits?.invoke()
                }) {
                    KladdeText(
                        stringResource(R.string.visit_history_clear),
                        style = KladdeTheme.typography.rowTitle,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearVisits = false }) {
                    KladdeText(
                        stringResource(android.R.string.cancel),
                        style = KladdeTheme.typography.rowTitle,
                    )
                }
            },
        )
    }
    pending?.let { (source, action) ->
        val copy = copyBySource.getValue(source)
        AlertDialog(
            onDismissRequest = { pending = null },
            title = {
                BasicText(
                    stringResource(copy.name),
                    style = KladdeTheme.typography.section.copy(color = KladdeTheme.colors.mainText),
                )
            },
            text = {
                val uri = LocalUriHandler.current
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    SourceText(copy.detail)
                    if (source == JournalSource.VISITS && action == SourceAction.SETTINGS) {
                        SourceText(R.string.source_background_detail)
                    }
                    copy.policy?.let { policy ->
                        TextButton(onClick = { runCatching { uri.openUri(policy) } }) {
                            SourceText(R.string.source_privacy)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    when (action) {
                        SourceAction.ENABLE -> onChange(source, true)
                        SourceAction.RESELECT -> onRequest(source)
                        SourceAction.SETTINGS -> onSettings(source)
                    }
                }) {
                    SourceText(
                        when (action) {
                            SourceAction.ENABLE -> R.string.source_enable
                            SourceAction.RESELECT -> R.string.source_reselect
                            SourceAction.SETTINGS -> R.string.source_settings
                        },
                    )
                }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { SourceText(android.R.string.cancel) } },
        )
    }
}

@Composable
private fun SourceText(
    id: Int,
    modifier: Modifier = Modifier,
) {
    BasicText(
        stringResource(id),
        modifier.padding(bottom = 6.dp),
        style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
    )
}

private fun statusLabel(
    source: JournalSource,
    access: SourceAccess,
): Int =
    when (access) {
        SourceAccess.DISABLED -> {
            R.string.source_off
        }

        SourceAccess.REQUESTING -> {
            R.string.source_requesting
        }

        SourceAccess.PARTIAL -> {
            if (source == JournalSource.PHOTOS) R.string.source_selected else R.string.source_foreground
        }

        SourceAccess.READY -> {
            when (source) {
                JournalSource.PHOTOS -> R.string.source_all_photos
                JournalSource.VISITS -> R.string.source_background
                else -> if (source.isNetwork) R.string.source_network_allowed else R.string.source_allowed
            }
        }

        SourceAccess.UNAVAILABLE -> {
            if (source.isNetwork) R.string.source_offline else R.string.source_unavailable
        }

        SourceAccess.REVOKED -> {
            if (source.isNetwork) R.string.source_offline else R.string.source_revoked
        }
    }
