package com.kladde.app.social

import com.kladde.app.database.EntryEntity

class ReplyThread internal constructor(
    val selected: EntryEntity,
    val root: EntryEntity,
    val replies: List<EntryEntity>,
) {
    val quote: EntryEntity? get() = root.takeIf { selected.id != it.id }
}
