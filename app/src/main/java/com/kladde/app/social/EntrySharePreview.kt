package com.kladde.app.social

internal sealed interface EntrySharePreview {
    class TextOnly(
        text: String,
    ) : EntrySharePreview {
        @Volatile
        private var content: String? = text

        val text: String get() = content.orEmpty()

        internal fun clear() {
            content = null
        }
    }

    data object Unavailable : EntrySharePreview
}
