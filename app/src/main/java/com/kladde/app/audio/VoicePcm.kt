package com.kladde.app.audio

internal class VoicePcm {
    private var bytes = ByteArray(0)
    private var used = 0
    val full get() = used == VOICE_PCM_LIMIT
    val durationMs get() = used * 1_000L / (VOICE_SAMPLE_RATE * 2)

    fun readFrom(read: (ByteArray, Int, Int) -> Int): Int {
        val count = minOf(4_096, VOICE_PCM_LIMIT - used)
        if (count == 0) return 0
        if (used + count > bytes.size) {
            val previous = bytes
            bytes = previous.copyOf(maxOf(used + count, previous.size * 2).coerceAtMost(VOICE_PCM_LIMIT))
            previous.fill(0)
        }
        val readCount = read(bytes, used, count)
        if (readCount in 1..count && readCount % 2 == 0) used += readCount
        return if (readCount > count) -1 else readCount
    }

    fun finish(keep: Boolean): VoiceTake? {
        val take = if (keep && used >= 32) VoiceTake(bytes, used) else null
        if (take == null) bytes.fill(0)
        bytes = ByteArray(0)
        used = 0
        return take
    }
}
