package com.kladde.app.gallery

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import java.io.Closeable

internal fun observeGalleryChanges(register: (() -> Unit) -> Closeable): Flow<Unit> =
    callbackFlow {
        val subscription = register { trySend(Unit) }
        trySend(Unit)
        awaitClose(subscription::close)
    }.conflate()
