package com.kladde.app.links

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI

internal data class JournalLink(
    val start: Int,
    val end: Int,
    val url: HttpUrl,
) {
    val host get() = url.host
}

private val webToken = Regex("""(?i)(?<![\p{L}\p{N}_@])https?://[^\s<>"'\p{C}]+""")
private val hostname = Regex("""(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?""")
private val siteLocal = setOf("local", "localhost", "internal", "home", "lan", "onion")
private val sensitivePath = setOf("auth", "oauth", "login", "logout", "reset", "invite", "token", "sign-in", "signin")
internal const val MAX_PREVIEW_LINKS = 6
private const val MAX_URL_LENGTH = 2_048

internal fun journalLinks(body: String): List<JournalLink> =
    webToken
        .findAll(body)
        .mapNotNull { hit ->
            val raw = hit.value.trimEnd('.', ',', ';', '!', ':', '?')
            var openParen = 0
            var closeParen = 0
            var openBracket = 0
            var closeBracket = 0
            var openBrace = 0
            var closeBrace = 0
            for (i in 0 until raw.length) {
                when (raw[i]) {
                    '(' -> openParen++
                    ')' -> closeParen++
                    '[' -> openBracket++
                    ']' -> closeBracket++
                    '{' -> openBrace++
                    '}' -> closeBrace++
                }
            }
            var end = raw.length
            while (end > 0 && raw[end - 1] == ')' && closeParen > openParen) {
                end--
                closeParen--
            }
            while (end > 0 && raw[end - 1] == ']' && closeBracket > openBracket) {
                end--
                closeBracket--
            }
            while (end > 0 && raw[end - 1] == '}' && closeBrace > openBrace) {
                end--
                closeBrace--
            }
            val text = if (end == raw.length) raw else raw.substring(0, end)
            val parsed = linkDestination(text) ?: return@mapNotNull null
            JournalLink(hit.range.first, hit.range.first + text.length, parsed)
        }.take(48)
        .toList()

internal fun linkDestination(raw: String): HttpUrl? {
    if (raw.length !in 1..MAX_URL_LENGTH || raw.any { it.isISOControl() || it == '\\' }) return null
    val address =
        try {
            URI(raw)
        } catch (_: java.net.URISyntaxException) {
            return null
        }
    if (address.isOpaque || address.rawAuthority.isNullOrEmpty() || '@' in address.rawAuthority) return null
    val url = raw.toHttpUrlOrNull() ?: return null
    if (url.encodedUsername.isNotEmpty() || url.encodedPassword.isNotEmpty()) return null
    if (!hostname.matches(url.host) || url.host.substringAfterLast('.') in siteLocal) return null
    return url
}

internal fun previewDestination(url: HttpUrl): HttpUrl? {
    val parsed = linkDestination(url.toString()) ?: return null
    if (!parsed.isHttps || parsed.port != 443 || parsed.encodedQuery != null) return null
    if (parsed.pathSegments.any { it.lowercase() in sensitivePath }) return null
    return parsed.newBuilder().fragment(null).build()
}

internal fun samePreviewSite(
    from: HttpUrl,
    target: HttpUrl,
): Boolean = from.scheme == target.scheme && from.host == target.host && from.port == target.port
