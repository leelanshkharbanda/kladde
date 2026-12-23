package com.kladde.app.media

import com.kladde.app.vault.VaultSession
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger

class SessionMediaStreamTest {
    @Test
    fun blockedReadThrowsAndWipesWrittenRangeAfterLock() {
        for (singleByte in listOf(false, true)) {
            VaultSession("fixture", ByteArray(32)).use { session ->
                val blocked = CountDownLatch(1)
                val resume = CountDownLatch(1)
                val source =
                    object : InputStream() {
                        override fun read(): Int {
                            blocked.countDown()
                            check(resume.await(5, SECONDS))
                            return 41
                        }

                        override fun read(
                            buffer: ByteArray,
                            offset: Int,
                            length: Int,
                        ): Int {
                            buffer[offset] = 41
                            blocked.countDown()
                            check(resume.await(5, SECONDS))
                            return 1
                        }
                    }
                val reader = SessionMediaStream(session, source) {}
                session.registerResource(reader)
                val destination = byteArrayOf(12, 13, 14)
                val worker = Executors.newSingleThreadExecutor()
                try {
                    val outcome =
                        worker.submit<Result<Int>> {
                            runCatching { if (singleByte) reader.read() else reader.read(destination, 1, 1) }
                        }
                    assertTrue(blocked.await(5, SECONDS))
                    session.close()
                    resume.countDown()
                    assertTrue(outcome.get(5, SECONDS).exceptionOrNull() is IOException)
                    assertArrayEquals(if (singleByte) byteArrayOf(12, 13, 14) else byteArrayOf(12, 0, 14), destination)
                } finally {
                    resume.countDown()
                    worker.shutdownNow()
                }
            }
        }
    }

    @Test
    fun openSessionOnlyWritesTheReturnedRange() {
        VaultSession("fixture", ByteArray(32)).use { session ->
            SessionMediaStream(session, byteArrayOf(41, 42).inputStream()) {}.use { reader ->
                val result = byteArrayOf(12, 13, 14, 15)
                assertEquals(2, reader.read(result, 1, 3))
                assertArrayEquals(byteArrayOf(12, 41, 42, 15), result)
                assertEquals(-1, reader.read(result, 0, result.size))
            }
        }
    }

    @Test
    fun closeIsIdempotentAndReportsReleaseOnce() {
        VaultSession("fixture", ByteArray(32)).use { session ->
            val released = AtomicInteger()
            val closed = AtomicInteger()
            val source =
                object : InputStream() {
                    override fun read(): Int = 7

                    override fun close() {
                        closed.incrementAndGet()
                    }
                }
            val reader = SessionMediaStream(session, source) { released.incrementAndGet() }
            reader.close()
            reader.close()
            assertEquals(1, closed.get())
            assertEquals(1, released.get())
            assertThrows(IOException::class.java) { reader.read() }
        }
    }

    @Test
    fun closedSessionNeverReadsFromSource() {
        val readCalled = AtomicInteger()
        val session = VaultSession("fixture", ByteArray(32))
        val source =
            object : InputStream() {
                override fun read(): Int {
                    readCalled.incrementAndGet()
                    return 7
                }

                override fun read(
                    buffer: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int {
                    readCalled.incrementAndGet()
                    return 1
                }
            }
        val reader = SessionMediaStream(session, source) {}
        session.close()
        assertThrows(IOException::class.java) { reader.read() }
        assertThrows(IOException::class.java) { reader.read(ByteArray(4), 0, 4) }
        assertEquals(0, readCalled.get())
    }
}
