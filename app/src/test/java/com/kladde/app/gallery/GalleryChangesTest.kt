package com.kladde.app.gallery

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.Closeable

@OptIn(ExperimentalCoroutinesApi::class)
class GalleryChangesTest {
    @Test fun pendingNotificationsBecomeOneRefreshAndUnregisterOnExit() =
        runTest {
            var registered: (() -> Unit)? = null
            var closures = 0
            var refreshes = 0
            val releaseInitial = CompletableDeferred<Unit>()
            val changes =
                observeGalleryChanges { changed ->
                    registered = changed
                    Closeable {
                        registered = null
                        closures++
                    }
                }
            val observer =
                backgroundScope.launch {
                    changes.collect {
                        refreshes++
                        if (refreshes == 1) releaseInitial.await()
                    }
                }
            runCurrent()
            assertEquals(1, refreshes)
            val change = checkNotNull(registered)
            repeat(8) { change() }
            releaseInitial.complete(Unit)
            runCurrent()
            assertEquals(2, refreshes)

            change()
            runCurrent()
            assertEquals(3, refreshes)
            observer.cancel()
            runCurrent()
            assertNull(registered)
            assertEquals(1, closures)
            change()
            runCurrent()
            assertEquals(3, refreshes)
        }
}
