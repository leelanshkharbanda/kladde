package com.kladde.app.composer

import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.TextSelection
import com.kladde.app.entries.TextSpan
import com.kladde.app.mentions.AppliedMention
import com.kladde.app.mentions.retainMentions
import com.kladde.app.tagging.reconcileInlineTags

internal fun DraftPayload.withMentionApplied(applied: AppliedMention): DraftPayload {
    val mapped = withMappedText(applied.body, applied.selection, applied.map)
    return mapped.copy(mentions = (mapped.mentions + applied.mention).sortedBy { it.span.start })
}

internal fun DraftPayload.withMappedText(
    text: String,
    selection: TextSelection,
    map: (TextSpan) -> TextSpan?,
): DraftPayload =
    copy(
        body = text,
        selection = selection,
        mentions = retainMentions(text, mentions, map),
        tags = reconcileInlineTags(body, text, tags, map),
    )
