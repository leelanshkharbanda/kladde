package com.kladde.app.vault

import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.util.UUID

interface VaultMetadataStore {
    fun read(): MetadataReadResult

    fun writeAtomic(metadata: WrappedVaultMetadata)
}

class FileVaultMetadataStore(
    metadataFile: File,
) : VaultMetadataStore {
    private val path = metadataFile.absoluteFile.toPath()
    private val createdMarker = metadataMarker(path)
    private val json = Json { encodeDefaults = true }

    override fun read(): MetadataReadResult {
        return try {
            val bytes = Files.newInputStream(path).use { it.readNBytes(MAX_METADATA_BYTES + 1) }
            require(bytes.size <= MAX_METADATA_BYTES)
            val contents = bytes.decodeToString()
            if (contents == EMPTY_AFTER_FAILED_FIRST_RESTORE) return MetadataReadResult.Missing
            val parsed = json.decodeFromString<WrappedVaultMetadata>(contents)
            require(parsed.formatVersion == 1)
            require(UUID.fromString(parsed.generationId).toString() == parsed.generationId)
            require(parsed.wrappedDbKey.ciphertextBase64.isNotBlank() && parsed.wrappedDbKey.ivBase64.isNotBlank())
            MetadataReadResult.Present(parsed)
        } catch (_: NoSuchFileException) {
            if (Files.notExists(createdMarker)) MetadataReadResult.Missing else MetadataReadResult.Corrupt
        } catch (_: Exception) {
            MetadataReadResult.Corrupt
        }
    }

    override fun writeAtomic(metadata: WrappedVaultMetadata) {
        publishMetadataFile(path, json.encodeToString(metadata).toByteArray(Charsets.UTF_8))
    }

    // Only the durable replacement journal can authorize reverting an interrupted first install.
    internal fun clearFailedFirstRestore() {
        publishMetadataFile(path, EMPTY_AFTER_FAILED_FIRST_RESTORE.encodeToByteArray())
    }

    private companion object {
        const val EMPTY_AFTER_FAILED_FIRST_RESTORE = "{\"emptyAfterFailedFirstRestore\":1}"
        const val MAX_METADATA_BYTES = 4096
    }
}
