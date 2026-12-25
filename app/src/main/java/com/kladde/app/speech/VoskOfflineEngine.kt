package com.kladde.app.speech

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.Closeable
import java.io.IOException

/** Native file-stream decoding; never uses Vosk's microphone or remote service helpers. */
internal class VoskOfflineEngine(
    private val installed: (VoskPack) -> VerifiedVoskPack?,
) : OfflineSpeechEngine,
    Closeable {
    override val id = "vosk_local"
    private val modelLock = Any()
    private var cachedPath: String? = null
    private var cachedModel: Model? = null
    private var closed = false

    override suspend fun modelStatus(locale: String): LocalModelStatus =
        withContext(Dispatchers.IO) {
            val release = VoskPack.forLocale(locale) ?: return@withContext LocalModelStatus.Unavailable
            val model = installed(release) ?: return@withContext LocalModelStatus.NotInstalled(release.approximateArchiveMb)
            if (model.pack != release || !model.directory.isDirectory) return@withContext LocalModelStatus.Unavailable
            try {
                LibVosk.setLogLevel(LogLevel.WARNINGS)
                LocalModelStatus.Ready
            } catch (_: LinkageError) {
                LocalModelStatus.Unavailable
            }
        }

    override suspend fun recognize(
        locale: String,
        recording: RecordingPcm,
    ): String? =
        withContext(Dispatchers.IO) {
            val release = VoskPack.forLocale(locale) ?: throw IOException("Unsupported speech model language")
            val pack = installed(release)?.takeIf { it.pack == release } ?: throw IOException("Speech model unavailable")
            val chunks = StringBuilder()
            val buffer = ByteArray(4_096)

            fun acceptFinal(encoded: String) {
                val text = JSONObject(encoded).optString("text").trim()
                if (text.isEmpty()) return
                if (chunks.length + text.length + 1 > 32_768) throw IOException("Transcript is too large")
                if (chunks.isNotEmpty()) chunks.append(' ')
                chunks.append(text)
            }
            val callerContext = currentCoroutineContext()
            try {
                synchronized(modelLock) {
                    if (closed) throw IOException("Offline recognizer closed")
                    val path = pack.directory.path
                    val model =
                        if (cachedPath == path && cachedModel != null) {
                            checkNotNull(cachedModel)
                        } else {
                            cachedModel?.close()
                            cachedModel = null
                            cachedPath = null
                            Model(path).also {
                                cachedModel = it
                                cachedPath = path
                            }
                        }
                    Recognizer(model, RecordingPcm.SAMPLE_RATE.toFloat()).use { decoder ->
                        while (true) {
                            callerContext.ensureActive()
                            val count = recording.read(buffer)
                            if (count < 0) break
                            if (decoder.acceptWaveForm(buffer, count)) acceptFinal(decoder.result)
                        }
                        callerContext.ensureActive()
                        acceptFinal(decoder.finalResult)
                    }
                }
            } catch (_: LinkageError) {
                throw IOException("Offline recognizer unavailable")
            } finally {
                buffer.fill(0)
            }
            chunks.toString().takeIf(String::isNotEmpty)
        }

    override fun close() {
        synchronized(modelLock) {
            closed = true
            runCatching { cachedModel?.close() }
            cachedModel = null
            cachedPath = null
        }
    }
}
