package com.kladde.app.speech

import android.content.res.AssetManager
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** The small audit manifests are bundled; the model weights are not. Missing or invalid audits are unavailable. */
internal class VoskAuditCatalog(
    private val assets: AssetManager,
) {
    fun auditedModels(): List<AuditedVoskArchive> = VoskPack.entries.mapNotNull(::read)

    private fun read(pack: VoskPack): AuditedVoskArchive? =
        try {
            val bytes = assets.open("offline-speech/${pack.locale}.json").use { it.readNBytes(MAX_AUDIT_BYTES + 1) }
            if (bytes.size > MAX_AUDIT_BYTES) {
                null
            } else {
                run {
                    val root = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
                    require(root.getString("locale") == pack.locale && root.getString("release") == pack.release)
                    require(root.getString("source") == "https://alphacephei.com/vosk/models/${pack.release}.zip")
                    require(root.getString("license") == "Apache-2.0")
                    val zip = root.getJSONObject("archive")
                    val files = root.getJSONObject("files")
                    require(files.length() in 1..256)
                    val audited =
                        buildMap {
                            for (name in files.keys()) {
                                val file = files.getJSONObject(name)
                                put(name, ApprovedModelFile(file.getLong("bytes"), file.getString("sha256")))
                            }
                        }
                    require(audited.values.sumOf(ApprovedModelFile::bytes) == root.getLong("decompressed_bytes"))
                    AuditedVoskArchive(pack, zip.getLong("bytes"), zip.getString("sha256"), audited)
                }
            }
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private companion object {
        const val MAX_AUDIT_BYTES = 96 * 1024
    }
}
