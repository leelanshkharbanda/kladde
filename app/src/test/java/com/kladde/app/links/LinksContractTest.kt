package com.kladde.app.links

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class LinksContractTest {
    @Test
    fun findsOnlyValidLinksAndLeavesNearbyTextAndUrlPunctuationIntact() {
        val body = "☕ Read (https://example.com/a(b)), then https://example.org/path#section. Broken https://"
        val links = journalLinks(body)
        assertEquals(
            listOf("https://example.com/a(b)", "https://example.org/path#section"),
            links.map { body.substring(it.start, it.end) },
        )
        assertEquals("https://example.org/path", previewDestination(links.last().url).toString())
        assertEquals("https://example.org/path#section", links.last().url.toString())
        assertEquals(listOf("example.com", "example.org"), links.map { it.host })
        assertNull(linkDestination("https://"))
        assertNull(linkDestination("unsupported://example.com"))
    }

    @Test
    fun previewDoesNotSendHttpOrPotentiallySensitiveQueryAddresses() {
        val regular = checkNotNull(linkDestination("http://example.com/"))
        val withQuery = checkNotNull(linkDestination("https://example.com/?page=1"))
        assertNull(previewDestination(regular))
        assertNull(previewDestination(withQuery))
        assertEquals("https://example.com/?page=1", withQuery.toString())
        assertNull(linkDestination("https://localhost/"))
    }

    @Test
    fun dnsDoesNotReturnAnAnswerSetContainingLocalAddresses() {
        val public = InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))
        val local = InetAddress.getLoopbackAddress()
        assertTrue(isPublicPreviewAddress(public))
        assertFalse(isPublicPreviewAddress(local))
        val mixed =
            PublicPreviewDns(
                object : Dns {
                    override fun lookup(hostname: String) = listOf(public, local)
                },
            )
        assertThrows(UnknownHostException::class.java) { mixed.lookup("example.com") }
    }

    @Test
    fun followsOneSameSiteRedirectAndOnlyUsesPlainHtmlMetadata() =
        runBlocking {
            val called = mutableListOf<String>()
            val client =
                fake(called) { url ->
                    if (url.encodedPath == "/first") {
                        PreviewResponse(302, "/article")
                    } else {
                        html(
                            """<head><meta property="og:title" content="A fixture title">
                <meta name="description" content="Just text"><script>alert(1)</script></head>""",
                        )
                    }
                }
            val result = client.fetch(link("/first").url) as LinkPreviewResult.Ready
            assertEquals(listOf("https://example.com/first", "https://example.com/article"), called)
            assertEquals(PreviewCard("A fixture title", "Just text", null), result.card)
        }

    @Test
    fun leavesOriginalOpenableAndNeverRequestsCrossSiteRedirectOrImage() =
        runBlocking {
            val called = mutableListOf<String>()
            val origin = link("/article#part")
            val crossSite = fake(called) { PreviewResponse(302, "https://example.org/other") }
            assertEquals(LinkPreviewResult.Unavailable, crossSite.fetch(origin.url))
            assertEquals(listOf("https://example.com/article"), called)
            called.clear()
            val foreignImage =
                fake(called) {
                    html("""<title>Fixture</title><meta property="og:image" content="https://example.net/art.png">""")
                }
            assertNull((foreignImage.fetch(origin.url) as LinkPreviewResult.Ready).card.thumbnail)
            assertEquals(listOf("https://example.com/article"), called)
            assertEquals("https://example.com/article#part", origin.url.toString())
        }

    @Test
    fun limitsRedirectsAndOversizedMetadataAndImageBodies() =
        runBlocking {
            val called = mutableListOf<String>()
            val repeat = fake(called) { PreviewResponse(302, "/again") }
            assertEquals(LinkPreviewResult.Unavailable, repeat.fetch(link("/first").url))
            assertEquals(4, called.size)
            called.clear()
            val oversizedPage =
                fake(called) {
                    PreviewResponse(200, mime = "text/html", bytes = ByteArray(512 * 1_024 + 1))
                }
            assertEquals(LinkPreviewResult.Unavailable, oversizedPage.fetch(link("/first").url))
            called.clear()
            val oversizedThumbnail =
                fake(called) { url ->
                    if (url.encodedPath == "/art.png") {
                        PreviewResponse(200, mime = "image/png", bytes = ByteArray(256 * 1_024 + 1))
                    } else {
                        html("""<title>Fixture</title><meta property="og:image" content="/art.png">""")
                    }
                }
            assertNull((oversizedThumbnail.fetch(link("/first").url) as LinkPreviewResult.Ready).card.thumbnail)
            assertEquals(listOf("https://example.com/first", "https://example.com/art.png"), called)
            assertNull(previewImageSample(2_049, 1))
            assertNull(previewImageSample(1_900, 1_900))
            assertEquals(4, previewImageSample(1_536, 768))
        }

    @Test
    fun slowTransportIsCancelledAndCannotPublishAPreview() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val client =
                LinkPreviewClient(
                    PreviewTransport { _, _, _ ->
                        started.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            stopped.complete(Unit)
                        }
                    },
                    decodeImage = { error("No image should load") },
                    budgetMs = 200,
                )
            assertEquals(LinkPreviewResult.Unavailable, client.fetch(link("/slow").url))
            assertTrue(started.isCompleted)
            assertTrue(stopped.isCompleted)
        }

    @Test
    fun sourceOptInAloneDoesNotSendAnythingAndRevocationCancelsOneConfirmedRequest() =
        runBlocking {
            val source = JournalSource.LINK_PREVIEWS
            val access =
                object : SourceConsentStore {
                    override suspend fun enabled(): Set<JournalSource> = emptySet()

                    override suspend fun write(
                        source: JournalSource,
                        enabled: Boolean,
                    ) = Unit
                }
            val gate = SourceConsentGate.open(access) { SourceAccess.READY }
            gate.setForeground(true)
            val requested = CompletableDeferred<Unit>()
            val canceled = CompletableDeferred<Unit>()
            val service =
                LinkPreviewSession(
                    gate,
                    LinkPreviewClient(
                        PreviewTransport { _, _, _ ->
                            requested.complete(Unit)
                            try {
                                awaitCancellation()
                            } finally {
                                canceled.complete(Unit)
                            }
                        },
                        decodeImage = { null },
                    ),
                )
            val target = link("/article")
            assertFalse(service.fetch(target) { error("Disabled source published a result") })
            assertFalse(requested.isCompleted)
            assertTrue(gate.setEnabled(source, true))
            assertFalse(requested.isCompleted)
            val ownerConfirmed = async { service.fetch(target) { error("Revoked request published a result") } }
            requested.await()
            assertTrue(gate.setEnabled(source, false))
            assertFalse(ownerConfirmed.await())
            assertTrue(canceled.isCompleted)
            assertFalse(service.fetch(target) { error("Revoked source published a result") })
            assertEquals("https://example.com/article", target.url.toString())
            gate.close()
        }

    private fun link(path: String) = journalLinks("https://example.com" + path).single()

    private fun fake(
        seen: MutableList<String>,
        response: (HttpUrl) -> PreviewResponse,
    ) = LinkPreviewClient(
        PreviewTransport { url, _, _ ->
            seen += url.toString()
            response(url)
        },
        decodeImage = { error("Unexpected image decode") },
    )

    private fun html(text: String) = PreviewResponse(200, mime = "text/html", bytes = text.encodeToByteArray())
}
