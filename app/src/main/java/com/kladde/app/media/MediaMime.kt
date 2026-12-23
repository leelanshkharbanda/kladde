package com.kladde.app.media

import com.kladde.app.database.MediaKind
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

internal const val MEDIA_MIME_PREFIX_BYTES = 256
private const val MAX_MP4_BOXES = 4096
private const val MAX_MP4_MOOV_BYTES = 16L * 1024 * 1024
private val SHARED_MP4_AUDIO_BRANDS = setOf("isom", "mp41", "mp42", "M4A ")

internal fun detectMediaMime(
    bytes: ByteArray,
    size: Int,
    kind: MediaKind,
    declaredMime: String?,
): String? {
    if (size !in 0..bytes.size) return null

    fun prefix(vararg expected: Int) = size >= expected.size && expected.indices.all { bytes[it].toInt() and 0xff == expected[it] }

    fun at(
        offset: Int,
        value: String,
    ) = size >= offset + value.length && value.indices.all { bytes[offset + it].toInt() == value[it].code }

    val detected =
        when {
            prefix(0xff, 0xd8, 0xff) -> "image/jpeg"
            prefix(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) -> "image/png"
            at(0, "RIFF") && at(8, "WEBP") -> "image/webp"
            at(0, "RIFF") && at(8, "WAVE") -> "audio/wav"
            at(0, "OggS") && at(4, "\u0000") -> "audio/ogg"
            at(4, "ftyp") -> isoBaseMediaMime(bytes, size) ?: return null
            else -> return null
        }
    val declared = normalizeDeclaredMime(declaredMime)
    return detected.takeIf {
        it.startsWith("${kind.code}/") &&
            (
                declared == null || declared == "application/octet-stream" || declared == it ||
                    setOf(it, declared) == setOf("image/heic", "image/heif")
            )
    }
}

internal fun isAmbiguousMp4AudioHeader(
    bytes: ByteArray,
    size: Int,
    kind: MediaKind,
    declaredMime: String?,
): Boolean {
    if (kind != MediaKind.AUDIO || size !in 0..bytes.size) return false
    val declared = normalizeDeclaredMime(declaredMime)
    if (declared != null && declared != "application/octet-stream" && declared != "audio/mp4") return false
    val brands = readFtypBrands(bytes, size) ?: return false
    return brands.any { it in SHARED_MP4_AUDIO_BRANDS }
}

internal fun isAudioOnlyMp4(
    channel: SeekableByteChannel,
    fileSize: Long,
    checkActive: () -> Unit = {},
): Boolean {
    if (fileSize < 16L) return false
    var seenMoov = false
    var hasAudio = false
    var hasVideo = false
    var boxesRead = 0
    val headerBuffer = ByteArray(8)

    fun nextBox(
        pos: Long,
        end: Long,
    ): Mp4Box? {
        if (++boxesRead > MAX_MP4_BOXES || end - pos < 8L) return null
        if (!readExact(channel, pos, headerBuffer)) return null
        val rawSize = ByteBuffer.wrap(headerBuffer).int.toLong() and 0xffffffffL
        val type = String(headerBuffer, 4, 4, Charsets.US_ASCII)
        return when (rawSize) {
            0L -> {
                Mp4Box(type, pos + 8L, end)
            }

            1L -> {
                if (end - pos < 16L || !readExact(channel, pos + 8L, headerBuffer)) return null
                val largeSize = ByteBuffer.wrap(headerBuffer).long
                if (largeSize < 16L || largeSize > end - pos) return null
                Mp4Box(type, pos + 16L, pos + largeSize)
            }

            in 8L..(end - pos) -> {
                Mp4Box(type, pos + 8L, pos + rawSize)
            }

            else -> {
                null
            }
        }
    }

    fun inspectContainer(
        start: Long,
        end: Long,
        onBox: (Mp4Box) -> Boolean,
    ): Boolean {
        var pos = start
        while (pos < end) {
            checkActive()
            val box = nextBox(pos, end) ?: return false
            if (!onBox(box)) return false
            pos = box.end
        }
        return true
    }

    val handler = ByteArray(4)
    val ok =
        inspectContainer(0L, fileSize) { top ->
            if (top.type != "moov") return@inspectContainer true
            if (seenMoov || top.end - top.payloadStart > MAX_MP4_MOOV_BYTES) return@inspectContainer false
            seenMoov = true
            inspectContainer(top.payloadStart, top.end) { moovChild ->
                if (moovChild.type != "trak") return@inspectContainer true
                inspectContainer(moovChild.payloadStart, moovChild.end) { trakChild ->
                    if (trakChild.type != "mdia") return@inspectContainer true
                    inspectContainer(trakChild.payloadStart, trakChild.end) { mdiaChild ->
                        if (mdiaChild.type != "hdlr") return@inspectContainer true
                        if (mdiaChild.end - mdiaChild.payloadStart < 12L) return@inspectContainer false
                        if (!readExact(channel, mdiaChild.payloadStart + 8L, handler)) return@inspectContainer false
                        when (String(handler, Charsets.US_ASCII)) {
                            "soun" -> hasAudio = true
                            "vide" -> hasVideo = true
                        }
                        true
                    }
                }
            }
        }
    return ok && seenMoov && hasAudio && !hasVideo
}

private data class Mp4Box(
    val type: String,
    val payloadStart: Long,
    val end: Long,
)

private fun readExact(
    channel: SeekableByteChannel,
    position: Long,
    target: ByteArray,
): Boolean {
    channel.position(position)
    val buffer = ByteBuffer.wrap(target)
    while (buffer.hasRemaining()) {
        if (channel.read(buffer) <= 0) return false
    }
    return true
}

private fun normalizeDeclaredMime(declaredMime: String?): String? =
    when (val mime = declaredMime?.substringBefore(';')?.trim()?.lowercase()) {
        "audio/x-wav", "audio/wave" -> "audio/wav"
        "audio/m4a", "audio/x-m4a" -> "audio/mp4"
        "image/jpg" -> "image/jpeg"
        else -> mime
    }

private fun readFtypBrands(
    bytes: ByteArray,
    size: Int,
): List<String>? {
    // Read complete brands from the first box only. Offset 12 is a version, not a brand.
    if (size < 16 || String(bytes, 4, 4, Charsets.US_ASCII) != "ftyp") return null
    val boxSize = ByteBuffer.wrap(bytes).int
    if (boxSize !in 16..minOf(size, MEDIA_MIME_PREFIX_BYTES) || boxSize % 4 != 0) return null
    val major = String(bytes, 8, 4, Charsets.US_ASCII)
    val compatible = (16 until boxSize step 4).map { String(bytes, it, 4, Charsets.US_ASCII) }
    return listOf(major) + compatible
}

private fun isoBaseMediaMime(
    bytes: ByteArray,
    size: Int,
): String? {
    val brands = readFtypBrands(bytes, size) ?: return null
    val major = brands.first()
    // isom/mp42 are shared by audio and video. Header-only checks accept only the explicit M4A major brand.
    when (major) {
        "M4A " -> return "audio/mp4"
        "avif" -> return "image/avif"
        "heic", "heix" -> return "image/heic"
    }
    val compatible = brands.drop(1)
    return when {
        "avif" in compatible -> "image/avif"
        compatible.any { it == "heic" || it == "heix" } -> "image/heic"
        major == "mif1" || "mif1" in compatible -> "image/heif"
        else -> null
    }
}
