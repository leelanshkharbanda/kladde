package com.kladde.app.photos

import com.kladde.app.entries.DraftId
import com.kladde.app.vault.VaultSession
import java.util.concurrent.atomic.AtomicBoolean

internal enum class PhotoSource { PICKER, CAMERA }

internal class PhotoRequest(
    val draftId: DraftId,
    session: VaultSession,
    private val source: PhotoSource,
) {
    private val pending = AtomicBoolean(true)
    private val generation = session.generationId
    private val cameraSession = session.takeIf { source == PhotoSource.CAMERA }

    fun claim(
        active: VaultSession,
        resultSource: PhotoSource,
    ): Boolean =
        active.isOpen && generation == active.generationId && source == resultSource &&
            (cameraSession == null || cameraSession === active) && pending.compareAndSet(true, false)

    fun cancel() {
        pending.set(false)
    }
}
