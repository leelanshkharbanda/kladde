package com.kladde.app.links

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceConsentGate
import kotlinx.coroutines.CancellationException

internal class LinkPreviewSession(
    private val consent: SourceConsentGate,
    private val client: LinkPreviewClient = LinkPreviewClient(),
) {
    val status = consent.observe(JournalSource.LINK_PREVIEWS)

    suspend fun fetch(
        link: JournalLink,
        publish: (LinkPreviewResult) -> Unit,
    ): Boolean {
        val url = previewDestination(link.url) ?: return false
        val source = JournalSource.LINK_PREVIEWS
        val request = url.toString()
        val confirmation = consent.confirm(source, request) ?: return false
        return consent.read(source, confirmation, request, load = {
            try {
                client.fetch(url)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                LinkPreviewResult.Unavailable
            }
        }, publish = publish)
    }
}
