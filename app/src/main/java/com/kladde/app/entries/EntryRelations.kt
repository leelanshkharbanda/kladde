package com.kladde.app.entries

import android.icu.text.BreakIterator
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryPlaceEntity
import com.kladde.app.database.EntryTagEntity
import com.kladde.app.database.JournalRules
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.TagEntity
import com.kladde.app.database.TagSpanEntity
import com.kladde.app.tagging.inlineTags
import com.kladde.app.tagging.tagKey
import com.kladde.app.tagging.tagName
import com.kladde.app.tagging.validTagEmoji
import java.util.Locale

internal class EntryRelations(
    private val db: KladdeDatabase,
) {
    private val people = db.peopleDao()
    private val tags = db.tagDao()
    private val places = db.entryPlaceDao()

    suspend fun editPayload(entry: EntryEntity): DraftPayload {
        val id = entry.id
        return DraftPayload(
            moment = EntryMoment(entry.occurredMs, entry.zoneId, entry.offsetSec, entry.localDay, entry.minute),
            body = entry.body,
            mood = entry.mood,
            manualTime = entry.manualTime,
            manualPlace = entry.manualPlace,
            place = places.getByEntryId(id)?.let { DraftPlace(it.latE7, it.lonE7, it.source, it.label, it.accuracyM) },
            selection = TextSelection(entry.body.length, entry.body.length),
            mentions =
                people.getMentionsForEntry(id).map {
                    DraftMention(DraftIdentity.Existing(it.personId), TextSpan(it.startU16, it.endU16))
                },
            tags = readTags(id),
        ).forCurrentInlineRules()
    }

    suspend fun readTags(entryId: String): List<DraftTag> {
        val spans = tags.getTagSpans(entryId).groupBy(TagSpanEntity::tagId)
        return tags.getEntryTags(entryId).map { tag ->
            DraftTag(
                DraftIdentity.Existing(tag.tagId),
                tag.picked == 1,
                spans[tag.tagId].orEmpty().map { TextSpan(it.startU16, it.endU16) },
            )
        }
    }

    suspend fun replace(
        entry: EntryEntity,
        payload: DraftPayload,
        now: Long,
        previous: EntryEntity?,
    ) {
        val id = entry.id
        val memberships = if (previous?.body == entry.body) keepHistoricalTagSpans(id, payload) else payload.tags
        places.deleteByEntryId(id)
        payload.place?.let {
            places.upsert(EntryPlaceEntity(id, it.latE7, it.lonE7, it.label, it.source, it.accuracyM))
        }
        people.clearMentions(id)
        people.insertMentions(
            payload.mentions.mapNotNull { mention ->
                personId(mention.identity, now)?.let {
                    MentionEntity(id, mention.span.start, mention.span.end, it)
                }
            },
        )

        replaceTags(id, memberships, now)
    }

    private suspend fun keepHistoricalTagSpans(
        id: String,
        payload: DraftPayload,
    ): List<DraftTag> {
        if (payload.tags.none { it.identity is DraftIdentity.Existing }) return payload.tags
        val stored = readTags(id).associateBy(DraftTag::identity)
        val inline = inlineTags(payload.body).toSet()
        val occupied = payload.mentions.map(DraftMention::span) + payload.tags.flatMap(DraftTag::spans)
        val retained =
            payload.tags.map { tag ->
                val saved = stored[tag.identity] ?: return@map tag
                val historical = saved.spans.filterNot(inline::contains)
                val reusable =
                    historical.filterNot { old ->
                        occupied.any { it.start < old.end && old.start < it.end }
                    }
                if (reusable.isEmpty()) return@map tag
                val reconstructionOnly = !saved.picked && saved.spans == historical && tag.spans.isEmpty()
                tag.copy(picked = tag.picked && !reconstructionOnly, spans = tag.spans + reusable)
            }
        if (retained != payload.tags) payload.copy(tags = retained).validateTokenBoundaries()
        return retained
    }

    suspend fun replaceTags(
        entryId: String,
        memberships: List<DraftTag>,
        now: Long,
    ) {
        val resolved =
            memberships
                .groupBy { link ->
                    when (val identity = link.identity) {
                        is DraftIdentity.Existing -> identity
                        is DraftIdentity.Pending -> DraftIdentity.Pending(tagKey(identity.name))
                    }
                }.mapNotNull { (identity, variants) ->
                    val id =
                        when (identity) {
                            is DraftIdentity.Existing -> {
                                tags.getTagById(identity.id)?.id
                            }

                            is DraftIdentity.Pending -> {
                                findOrCreateTag(
                                    identity.name,
                                    variants.firstOrNull(DraftTag::picked) ?: variants.first(),
                                    now,
                                )
                            }
                        }
                    id?.let { it to variants }
                }.groupBy({ it.first }, { it.second })
                .mapValues { (_, duplicates) -> duplicates.flatten() }

        tags.clearEntryTags(entryId)
        tags.insertEntryTags(
            resolved.entries.mapIndexed { position, (tagId, variants) ->
                EntryTagEntity(entryId, tagId, position, if (variants.any { it.picked }) 1 else 0)
            },
        )
        tags.insertTagSpans(
            resolved.flatMap { (tagId, variants) ->
                variants.flatMap(DraftTag::spans).distinct().map { TagSpanEntity(entryId, it.start, it.end, tagId) }
            },
        )
    }

    private suspend fun findOrCreateTag(
        key: String,
        chosen: DraftTag,
        now: Long,
    ): String =
        tags.getTagByKey(key)?.id ?: JournalRules.newId().also { id ->
            val identity = chosen.identity as DraftIdentity.Pending
            val name = checkNotNull(tagName(identity.name))
            tags.insertTag(TagEntity(id, name, key, chosen.emoji, createdMs = now, updatedMs = now))
        }

    private suspend fun personId(
        identity: DraftIdentity,
        now: Long,
    ): String? =
        when (identity) {
            is DraftIdentity.Existing -> {
                people.getPersonById(identity.id)?.id
            }

            is DraftIdentity.Pending -> {
                val key = JournalRules.normalizeHandleKey(identity.name)
                people.getPersonByHandleKey(key)?.id ?: JournalRules.newId().also { id ->
                    val handle =
                        identity.name
                            .trim()
                            .removePrefix("@")
                            .trim()
                    people.insertPerson(PersonEntity(id, handle, key, createdMs = now, updatedMs = now))
                }
            }
        }
}

private fun DraftPayload.forCurrentInlineRules(): DraftPayload {
    if (tags.none { it.spans.isNotEmpty() }) return this
    val inline = inlineTags(body).toSet()
    val memberships =
        tags.map { tag ->
            val current = tag.spans.filter(inline::contains)
            if (current == tag.spans) tag else tag.copy(picked = tag.picked || current.isEmpty(), spans = current)
        }
    if (memberships == tags) return this
    validateTokenBoundaries()
    return copy(tags = memberships)
}

internal fun DraftPayload.validateSpans() {
    val inline by lazy { inlineTags(body).toSet() }
    for (tag in tags) {
        require(tag.picked || tag.spans.isNotEmpty()) { "A tag requires a selection or a span" }
        val identity = tag.identity
        val key = (identity as? DraftIdentity.Pending)?.let { tagKey(it.name) }
        require(tag.emoji == null || (key != null && tag.picked && validTagEmoji(tag.emoji))) { "Invalid tag emoji" }
        for (span in tag.spans) {
            require(span in inline) { "Invalid hashtag token" }
            require(key == null || key == tagKey(body.substring(span.start + 1, span.end))) {
                "Pending tag does not match its token"
            }
        }
    }
    validateTokenBoundaries()
}

private fun DraftPayload.validateTokenBoundaries() {
    val spans = mentions.map { it.span to '@' } + tags.flatMap { tag -> tag.spans.map { it to '#' } }
    if (spans.isEmpty()) return
    val graphemes = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(body) }
    var previousEnd = 0
    for ((span, prefix) in spans.sortedBy { it.first.start }) {
        JournalRules.validateSpan(body, span.start, span.end)
        require(
            span.start >= previousEnd && body[span.start] == prefix &&
                graphemes.isBoundary(span.start) && graphemes.isBoundary(span.end),
        ) { "Invalid token boundaries" }
        previousEnd = span.end
    }
}
