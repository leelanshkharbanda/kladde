package com.kladde.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BuildContractTest {
    private val projectRoot: File
        get() = File(System.getProperty("kladde.projectRoot") ?: "..").canonicalFile

    @Test
    fun debugBuildUsesSeparateApplicationId() {
        assertEquals("com.kladde.app.debug", BuildConfig.APPLICATION_ID)
        assertTrue(BuildConfig.DEBUG)
    }

    @Test
    fun referenceMediaIsNeverPlacedInsideAndroidModule() {
        val appDir = File(projectRoot, "app/src")
        val files = appDir.walkTopDown().filter { it.isFile }.toList()
        assertFalse(
            "Unexpected video media leaked into app/src",
            files.any { file -> file.name.endsWith(".mp4") },
        )
    }
}
