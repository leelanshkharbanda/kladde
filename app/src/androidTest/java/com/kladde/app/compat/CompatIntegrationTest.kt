package com.kladde.app.compat

import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompatIntegrationTest {
    @Test
    fun roundTrip() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val phase = InstrumentationRegistry.getArguments().getString("kladdeCompatPhase") ?: "roundTrip"
        val start = SystemClock.elapsedRealtime()
        val beforePss = Debug.getPss()

        fun status(label: String) =
            instrumentation.sendStatus(
                2,
                Bundle().apply {
                    putString("kladdeCompatStatus", label)
                    putInt("kladdeCompatPid", Process.myPid())
                    putLong("kladdeCompatElapsedMs", SystemClock.elapsedRealtime() - start)
                    putLong("kladdeCompatPssKiB", Debug.getPss())
                    putLong("kladdeCompatBaselinePssKiB", beforePss)
                },
            )

        status("started")
        CompatFixture(instrumentation.targetContext).runPhase(phase) { status("transaction-pending") }
        status("complete")
    }
}
