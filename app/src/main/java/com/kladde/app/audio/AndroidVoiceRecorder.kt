package com.kladde.app.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.kladde.app.audio.VoiceRecording.Read

internal class AndroidVoiceRecorder private constructor(
    private val device: AudioRecord,
    onSilenced: () -> Unit,
) : VoiceRecording {
    private val callback =
        object : AudioManager.AudioRecordingCallback() {
            private val sessionId = device.audioSessionId

            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                if (configs.hasSilencedRecording(sessionId, { it.clientAudioSessionId }, { it.isClientSilenced })) {
                    onSilenced()
                }
            }
        }
    private var pcm: VoicePcm? = VoicePcm()

    @Synchronized
    override fun read(): Read {
        val buffer = pcm ?: return Read.ENDED
        if (buffer.full) return Read.FULL
        val count =
            buffer.readFrom { bytes, offset, take ->
                device.read(bytes, offset, take, AudioRecord.READ_NON_BLOCKING)
            }
        if (count < 0 || count % 2 != 0) return Read.ERROR
        return when {
            count == 0 -> Read.IDLE
            buffer.full -> Read.FULL
            else -> Read.ACTIVE
        }
    }

    @Synchronized
    override fun durationMs(): Long = pcm?.durationMs ?: 0

    @Synchronized
    override fun finish(keep: Boolean): VoiceTake? {
        val buffer = pcm ?: return null
        pcm = null
        runCatching { device.unregisterAudioRecordingCallback(callback) }
        runCatching { device.stop() }
        runCatching { device.release() }
        return buffer.finish(keep)
    }

    companion object {
        fun hasPermission(context: Context) =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED

        @SuppressLint("MissingPermission")
        fun start(
            context: Context,
            onSilenced: () -> Unit,
            activate: (AndroidVoiceRecorder, () -> Unit) -> Boolean,
        ): AndroidVoiceRecorder {
            check(hasPermission(context))
            val format =
                AudioFormat
                    .Builder()
                    .setSampleRate(VOICE_SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            val minimum =
                AudioRecord.getMinBufferSize(
                    VOICE_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
            check(minimum > 0)
            val device =
                AudioRecord
                    .Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(minimum * 2)
                    .build()
            var recorder: AndroidVoiceRecorder? = null
            try {
                check(device.state == AudioRecord.STATE_INITIALIZED)
                val candidate = AndroidVoiceRecorder(device, onSilenced)
                recorder = candidate
                device.registerAudioRecordingCallback(context.mainExecutor, candidate.callback)
                check(
                    activate(candidate) {
                        device.startRecording()
                        check(device.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    },
                )
                return candidate
            } catch (failure: Throwable) {
                if (recorder != null) {
                    recorder.finish(keep = false)
                } else {
                    runCatching { device.release() }
                }
                throw failure
            }
        }
    }
}

internal inline fun <T> Iterable<T>.hasSilencedRecording(
    sessionId: Int,
    clientSessionId: (T) -> Int,
    isClientSilenced: (T) -> Boolean,
): Boolean = sessionId > 0 && any { clientSessionId(it) == sessionId && isClientSilenced(it) }
