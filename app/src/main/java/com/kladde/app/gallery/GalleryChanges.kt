package com.kladde.app.gallery

import java.io.Closeable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

internal fun observeGalleryChanges(register: (() -> Unit) -> Closeable): Flow<Unit> = callbackFlow {
    val subscription = register { trySend(Unit) }
    trySend(Unit)
    awaitClose(subscription::close)
}.conflate()
