package com.kladde.app.social

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileNotFoundException

@RunWith(AndroidJUnit4::class)
class SharedPhotoProviderTest {
    @Test
    fun photoChooserGrantsReadOnlyStreamWithoutTextOrMetadataExtras() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val uri = SharedPhotoProvider.uriFor(context, "11111111-1111-1111-1111-111111111111")
        val chooser = entryPhotoChooser(uri, "image/jpeg")
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertTrue(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val inner = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, inner.action)
        assertEquals("image/jpeg", inner.type)
        assertEquals(uri, inner.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(uri, inner.clipData?.getItemAt(0)?.uri)
        assertTrue(inner.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertFalse(inner.hasExtra(Intent.EXTRA_TEXT))
        assertFalse(inner.hasExtra(Intent.EXTRA_SUBJECT))
    }

    @Test
    fun providerServesOnlyActiveTokenReadOnlyAndDeniesOtherPathsOrWrites() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val resolver = context.contentResolver
        val payload = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 1, 2, 3)
        val uri = checkNotNull(SharedPhotoProvider.stage(context, payload, "image/jpeg"))
        try {
            assertEquals("image/jpeg", resolver.getType(uri))
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("photo.jpg", cursor.getString(0))
                assertEquals(payload.size.toLong(), cursor.getLong(1))
            }
            val streamed = resolver.openInputStream(uri)!!.use { it.readBytes() }
            assertArrayEquals(payload, streamed)

            val wrong = SharedPhotoProvider.uriFor(context, "22222222-2222-2222-2222-222222222222")
            assertNull(resolver.getType(wrong))
            assertNull(resolver.query(wrong, null, null, null, null))
            assertThrows<FileNotFoundException> { resolver.openInputStream(wrong) }
            assertThrows<FileNotFoundException> { resolver.openFileDescriptor(uri, "w") }
            assertThrows<UnsupportedOperationException> { resolver.insert(uri, android.content.ContentValues()) }
            assertThrows<UnsupportedOperationException> { resolver.update(uri, android.content.ContentValues(), null, null) }
            assertThrows<UnsupportedOperationException> { resolver.delete(uri, null, null) }
        } finally {
            SharedPhotoProvider.revoke(context, uri)
        }
        assertNull(resolver.getType(uri))
        assertThrows<FileNotFoundException> { resolver.openInputStream(uri) }
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected ${T::class.java.simpleName}")
        } catch (error: Throwable) {
            if (error !is T) throw error
        }
    }
}
