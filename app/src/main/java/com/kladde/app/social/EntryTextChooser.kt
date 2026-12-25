package com.kladde.app.social

import android.content.Intent

internal fun entryTextChooser(text: String): Intent =
    Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text),
        null,
    )
