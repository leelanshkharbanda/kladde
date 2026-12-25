package com.kladde.app.cloudspeech

import androidx.room.withTransaction
import com.kladde.app.audio.VOICE_HEADER_SIZE
import com.kladde.app.audio.VOICE_PCM_LIMIT
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaKind
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.media.MediaReadResult
import com.kladde.app.search.SearchIndex
import com.kladde.app.speech.RecordingPcm
import com.kladde.app.speech.SpeechAttempt
import com.kladde.app.speech.SpeechAttempts
import com.kladde.app.speech.SpeechFailure
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

internal interface TranscriptAttemptStore {
    fun observeTranscript(mediaId: String): Flow<TranscriptEntity?>

    suspend fun beginAttempt(attempt: SpeechAttempt): Boolean

    suspend fun readAudioBytes(mediaId: String): ByteArray?

    suspend fun completeAttempt(
        attempt: SpeechAttempt,
        text: String,
        stillAuthorized: () -> Boolean,
    ): Boolean

    suspend fun failAttempt(
        attempt: SpeechAttempt,
        error: SpeechFailure,
    ): Boolean

    suspend fun cancelAttempt(attempt: SpeechAttempt): Boolean
}

internal class VaultTranscriptAttemptStore(
    private val database: KladdeDatabase,
    private val vault: VaultSession,
    private val clock: () -> Long = System::currentTimeMillis,
    private val isExternalAttemptActive: (mediaId: String) -> Boolean = { false },
) : TranscriptAttemptStore {
    override fun observeTranscript(mediaId: String): Flow<TranscriptEntity?> = database.mediaDao().observeTranscript(mediaId)

    override suspend fun beginAttempt(attempt: SpeechAttempt): Boolean {
        if (!vault.isOpen) return false
        val mediaId = attempt.recording.mediaId
        return database.withTransaction {
            if (!vault.isOpen) return@withTransaction false
            if (!isLinkedAudio(attempt)) return@withTransaction false
            val existing = database.mediaDao().getTranscript(mediaId)
            if (SpeechAttempts.isActive(existing) && isExternalAttemptActive(mediaId)) {
                return@withTransaction false
            }
            val now = clock()
            val queued = SpeechAttempts.queue(attempt, now)
            val running = SpeechAttempts.start(queued, attempt, now) ?: return@withTransaction false
            database.mediaDao().upsertTranscript(running)
            SearchIndex(database).refreshForMedia(mediaId)
            true
        }
    }

    override suspend fun readAudioBytes(mediaId: String): ByteArray? {
        if (!vault.isOpen) return null
        val maxBytes = VOICE_HEADER_SIZE + VOICE_PCM_LIMIT
        return when (val read = database.media.openMedia(mediaId)) {
            is MediaReadResult.Unavailable -> {
                null
            }

            is MediaReadResult.Ready -> {
                read.stream.use { stream ->
                    if (read.byteCount <= 0L || read.byteCount > maxBytes) return@use null
                    withContext(Dispatchers.IO) {
                        val bytes = stream.readNBytes(maxBytes + 1)
                        if (bytes.isEmpty() || bytes.size > maxBytes) {
                            bytes.fill(0)
                            null
                        } else {
                            bytes
                        }
                    }
                }
            }
        }
    }

    override suspend fun completeAttempt(
        attempt: SpeechAttempt,
        text: String,
        stillAuthorized: () -> Boolean,
    ): Boolean {
        if (!vault.isOpen || !stillAuthorized()) return false
        val mediaId = attempt.recording.mediaId
        return database.withTransaction {
            if (!vault.isOpen || !stillAuthorized()) return@withTransaction false
            if (!isLinkedAudio(attempt)) return@withTransaction false
            val next =
                SpeechAttempts.complete(database.mediaDao().getTranscript(mediaId), attempt, text, clock())
                    ?: return@withTransaction false
            database.mediaDao().upsertTranscript(next)
            SearchIndex(database).refreshForMedia(mediaId)
            true
        }
    }

    override suspend fun failAttempt(
        attempt: SpeechAttempt,
        error: SpeechFailure,
    ): Boolean {
        if (!vault.isOpen) return false
        val mediaId = attempt.recording.mediaId
        return database.withTransaction {
            if (!vault.isOpen) return@withTransaction false
            if (database.mediaDao().getById(mediaId) == null) return@withTransaction false
            val next =
                SpeechAttempts.fail(database.mediaDao().getTranscript(mediaId), attempt, error, clock())
                    ?: return@withTransaction false
            database.mediaDao().upsertTranscript(next)
            SearchIndex(database).refreshForMedia(mediaId)
            true
        }
    }

    override suspend fun cancelAttempt(attempt: SpeechAttempt): Boolean {
        if (!vault.isOpen) return false
        val mediaId = attempt.recording.mediaId
        return database.withTransaction {
            if (!vault.isOpen) return@withTransaction false
            if (database.mediaDao().getById(mediaId) == null) return@withTransaction false
            val next =
                SpeechAttempts.cancel(database.mediaDao().getTranscript(mediaId), attempt, clock())
                    ?: return@withTransaction false
            database.mediaDao().upsertTranscript(next)
            SearchIndex(database).refreshForMedia(mediaId)
            true
        }
    }

    private suspend fun isLinkedAudio(attempt: SpeechAttempt): Boolean {
        val mediaDao = database.mediaDao()
        val media = mediaDao.getById(attempt.recording.mediaId) ?: return false
        if (media.kind != MediaKind.AUDIO.code || media.mime != RecordingPcm.WAV_MIME) return false
        val entryId = attempt.recording.entryId
        if (entryId.isEmpty()) return true
        return mediaDao.getEntryMedia(entryId).any { link -> link.mediaId == attempt.recording.mediaId }
    }
}
