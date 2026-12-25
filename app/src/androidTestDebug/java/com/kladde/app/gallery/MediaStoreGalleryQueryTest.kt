package com.kladde.app.gallery

import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore.Images.Media
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.day.DayWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MediaStoreGalleryQueryTest {
    @Test
    fun lookupAndPageUseOnlyTakenMillisAndProviderOwnedIdentity() {
        val day = DayWindow(LocalDate.of(2024, 3, 10), ZoneId.of("America/New_York"))
        val first = galleryQuery(day)
        val id = LibraryPhotoId("abcd-4321", 8)
        val item = galleryQuery(day, id = id)
        val page = galleryQuery(day, after = GalleryOrderKey(day.start.toEpochMilli(), id))
        assertEquals("content://media/external/images/media", first.uri.toString())
        assertEquals("content://media/abcd-4321/images/media/8", item.uri.toString())
        assertEquals(listOf("1710046800000", "1710129600000"), first.args)
        assertTrue(first.selection.contains("datetaken >= ? AND datetaken < ? AND datetaken > 0"))
        assertTrue(first.selection.contains("is_pending = 0 AND is_trashed = 0"))
        assertFalse(page.selection.contains("date_added") || page.selection.contains("date_modified"))
        assertEquals(listOf("1710046800000", "1710046800000", "abcd-4321", "abcd-4321", "8"), page.args.drop(2))
        assertEquals(49, page.count)
        assertEquals(2, item.count)
    }

    @Test
    fun preCancelledCallerDoesNotReachTheProvider() =
        runBlocking<Unit> {
            var invoked = false
            var failure: Throwable? = null
            launch(start = CoroutineStart.UNDISPATCHED) {
                coroutineContext.cancel()
                failure =
                    runCatching {
                        readGalleryQuery {
                            invoked = true
                            emptyList<GalleryRow>()
                        }
                    }.exceptionOrNull()
            }.join()
            assertFalse(invoked)
            assertTrue(failure is CancellationException)
        }

    @Test
    fun androidCancellationRemainsCancellationNotUnavailable() =
        runBlocking<Unit> {
            val canceled = OperationCanceledException("synthetic")
            val failure = runCatching { readGalleryQuery<GalleryRow> { throw canceled } }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertSame(canceled, failure?.cause)
            assertNull(readGalleryQuery<GalleryRow> { throw IllegalStateException("synthetic provider failure") })
        }

    @Test
    fun cancellingTheCallerSignalsAnInFlightProviderWithoutPublishingRows() =
        runBlocking<Unit> {
            val inProvider = CompletableDeferred<CancellationSignal>()
            val released = CountDownLatch(1)
            val worker =
                async {
                    readGalleryQuery<GalleryRow> { signal ->
                        signal.setOnCancelListener { released.countDown() }
                        inProvider.complete(signal)
                        check(released.await(5, TimeUnit.SECONDS))
                        signal.throwIfCanceled()
                        error("A canceled provider read must not yield a gallery row.")
                    }
                }
            val signal = withTimeout(3_000) { inProvider.await() }
            worker.cancelAndJoin()
            assertTrue(signal.isCanceled)
            assertTrue(runCatching { worker.await() }.exceptionOrNull() is CancellationException)
        }

    @Test
    fun cursorReadsOnlyMetadataAndCapsRowsEvenIfProviderIgnoresLimit() {
        MatrixCursor(arrayOf(Media._ID, Media.GENERATION_MODIFIED, Media.DATE_TAKEN, Media.VOLUME_NAME)).use {
            it.addRow(arrayOf<Any?>(2L, 9L, 1_710_047_000_000L, "external_primary"))
            it.addRow(arrayOf<Any?>(2L, null, 1_710_047_000_001L, "abcd-4321"))
            var cancellationChecks = 0
            val rows = it.readGalleryRows(limit = 1) { cancellationChecks++ }
            assertEquals(listOf(GalleryRow("external_primary", 2, 1_710_047_000_000L, 9)), rows)
            assertEquals(2, cancellationChecks)
        }
    }
}
