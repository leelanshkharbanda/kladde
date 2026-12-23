package com.kladde.app.social

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EntryTextChooserTest {
    @Test
    fun constructsOnlyAnUntargetedTextChooserWithoutDispatch() {
        val literal = "Synthetic @Mira\nhttps://example.com"
        val chooser = entryTextChooser(literal)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertNull(chooser.component)
        assertNull(chooser.getPackage())
        assertNull(chooser.data)
        assertNull(chooser.clipData)
        val grants =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        assertEquals(0, chooser.flags and grants)

        val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals(literal, send.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(setOf(Intent.EXTRA_TEXT), send.extras?.keySet())
        assertNull(send.component)
        assertNull(send.getPackage())
        assertNull(send.selector)
        assertNull(send.data)
        assertNull(send.clipData)
        assertEquals(0, send.flags)
    }
}
