package com.kladde.app.privacy

import java.io.InputStream
import java.security.MessageDigest
import java.util.HexFormat

internal object K47RestoreOracle {
    const val TODAY = "2026-10-21"
    const val YESTERDAY = "2026-10-20"
    const val LAST_YEAR = "2025-10-21"
    const val ZONE = "Asia/Kolkata"
    const val OFFSET = 19_800
    const val DRAFT = "Synthetic unpublished K47 draft"
    const val NOTE = "Synthetic K47 private note marker"
    const val TRANSCRIPT = "station"

    fun id(slot: Int): String = "47000000-0000-4000-8000-${slot.toString().padStart(12, '0')}"

    val a = id(1)
    val b = id(2)
    val c = id(3)
    val d = id(4)
    val e = id(5)
    val ana = id(11)
    val ann2 = id(12)
    val tea = id(21)
    val walk = id(22)
    val note = id(31)
    val reminder = id(41)

    enum class Asset(
        val mime: String,
        private val hex: String,
        val sha256: String,
    ) {
        A_PHOTO(
            "image/png",
            "89504e470d0a1a0a0000000d4948445200000001000000010802000000907753de0000000c49444154789c63b8e416050003600173abb7c9b50000000049454e44ae426082",
            "eed08cacb3edd9664810728016144e2d66e1f36b571474521277068d136b3a61",
        ),
        C_AUDIO(
            "audio/wav",
            "524946462600000057415645666d74201000000001000100401f0000803e00000200100064617461020000000000",
            "4aebda3a657a0d8f532d11ceacb1679081d7bdf7d7d301a53f1096af3580be91",
        ),
        D_PHOTO(
            "image/png",
            "89504e470d0a1a0a0000000d4948445200000001000000010802000000907753de0000000c49444154789c6308d812020002b001593675c0320000000049454e44ae426082",
            "de92ed795ff664749a4726e5bd385ec4944d3e5119a5da6335c167ad29ec164b",
        ),
        F_PHOTO(
            "image/png",
            "89504e470d0a1a0a0000000d4948445200000001000000010802000000907753de0000000c49444154789c631049790d0001f3016482a1ee980000000049454e44ae426082",
            "78216d00fad502c3e2a920d716c6e0e0a41473c3a9882dc34e6d062ec8d5d70b",
        ),
        ;

        fun bytes(): ByteArray = HexFormat.of().parseHex(hex)
    }

    data class SourceIds(
        val draft: String,
        val media: Map<Asset, String>,
    ) {
        init {
            require(media.keys == Asset.entries.toSet() && (media.values + draft).distinct().size == 5)
        }

        fun asset(asset: Asset): String = media.getValue(asset)
    }

    data class Entry(
        val id: String,
        val body: String,
        val day: String,
        val minute: Int,
        val mood: Int?,
        val parent: String?,
        val bookmarked: Boolean,
        val zone: String = ZONE,
        val offset: Int = OFFSET,
    )

    data class Draft(
        val id: String,
        val body: String,
    )

    data class Person(
        val id: String,
        val handle: String,
        val name: String?,
    )

    data class Note(
        val id: String,
        val person: String,
        val category: String?,
        val body: String,
    )

    data class Span(
        val entry: String,
        val target: String,
        val start: Int,
        val end: Int,
    )

    data class TagLink(
        val entry: String,
        val tag: String,
        val position: Int,
        val picked: Int,
    )

    data class MediaLink(
        val owner: String,
        val media: String,
        val position: Int,
        val draft: Boolean,
    )

    data class Media(
        val id: String,
        val mime: String,
        val sha256: String,
    )

    data class Transcript(
        val media: String,
        val state: String,
        val text: String?,
    )

    data class Reminder(
        val id: String,
        val minute: Int,
        val weekdays: Int,
        val enabled: Int,
    )

    data class Snapshot(
        val entries: List<Entry>,
        val drafts: List<Draft>,
        val people: List<Person>,
        val notes: List<Note>,
        val tags: List<Pair<String, String>>,
        val mentions: List<Span>,
        val tagSpans: List<Span>,
        val tagLinks: List<TagLink>,
        val mediaLinks: List<MediaLink>,
        val media: List<Media>,
        val transcripts: List<Transcript>,
        val reminders: List<Reminder>,
        val enabledSources: Set<String>,
        val inlinePreferencePresent: Boolean,
    )

    val entries =
        listOf(
            Entry(a, "☕😀 @ana #tea", TODAY, 480, 2, null, false),
            Entry(b, "Reply to @ana and @ana.", TODAY, 719, 3, a, true),
            Entry(c, "Voice note @ann2", TODAY, 720, 5, null, false),
            Entry(d, "Photo without a mood", YESTERDAY, 1439, null, null, false),
            Entry(e, "Last year's text memory", LAST_YEAR, 1080, null, null, false),
        )
    val people = listOf(Person(ana, "ana", "Anna"), Person(ann2, "ann2", "Anna"))
    val notes = listOf(Note(note, ana, null, NOTE))
    val tags = listOf(tea to "Tea", walk to "Walk")
    val mentions = listOf(Span(a, ana, 4, 8), Span(b, ana, 9, 13), Span(b, ana, 18, 22), Span(c, ann2, 11, 16))
    val tagSpans = listOf(Span(a, tea, 9, 13))
    val tagLinks = listOf(TagLink(a, tea, 0, 0), TagLink(b, walk, 0, 1), TagLink(c, tea, 0, 1))

    fun assertReopened(
        ids: SourceIds,
        actual: Snapshot,
    ) {
        exact("published posts", entries, actual.entries)
        exact("unpublished drafts", listOf(Draft(ids.draft, DRAFT)), actual.drafts)
        exact("people", people, actual.people)
        exact("private notes", notes, actual.notes)
        exact("tags", tags, actual.tags)
        exact("mention spans", mentions, actual.mentions)
        exact("inline tag spans", tagSpans, actual.tagSpans)
        exact("ordered tag links", tagLinks, actual.tagLinks)
        val links =
            listOf(
                MediaLink(a, ids.asset(Asset.A_PHOTO), 0, false),
                MediaLink(c, ids.asset(Asset.C_AUDIO), 0, false),
                MediaLink(d, ids.asset(Asset.D_PHOTO), 0, false),
                MediaLink(ids.draft, ids.asset(Asset.F_PHOTO), 0, true),
            )
        exact("media ownership and order", links, actual.mediaLinks)
        exact("reopened media bytes", Asset.entries.map { Media(ids.asset(it), it.mime, it.sha256) }, actual.media)
        exact("transcripts", listOf(Transcript(ids.asset(Asset.C_AUDIO), "complete", TRANSCRIPT)), actual.transcripts)
        exact("disabled portable reminders", listOf(Reminder(reminder, 540, 0x7f, 0)), actual.reminders)
        check(actual.enabledSources.isEmpty()) { "An optional source is enabled after restore" }
        check(!actual.inlinePreferencePresent) { "Inline capture preference was restored" }
    }

    fun requireDistinctReopens(
        firstGeneration: String,
        secondGeneration: String,
    ) {
        check(firstGeneration.isNotBlank() && secondGeneration.isNotBlank() && firstGeneration != secondGeneration) {
            "Two distinct selected generations are required"
        }
    }

    fun sha256(input: InputStream): String =
        input.use {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(1024)
            var bytes = 0
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                check(read > 0 && bytes + read <= 8192) { "Unexpected synthetic attachment size" }
                digest.update(buffer, 0, read)
                bytes += read
            }
            HexFormat.of().formatHex(digest.digest())
        }

    private fun <T> exact(
        label: String,
        expected: List<T>,
        actual: List<T>,
    ) {
        check(actual.size == expected.size && actual.toSet() == expected.toSet()) { "Unexpected K47 $label" }
    }
}
