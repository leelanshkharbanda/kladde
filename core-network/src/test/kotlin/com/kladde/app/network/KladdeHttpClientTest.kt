package com.kladde.app.network

import com.kladde.app.consent.JournalSource
import com.kladde.app.links.PublicPreviewDns
import com.kladde.app.links.isPublicPreviewAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class KladdeHttpClientTest {
    @Test
    fun rejectsSwitchedMapProviderHostAndCleartextUrls(): Unit =
        runBlocking {
            val client = KladdeHttpClient()
            assertNull(client.validatePolicy(JournalSource.MAPS, WebUrl.requireParse("https://tile.openstreetmap.org/1/0/0.png")))

            val legacyHost = WebUrl.requireParse("https://tiles.openfreemap.org/tiles/1/0/0.png")
            assertNotNull(client.validatePolicy(JournalSource.MAPS, legacyHost))
            val rejected =
                client.get(
                    GuardedGetRequest(source = JournalSource.MAPS, url = legacyHost, maxBytes = 1024),
                )
            assertEquals(HttpTransportErrorKind.POLICY_REJECTED, rejected.error)

            val cleartext = WebUrl.requireParse("http://tile.openstreetmap.org/1/0/0.png")
            assertNotNull(client.validatePolicy(JournalSource.MAPS, cleartext))
        }

    @Test
    fun rejectsNonPublicDnsAnswers() {
        val publicIp = InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))
        val loopback = InetAddress.getLoopbackAddress()
        assertTrue(isPublicPreviewAddress(publicIp))
        assertFalse(isPublicPreviewAddress(loopback))
        val dns = PublicPreviewDns { listOf(publicIp, loopback) }
        assertThrows(UnknownHostException::class.java) { dns.lookup("example.com") }
    }
}
