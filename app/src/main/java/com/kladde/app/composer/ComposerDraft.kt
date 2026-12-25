package com.kladde.app.composer

import android.icu.text.BreakIterator
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.JournalDraft
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSelection
import com.kladde.app.entries.TextSpan
import com.kladde.app.mentions.AppliedMention
import com.kladde.app.mentions.MentionChoice
import com.kladde.app.mentions.MentionPrompt
import com.kladde.app.mentions.applyMentionChoice
import com.kladde.app.mentions.unchangedTextSpans
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

internal interface ComposerDraftStore {
    val slot: DraftSlot get() = DraftSlot.New

    suspend fun recover(): JournalDraft?

    suspend fun begin(moment: EntryMoment): JournalDraft?

    suspend fun beginFreshEdit(moment: EntryMoment): JournalDraft? = null

    suspend fun write(
        id: DraftId,
        revision: Int,
        payload: DraftPayload,
    ): JournalDraft?

    suspend fun discard(id: DraftId): Boolean

    suspend fun discardPristineEdit(stamp: DraftStamp): Boolean = false

    suspend fun discardUnusedPhotoDraft(id: DraftId): Boolean = false

    suspend fun orderAttachments(
        stamp: DraftStamp,
        orderedIds: List<String>,
    ): JournalDraft?

    suspend fun publish(stamp: DraftStamp): PublishResult

    suspend fun publishEditAsNew(stamp: DraftStamp): PublishResult = PublishResult.DraftClosed
}

internal class VaultComposerDrafts(
    private val entries: EntriesRepository,
    override val slot: DraftSlot = DraftSlot.New,
) : ComposerDraftStore {
    override suspend fun recover() = entries.recover(slot)

    override suspend fun begin(moment: EntryMoment) = entries.begin(slot, moment)

    override suspend fun beginFreshEdit(moment: EntryMoment) = (slot as? DraftSlot.Edit)?.let { entries.beginFreshEdit(it, moment) }

    override suspend fun write(
        id: DraftId,
        revision: Int,
        payload: DraftPayload,
    ) = entries.autosave(id, revision, payload)

    override suspend fun discard(id: DraftId) = entries.discard(id)

    override suspend fun discardPristineEdit(stamp: DraftStamp) =
        (slot as? DraftSlot.Edit)?.let { entries.discardPristineEdit(it, stamp) } ?: false

    override suspend fun discardUnusedPhotoDraft(id: DraftId) = entries.discardUnusedPhotoDraft(id)

    override suspend fun orderAttachments(
        stamp: DraftStamp,
        orderedIds: List<String>,
    ) = entries.orderAttachments(stamp, orderedIds)

    override suspend fun publish(stamp: DraftStamp) = entries.publish(stamp)

    override suspend fun publishEditAsNew(stamp: DraftStamp) = entries.publishEditAsNew(stamp)
}

internal data class ComposerText(
    val body: String,
    val selection: TextSelection,
) {
    companion object {
        fun at(
            body: String,
            anchor: Int,
            focus: Int,
        ) = ComposerText(body, TextSelection(body.validOffset(anchor), body.validOffset(focus)))
    }
}

private fun String.validOffset(index: Int): Int {
    val offset = index.coerceIn(0, length)
    return if (offset in 1 until length && this[offset].isLowSurrogate() && this[offset - 1].isHighSurrogate()) {
        offset - 1
    } else {
        offset
    }
}

internal fun DraftPayload.withText(
    value: ComposerText,
    replaced: TextSpan? = null,
    graphemeBoundaries: (String) -> (Int) -> Boolean = ::icuGraphemeBoundaries,
): DraftPayload {
    if (value.body == body ||
        (mentions.isEmpty() && tags.none { it.spans.isNotEmpty() } && '#' !in value.body)
    ) {
        return copy(body = value.body, selection = value.selection)
    }
    val boundaries by lazy(LazyThreadSafetyMode.NONE) { graphemeBoundaries(value.body) }
    val map = unchangedTextSpans(body, value.body, replaced) { boundaries(it) }
    return withMappedText(value.body, value.selection, map)
}

internal fun DraftPayload.applyMention(
    prompt: MentionPrompt,
    choice: MentionChoice,
    graphemeBoundaries: (String) -> (Int) -> Boolean = ::icuGraphemeBoundaries,
): Pair<DraftPayload, AppliedMention>? {
    val applied =
        applyMentionChoice(
            body = body,
            links = mentions.map { it.span } + tags.flatMap { it.spans },
            prompt = prompt,
            choice = choice,
            graphemeBoundaries = graphemeBoundaries,
        ) ?: return null
    return withMentionApplied(applied) to applied
}

internal fun icuGraphemeBoundaries(text: String): (Int) -> Boolean =
    BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }::isBoundary

internal fun composerMoment(
    day: LocalDate?,
    instant: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
): EntryMoment =
    if (day == null || day == instant.atZone(zone).toLocalDate()) {
        EntryMoment.fromInstant(instant, zone)
    } else {
        EntryMoment.fromInstant(day.atTime(LocalTime.NOON).atZone(zone).toInstant(), zone)
    }
