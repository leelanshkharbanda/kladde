package com.kladde.app.inbox

import android.content.Context
import android.os.UserManager
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

internal class AtomicCaptureInboxStorage private constructor(
    inboxDir: File,
    private val generation: String,
) : CaptureInboxStorage {
    init {
        require(UUID.fromString(generation).toString() == generation)
    }

    private val base = File(inboxDir, "$generation.captures")
    private val file = AtomicFile(base)

    override fun load(): InboxSnapshot {
        val stored =
            try {
                file.openRead().use { it.readNBytes(MAX_FILE_BYTES + 1) }
            } catch (missing: FileNotFoundException) {
                if (base.exists() || File(base.path + ".bak").exists() || File(base.path + ".new").exists()) throw missing
                return InboxSnapshot()
            }
        require(stored.size <= MAX_FILE_BYTES)
        val input = DataInputStream(ByteArrayInputStream(stored))
        val format = input.readInt()
        require(format in 1..VERSION)
        val storedEpoch = if (format >= 2) input.readLong().also { require(it >= 0) } else null
        val grants = mutableMapOf<CaptureKind, Long>()
        val floors = mutableMapOf<CaptureKind, Long>()
        val pending = mutableListOf<SealedCapture>()
        val receipts = mutableMapOf<CaptureKind, List<UUID>>()
        val kinds = if (format >= 3) CaptureKind.entries else listOf(CaptureKind.VISIT)
        for (kind in kinds) {
            val revision = input.readLong()
            val floor = input.readLong()
            require(revision >= -1 && floor >= revision)
            if (revision >= 0) grants[kind] = revision
            if (floor >= 0) floors[kind] = floor
            repeat(input.readInt().also { require(it in 0..kind.quota) }) {
                val id = CaptureIdentity(CaptureGrant(generation, kind, input.readLong()), input.uuid())
                val ciphertext =
                    ByteArray(
                        input.readInt().also {
                            require(it in 1..(kind.maxBytes + CaptureInbox.OVERHEAD_LIMIT))
                        },
                    ).also(input::readFully)
                pending += SealedCapture(id, ciphertext)
            }
            receipts[kind] = List(input.readInt().also { require(it in 0..CaptureInbox.RECENT_RECEIPT_LIMIT) }) { input.uuid() }
        }
        require(input.read() == -1)
        require(pending.map { it.id.grant.kind to it.id.operation }.distinct().size == pending.size)
        val visibleOperations = pending.size.toLong() + receipts.values.sumOf { it.size }
        require(storedEpoch == null || storedEpoch >= visibleOperations)
        return InboxSnapshot(grants, floors, pending, receipts, storedEpoch ?: visibleOperations)
    }

    override fun store(snapshot: InboxSnapshot) {
        base.parentFile?.mkdirs()
        val stream = file.startWrite()
        try {
            val output = DataOutputStream(stream)
            output.writeInt(VERSION)
            output.writeLong(snapshot.admissionEpoch)
            for (kind in CaptureKind.entries) {
                output.writeLong(snapshot.grants[kind] ?: -1)
                output.writeLong(snapshot.grantFloors[kind] ?: -1)
                val pending = snapshot.pending.filter { it.id.grant.kind == kind }
                require(pending.size <= kind.quota)
                output.writeInt(pending.size)
                pending.forEach {
                    require(it.id.grant.generation == generation)
                    output.writeLong(it.id.grant.revision)
                    output.uuid(it.id.operation)
                    output.writeInt(it.ciphertext.size)
                    output.write(it.ciphertext)
                }
                val receipts = snapshot.recentReceipts[kind].orEmpty()
                require(receipts.size <= CaptureInbox.RECENT_RECEIPT_LIMIT)
                output.writeInt(receipts.size)
                receipts.forEach { output.uuid(it) }
            }
            output.flush()
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
        val written = load()
        check(written.admissionEpoch == snapshot.admissionEpoch)
        check(written.grants == snapshot.grants && written.grantFloors == snapshot.grantFloors)
        for (kind in CaptureKind.entries) {
            val expected = snapshot.pending.filter { it.id.grant.kind == kind }
            val actual = written.pending.filter { it.id.grant.kind == kind }
            check(
                actual.size == expected.size &&
                    actual.zip(expected).all { (read, intended) ->
                        read.id == intended.id && read.ciphertext.contentEquals(intended.ciphertext)
                    },
            )
            check(written.recentReceipts[kind].orEmpty() == snapshot.recentReceipts[kind].orEmpty())
        }
    }

    private fun DataInputStream.uuid() = UUID(readLong(), readLong())

    private fun DataOutputStream.uuid(value: UUID) {
        writeLong(value.mostSignificantBits)
        writeLong(value.leastSignificantBits)
    }

    companion object {
        fun credentialProtected(
            context: Context,
            generation: String,
        ): AtomicCaptureInboxStorage? {
            val app = context.applicationContext
            if (app.isDeviceProtectedStorage ||
                app.getSystemService(UserManager::class.java)?.isUserUnlocked != true
            ) {
                return null
            }
            return AtomicCaptureInboxStorage(File(app.noBackupFilesDir, "sealed_captures"), generation)
        }

        const val VERSION = 3
        const val MAX_FILE_BYTES = 320 * 1024
    }
}
