package com.kladde.app.restore

import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.MetadataReadResult
import com.kladde.app.vault.WrappedVaultMetadata
import com.kladde.app.vault.publishMetadataFile
import com.kladde.app.vault.syncDirectory
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException

internal class FileGenerationSelection(
    directory: File,
    private val metadata: FileVaultMetadataStore,
) : GenerationSelection {
    private val journal = File(directory, "restore-install.json").toPath()
    private val json = Json { encodeDefaults = true }

    override fun selected(): WrappedVaultMetadata? =
        when (val read = metadata.read()) {
            MetadataReadResult.Missing -> null
            MetadataReadResult.Corrupt -> error("Cannot determine the selected journal")
            is MetadataReadResult.Present -> read.metadata
        }

    override fun plan(): ReplacementPlan? {
        val bytes =
            try {
                Files.newInputStream(journal).use { it.readNBytes(MAX_PLAN_BYTES + 1) }
            } catch (_: NoSuchFileException) {
                return null
            }
        require(bytes.size <= MAX_PLAN_BYTES)
        return json.decodeFromString<ReplacementPlan>(bytes.decodeToString()).also {
            it.previous?.requireCanonicalGeneration()
            it.candidate.requireCanonicalGeneration()
        }
    }

    override fun prepare(value: ReplacementPlan) {
        check(plan() == null)
        publishMetadataFile(journal, json.encodeToString(value).encodeToByteArray())
    }

    override fun recordRollback(value: ReplacementPlan) {
        check(plan() == value)
        publishMetadataFile(journal, json.encodeToString(value.copy(rollbackInProgress = true)).encodeToByteArray())
    }

    override fun publish(value: WrappedVaultMetadata?) {
        if (value == null) metadata.clearFailedFirstRestore() else metadata.writeAtomic(value)
    }

    override fun finish() {
        if (Files.deleteIfExists(journal)) syncDirectory(journal.parent)
    }

    private fun WrappedVaultMetadata.requireCanonicalGeneration() {
        require(
            java.util.UUID
                .fromString(generationId)
                .toString() == generationId,
        )
        require(formatVersion == 1 && wrappedDbKey.ciphertextBase64.isNotBlank() && wrappedDbKey.ivBase64.isNotBlank())
    }

    private companion object {
        const val MAX_PLAN_BYTES = 12_288
    }
}
