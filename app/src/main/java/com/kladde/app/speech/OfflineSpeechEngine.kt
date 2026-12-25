package com.kladde.app.speech

internal sealed interface LocalModelStatus {
    data object Ready : LocalModelStatus

    data class NotInstalled(
        val approximateDownloadMb: Int?,
    ) : LocalModelStatus

    data object Unavailable : LocalModelStatus
}

/** A file-input-only decoder. Never captures a microphone or sends recordings elsewhere. */
internal interface OfflineSpeechEngine {
    val id: String

    suspend fun modelStatus(locale: String): LocalModelStatus

    /** A final recognition result, never a partial preview. Null means no speech was found. */
    suspend fun recognize(
        locale: String,
        recording: RecordingPcm,
    ): String?
}
