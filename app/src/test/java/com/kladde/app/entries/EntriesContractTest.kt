package com.kladde.app.entries

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

class EntriesContractTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val moment = EntryMoment.fromInstant(Instant.parse("2026-10-20T18:29:00Z"), ist)

    @Test
    fun autosaveSnapshotMatchesRecoveryAndDetachesCallerLists() {
        val spans = mutableListOf(TextSpan(5, 9))
        val tags = mutableListOf(DraftTag(DraftIdentity.Pending("tea"), false, spans))
        val mentions = mutableListOf(DraftMention(DraftIdentity.Pending("ana"), TextSpan(0, 4)))
        val draft = DraftPayload(moment, "@ana #tea ☕😀", mentions = mentions, tags = tags, manualTime = true)
        val expected = Json.decodeFromString(DraftPayload.serializer(), Json.encodeToString(DraftPayload.serializer(), draft))
        val saved = draft.autosaveSnapshot()
        spans.clear()
        tags.clear()
        mentions.clear()
        assertEquals(expected, saved)
    }

    @Test
    fun emptyOrPlaceOnlyDoesNotPublishButMoodOrReadyAttachmentDoes() {
        assertFalse(DraftPayload(moment, body = " \t\n").hasPublishableContent(0))
        assertFalse(DraftPayload(moment, place = DraftPlace(100, 200, "manual")).hasPublishableContent(0))
        assertFalse(DraftPayload(moment, tags = listOf(DraftTag(DraftIdentity.Pending("tea"), true))).hasPublishableContent(0))
        assertTrue(DraftPayload(moment, mood = 2).hasPublishableContent(0))
        assertTrue(DraftPayload(moment).hasPublishableContent(1))
        assertTrue(DraftPayload(moment, body = "fixture").hasPublishableContent(0))
    }

    @Test
    fun wallTimeRejectsSkippedOrUnresolvedRepeatedTimesAndPreservesChosenOffset() {
        val zone = ZoneId.of("America/New_York")
        val repeated = LocalDate.parse("2026-11-01")
        val halfPast = LocalTime.of(1, 30)
        assertNull(EntryMoment.fromLocal(LocalDate.parse("2026-03-08"), LocalTime.of(2, 30), zone))
        assertNull(EntryMoment.fromLocal(repeated, halfPast, zone))
        val early = checkNotNull(EntryMoment.fromLocal(repeated, halfPast, zone, ZoneOffset.ofHours(-4)))
        val late = checkNotNull(EntryMoment.fromLocal(repeated, halfPast, zone, ZoneOffset.ofHours(-5)))
        assertEquals("2026-11-01", late.localDay)
        assertEquals(90, late.minute)
        assertEquals(-18_000, late.offsetSec)
        assertEquals(3_600_000L, late.occurredMs - early.occurredMs)
        assertThrows(IllegalArgumentException::class.java) { moment.copy(localDay = "2026-10-21") }
        assertThrows(IllegalArgumentException::class.java) { moment.copy(localDay = "2026-02-30") }
        assertThrows(IllegalArgumentException::class.java) { moment.copy(zoneId = "Unknown/Place") }
        assertThrows(IllegalArgumentException::class.java) { moment.copy(zoneId = "UTC") }
    }

    @Test
    fun draftSerializationRetainsDirectionOfUtf16SelectionAndPendingNames() {
        val payload =
            DraftPayload(
                moment,
                body = "☕😀 @ana #tea",
                selection = TextSelection(8, 4),
                mentions = listOf(DraftMention(DraftIdentity.Pending("ana"), TextSpan(4, 8))),
                tags = listOf(DraftTag(DraftIdentity.Pending("tea"), false, listOf(TextSpan(9, 13)))),
            )
        val recovered = Json.decodeFromString(DraftPayload.serializer(), Json.encodeToString(DraftPayload.serializer(), payload))
        assertEquals(payload, recovered)
        assertEquals(TextSelection(8, 4), recovered.selection)
        assertEquals("2026-10-20", recovered.moment.localDay)
        assertEquals(1439, recovered.moment.minute)
        assertThrows(IllegalArgumentException::class.java) { payload.copy(selection = TextSelection(2, 4)) }
    }
}
