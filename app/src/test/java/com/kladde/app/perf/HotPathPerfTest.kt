package com.kladde.app.perf

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.kladde.app.database.JournalRules
import com.kladde.app.export.ExportProjectionSql
import com.kladde.app.links.journalLinks
import com.kladde.app.maps.LocalMapClusterer
import com.kladde.app.maps.MapPoint
import com.kladde.app.maps.MapPointKind
import com.kladde.app.maps.MapProjection
import com.kladde.app.media.MediaReadWriteLock
import com.kladde.app.media.VaultBitmapCache
import com.kladde.app.mentions.MentionPerson
import com.kladde.app.mentions.findNameMentionPrompts
import com.kladde.app.search.REBUILD_ALL_SEARCH_FTS
import com.kladde.app.search.SEARCH_SOURCES
import com.kladde.app.search.SearchFilters
import com.kladde.app.search.SearchRequest
import com.kladde.app.search.statement
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HotPathPerfTest {
    private class FakeBitmap(
        override val width: Int,
        override val height: Int,
    ) : ImageBitmap {
        override val colorSpace: ColorSpace = ColorSpaces.Srgb
        override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888
        override val hasAlpha: Boolean = true

        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int,
        ) = Unit

        override fun prepareToDraw() = Unit
    }

    @Test
    fun vaultBitmapCacheEvictsLruAndClearsOnLock() {
        val cache = VaultBitmapCache(maxBytes = 2 * 10 * 10 * 4)
        val first = FakeBitmap(10, 10)
        val second = FakeBitmap(10, 10)
        val third = FakeBitmap(10, 10)

        cache.put("a", first)
        cache.put("b", second)
        assertEquals(2, cache.count())
        assertEquals(800, cache.sizeBytes())

        assertNotNull(cache.get("a"))
        cache.put("c", third)

        assertNotNull(cache.get("a"))
        assertNull(cache.get("b"))
        assertNotNull(cache.get("c"))
        assertEquals(800, cache.sizeBytes())

        cache.close()
        assertEquals(0, cache.count())
        assertEquals(0, cache.sizeBytes())
        assertNull(cache.get("a"))
        assertNull(cache.get("c"))
        cache.put("after-lock", first)
        assertEquals(0, cache.count())
        assertNull(cache.get("after-lock"))
    }

    @Test
    fun vaultBitmapCacheSkipsOversizedEntry() {
        val cache = VaultBitmapCache(maxBytes = 100)
        cache.put("huge", FakeBitmap(10, 10))
        assertEquals(0, cache.count())
        assertEquals(0, cache.sizeBytes())
    }

    @Test
    fun exportMediaBatchSqlMatchesBoundedPageSize() {
        val sql = ExportProjectionSql.media(3)
        assertTrue(sql.contains("WHERE link.entry_id IN (?,?,?)"))
        assertTrue(sql.contains("ORDER BY link.entry_id,link.position,m.id"))
        assertTrue(sql.contains("m.purpose='attachment'"))
    }

    @Test
    fun searchFiltersUseIndexedInSubqueriesAndCrossJoinSources() {
        val stmt =
            SearchRequest(
                filters =
                    SearchFilters(
                        personIds = setOf("p1"),
                        tagIds = setOf("t1"),
                        bookmarkedOnly = true,
                    ),
            ).statement()
        assertTrue(stmt.sql.contains("e.id IN (SELECT m.entry_id FROM mention AS m WHERE m.person_id IN (?))"))
        assertTrue(stmt.sql.contains("e.id IN (SELECT t.entry_id FROM entry_tag AS t WHERE t.tag_id IN (?))"))
        assertTrue(stmt.sql.contains("e.id IN (SELECT b.id FROM entry AS b WHERE b.bookmarked_ms IS NOT NULL)"))
        assertTrue(SEARCH_SOURCES.contains("FROM target CROSS JOIN mention"))
        assertTrue(SEARCH_SOURCES.contains("FROM target CROSS JOIN entry_tag"))
        assertTrue(SEARCH_SOURCES.contains("FROM target CROSS JOIN entry_media"))
        assertTrue(REBUILD_ALL_SEARCH_FTS.contains("INSERT OR REPLACE INTO entry_fts"))
    }

    @Test
    fun journalLinksLinearBracketTrimmingHandlesPathologicalTrailingParens() {
        val balanced = journalLinks("See (https://example.com/wiki/Foo_(bar)) and [https://example.com/a]")
        assertEquals(2, balanced.size)
        assertEquals("https://example.com/wiki/Foo_(bar)", balanced[0].url.toString())
        assertEquals("https://example.com/a", balanced[1].url.toString())

        val evil = "https://example.com/path" + ")".repeat(1500)
        val startNs = System.nanoTime()
        val parsed = journalLinks(evil)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        assertEquals(1, parsed.size)
        assertEquals("https://example.com/path", parsed[0].url.toString())
        assertTrue("Expected linear bracket trimming (<50ms), took ${elapsedMs}ms", elapsedMs < 50.0)
    }

    @Test
    fun normalizeKeyAsciiFastPathAndNameMentionFirstWordIndex() {
        assertEquals("ana_123", JournalRules.normalizeHandleKey("  @Ana_123 "))
        assertEquals("morning-tea", JournalRules.normalizeTagKey(" #Morning-Tea  "))
        val people =
            listOf(
                MentionPerson("1", "ana", "ana", "Ana Maria", null, "ana maria"),
                MentionPerson("2", "bob", "bob", "Bob", null, "bob"),
            )
        val prompts =
            findNameMentionPrompts(
                body = "Met Ana Maria and Bob at the cafe with Ana later.",
                links = emptyList(),
                people = people,
                key = JournalRules::normalizeKey,
            )
        assertEquals(2, prompts.size)
        assertEquals("Ana Maria", "Met Ana Maria and Bob at the cafe with Ana later.".substring(prompts[0].span.start, prompts[0].span.end))
        assertEquals("Bob", "Met Ana Maria and Bob at the cafe with Ana later.".substring(prompts[1].span.start, prompts[1].span.end))
    }

    @Test
    fun mapClustererPrecomputesProjectionAndAllVisits() {
        val points =
            listOf(
                MapPoint("1", 525_200_000, 134_050_000, "Berlin", "2026-05-01", MapPointKind.VISIT),
                MapPoint("2", 525_210_000, 134_060_000, "Mitte", "2026-05-02", MapPointKind.VISIT),
            )
        val clusters = LocalMapClusterer.cluster(points, cellSizeE7 = 50_000)
        assertEquals(1, clusters.size)
        val c = clusters.single()
        assertTrue(c.allVisits)
        assertEquals(MapProjection.lonToNormX(c.centerLonE7), c.normX, 1e-12)
        assertEquals(MapProjection.latToNormY(c.centerLatE7), c.normY, 1e-12)
        assertEquals(listOf("2", "1"), c.points.map { it.id })
    }

    @Test
    fun mediaReadWriteLockAllowsConcurrentReadersAndSerializesWriters() =
        runBlocking {
            val lock = MediaReadWriteLock()
            val reader1Entered = CompletableDeferred<Unit>()
            val reader2Entered = CompletableDeferred<Unit>()
            val releaseReaders = CompletableDeferred<Unit>()
            val activeReaders = AtomicInteger(0)
            val maxConcurrentReaders = AtomicInteger(0)
            val writerRanDuringRead = AtomicBoolean(false)

            val r1 =
                async {
                    lock.withRead {
                        val n = activeReaders.incrementAndGet()
                        maxConcurrentReaders.accumulateAndGet(n, ::maxOf)
                        reader1Entered.complete(Unit)
                        releaseReaders.await()
                        activeReaders.decrementAndGet()
                    }
                }
            val r2 =
                async {
                    reader1Entered.await()
                    lock.withRead {
                        val n = activeReaders.incrementAndGet()
                        maxConcurrentReaders.accumulateAndGet(n, ::maxOf)
                        reader2Entered.complete(Unit)
                        releaseReaders.await()
                        activeReaders.decrementAndGet()
                    }
                }
            reader2Entered.await()
            assertEquals(2, maxConcurrentReaders.get())

            val writer =
                async {
                    lock.withWrite {
                        if (activeReaders.get() > 0) writerRanDuringRead.set(true)
                    }
                }
            delay(20)
            assertFalse(writer.isCompleted)
            releaseReaders.complete(Unit)
            r1.await()
            r2.await()
            writer.await()
            assertFalse(writerRanDuringRead.get())
        }
}
