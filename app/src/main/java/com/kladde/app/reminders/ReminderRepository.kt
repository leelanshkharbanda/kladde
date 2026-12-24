package com.kladde.app.reminders

import com.kladde.app.database.DaySourceDao
import com.kladde.app.database.ReminderEntity
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

internal class ReminderRepository(
    private val dao: DaySourceDao,
    private val onSynced: suspend (List<ReminderSchedule>) -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val mutations = Mutex()

    fun observeReminders(): Flow<List<ReminderSchedule>> = dao.observeReminders().map { rows -> rows.map(::toSchedule) }

    suspend fun getAllReminders(): List<ReminderSchedule> = dao.getAllReminders().map(::toSchedule)

    suspend fun save(
        id: String?,
        minute: Int,
        weekdays: Int,
        enabled: Boolean,
    ): ReminderSchedule =
        mutations.withLock {
            save(getAllReminders(), id, minute, weekdays, enabled)
        }

    private suspend fun save(
        previous: List<ReminderSchedule>,
        id: String?,
        minute: Int,
        weekdays: Int,
        enabled: Boolean,
    ): ReminderSchedule {
        ReminderRules.validate(minute, weekdays)
        val existing = previous.firstOrNull { it.id == id }
        val timestamp = nowMs()
        val entity =
            ReminderEntity(
                id = id ?: newId(),
                minute = minute,
                weekdays = weekdays,
                enabled = if (enabled) 1 else 0,
                revision = existing?.let { ReminderRules.nextRevision(it.revision) } ?: 1,
                createdMs = existing?.createdMs ?: timestamp,
                updatedMs = timestamp,
            )
        val saved = toSchedule(entity)
        commit(previous.filterNot { it.id == saved.id } + saved) { dao.upsertReminder(entity) }
        return saved
    }

    suspend fun setEnabled(
        id: String,
        enabled: Boolean,
    ): ReminderSchedule? =
        mutations.withLock {
            val previous = getAllReminders()
            val existing = previous.firstOrNull { it.id == id } ?: return@withLock null
            if (existing.enabled == enabled) return@withLock existing
            save(previous, existing.id, existing.minute, existing.weekdays, enabled)
        }

    suspend fun delete(id: String): ReminderSchedule? =
        mutations.withLock {
            val previous = getAllReminders()
            val existing = previous.firstOrNull { it.id == id } ?: return@withLock null
            commit(previous.filterNot { it.id == id }) { dao.deleteReminderById(id) }
            existing
        }

    suspend fun syncCurrent() = mutations.withLock { onSynced(getAllReminders()) }

    private suspend fun commit(
        current: List<ReminderSchedule>,
        write: suspend () -> Unit,
    ) {
        currentCoroutineContext().ensureActive()
        // Leaving Settings can cancel the caller after Room commits but before the mirror is written.
        withContext(NonCancellable) {
            write()
            onSynced(current)
        }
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
