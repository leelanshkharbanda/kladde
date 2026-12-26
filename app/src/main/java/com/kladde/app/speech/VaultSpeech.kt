package com.kladde.app.speech

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.vault.VaultSession
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Only the models are app-wide; attempts and text belong to the single open vault. */
internal class VaultSpeech(
    context: Context,
    private val vault: VaultSession,
    database: KladdeDatabase,
    auditedModels: List<AuditedVoskArchive> = VoskAuditCatalog(context.assets).auditedModels(),
    isExternalAttemptActive: (mediaId: String, attemptId: String?) -> Boolean = { _, _ -> false },
) {
    private data class CachedPack(
        val verified: VerifiedVoskPack,
        val metadata: Map<String, Pair<Long, Long>>,
    )

    private val root = File(context.noBackupFilesDir, "offline-speech-models")
    private val audits = auditedModels.associateBy(AuditedVoskArchive::pack)
    private val verifiedCache = ConcurrentHashMap<VoskPack, CachedPack>()
    val importer = VoskModelImport(root)
    private val engine = VoskOfflineEngine(::verifiedPack).also(vault::registerResource)
    val transcriptions =
        LocalTranscriptions(
            vault = vault,
            database = database,
            engine = engine,
            isExternalAttemptActive = isExternalAttemptActive,
        )

    private fun verifiedPack(pack: VoskPack): VerifiedVoskPack? {
        val audit = audits[pack] ?: return null
        val cached = verifiedCache[pack]
        if (cached != null) {
            val currentMeta = runCatching { VerifiedVoskPack.snapshotMetadata(pack, root, audit.files) }.getOrNull()
            if (currentMeta != null && currentMeta == cached.metadata) return cached.verified
            verifiedCache.remove(pack, cached)
        }
        val verified = VerifiedVoskPack.verify(pack, root, audit.files) ?: return null
        val meta = runCatching { VerifiedVoskPack.snapshotMetadata(pack, root, audit.files) }.getOrNull()
        if (meta != null) verifiedCache[pack] = CachedPack(verified, meta)
        return verified
    }

    val isOpen: Boolean get() = vault.isOpen

    fun audit(pack: VoskPack) = audits[pack]
}

@Composable
internal fun PublishedClipTranscript(
    speech: VaultSpeech,
    entryId: String,
    linkedRecordingId: String,
    isExternalEngine: (String?) -> Boolean = { false },
    externalStatus: (@Composable (TranscriptEntity?) -> String?)? = null,
    externalControls: (@Composable (row: TranscriptEntity?, active: Boolean, localActive: Boolean, showControls: Boolean) -> Unit)? = null,
    pickedOfflineModel: PickedOfflineModel? = null,
    onChooseOfflineModel: (entryId: String, linkedRecordingId: String, pack: VoskPack) -> Boolean = { _, _, _ -> false },
    onClearPickedOfflineModel: (PickedOfflineModel) -> Unit = {},
) {
    val recording = remember(entryId, linkedRecordingId) { SpeechRecording(entryId, linkedRecordingId) }
    var model by remember(speech, recording) { mutableStateOf<AuditedVoskArchive?>(null) }
    var modelRevision by remember(speech, recording) { mutableIntStateOf(0) }
    val matchingPick =
        pickedOfflineModel?.takeIf {
            it.entryId == entryId && it.linkedRecordingId == linkedRecordingId
        }
    val matchingAudit = matchingPick?.let { speech.audit(it.pack) }
    LaunchedEffect(matchingPick, matchingAudit, speech.isOpen) {
        if (matchingPick != null) {
            if (!speech.isOpen || matchingAudit == null) {
                onClearPickedOfflineModel(matchingPick)
            } else if (matchingPick.uri == null) {
                model = matchingAudit
                onClearPickedOfflineModel(matchingPick)
            }
        }
    }
    LocalTranscriptPanel(
        speech.transcriptions,
        recording,
        modelRevision = modelRevision,
        mayProvideModel = { speech.audit(it) != null },
        onProvideModel = { pack -> model = speech.audit(pack) },
        isExternalEngine = isExternalEngine,
        externalStatus = externalStatus,
        externalControls = externalControls,
    )
    val selected = model ?: matchingAudit
    if (selected != null && speech.isOpen) {
        val selectedPick = matchingPick?.takeIf { it.pack == selected.pack }
        val pendingPick = selectedPick?.takeIf { it.uri != null }
        OfflineModelConsent(
            audit = selected,
            importer = speech.importer,
            stillCurrent = { speech.isOpen && (model == selected || matchingAudit == selected) },
            onChooseZip = { onChooseOfflineModel(entryId, linkedRecordingId, selected.pack) },
            onInstalled = {
                model = null
                modelRevision++
            },
            onDismiss = {
                model = null
                selectedPick?.let(onClearPickedOfflineModel)
            },
            pickedUri = pendingPick?.uri,
            onConsumePickedUri = {
                model = selected
                pendingPick?.let(onClearPickedOfflineModel)
            },
        )
    }
}
