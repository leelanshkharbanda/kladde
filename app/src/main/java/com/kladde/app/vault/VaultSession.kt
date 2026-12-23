package com.kladde.app.vault

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.Closeable
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class VaultSession internal constructor(
    val generationId: String,
    dbKey: ByteArray,
) : Closeable {
    private val dbKeyBuffer = dbKey.copyOf()
    private val resources = mutableListOf<Closeable>()
    private var database: Closeable? = null
    private val monitor = Any()
    private val closeWait = ReentrantLock()
    private val closeCondition = closeWait.newCondition()
    private var closeOwner: Thread? = null
    private var closeFinished = false
    private var shutdownHandles: Pair<Closeable?, List<Closeable>>? = null

    @Volatile
    var isOpen: Boolean = true
        private set

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun copyDbKey(): ByteArray =
        synchronized(monitor) {
            check(isOpen) { "Vault session is closed" }
            dbKeyBuffer.copyOf()
        }

    internal fun <T : Any> whileOpen(action: () -> T): T? =
        synchronized(monitor) {
            if (isOpen) action() else null
        }

    fun registerResource(resource: Closeable) {
        synchronized(monitor) {
            if (isOpen) {
                resources += resource
                return
            }
        }
        runCatching(resource::close)
    }

    internal fun registerDatabase(resource: Closeable) {
        synchronized(monitor) {
            if (isOpen) {
                check(database == null) { "Vault database is already registered" }
                database = resource
                return
            }
        }
        resource.close()
    }

    internal fun invalidate() {
        val changed = synchronized(monitor) { invalidateLocked() }
        if (changed) scope.cancel()
    }

    private fun invalidateLocked(): Boolean {
        if (!isOpen) return false
        isOpen = false
        dbKeyBuffer.fill(0)
        shutdownHandles = database to resources.toList()
        database = null
        resources.clear()
        return true
    }

    override fun close() {
        val caller = Thread.currentThread()
        val handles =
            closeWait.withLock {
                if (closeOwner === caller || closeFinished) return
                while (closeOwner != null) {
                    closeCondition.await()
                    if (closeFinished) return
                }
                closeOwner = caller
                synchronized(monitor) {
                    invalidateLocked()
                    shutdownHandles.also { shutdownHandles = null }
                }
            }
        scope.cancel()
        try {
            if (handles != null) {
                val (openDatabase, registered) = handles
                try {
                    openDatabase?.close()
                } finally {
                    registered.asReversed().forEach { runCatching(it::close) }
                }
            }
        } finally {
            closeWait.withLock {
                closeOwner = null
                closeFinished = true
                closeCondition.signalAll()
            }
        }
    }
}
