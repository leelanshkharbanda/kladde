package com.kladde.app.photos

import com.kladde.app.entries.DraftId
import com.kladde.app.vault.VaultSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoRequestContractTest {
    @Test
    fun pendingResultBelongsToOneGenerationAndIsConsumedOnce() {
        val draft = DraftId("draft")
        VaultSession("vault", ByteArray(32)).use { original ->
            val picker = PhotoRequest(draft, original, PhotoSource.PICKER)
            val camera = PhotoRequest(draft, original, PhotoSource.CAMERA)
            VaultSession("replacement", ByteArray(32)).use { replacement ->
                assertFalse(picker.claim(replacement, PhotoSource.PICKER))
            }
            assertFalse(picker.claim(original, PhotoSource.CAMERA))
            original.close()
            assertFalse(picker.claim(original, PhotoSource.PICKER))
            VaultSession("vault", ByteArray(32)).use { reauthenticated ->
                assertFalse(camera.claim(reauthenticated, PhotoSource.CAMERA))
                assertTrue(picker.claim(reauthenticated, PhotoSource.PICKER))
                assertEquals(draft, picker.draftId)
                assertFalse(picker.claim(reauthenticated, PhotoSource.PICKER))
                val canceled = PhotoRequest(draft, reauthenticated, PhotoSource.CAMERA)
                canceled.cancel()
                assertFalse(canceled.claim(reauthenticated, PhotoSource.CAMERA))
            }
        }
    }
}
