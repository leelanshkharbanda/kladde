package com.kladde.app.cloudspeech

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudspeechConsentBoundaryTest {
    @Test
    fun approvedOpaqueProposalOnlyRunsOnceForItsOwnId() =
        runBlocking {
            val source = JournalSource.CLOUD_TRANSCRIPTION
            val approvedAttempt = "proposal-one"
            val retryOfSameRecording = "proposal-two"
            val differentRecording = "proposal-three"
            val started = mutableListOf<String>()
            val published = mutableListOf<String>()

            val store =
                object : SourceConsentStore {
                    override suspend fun enabled() = setOf(source)

                    override suspend fun write(
                        source: JournalSource,
                        enabled: Boolean,
                    ) = Unit
                }
            SourceConsentGate.open(store) { SourceAccess.READY }.use { gate ->
                gate.setForeground(true)

                suspend fun tryProposal(
                    id: String,
                    proof: SourceConsentGate.Confirmation? = null,
                ): Boolean =
                    gate.read(source, proof, id, {
                        started.add(id)
                        id
                    }, published::add)

                assertFalse(tryProposal(approvedAttempt))
                val approval = checkNotNull(gate.confirm(source, approvedAttempt))
                assertFalse(tryProposal(retryOfSameRecording, approval))
                assertFalse(tryProposal(differentRecording, approval))
                assertTrue(started.isEmpty())
                assertTrue(published.isEmpty())

                assertTrue(tryProposal(approvedAttempt, approval))
                assertFalse(tryProposal(approvedAttempt, approval))
                assertFalse(tryProposal(retryOfSameRecording))
                assertEquals(listOf(approvedAttempt), started)
                assertEquals(listOf(approvedAttempt), published)
            }
        }
}
