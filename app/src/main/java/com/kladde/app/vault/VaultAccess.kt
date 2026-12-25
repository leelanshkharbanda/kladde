package com.kladde.app.vault

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged

internal class VaultAccess(
    private val vault: VaultSession,
) {
    private val lifetime = Job()

    init {
        vault.registerResource { lifetime.cancel() }
    }

    fun <T> observe(source: () -> Flow<T>): Flow<T> =
        channelFlow {
            this@VaultAccess.run {
                source().distinctUntilChanged().collect {
                    checkOpen()
                    send(it)
                }
            }
        }.buffer(Channel.RENDEZVOUS)

    suspend fun <T> run(block: suspend () -> T): T =
        coroutineScope {
            checkOpen()
            val close = lifetime.invokeOnCompletion { cancel() }
            try {
                block().also { checkOpen() }
            } catch (error: Exception) {
                checkOpen()
                throw error
            } finally {
                close.dispose()
            }
        }

    private fun checkOpen() {
        if (!vault.isOpen) throw CancellationException("Vault session is closed")
    }
}
