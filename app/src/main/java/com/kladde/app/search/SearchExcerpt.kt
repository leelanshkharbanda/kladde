package com.kladde.app.search

internal sealed interface SearchExcerptSource {
    data object Body : SearchExcerptSource

    data class Person(
        val personId: String,
    ) : SearchExcerptSource

    data class Tag(
        val tagId: String,
    ) : SearchExcerptSource

    data class Recording(
        val mediaId: String,
    ) : SearchExcerptSource
}

internal data class SearchHighlight(
    val start: Int,
    val endExclusive: Int,
)

internal data class SearchExcerpt(
    val source: SearchExcerptSource,
    val text: String,
    val highlights: List<SearchHighlight>,
    val leadingOmitted: Boolean,
    val trailingOmitted: Boolean,
)

internal data class SearchSegment(
    val source: SearchExcerptSource,
    val text: String,
    val bytes: Int,
)

internal fun searchExcerpts(
    offsets: String,
    segments: List<SearchSegment>,
): List<SearchExcerpt> {
    val spans =
        offsets
            .splitToSequence(' ')
            .filter(String::isNotEmpty)
            .chunked(4)
            .mapNotNull { fields ->
                val start = fields.getOrNull(2)?.toIntOrNull() ?: return@mapNotNull null
                val length = fields.getOrNull(3)?.toIntOrNull() ?: return@mapNotNull null
                if (start < 0 || length <= 0 || start > Int.MAX_VALUE - length) return@mapNotNull null
                SearchHighlight(start, start + length)
            }.distinct()
            .sortedBy(SearchHighlight::start)
            .iterator()
    var next = if (spans.hasNext()) spans.next() else null
    var start = 0
    return segments.mapNotNull { segment ->
        val end = start + segment.bytes
        val local = mutableListOf<SearchHighlight>()
        while (true) {
            val span = next ?: break
            if (span.start >= end) break
            if (span.start >= start && span.endExclusive <= end) {
                local += SearchHighlight(span.start - start, span.endExclusive - start)
            }
            next = if (spans.hasNext()) spans.next() else null
        }
        start = end + 1
        if (local.isEmpty()) null else segment.excerpt(local)
    }
}

private fun SearchSegment.excerpt(bytes: List<SearchHighlight>): SearchExcerpt? {
    val positions = (bytes.map(SearchHighlight::start) + bytes.map(SearchHighlight::endExclusive)).distinct().sorted()
    val utf16 = mutableMapOf<Int, Int>()
    var byte = 0
    var index = 0
    for (position in positions) {
        while (byte < position && index < text.length) {
            val code = text.codePointAt(index)
            byte +=
                when {
                    code <= 0x7F -> 1
                    code <= 0x7FF -> 2
                    code <= 0xFFFF -> 3
                    else -> 4
                }
            index += Character.charCount(code)
        }
        if (byte == position) utf16[position] = index
    }
    val matches =
        bytes.mapNotNull { span ->
            val start = utf16[span.start] ?: return@mapNotNull null
            val end = utf16[span.endExclusive] ?: return@mapNotNull null
            SearchHighlight(start, end)
        }
    val first = matches.firstOrNull() ?: return null
    val start = text.safeBoundary((first.start - 48).coerceAtLeast(0))
    val end = text.safeBoundary((first.start + 112).coerceAtMost(text.length))
    val highlights =
        matches.filter { it.start < end && it.endExclusive > start }.map {
            SearchHighlight(it.start.coerceAtLeast(start) - start, it.endExclusive.coerceAtMost(end) - start)
        }
    return SearchExcerpt(source, text.substring(start, end), highlights, start > 0, end < text.length)
}

private fun String.safeBoundary(index: Int): Int =
    if (index > 0 && index < length && this[index].isLowSurrogate() && this[index - 1].isHighSurrogate()) {
        index - 1
    } else {
        index
    }
