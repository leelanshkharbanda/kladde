package com.kladde.app.events

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Intent
import android.database.Cursor
import android.database.SQLException
import android.database.StaleDataException
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal class AndroidCalendarProvider(
    private val resolver: ContentResolver,
) : CalendarProvider {
    override suspend fun visibleCalendars(): List<VisibleCalendar>? =
        cancellable { signal ->
            resolver
                .query(
                    Calendars.CONTENT_URI,
                    arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME),
                    "${Calendars.VISIBLE} = ?",
                    arrayOf("1"),
                    Calendars._ID,
                    signal,
                )?.use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            val id = cursor.getLong(0)
                            if (id > 0) add(VisibleCalendar(CalendarId(id), cursor.getString(1)))
                        }
                    }
                }
        }

    override suspend fun instances(
        range: CalendarRange,
        selected: Set<CalendarId>,
        occurrence: CalendarOccurrenceId?,
    ): List<CalendarInstance>? =
        cancellable { signal ->
            val uri =
                Instances.CONTENT_URI
                    .buildUpon()
                    .apply {
                        ContentUris.appendId(this, range.start.toEpochMilli())
                        ContentUris.appendId(this, range.endExclusive.toEpochMilli())
                    }.build()
            val all = mutableListOf<CalendarInstance>()
            for (ids in selected.chunked(400)) {
                val markers = ids.joinToString(",") { "?" }
                val where = "${Calendars.VISIBLE} = ? AND ${Events.CALENDAR_ID} IN ($markers)"
                val scopeArgs = listOf("1") + ids.map { it.value.toString() }
                val (filter, args) =
                    if (occurrence == null) {
                        where to scopeArgs
                    } else {
                        val identity =
                            "((${Instances.EVENT_ID} = ? AND ${Instances.BEGIN} = ?) OR " +
                                "(${Events.ORIGINAL_ID} = ? AND ${Events.ORIGINAL_INSTANCE_TIME} = ?))"
                        val key = listOf(occurrence.eventId.toString(), occurrence.occurrenceStartMs.toString())
                        "$where AND $identity" to scopeArgs + key + key
                    }
                val found =
                    resolver
                        .query(uri, instanceColumns, filter, args.toTypedArray(), null, signal)
                        ?.use(::readInstances) ?: return@cancellable null
                all += found
            }
            all
        }

    private fun readInstances(cursor: Cursor): List<CalendarInstance> =
        buildList {
            while (cursor.moveToNext()) {
                if (cursor.isNull(0) || cursor.isNull(1) || cursor.isNull(2) || cursor.isNull(3)) continue
                val calendarId = cursor.getLong(0)
                val eventId = cursor.getLong(1)
                if (calendarId <= 0 || eventId <= 0) continue
                add(
                    CalendarInstance(
                        calendarId = CalendarId(calendarId),
                        eventId = eventId,
                        beginMs = cursor.getLong(2),
                        endMs = cursor.getLong(3),
                        allDay = cursor.getInt(4) == 1,
                        title = cursor.getString(5),
                        canceled = cursor.getInt(6) == Events.STATUS_CANCELED || cursor.getInt(7) != 0,
                        originalEventId = if (cursor.isNull(8)) null else cursor.getLong(8).takeIf { it > 0 },
                        originalStartMs = if (cursor.isNull(9)) null else cursor.getLong(9),
                    ),
                )
            }
        }

    private suspend fun <T> cancellable(load: (CancellationSignal) -> T?): T? =
        coroutineScope {
            val signal = CancellationSignal()
            val query =
                async(Dispatchers.IO) {
                    try {
                        load(signal)
                    } catch (_: IllegalArgumentException) {
                        null
                    } catch (_: SQLException) {
                        null
                    } catch (_: StaleDataException) {
                        null
                    } catch (_: OperationCanceledException) {
                        coroutineContext.ensureActive()
                        null
                    }
                }
            try {
                query.await()
            } finally {
                signal.cancel()
            }
        }

    private companion object {
        val instanceColumns =
            arrayOf(
                Events.CALENDAR_ID,
                Instances.EVENT_ID,
                Instances.BEGIN,
                Instances.END,
                Events.ALL_DAY,
                Events.TITLE,
                Events.STATUS,
                Events.DELETED,
                Events.ORIGINAL_ID,
                Events.ORIGINAL_INSTANCE_TIME,
            )
    }
}

internal fun CalendarViewRequest.asReadOnlyIntent(): Intent =
    Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(Events.CONTENT_URI, eventId))
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginMs)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
