package com.kladde.app.consent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class ConsentContractTest {
    private val photos = JournalSource.PHOTOS
    private val calendar = JournalSource.CALENDAR
    private val weather = JournalSource.WEATHER

    @Test fun androidGrantAloneDoesNotReadAndWeatherCannotEnableMaps() =
        runTest {
            val fixture = Fixture()
            fixture.grants[calendar] = SourceAccess.READY
            fixture.grants[weather] = SourceAccess.READY
            fixture.grants[JournalSource.MAPS] = SourceAccess.READY
            val gate = fixture.open()
            gate.refresh()
            assertNull(gate.beginAccessChange(calendar))
            assertFalse(fixture.fetch(gate, calendar))
            assertEquals(emptyList<JournalSource>(), fixture.checked)
            assertTrue(gate.setEnabled(weather, true))
            assertFalse(fixture.fetch(gate, JournalSource.MAPS))
            assertTrue(fixture.fetch(gate, weather))
            assertEquals(setOf(weather), fixture.checked.toSet())
            assertEquals(listOf(weather), fixture.requests)
            assertEquals(listOf("synthetic result"), fixture.results)
        }

    @Test fun settingsTurnClearsOnlyItsOwnSourceAndRejectsItsLateResultAfterReturning() =
        runTest {
            val fixture = Fixture(setOf(photos, calendar))
            fixture.grants[photos] = SourceAccess.PARTIAL
            fixture.grants[calendar] = SourceAccess.READY
            val gate = fixture.open()
            val oldCalendar = gate.status(calendar)
            val visible = mutableMapOf(photos to "older selected photo", calendar to "kept event")
            gate.onInvalidate(photos) { visible.remove(photos) }
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val read =
                async {
                    gate.read(photos, load = {
                        started.complete(Unit)
                        withContext(NonCancellable) {
                            release.await()
                            "late selected photo"
                        }
                    }) { visible[photos] = it }
                }
            started.await()
            val flow = checkNotNull(gate.beginAccessChange(photos))
            assertNull(gate.beginAccessChange(calendar))
            assertEquals(SourceAccess.REQUESTING, gate.status(photos).access)
            assertEquals(oldCalendar, gate.status(calendar))
            assertEquals(mapOf(calendar to "kept event"), visible)
            assertFalse(fixture.fetch(gate, photos))
            assertTrue(gate.finishAccessChange(flow))
            assertFalse(gate.finishAccessChange(flow))
            assertEquals(SourceAccess.PARTIAL, gate.status(photos).access)
            release.complete(Unit)
            assertFalse(read.await())
            assertEquals(mapOf(calendar to "kept event"), visible)
            assertTrue(fixture.fetch(gate, photos))
        }

    @Test fun listenersSeeRevocationBeforeTheyRunAndCanMutateTheGateFromAnotherThread() =
        runTest {
            val fixture = Fixture(setOf(photos, calendar))
            fixture.grants[photos] = SourceAccess.READY
            fixture.grants[calendar] = SourceAccess.READY
            val gate = fixture.open()
            val otherThread = Executors.newSingleThreadExecutor()
            try {
                val seen = mutableListOf<SourceAccess>()
                gate.onInvalidate(photos) {
                    seen.add(gate.status(photos).access)
                    val change =
                        otherThread
                            .submit<SourceConsentGate.AccessChange?> {
                                gate.beginAccessChange(calendar)
                            }.get(2, TimeUnit.SECONDS)
                    if (change != null) seen.add(gate.status(calendar).access)
                }
                assertFalse(gate.read(photos, load = { throw SecurityException() }, publish = {}))
                assertEquals(listOf(SourceAccess.REVOKED, SourceAccess.REQUESTING), seen)
                assertEquals(SourceAccess.REVOKED, gate.status(photos).access)
                assertFalse(fixture.fetch(gate, photos))
            } finally {
                otherThread.shutdownNow()
            }
        }

    @Test fun aCancelledDisablePersistsOffEvenWhileWaitingForEarlierWrite() =
        runTest {
            val fixture = Fixture(setOf(photos))
            fixture.grants[photos] = SourceAccess.READY
            val gate = fixture.open()
            val enableStarted = CompletableDeferred<Unit>()
            val allowEnableToFinish = CompletableDeferred<Unit>()
            fixture.store.beforeWrite = { _, enabled ->
                if (enabled) {
                    enableStarted.complete(Unit)
                    allowEnableToFinish.await()
                }
            }
            val enabling = async { gate.setEnabled(photos, true) }
            enableStarted.await()
            val disabling = async { gate.setEnabled(photos, false) }
            runCurrent()
            assertFalse(gate.status(photos).enabled)
            assertFalse(fixture.fetch(gate, photos))
            disabling.cancel()
            allowEnableToFinish.complete(Unit)
            disabling.join()
            assertFalse(enabling.await())
            assertEquals(emptySet<JournalSource>(), fixture.store.enabled())
            val reopened = fixture.open()
            assertEquals(SourceAccess.DISABLED, reopened.status(photos).access)
            assertTrue(reopened.setEnabled(photos, true))
            assertTrue(fixture.fetch(reopened, photos))
        }

    @Test fun sameLaneDisableDuringAWriteDoesNotBlockAnUnrelatedSource() =
        runTest {
            val fixture = Fixture(setOf(photos))
            fixture.grants[photos] = SourceAccess.READY
            fixture.grants[weather] = SourceAccess.READY
            val gate = fixture.open()
            val offStarted = CompletableDeferred<Unit>()
            val finishOff = CompletableDeferred<Unit>()
            fixture.store.beforeWrite = { source, enabled ->
                if (source == photos && !enabled) {
                    offStarted.complete(Unit)
                    finishOff.await()
                }
            }
            val off = async { gate.setEnabled(photos, false) }
            offStarted.await()
            off.cancel()
            assertFalse(fixture.fetch(gate, photos))
            assertTrue(gate.setEnabled(weather, true))
            assertTrue(fixture.fetch(gate, weather))
            finishOff.complete(Unit)
            off.join()
            assertEquals(setOf(weather), fixture.store.enabled())
        }

    @Test fun aPartialOsGrantIsPhotoReadAccessButNotBackgroundVisitsAccess() =
        runTest {
            val visits = JournalSource.VISITS
            val fixture = Fixture(setOf(photos, visits))
            fixture.grants[photos] = SourceAccess.PARTIAL
            fixture.grants[visits] = SourceAccess.PARTIAL
            val gate = fixture.open()
            assertFalse(fixture.fetch(gate, visits))
            assertTrue(gate.read(photos, load = { it }, publish = { assertEquals(SourceAccess.PARTIAL, it) }))
            assertEquals(SourceAccess.PARTIAL, gate.status(visits).access)
        }

    @Test fun backgroundCancelsAndResumeRechecksPhotosWithoutOpeningDisabledCalendar() =
        runTest {
            val fixture = Fixture(setOf(photos))
            fixture.grants[photos] = SourceAccess.READY
            val gate = fixture.open()
            gate.onInvalidate(photos, fixture.results::clear)
            assertTrue(fixture.fetch(gate, photos))
            gate.setForeground(false)
            assertEquals(emptyList<String>(), fixture.results)
            assertFalse(fixture.fetch(gate, photos))
            fixture.grants[photos] = SourceAccess.UNAVAILABLE
            gate.setForeground(true)
            assertEquals(SourceAccess.REVOKED, gate.status(photos).access)
            assertFalse(fixture.fetch(gate, photos))
            assertEquals(setOf(photos), fixture.checked.toSet())
            fixture.grants[photos] = SourceAccess.PARTIAL
            gate.refresh()
            assertTrue(fixture.fetch(gate, photos))
            gate.close()
            assertEquals(emptyList<String>(), fixture.results)
            assertFalse(gate.setEnabled(photos, true))
            assertFalse(fixture.fetch(gate, photos))
        }

    @Test fun confirmationIsSingleUseAndBoundToTheExactSourceRequestAndRevision() =
        runTest {
            val links = JournalSource.LINK_PREVIEWS
            val audio = JournalSource.CLOUD_TRANSCRIPTION
            val fixture = Fixture(setOf(links, audio))
            fixture.grants[links] = SourceAccess.READY
            fixture.grants[audio] = SourceAccess.READY
            val gate = fixture.open()
            val url = "https://example.invalid/confirmed"
            val allowed = checkNotNull(gate.confirm(links, url))
            val seen = mutableListOf<String>()

            suspend fun request(
                source: JournalSource,
                proof: SourceConsentGate.Confirmation?,
                id: String,
            ) = gate.read(source, proof, id, { id }, seen::add)
            assertFalse(request(links, null, url))
            assertFalse(request(links, allowed, "https://example.invalid/other"))
            assertFalse(request(audio, allowed, url))
            assertTrue(request(links, allowed, url))
            assertFalse(request(links, allowed, url))
            val clip = checkNotNull(gate.confirm(audio, "synthetic clip"))
            gate.setForeground(false)
            gate.setForeground(true)
            assertFalse(request(audio, clip, "synthetic clip"))
            assertEquals(listOf(url), seen)
        }

    @Test fun aDowngradeBeforePublishDropsTheResultWithoutAnotherRead() =
        runTest {
            val fixture = Fixture(setOf(photos))
            fixture.grants[photos] = SourceAccess.READY
            val gate = fixture.open()
            assertFalse(
                gate.read(photos, load = {
                    fixture.grants[photos] = SourceAccess.PARTIAL
                    "all photos"
                }, publish = fixture.results::add),
            )
            assertEquals(emptyList<String>(), fixture.results)
            assertEquals(SourceAccess.PARTIAL, gate.status(photos).access)
            assertTrue(fixture.fetch(gate, photos))
        }

    private class Fixture(
        initial: Set<JournalSource> = emptySet(),
    ) {
        val store = MemoryConsent(initial)
        val checked = mutableListOf<JournalSource>()
        val requests = mutableListOf<JournalSource>()
        val results = mutableListOf<String>()
        val grants = mutableMapOf<JournalSource, SourceAccess>()

        suspend fun open() =
            SourceConsentGate
                .open(store) { source ->
                    checked.add(source)
                    grants[source] ?: SourceAccess.UNAVAILABLE
                }.also { it.setForeground(true) }

        suspend fun fetch(
            gate: SourceConsentGate,
            source: JournalSource,
        ) = gate.read(source, load = {
            requests.add(source)
            "synthetic result"
        }, publish = results::add)
    }

    private class MemoryConsent(
        initial: Set<JournalSource>,
    ) : SourceConsentStore {
        private val saved = initial.toMutableSet()
        var beforeWrite: suspend (JournalSource, Boolean) -> Unit = { _, _ -> }

        override suspend fun enabled() = saved.toSet()

        override suspend fun write(
            source: JournalSource,
            enabled: Boolean,
        ) {
            beforeWrite(source, enabled)
            if (enabled) saved += source else saved -= source
        }
    }
}
