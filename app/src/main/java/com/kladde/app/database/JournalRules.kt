package com.kladde.app.database

import android.icu.lang.UCharacter
import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

object JournalRules {
    const val MIN_MOOD = 1
    const val MAX_MOOD = 5
    const val MIN_MINUTE = 0
    const val MAX_MINUTE = 1439
    const val MAX_LAT_E7 = 900_000_000
    const val MAX_LON_E7 = 1_800_000_000
    const val FULL_WEEKDAY_MASK = 0b111_1111

    fun newId(): String = UUID.randomUUID().toString().lowercase(Locale.ROOT)

    fun normalizeKey(
        raw: String,
        stripPrefix: Char? = null,
    ): String {
        val trimmed = raw.trim()
        val stripped =
            if (stripPrefix != null && trimmed.startsWith(stripPrefix)) {
                trimmed.substring(1).trim()
            } else {
                trimmed
            }
        require(stripped.isNotEmpty()) { "Lookup key cannot be empty" }
        var asciiOnly = true
        var needsLower = false
        for (i in 0 until stripped.length) {
            val code = stripped[i].code
            if (code >= 0x80) {
                asciiOnly = false
                break
            }
            if (code in 'A'.code..'Z'.code) needsLower = true
        }
        if (asciiOnly) {
            if (!needsLower) return stripped
            val out = CharArray(stripped.length)
            for (i in 0 until stripped.length) {
                val c = stripped[i]
                out[i] = if (c in 'A'..'Z') (c.code + 32).toChar() else c
            }
            return String(out)
        }
        val normalized =
            UCharacter.foldCase(
                Normalizer.normalize(stripped, Normalizer.Form.NFKC),
                UCharacter.FOLD_CASE_DEFAULT,
            )
        require(normalized.isNotEmpty()) { "Lookup key cannot be empty" }
        return normalized
    }

    fun normalizeHandleKey(handle: String): String = normalizeKey(handle, stripPrefix = '@')

    fun normalizeTagKey(tagName: String): String = normalizeKey(tagName, stripPrefix = '#')

    fun validateMoment(
        localDay: String,
        minute: Int,
        zoneId: String,
        offsetSec: Int,
    ) {
        require(localDay.length == 10) { "Date must use YYYY-MM-DD" }
        try {
            LocalDate.parse(localDay)
        } catch (_: DateTimeException) {
            throw IllegalArgumentException("Date must be a valid ISO calendar day")
        }
        require(minute in MIN_MINUTE..MAX_MINUTE) { "Minute out of range: $minute" }
        require(offsetSec in -18 * 3600..18 * 3600) { "Offset out of range: $offsetSec" }
        val zone =
            try {
                ZoneId.of(zoneId)
            } catch (_: DateTimeException) {
                throw IllegalArgumentException("Time zone must be an IANA region or a fixed offset")
            }
        val fixedOffset = zone.normalized() as? ZoneOffset
        require(fixedOffset == null || fixedOffset.totalSeconds == offsetSec) {
            "Saved offset does not match the fixed time zone"
        }
    }

    fun validateMood(mood: Int?) {
        if (mood != null) {
            require(mood in MIN_MOOD..MAX_MOOD) { "Mood out of range: $mood" }
        }
    }

    fun validateCoordinates(
        latE7: Int,
        lonE7: Int,
        accuracyM: Float?,
    ) {
        require(latE7 in -MAX_LAT_E7..MAX_LAT_E7) { "Latitude out of range: $latE7" }
        require(lonE7 in -MAX_LON_E7..MAX_LON_E7) { "Longitude out of range: $lonE7" }
        if (accuracyM != null) {
            require(accuracyM >= 0f && accuracyM.isFinite()) { "Accuracy must be finite and nonnegative" }
        }
    }

    fun validateReminder(
        minute: Int,
        weekdays: Int,
    ) {
        require(minute in MIN_MINUTE..MAX_MINUTE) { "Reminder minute out of range: $minute" }
        require(weekdays in 1..FULL_WEEKDAY_MASK) { "Reminder requires at least one weekday bit" }
    }

    fun validateSpan(
        body: String,
        startU16: Int,
        endU16: Int,
    ) {
        require(startU16 in 0 until endU16 && endU16 <= body.length) {
            "Span [$startU16, $endU16) out of bounds for length ${body.length}"
        }
        if (startU16 > 0 && Character.isLowSurrogate(body[startU16]) && Character.isHighSurrogate(body[startU16 - 1])) {
            throw IllegalArgumentException("Span start splits UTF-16 surrogate pair at $startU16")
        }
        if (endU16 < body.length && Character.isLowSurrogate(body[endU16]) && Character.isHighSurrogate(body[endU16 - 1])) {
            throw IllegalArgumentException("Span end splits UTF-16 surrogate pair at $endU16")
        }
    }

    fun validateNonOverlappingSpans(
        body: String,
        ranges: List<IntRange>,
    ) {
        val sorted = ranges.sortedBy { it.first }
        var previousEnd = 0
        for (range in sorted) {
            val endExclusive = range.last + 1
            validateSpan(body, range.first, endExclusive)
            require(range.first >= previousEnd) { "Overlapping span detected at ${range.first}" }
            previousEnd = endExclusive
        }
    }

    fun canPublishEntry(
        body: String,
        mood: Int?,
        readyMediaCount: Int,
    ): Boolean {
        validateMood(mood)
        return body.isNotBlank() || mood != null || readyMediaCount > 0
    }

    private val ftsTokenSeparator = Regex("""[^\p{L}\p{N}]+""")

    fun buildSafeFtsQuery(rawQuery: String): String? {
        val tokens =
            rawQuery
                .split(ftsTokenSeparator)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        return tokens.joinToString(" ") { token -> "\"${token.replace("\"", "")}\"*" }
    }

    fun roundHalfUpMean(values: List<Int>): Int? = roundHalfUpMean(values.sumOf(Int::toLong), values.size)

    internal fun roundHalfUpMean(
        sum: Long,
        count: Int,
    ): Int? = if (count == 0) null else ((sum * 2L + count) / (2L * count)).toInt()

    fun moodPeriod(minute: Int): MoodPeriod {
        require(minute in MIN_MINUTE..MAX_MINUTE) { "Minute out of range: $minute" }
        return when {
            minute < 720 -> MoodPeriod.MORNING
            minute < 1080 -> MoodPeriod.MIDDAY
            else -> MoodPeriod.EVENING
        }
    }
}

enum class MoodPeriod {
    MORNING,
    MIDDAY,
    EVENING,
}

enum class PlaceSource(
    val code: String,
) {
    MANUAL("manual"),
    DEVICE("device"),
    PHOTO("photo"),
}

enum class MediaKind(
    val code: String,
) {
    IMAGE("image"),
    AUDIO("audio"),
}

enum class TranscriptState(
    val code: String,
) {
    QUEUED("queued"),
    RUNNING("running"),
    COMPLETE("complete"),
    FAILED("failed"),
    CANCELLED("cancelled"),
}
