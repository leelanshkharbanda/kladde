package com.kladde.app.links

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.consent.SourceAccess
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun JournalEntryLinks(
    body: String,
    revision: Int,
    bodyStyle: TextStyle,
    bodyColor: Color,
    enabled: Boolean,
    previews: LinkPreviewSession?,
    open: ((JournalLink) -> Boolean)?,
) {
    val links = remember(body, open != null) { if (open != null) journalLinks(body) else emptyList() }
    if (links.isEmpty() || open == null) {
        Text(body, style = bodyStyle, color = bodyColor)
        return
    }
    var openTarget by remember(body, revision) { mutableStateOf<JournalLink?>(null) }
    var openFailed by remember(body, revision) { mutableStateOf(false) }
    val source = previews?.status?.collectAsState(initial = null)?.value
    val canPreview = enabled && source?.access == SourceAccess.READY
    val linkColor = KladdeTheme.colors.accent
    Text(
        text =
            buildAnnotatedString {
                append(body)
                if (enabled) {
                    links.forEach { link ->
                        addLink(
                            LinkAnnotation.Clickable(
                                tag = "journal-web-link",
                                styles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                                linkInteractionListener = {
                                    openTarget = link
                                    openFailed = false
                                },
                            ),
                            link.start,
                            link.end,
                        )
                    }
                }
            },
        style = bodyStyle,
        color = bodyColor,
    )
    if (openFailed) Text(stringResource(R.string.link_open_unavailable))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (link in links.distinctBy(JournalLink::url).take(MAX_PREVIEW_LINKS)) {
            key(revision, link.url, source?.revision) {
                Text(link.host, style = KladdeTheme.typography.secondary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        enabled = enabled,
                        onClick = {
                            openTarget = link
                            openFailed = false
                        },
                    ) { Text(stringResource(R.string.link_view_destination)) }
                    if (canPreview && previewDestination(link.url) != null) {
                        PreviewAction(link, previews)
                    }
                }
            }
        }
    }
    openTarget?.let { link ->
        AlertDialog(
            onDismissRequest = { openTarget = null },
            title = { Text(stringResource(R.string.link_open_title, link.host)) },
            text = { Text(link.url.toString(), Modifier.heightIn(max = 268.dp).verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = {
                    openTarget = null
                    if (enabled) openFailed = !open(link)
                }) { Text(stringResource(R.string.link_open_browser)) }
            },
            dismissButton = {
                TextButton(onClick = { openTarget = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun PreviewAction(
    link: JournalLink,
    previews: LinkPreviewSession,
) {
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<LinkPreviewResult?>(null) }
    val card = (result as? LinkPreviewResult.Ready)?.card
    LaunchedEffect(card) {
        if (card != null) {
            delay(120_000)
            result = null
        }
    }
    Column(Modifier.fillMaxWidth()) {
        when {
            loading -> {
                Text(
                    stringResource(R.string.link_preview_loading),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            card != null -> {
                card.thumbnail?.let {
                    Image(it, contentDescription = null, modifier = Modifier.heightIn(max = 104.dp).padding(bottom = 6.dp))
                }
                Text(card.title, style = KladdeTheme.typography.rowTitle)
                card.description?.let { Text(it, style = KladdeTheme.typography.secondary) }
            }

            else -> {
                if (result == LinkPreviewResult.Unavailable) Text(stringResource(R.string.link_preview_failed))
                TextButton(onClick = { asking = true }) { Text(stringResource(R.string.link_fetch_preview)) }
            }
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.link_preview_title, link.host)) },
            text = {
                Column(Modifier.heightIn(max = 268.dp).verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.link_preview_disclosure))
                    Text(previewDestination(link.url).toString(), Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    if (!loading) {
                        loading = true
                        scope.launch {
                            try {
                                if (!previews.fetch(link) { result = it }) result = LinkPreviewResult.Unavailable
                            } finally {
                                loading = false
                            }
                        }
                    }
                }) { Text(stringResource(R.string.link_fetch_preview)) }
            },
            dismissButton = {
                TextButton(onClick = { asking = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}
