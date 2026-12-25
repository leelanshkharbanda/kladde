package com.kladde.app.importer

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PublicRestoreCleanupWitnessTest {
    @Test
    fun noDetachedDirectoriesRemainAfterOrdinaryReopen() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val args = InstrumentationRegistry.getArguments()
        check(
            app.packageName == "com.kladde.app.debug" &&
                app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
                args.getString("k43SyntheticTargetPackage") == app.packageName &&
                args.getString("k43SyntheticTargetLease")?.matches(Regex("[A-Za-z0-9_-]{6,80}")) == true,
        ) { "Run only on the A-verified disposable guest with the ordinary synthetic debug package." }
        check(args.getString("k43PublicReopenObserved") == "true") {
            "Verify the ordinary post-interruption app reopen before starting this witness."
        }
        val root = File(app.noBackupFilesDir, "restore-staging-v1")
        val stageCount =
            if (root.exists()) {
                checkNotNull(root.list()).count { it.startsWith("stage-") }
            } else {
                0
            }
        assertEquals("Only the count is inspected; this witness does not clean or open vault files.", 0, stageCount)
    }
}
