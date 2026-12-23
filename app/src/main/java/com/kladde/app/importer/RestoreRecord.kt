package com.kladde.app.importer

import com.kladde.app.backup.BackupCollection
import com.kladde.app.backup.BackupRecordPlan
import com.kladde.app.backup.backupRecordQueries
import com.kladde.app.composer.icuGraphemeBoundaries
import com.kladde.app.database.JournalRules
import com.kladde.app.database.PlaceSource
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.TextSelection
import com.kladde.app.settings.PortablePreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.time.ZoneId

private const val MAX_SUPPORTED_DRAFT_PAYLOAD = 2
internal val restoreJson =
    Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
    }

internal class RestoreRecord(
    val kind: BackupCollection,
    val row: JsonObject,
) {
    private val plan = backupRecordQueries[kind]

    fun identity(): String {
        if (kind == BackupCollection.Preferences || kind == BackupCollection.Profile) return "singleton"
        val fields =
            when (kind) {
                BackupCollection.Place -> listOf("entry_id")
                BackupCollection.DraftMedia -> listOf("draft_id", "position")
                BackupCollection.EntryMedia -> listOf("entry_id", "position")
                BackupCollection.Transcript -> listOf("media_id")
                BackupCollection.Mention, BackupCollection.TagSpan -> listOf("entry_id", "start_u16")
                BackupCollection.EntryTag -> listOf("entry_id", "tag_id")
                else -> listOf("id")
            }
        return fields.joinToString(":") { key ->
            if (key == "position" || key == "start_u16") {
                int(key).also { rejectUnless(it >= 0) }.toString()
            } else {
                id(key)
            }
        }
    }

    fun validate() {
        try {
            if (kind == BackupCollection.Preferences) {
                restoreJson.decodeFromJsonElement(PortablePreferences.serializer(), row)
                return
            }
            val fields = checkNotNull(plan).fields()
            rejectUnless(row.keys.all { key -> fields.any { it.first() == key } })
            fields.forEach { field ->
                val key = field.first()
                if (key.endsWith("_id") && key != "zone_id") textOrNull(key)?.let { rejectUnless(portableId.matches(it)) }
            }
            identity()
            when (kind) {
                BackupCollection.Entry -> {
                    EntryMoment(long("occurred_ms"), text("zone_id"), int("offset_sec"), text("local_day"), int("minute"))
                    text("body")
                    JournalRules.validateMood(numberOrNull("mood")?.also { rejectUnless(it in 1..5) }?.toInt())
                    rejectUnless(long("revision") > 0)
                    listOf("manual_time", "manual_place").forEach { rejectUnless((numberOrNull(it) ?: 0) in 0..1) }
                }

                BackupCollection.Place -> {
                    val lat = numberOrNull("lat_e7")
                    val lon = numberOrNull("lon_e7")
                    val accuracy = realOrNull("accuracy_m")?.toFloat()
                    rejectUnless((lat == null) == (lon == null) && PlaceSource.entries.any { it.code == text("source") })
                    if (lat == null || lon == null) {
                        rejectUnless(!textOrNull("label").isNullOrBlank() && accuracy == null)
                    } else {
                        rejectUnless(lat in -900_000_000..900_000_000 && lon in -1_800_000_000..1_800_000_000)
                        JournalRules.validateCoordinates(lat.toInt(), lon.toInt(), accuracy)
                    }
                }

                BackupCollection.Draft -> {
                    val target = textOrNull("target_id")
                    val parent = textOrNull("parent_id")
                    val slot = text("slot")
                    rejectUnless(int("payload_version") in 1..MAX_SUPPORTED_DRAFT_PAYLOAD && long("revision") >= 0)
                    rejectUnless(
                        when {
                            target != null -> parent == null && slot == "edit:$target" && long("base_revision") > 0
                            parent != null -> slot == "reply:$parent" && numberOrNull("base_revision") == null
                            else -> slot == "new" && numberOrNull("base_revision") == null
                        },
                    )
                    val payload = restoreJson.decodeFromString(DraftPayload.serializer(), text("payload"))
                    val spans = payload.mentions.map { it.span } + payload.tags.flatMap { it.spans }
                    JournalRules.validateNonOverlappingSpans(payload.body, spans.map { it.start until it.end })
                    val boundaries = icuGraphemeBoundaries(payload.body)
                    rejectUnless(spans.all { boundaries(it.start) && boundaries(it.end) })
                }

                BackupCollection.Media -> {
                    rejectUnless(long("byte_count") > 0 && text("mime").isNotBlank())
                    when (text("kind")) {
                        "image" -> {
                            rejectUnless(int("width_px") > 0 && int("height_px") > 0 && numberOrNull("duration_ms") == null)
                        }

                        "audio" -> {
                            rejectUnless(long("duration_ms") > 0 && numberOrNull("width_px") == null && numberOrNull("height_px") == null)
                        }

                        else -> {
                            rejectUnless(false)
                        }
                    }
                }

                BackupCollection.Transcript -> {
                    rejectUnless(text("state") == "complete" && text("text").isNotBlank())
                }

                BackupCollection.Profile -> {
                    rejectUnless(int("singleton") == 1 && text("name").isNotBlank())
                }

                BackupCollection.Person -> {
                    rejectUnless(JournalRules.normalizeHandleKey(text("handle")) == text("handle_key"))
                }

                BackupCollection.NoteCategory -> {
                    rejectUnless(JournalRules.normalizeKey(text("name")) == text("name_key") && int("position") >= 0)
                }

                BackupCollection.PersonNote -> {
                    rejectUnless(text("body").isNotBlank())
                }

                BackupCollection.PersonNoteDraft -> {
                    TextSelection(int("anchor"), int("focus")).validate(text("body"))
                    rejectUnless(long("revision") >= 0 && ((textOrNull("target_id") == null) == (numberOrNull("base_updated_ms") == null)))
                }

                BackupCollection.Tag -> {
                    rejectUnless(JournalRules.normalizeTagKey(text("name")) == text("name_key"))
                }

                BackupCollection.EntryTag -> {
                    rejectUnless(int("position") >= 0 && int("picked") in 0..1)
                }

                BackupCollection.Mention, BackupCollection.TagSpan -> {
                    rejectUnless(int("end_u16") > int("start_u16"))
                }

                BackupCollection.Visit -> {
                    ZoneId.of(text("zone_id"))
                    rejectUnless(long("end_ms") > long("start_ms"))
                    JournalRules.validateCoordinates(int("lat_e7"), int("lon_e7"), realOrNull("accuracy_m")?.toFloat())
                    rejectUnless((realOrNull("accuracy_m") ?: -1.0) >= 150)
                }

                BackupCollection.Reminder -> {
                    JournalRules.validateReminder(int("minute"), int("weekdays"))
                }

                BackupCollection.DraftMedia, BackupCollection.EntryMedia, BackupCollection.Preferences -> {
                    Unit
                }
            }
            args()
        } catch (failure: RestoreRejected) {
            throw failure
        } catch (_: Exception) {
            throw RestoreRejected(RestoreIssue.INVALID_CONTENT)
        }
    }

    fun args(): Array<Any?> =
        checkNotNull(plan)
            .fields()
            .map { field ->
                val key = field.first()
                when {
                    kind == BackupCollection.Reminder && key == "enabled" -> 0L
                    kind == BackupCollection.Transcript && (key == "attempt_id" || key == "error_code") -> null
                    field.getOrNull(1) == "int" -> numberOrNull(key) ?: if (key in setOf("manual_time", "manual_place")) 0L else null
                    field.getOrNull(1) == "real" -> realOrNull(key)
                    else -> textOrNull(key)
                }
            }.toTypedArray()

    fun text(key: String): String = textOrNull(key) ?: throw RestoreRejected(RestoreIssue.INVALID_CONTENT)

    fun textOrNull(key: String): String? =
        primitive(key)?.let {
            rejectUnless(it.isString)
            it.content
        }

    fun id(key: String): String = text(key).also { rejectUnless(portableId.matches(it)) }

    fun numberOrNull(key: String): Long? =
        primitive(key)?.let {
            rejectUnless(!it.isString)
            it.longOrNull ?: throw RestoreRejected(RestoreIssue.INVALID_CONTENT)
        }

    fun long(key: String): Long = numberOrNull(key) ?: throw RestoreRejected(RestoreIssue.INVALID_CONTENT)

    fun int(key: String): Int = long(key).also { rejectUnless(it in Int.MIN_VALUE..Int.MAX_VALUE) }.toInt()

    private fun realOrNull(key: String): Double? =
        primitive(key)?.let {
            rejectUnless(!it.isString)
            it.doubleOrNull?.takeIf(Double::isFinite) ?: throw RestoreRejected(RestoreIssue.INVALID_CONTENT)
        }

    private fun primitive(key: String): JsonPrimitive? =
        when (val value = row[key]) {
            null, JsonNull -> null
            is JsonPrimitive -> value
            else -> throw RestoreRejected(RestoreIssue.INVALID_CONTENT)
        }
}

internal fun BackupRecordPlan.fields(): List<List<String>> = parsedColumns
