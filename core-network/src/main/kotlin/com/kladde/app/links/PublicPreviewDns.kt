package com.kladde.app.links

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException

fun interface AddressLookup {
    fun lookup(hostname: String): List<InetAddress>
}

class PublicPreviewDns(
    private val delegate: AddressLookup = AddressLookup { hostname -> Dns.SYSTEM.lookup(hostname) },
) : AddressLookup {
    override fun lookup(hostname: String): List<InetAddress> {
        val answers = delegate.lookup(hostname)
        if (answers.isEmpty() || answers.any { !isPublicPreviewAddress(it) }) {
            throw UnknownHostException("Preview destination is not public")
        }
        return answers
    }
}

fun isPublicPreviewAddress(value: InetAddress): Boolean {
    if (value.isAnyLocalAddress || value.isLoopbackAddress || value.isLinkLocalAddress ||
        value.isSiteLocalAddress || value.isMulticastAddress
    ) {
        return false
    }
    val b = value.address.map { it.toInt() and 255 }
    val first = b[0]
    val second = b[1]
    val third = b[2]
    if (b.size == 4) {
        return when {
            first == 0 || first == 10 || first == 127 || first >= 224 -> false

            first == 100 && second in 64..127 -> false

            first == 169 && second == 254 -> false

            first == 172 && second in 16..31 -> false

            first == 192 && (
                second == 168 || (second == 0 && third in setOf(0, 2)) ||
                    (second == 88 && third == 99)
            ) -> false

            first == 198 && (second in 18..19 || (second == 51 && third == 100)) -> false

            first == 203 && second == 0 && third == 113 -> false

            else -> true
        }
    }
    return b.size == 16 && (first and 0xe0) == 0x20 &&
        !(first == 0x20 && second == 1 && (third <= 1 || (third == 0x0d && b[3] == 0xb8))) &&
        !(first == 0x20 && second == 2) &&
        !(first == 0x3f && second == 0xff)
}
