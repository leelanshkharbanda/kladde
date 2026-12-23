package com.kladde.app.media

import com.kladde.app.vault.VaultSession
import java.io.IOException
import java.io.InputStream
import java.util.Objects
import java.util.concurrent.atomic.AtomicReference

internal class SessionMediaStream(
    private val session: VaultSession,
    input: InputStream,
    private val released: (SessionMediaStream) -> Unit,
) : InputStream() {
    private val delegate = AtomicReference<InputStream?>(input)

    override fun read(): Int {
        val source = active()
        val value = source.read()
        if (!session.isOpen || delegate.get() !== source) throw IOException("Vault session is closed")
        return value
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        Objects.checkFromIndexSize(offset, length, buffer.size)
        val source = active()
        if (length == 0) return 0
        val count = source.read(buffer, offset, length)
        if (!session.isOpen || delegate.get() !== source) {
            if (count > 0) buffer.fill(0, offset, offset + count)
            throw IOException("Vault session is closed")
        }
        return count
    }

    private fun active(): InputStream {
        if (!session.isOpen) throw IOException("Vault session is closed")
        return delegate.get() ?: throw IOException("Media stream is closed")
    }

    override fun close() {
        val source = delegate.getAndSet(null) ?: return
        try {
            source.close()
        } finally {
            released(this)
        }
    }
}
