package com.kladde.app.design

import android.icu.text.BreakIterator
import java.util.Locale

internal fun avatarInitial(
    label: String,
    locale: Locale,
): String {
    val trimmed = label.trim()
    if (trimmed.isEmpty()) return "·"
    val first = BreakIterator.getCharacterInstance(locale).apply { setText(trimmed) }.next()
    return if (first > 0) trimmed.substring(0, first).uppercase(locale) else "·"
}
