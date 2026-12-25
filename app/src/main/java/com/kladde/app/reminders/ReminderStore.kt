package com.kladde.app.reminders

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class MinimalReminderRecord(
    val id: String,
    val minute: Int,
    val weekdays: Int,
    val enabled: Boolean,
    val revision: Int,
)

/**
 * Credential-protected minimal mirror containing only opaque reminder IDs,
 * local minute, weekday mask, enabled flag and revision.
 * Never stores journal text, titles, snippets, or inline replies.
 */
internal object ReminderMirrorCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(schedules: List<ReminderSchedule>): String = json.encodeToString(schedules.map(ReminderSchedule::minimalRecord))

    fun decode(raw: String?): List<ReminderSchedule> {
        if (raw.isNullOrBlank()) return emptyList()
        val parsed =
            runCatching { json.decodeFromString<List<MinimalReminderRecord>>(raw) }
                .getOrNull() ?: return emptyList()
        return parsed
            .filter {
                it.id.isNotBlank() &&
                    ReminderRules.isValidMinute(it.minute) &&
                    ReminderRules.isValidWeekdays(it.weekdays) &&
                    it.revision > 0
            }.map {
                ReminderSchedule(
                    id = it.id,
                    minute = it.minute,
                    weekdays = it.weekdays,
                    enabled = it.enabled,
                    revision = it.revision,
                    createdMs = 0L,
                    updatedMs = 0L,
                )
            }
    }
}

private fun ReminderSchedule.minimalRecord() = MinimalReminderRecord(id, minute, weekdays, enabled, revision)

internal fun changedReminderIds(
    previous: List<ReminderSchedule>,
    current: List<ReminderSchedule>,
): Set<String> {
    val before = previous.associate { it.id to it.minimalRecord() }
    val after = current.associate { it.id to it.minimalRecord() }
    return (before.keys + after.keys).filterTo(mutableSetOf()) { before[it] != after[it] }
}

internal fun syncReminderProjection(
    previous: List<ReminderSchedule>,
    current: List<ReminderSchedule>,
    persist: (List<ReminderSchedule>) -> Unit,
    cancel: (ReminderSchedule) -> Unit,
    dismiss: (String) -> Unit,
    reschedule: (ReminderSchedule) -> Unit,
) {
    val changed = changedReminderIds(previous, current)
    if (changed.isEmpty()) return

    persist(current)
    val active = current.filter { it.enabled }.associateBy { it.id }
    for (old in previous) {
        if (old.id !in changed) continue
        val replacement = active[old.id]
        if (replacement?.revision != old.revision) cancel(old)
        if (replacement == null) dismiss(old.id)
    }
    for (schedule in current) {
        if (schedule.id in changed) reschedule(schedule)
    }
}

internal class ReminderScheduleMirror(
    context: Context,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadAll(): List<ReminderSchedule> = ReminderMirrorCodec.decode(prefs.getString(KEY_SCHEDULES, null))

    fun find(id: String): ReminderSchedule? = loadAll().firstOrNull { it.id == id }

    fun saveAll(schedules: List<ReminderSchedule>) {
        prefs.edit().putString(KEY_SCHEDULES, ReminderMirrorCodec.encode(schedules)).commit()
    }

    companion object {
        private const val PREFS_NAME = "kladde_reminder_schedules"
        private const val KEY_SCHEDULES = "schedules"
    }
}
