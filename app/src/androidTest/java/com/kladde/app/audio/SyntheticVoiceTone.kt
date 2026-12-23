package com.kladde.app.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

internal fun syntheticVoiceTone(
    durationMs: Int,
    hz: Double,
): VoiceTake {
    val frames = durationMs * VOICE_SAMPLE_RATE / 1_000
    val pcm = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
    repeat(frames) { frame ->
        pcm.putShort((4_000 * sin(2 * PI * hz * frame / VOICE_SAMPLE_RATE)).toInt().toShort())
    }
    return VoiceTake(pcm.array(), pcm.capacity())
}
