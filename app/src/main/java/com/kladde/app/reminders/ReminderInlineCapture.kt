package com.kladde.app.reminders

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.UserManager
import android.util.AtomicFile
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.JournalRules
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.entries.EntryMoment
import com.kladde.app.inbox.CaptureAdmission
import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.inbox.CaptureIdentity
import com.kladde.app.inbox.CaptureKind
import com.kladde.app.inbox.OpenedInlineReply
import com.kladde.app.inbox.RecordCommittedInlineReplies
import com.kladde.app.search.SearchIndex
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal object ReminderInlineCapture {
    const val PREF_KEY = "reminders.inline_capture.enabled.v1"
}

internal data class InlineReplySample(
    val operation: UUID,
    val text: String,
    val capturedAt: Instant,
    val zone: ZoneId,
) {
    override fun toString() = "InlineReplySample(operation=$operation)"
}

internal object InlineReplyPayload {
    private const val VERSION: Byte = 1
    private const val MIN_BYTES = 1 + 8 + 1 + 1 + 4 + 1
    private val allowedZone = Regex("[A-Za-z0-9_+:/.-]{1,128}")

    fun encode(sample: InlineReplySample): ByteArray? {
        val trimmed = sample.text.trim()
        if (trimmed.isEmpty() || !sample.zone.id.matches(allowedZone)) return null
        if (sample.capturedAt <= Instant.EPOCH) return null
        val year =
            try {
                sample.capturedAt.atZone(sample.zone).year
            } catch (_: DateTimeException) {
                return null
            }
        if (year !in 1..9999) return null
        val zoneBytes = sample.zone.id.encodeToByteArray()
        val textBytes = trimmed.encodeToByteArray()
        if (zoneBytes.size !in 1..128 || textBytes.isEmpty()) return null
        val total = 1 + 8 + 1 + zoneBytes.size + 4 + textBytes.size
        if (total > CaptureKind.INLINE_REPLY.maxBytes) return null
        return ByteBuffer
            .allocate(total)
            .put(VERSION)
            .putLong(sample.capturedAt.toEpochMilli())
            .put(zoneBytes.size.toByte())
            .put(zoneBytes)
            .putInt(textBytes.size)
            .put(textBytes)
            .array()
    }

    fun decode(
        identity: CaptureIdentity,
        payload: ByteArray,
    ): InlineReplySample? {
        if (identity.grant.kind != CaptureKind.INLINE_REPLY ||
            payload.size !in MIN_BYTES..CaptureKind.INLINE_REPLY.maxBytes
        ) {
            return null
        }
        val data = ByteBuffer.wrap(payload)
        if (data.get() != VERSION) return null
        val epochMillis = data.long
        val zoneLen = data.get().toInt() and 0xff
        if (zoneLen !in 1..128 || data.remaining() < zoneLen + 4) return null
        val zoneBytes = ByteArray(zoneLen).also(data::get)
        val zoneId = decodeUtf8Strict(zoneBytes) ?: return null
        if (!zoneId.matches(allowedZone)) return null
        val textLen = data.int
        if (textLen <= 0 || textLen != data.remaining()) return null
        val textBytes = ByteArray(textLen).also(data::get)
        val text =
            try {
                decodeUtf8Strict(textBytes)?.trim()
            } finally {
                textBytes.fill(0)
            } ?: return null
        if (text.isEmpty()) return null
        return try {
            val capturedAt = Instant.ofEpochMilli(epochMillis)
            val zone = ZoneId.of(zoneId)
            if (capturedAt <= Instant.EPOCH || capturedAt.atZone(zone).year !in 1..9999) {
                null
            } else {
                InlineReplySample(identity.operation, text, capturedAt, zone)
            }
        } catch (_: DateTimeException) {
            null
        }
    }

    private fun decodeUtf8Strict(bytes: ByteArray): String? =
        try {
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        }
}

internal class VaultInlineReplyStore(
    private val database: KladdeDatabase,
    private val vault: VaultSession,
) : RecordCommittedInlineReplies {
    private val invalidPayloadCount = MutableStateFlow(0)
    val failedDecodeCount: StateFlow<Int> = invalidPayloadCount.asStateFlow()

    override suspend fun persist(
        replies: List<OpenedInlineReply>,
        alreadyCommitted: Set<UUID>,
        now: Instant,
    ): Set<UUID> {
        if (!vault.isOpen || replies.isEmpty() || replies.size > CaptureKind.INLINE_REPLY.quota) return emptySet()
        val grant = replies.first().id.grant
        if (grant.kind != CaptureKind.INLINE_REPLY || grant.generation != vault.generationId ||
            replies.any { it.id.grant != grant } ||
            replies.map { it.id.operation }.toSet().size != replies.size
        ) {
            return emptySet()
        }

        val retired = linkedSetOf<UUID>()
        var invalidInBatch = 0
        val nowMs = now.toEpochMilli()
        val entries = database.entryDao()
        val search = SearchIndex(database)

        for (item in replies) {
            val op = item.id.operation
            if (op in alreadyCommitted) {
                retired += op
                continue
            }
            val sample = InlineReplyPayload.decode(item.id, item.bytes)
            if (sample == null) {
                retired += op
                invalidInBatch++
                continue
            }
            val moment = EntryMoment.fromInstant(sample.capturedAt, sample.zone)
            val entry =
                EntryEntity(
                    id = JournalRules.newId(),
                    body = sample.text,
                    occurredMs = moment.occurredMs,
                    zoneId = moment.zoneId,
                    offsetSec = moment.offsetSec,
                    localDay = moment.localDay,
                    minute = moment.minute,
                    mood = null,
                    parentId = null,
                    bookmarkedMs = null,
                    revision = 1,
                    createdMs = nowMs,
                    updatedMs = nowMs,
                    manualTime = false,
                    manualPlace = false,
                )
            check(vault.isOpen)
            entries.insert(entry)
            search.refresh(entry.id)
            retired += op
        }
        if (invalidInBatch > 0) {
            invalidPayloadCount.update { it + invalidInBatch }
        }
        return retired
    }
}

/**
 * Credential-protected, no-backup mirror holding only the opaque active inline-reply grant
 * (generation + revision). Never stores keys, journal text, or pending payloads.
 */
internal class InlineReplyGrantMirror(
    private val file: AtomicFile,
) {
    fun load(): CaptureGrant? =
        try {
            val bytes = file.openRead().use { it.readNBytes(129) }
            val parts = bytes.decodeToString().split(':', limit = 3)
            if (bytes.size !in 1..128 || parts.size != 2) {
                null
            } else {
                val generation =
                    try {
                        UUID.fromString(parts[0]).toString().takeIf { it == parts[0] }
                    } catch (_: IllegalArgumentException) {
                        null
                    } ?: return null
                val revision = parts[1].toLongOrNull()?.takeIf { it >= 0 && it.toString() == parts[1] } ?: return null
                CaptureGrant(generation, CaptureKind.INLINE_REPLY, revision)
            }
        } catch (_: FileNotFoundException) {
            null
        } catch (_: IOException) {
            null
        }

    fun save(grant: CaptureGrant): Boolean {
        require(grant.kind == CaptureKind.INLINE_REPLY)
        file.baseFile.parentFile?.mkdirs()
        val stream =
            try {
                file.startWrite()
            } catch (_: IOException) {
                return false
            }
        return try {
            stream.write("${grant.generation}:${grant.revision}".encodeToByteArray())
            stream.fd.sync()
            file.finishWrite(stream)
            load() == grant
        } catch (_: IOException) {
            file.failWrite(stream)
            false
        }
    }

    fun clear(): Boolean {
        file.delete()
        return load() == null
    }

    companion object {
        fun credentialProtected(context: Context): InlineReplyGrantMirror? {
            val app = context.applicationContext
            if (context.isDeviceProtectedStorage || app.isDeviceProtectedStorage ||
                app.getSystemService(UserManager::class.java)?.isUserUnlocked != true
            ) {
                return null
            }
            return InlineReplyGrantMirror(AtomicFile(File(app.noBackupFilesDir, "reminders/inline_reply_grant")))
        }
    }
}

internal object ReminderInlineReplyIntent {
    private const val SCHEME = "kladde-reply"
    private val safeScheduleId = Regex("[A-Za-z0-9._-]{1,128}")

    data class Parsed(
        val grant: CaptureGrant,
        val operationId: UUID,
        val scheduleId: String,
    )

    fun build(
        context: Context,
        grant: CaptureGrant,
        operationId: UUID,
        scheduleId: String,
    ): Intent {
        require(grant.kind == CaptureKind.INLINE_REPLY)
        require(scheduleId.matches(safeScheduleId)) { "Invalid reminder schedule ID" }
        return Intent(context, ReminderReceiver::class.java).apply {
            action = ReminderScheduler.ACTION_REMINDER_INLINE_REPLY
            data =
                Uri
                    .Builder()
                    .scheme(SCHEME)
                    .authority(context.packageName)
                    .appendPath(grant.generation)
                    .appendPath(grant.revision.toString())
                    .appendPath(operationId.toString())
                    .appendPath(scheduleId)
                    .build()
        }
    }

    fun parse(
        context: Context,
        intent: Intent,
    ): Parsed? {
        if (intent.action != ReminderScheduler.ACTION_REMINDER_INLINE_REPLY ||
            intent.component?.packageName != context.packageName ||
            intent.component?.className != ReminderReceiver::class.java.name
        ) {
            return null
        }
        val uri = intent.data ?: return null
        val parts = uri.pathSegments
        if (uri.scheme != SCHEME || uri.authority != context.packageName ||
            uri.query != null || uri.fragment != null || parts.size != 4
        ) {
            return null
        }
        val generation =
            try {
                UUID.fromString(parts[0]).toString().takeIf { it == parts[0] }
            } catch (_: IllegalArgumentException) {
                return null
            } ?: return null
        val revision = parts[1].toLongOrNull()?.takeIf { it >= 0 && it.toString() == parts[1] } ?: return null
        val operationId =
            try {
                UUID.fromString(parts[2]).takeIf { it.toString() == parts[2] }
            } catch (_: IllegalArgumentException) {
                return null
            } ?: return null
        val scheduleId = parts[3].takeIf { it.matches(safeScheduleId) } ?: return null
        return Parsed(
            grant = CaptureGrant(generation, CaptureKind.INLINE_REPLY, revision),
            operationId = operationId,
            scheduleId = scheduleId,
        )
    }
}

internal sealed interface InlineReplyOutcome {
    data object Queued : InlineReplyOutcome

    data object AlreadyQueued : InlineReplyOutcome

    data object Full : InlineReplyOutcome

    data object Inactive : InlineReplyOutcome

    data object Invalid : InlineReplyOutcome

    data object StorageUnavailable : InlineReplyOutcome
}

internal suspend fun acceptInlineReplySubmission(
    grant: CaptureGrant,
    operationId: UUID,
    rawText: String?,
    isUserUnlocked: () -> Boolean,
    currentGrant: () -> CaptureGrant?,
    isAdmitted: suspend (CaptureGrant) -> Boolean,
    enqueue: suspend (CaptureGrant, UUID, ByteArray) -> CaptureAdmission,
    now: () -> Instant = Instant::now,
    zone: () -> ZoneId = ZoneId::systemDefault,
): InlineReplyOutcome {
    if (grant.kind != CaptureKind.INLINE_REPLY || !isUserUnlocked()) return InlineReplyOutcome.Inactive
    if (currentGrant() != grant || !isAdmitted(grant)) return InlineReplyOutcome.Inactive
    val trimmed = rawText?.trim().orEmpty()
    if (trimmed.isEmpty()) return InlineReplyOutcome.Invalid
    val bytes =
        InlineReplyPayload.encode(InlineReplySample(operationId, trimmed, now(), zone()))
            ?: return InlineReplyOutcome.Invalid
    return try {
        if (!isUserUnlocked() || currentGrant() != grant) return InlineReplyOutcome.Inactive
        when (enqueue(grant, operationId, bytes)) {
            CaptureAdmission.Queued -> InlineReplyOutcome.Queued
            CaptureAdmission.AlreadyQueued -> InlineReplyOutcome.AlreadyQueued
            CaptureAdmission.Full -> InlineReplyOutcome.Full
            CaptureAdmission.Inactive -> InlineReplyOutcome.Inactive
            CaptureAdmission.Invalid -> InlineReplyOutcome.Invalid
            CaptureAdmission.StorageUnavailable -> InlineReplyOutcome.StorageUnavailable
        }
    } finally {
        bytes.fill(0)
    }
}
