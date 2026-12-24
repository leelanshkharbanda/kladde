package com.kladde.app.maps

import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DayMapPreviewTest {
    @Test
    fun hiddenPreviewDoesNotReadAndReturningToReadyDisplaysCurrentPoints() =
        runTest {
            val status = MutableStateFlow(SourceStatus(false, SourceAccess.DISABLED, 0))
            val pins =
                MutableStateFlow(
                    listOf(
                        MapPoint("entry:a", 100, 200, "Park", "2026-05-11"),
                        MapPoint("photo:a", 100, 200, "Park", "2026-05-11", MapPointKind.PHOTO),
                    ),
                )
            var subscriptions = 0
            var reads = 0
            var cancellations = 0
            val displayed = mutableListOf<List<MapPoint>>()
            val preview =
                observeDayMapPreview(status) {
                    flow {
                        subscriptions++
                        try {
                            pins.collect {
                                reads++
                                emit(it)
                            }
                        } finally {
                            cancellations++
                        }
                    }
                }

            var collector = backgroundScope.launch { preview.collect { displayed.add(it) } }
            runCurrent()
            assertEquals(0, subscriptions)
            assertEquals(0, reads)
            assertEquals(emptyList<MapPoint>(), displayed.last())

            status.value = SourceStatus(true, SourceAccess.READY, 1)
            runCurrent()
            assertEquals(listOf("entry:a", "photo:a"), displayed.last().map { it.id })
            assertEquals(pins.value, displayed.last())
            assertEquals(1, subscriptions)
            assertEquals(1, reads)

            status.value = SourceStatus(true, SourceAccess.READY, 2)
            runCurrent()
            assertEquals(1, subscriptions)

            val next = MapPoint("visit:b", 300, 400, "Café", "2026-05-11", MapPointKind.VISIT)
            pins.value = listOf(next)
            runCurrent()
            assertEquals(listOf(next), displayed.last())
            assertEquals(2, reads)

            status.value = SourceStatus(false, SourceAccess.DISABLED, 3)
            runCurrent()
            assertEquals(1, cancellations)
            assertEquals(emptyList<MapPoint>(), displayed.last())

            val updated = next.copy(label = "Bookshop")
            pins.value = listOf(updated)
            runCurrent()
            assertEquals(2, reads)
            assertEquals(emptyList<MapPoint>(), displayed.last())

            collector.cancel()
            collector = backgroundScope.launch { preview.collect { displayed.add(it) } }
            runCurrent()
            assertEquals(1, subscriptions)
            assertEquals(2, reads)
            assertEquals(emptyList<MapPoint>(), displayed.last())

            status.value = SourceStatus(true, SourceAccess.READY, 4)
            runCurrent()
            assertEquals(listOf(updated), displayed.last())
            assertEquals(2, subscriptions)
            assertEquals(3, reads)

            collector.cancel()
            runCurrent()
            assertEquals(2, cancellations)
        }
}
