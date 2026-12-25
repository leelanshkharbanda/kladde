package com.kladde.app.consent

import android.Manifest.permission.READ_CALENDAR
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceConsentRevocationTest {
    @Test fun aRuntimeGrantCannotOverrideAnInAppOffSwitchOrReinstateALateRead() =
        runBlocking {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val context = instrumentation.targetContext
            val calendar = JournalSource.CALENDAR
            if (context.checkSelfPermission(READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, READ_CALENDAR)
            }
            val platform = AndroidSourceAccess(context)
            assertEquals(SourceAccess.READY, platform.check(calendar))

            val allowed = mutableSetOf<JournalSource>()
            val store =
                object : SourceConsentStore {
                    override suspend fun enabled() = allowed.toSet()

                    override suspend fun write(
                        source: JournalSource,
                        enabled: Boolean,
                    ) {
                        if (enabled) allowed += source else allowed -= source
                    }
                }
            SourceConsentGate.open(store, platform::check).use { gate ->
                gate.setForeground(true)
                assertEquals(SourceAccess.DISABLED, gate.status(calendar).access)
                assertFalse(gate.read(calendar, load = { error("read while off") }, publish = {}))
                assertTrue(gate.setEnabled(calendar, true))
                assertEquals(SourceAccess.READY, gate.status(calendar).access)

                val results = mutableListOf("old synthetic event")
                gate.onInvalidate(calendar, results::clear).use {
                    val started = CompletableDeferred<Unit>()
                    val finish = CompletableDeferred<Unit>()
                    val read =
                        async {
                            gate.read(calendar, load = {
                                started.complete(Unit)
                                withContext(NonCancellable) {
                                    finish.await()
                                    "late synthetic event"
                                }
                            }, publish = results::add)
                        }
                    try {
                        withTimeout(8_000) { started.await() }
                        assertTrue(gate.setEnabled(calendar, false))
                        assertEquals(SourceAccess.READY, platform.check(calendar))
                        assertEquals(SourceAccess.DISABLED, gate.status(calendar).access)
                        assertEquals(emptyList<String>(), results)
                    } finally {
                        finish.complete(Unit)
                    }
                    assertFalse(withTimeout(8_000) { read.await() })
                    assertEquals(emptyList<String>(), results)
                    assertFalse(gate.read(calendar, load = { error("restarted while off") }, publish = {}))

                    assertTrue(gate.setEnabled(calendar, true))
                    assertFalse(
                        gate.read(calendar, load = { throw SecurityException() }, publish = { _: String ->
                            error("published after provider denial")
                        }),
                    )
                    assertEquals(SourceAccess.REVOKED, gate.status(calendar).access)
                    gate.refresh()
                    assertTrue(gate.read(calendar, load = { "fresh synthetic event" }, publish = results::add))
                    assertEquals(listOf("fresh synthetic event"), results)
                }
            }
        }
}
