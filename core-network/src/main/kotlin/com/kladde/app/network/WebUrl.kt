package com.kladde.app.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Immutable web URL value type exposed across `:app` without leaking `okhttp3.HttpUrl`.
 */
class WebUrl internal constructor(
    internal val delegate: HttpUrl,
) {
    val scheme: String get() = delegate.scheme
    val host: String get() = delegate.host
    val port: Int get() = delegate.port
    val isHttps: Boolean get() = delegate.isHttps
    val encodedPath: String get() = delegate.encodedPath
    val query: String? get() = delegate.query
    val encodedQuery: String? get() = delegate.encodedQuery
    val queryParameterNames: Set<String> get() = delegate.queryParameterNames
    val pathSegments: List<String> get() = delegate.pathSegments
    val encodedUsername: String get() = delegate.encodedUsername
    val encodedPassword: String get() = delegate.encodedPassword

    fun queryParameter(name: String): String? = delegate.queryParameter(name)

    fun resolve(link: String): WebUrl? = delegate.resolve(link)?.let(::WebUrl)

    fun withoutFragment(): WebUrl = WebUrl(delegate.newBuilder().fragment(null).build())

    override fun toString(): String = delegate.toString()

    override fun equals(other: Any?): Boolean = other is WebUrl && delegate == other.delegate

    override fun hashCode(): Int = delegate.hashCode()

    companion object {
        fun parse(raw: String): WebUrl? = raw.toHttpUrlOrNull()?.let(::WebUrl)

        fun requireParse(raw: String): WebUrl = requireNotNull(parse(raw)) { "Invalid URL: $raw" }

        fun https(
            host: String,
            pathSegments: List<String>,
            queryParameters: List<Pair<String, String>> = emptyList(),
        ): WebUrl {
            val builder =
                HttpUrl
                    .Builder()
                    .scheme("https")
                    .host(host)
            pathSegments.forEach(builder::addPathSegment)
            queryParameters.forEach { (k, v) -> builder.addQueryParameter(k, v) }
            return WebUrl(builder.build())
        }
    }
}
