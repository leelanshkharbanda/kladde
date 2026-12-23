package com.kladde.app.reminders

import com.kladde.app.database.DaySourceDao
import com.kladde.app.database.ReminderEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

internal class ReminderRepository(
    private val dao: DaySourceDao,
    private val onSynced: (previous: List<ReminderSchedule>, current: List<ReminderSchedule>) -> Unit = { _, _ -> },
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    fun observeReminders(): Flow<List<ReminderSchedule>> = dao.observeReminders().map { rows -> rows.map(::toSchedule) }

    suspend fun getAllReminders(): List<ReminderSchedule> = dao.getAllReminders().map(::toSchedule)

    suspend fun save(
        id: String?,
        minute: Int,
        weekdays: Int,
        enabled: Boolean,
    ): ReminderSchedule {
        ReminderRules.validate(minute, weekdays)
        val previous = getAllReminders()
        val existing = id?.let { target -> previous.firstOrNull { it.id == target } }
        val timestamp = nowMs()
        val entity =
            if (existing == null) {
                ReminderEntity(
                    id = id ?: newId(),
                    minute = minute,
                    weekdays = weekdays,
                    enabled = if (enabled) 1 else 0,
                    revision = 1,
                    createdMs = timestamp,
                    updatedMs = timestamp,
                )
            } else {
                ReminderEntity(
                    id = existing.id,
                    minute = minute,
                    weekdays = weekdays,
                    enabled = if (enabled) 1 else 0,
                    revision = ReminderRules.nextRevision(existing.revision),
                    createdMs = existing.createdMs,
                    updatedMs = timestamp,
                )
            }
        dao.upsertReminder(entity)
        val current = getAllReminders()
        onSynced(previous, current)
        return toSchedule(entity)
    }

    suspend fun setEnabled(
        id: String,
        enabled: Boolean,
    ): ReminderSchedule? {
        val existing = getAllReminders().firstOrNull { it.id == id } ?: return null
        if (existing.enabled == enabled) return existing
        return save(
            id = existing.id,
            minute = existing.minute,
            weekdays = existing.weekdays,
            enabled = enabled,
        )
    }

    suspend fun delete(id: String): ReminderSchedule? {
        val previous = getAllReminders()
        val existing = previous.firstOrNull { it.id == id } ?: return null
        dao.deleteReminderById(id)
        val current = getAllReminders()
        onSynced(previous, current)
        return existing
    }

    suspend fun syncCurrent(): List<ReminderSchedule> {
        val current = getAllReminders()
        onSynced(current, current)
        return current
    }

    companion object {
        fun toSchedule(entity: ReminderEntity): ReminderSchedule =
            ReminderSchedule(
                id = entity.id,
                minute = entity.minute,
                weekdays = entity.weekdays,
                enabled = entity.enabled != 0,
                revision = entity.revision,
                createdMs = entity.createdMs,
                updatedMs = entity.updatedMs,
            )
    }
}
