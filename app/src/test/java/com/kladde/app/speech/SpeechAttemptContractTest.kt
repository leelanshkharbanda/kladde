package com.kladde.app.speech

import com.kladde.app.database.TranscriptState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeechAttemptContractTest {
    private val first = SpeechAttempt(SpeechRecording("entry-one", "clip-one"), "attempt-one", "en-US", "generated-fixture")
    private val retry = first.copy(id = "attempt-two")

    @Test
    fun onlyRunningExactAttemptCanMakeItsOwnClipSearchable() {
        val queued = SpeechAttempts.queue(first, 10)
        assertNull(SpeechAttempts.complete(queued, first, "station", 11))
        val running = checkNotNull(SpeechAttempts.start(queued, first, 11))
        assertNull(SpeechAttempts.complete(running, retry, "station", 12))
        assertNull(SpeechAttempts.complete(running, first.copy(recording = SpeechRecording("entry-two", "clip-two")), "station", 12))
        assertNull(SpeechAttempts.complete(running, first.copy(locale = "de-DE"), "station", 12))
        assertNull(SpeechAttempts.complete(null, first, "station", 12))

        val cancelled = checkNotNull(SpeechAttempts.cancel(running, first, 13))
        assertNull(SpeechAttempts.complete(cancelled, first, "station", 14))
        val newRunning = checkNotNull(SpeechAttempts.start(SpeechAttempts.queue(retry, 14), retry, 15))
        val result = checkNotNull(SpeechAttempts.complete(newRunning, retry, " station ", 16))
        assertEquals(TranscriptState.COMPLETE.code, result.state)
        assertEquals("clip-one", result.mediaId)
        assertEquals("attempt-two", result.attemptId)
        assertEquals("station", result.text)
        assertNull(SpeechAttempts.cancel(result, retry, 17))
    }

    @Test
    fun silenceAndExplicitFailureNeverPersistSearchableText() {
        val active = checkNotNull(SpeechAttempts.start(SpeechAttempts.queue(first, 10), first, 11))
        val empty = checkNotNull(SpeechAttempts.complete(active, first, "   ", 12))
        assertEquals(TranscriptState.FAILED.code, empty.state)
        assertEquals("no_speech", empty.errorCode)
        assertNull(empty.text)
        val failed = checkNotNull(SpeechAttempts.fail(active, first, SpeechFailure.TimedOut, 12))
        assertEquals("timeout", failed.errorCode)
        assertNull(failed.text)
    }
}
