package com.kladde.app.audio

import com.kladde.app.entries.DraftId
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaReadResult
import com.kladde.app.media.MediaRepository
import com.kladde.app.media.UnavailableMediaException
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable

internal class VaultVoiceNotes(
    private val media: MediaRepository,
    private val vault: VaultSession,
) {
    private val activePlayback = mutableSetOf<() -> Unit>()

    fun registerPlayback(stop: () -> Unit): Closeable {
        activePlayback += stop
        return Closeable { activePlayback.remove(stop) }
    }

    fun endPresentation() {
        val playback = activePlayback.toList()
        activePlayback.clear()
        playback.forEach { it() }
    }

    suspend fun attach(
        draft: DraftId,
        take: VoiceTake,
    ) = take.open().use { media.importAudio(MediaOwner.Draft(draft.value), it, take.durationMs, VOICE_MIME) }

    suspend fun open(id: String): MemoryVoiceSource = open(media.openMedia(id))

    suspend fun open(take: VoiceTake): MemoryVoiceSource = open(MediaReadResult.Ready(take.open(), take.byteCount))

    private suspend fun open(read: MediaReadResult): MemoryVoiceSource =
        when (read) {
            is MediaReadResult.Unavailable -> {
                throw UnavailableMediaException("voice", read.reason)
            }

            is MediaReadResult.Ready -> {
                read.stream.use { stream ->
                    val source = MemoryVoiceSource(read.byteCount)
                    vault.registerResource(source)
                    var ready = false
                    try {
                        withContext(Dispatchers.IO) { source.load(stream) }
                        ready = true
                        source
                    } finally {
                        if (!ready) source.close()
                    }
                }
            }
        }
}
