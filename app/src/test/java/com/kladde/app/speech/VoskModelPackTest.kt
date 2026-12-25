package com.kladde.app.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class VoskModelPackTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun exactAuditedFilesAreRequiredBeforeAnInstalledModelIsExposed() {
        val root = temp.newFolder()
        val pack = VoskPack.German
        val dir = File(root, pack.release).apply { mkdir() }
        val file = File(dir, "example.dat").apply { writeText("synthetic model marker") }
        val emptyConf = File(dir, "online_cmvn.conf").apply { writeBytes(ByteArray(0)) }
        val expected =
            mapOf(
                file.name to ApprovedModelFile(file.length(), hash(file)),
                emptyConf.name to ApprovedModelFile(0L, hash(emptyConf)),
            )
        val ready = checkNotNull(VerifiedVoskPack.verify(pack, root, expected))
        assertEquals(pack, ready.pack)
        assertEquals(dir.canonicalFile, ready.directory)

        file.writeText("synthetic changed mark")
        assertNull(VerifiedVoskPack.verify(pack, root, expected))
    }

    @Test
    fun anUnauditedExtraFilePreventsPassingTheApprovedPathToTheDecoder() {
        val root = temp.newFolder()
        val pack = VoskPack.English
        val dir = File(root, pack.release).apply { mkdir() }
        val known = File(dir, "known.dat").apply { writeText("synthetic") }
        File(dir, "unexpected.dat").writeText("unexpected")
        val expected = mapOf(known.name to ApprovedModelFile(known.length(), hash(known)))
        assertNull(VerifiedVoskPack.verify(pack, root, expected))
    }

    private fun hash(file: File): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(file.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
