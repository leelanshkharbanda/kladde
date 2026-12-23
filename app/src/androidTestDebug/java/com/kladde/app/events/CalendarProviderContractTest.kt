package com.kladde.app.events

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class CalendarProviderContractTest {
    @Test
    fun expandedReadUsesBoundVisibleCalendarsAndOnlySelectedOccurrenceViewIntent() =
        runBlocking {
            val stub = SyntheticProvider()
            val calendar = AndroidCalendarProvider(ContentResolver.wrap(stub))
            assertEquals(listOf(VisibleCalendar(CalendarId(7), "Visible fixture")), calendar.visibleCalendars())
            val range = CalendarRange(Instant.EPOCH, Instant.ofEpochMilli(86_400_000))
            val id = CalendarOccurrenceId(CalendarId(7), 23, 125)
            val rows = checkNotNull(calendar.instances(range, setOf(CalendarId(7)), id))
            val event = rows.single()
            assertEquals(id, event.id)
            assertEquals(125L, event.beginMs)
            assertEquals(200L, event.endMs)
            assertEquals("fixture instance", event.title)

            val query = checkNotNull(stub.last)
            assertEquals(listOf("0", "86400000"), query.uri.pathSegments.takeLast(2))
            assertTrue(query.where.orEmpty().contains("${Calendars.VISIBLE} = ?"))
            assertEquals(listOf("1", "7", "23", "125", "23", "125"), query.args)
            assertFalse(query.columns.contains(Events.DESCRIPTION))
            assertFalse(query.columns.contains(Events.EVENT_LOCATION))

            val intent = CalendarViewRequest(event.eventId, event.beginMs, event.endMs).asReadOnlyIntent()
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("${Events.CONTENT_URI}/23", intent.dataString)
            assertEquals(125L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1))
            assertEquals(200L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1))
            assertEquals(0, intent.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        }

    private data class Query(
        val uri: Uri,
        val columns: List<String>,
        val where: String?,
        val args: List<String>,
    )

    private class SyntheticProvider : ContentProvider() {
        var last: Query? = null

        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val columns = projection.orEmpty().toList()
            last = Query(uri, columns, selection, selectionArgs.orEmpty().toList())
            val values: Map<String, Any> =
                if (uri == Calendars.CONTENT_URI) {
                    mapOf(
                        Calendars._ID to 7L,
                        Calendars.CALENDAR_DISPLAY_NAME to "Visible fixture",
                    )
                } else {
                    mapOf(
                        Events.CALENDAR_ID to 7L,
                        Instances.EVENT_ID to 23L,
                        Instances.BEGIN to 125L,
                        Instances.END to 200L,
                        Events.ALL_DAY to 0,
                        Events.TITLE to "fixture instance",
                        Events.STATUS to Events.STATUS_CONFIRMED,
                        Events.DELETED to 0,
                    )
                }
            return MatrixCursor(columns.toTypedArray()).apply { addRow(columns.map(values::get)) }
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = error("Unexpected calendar write")

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = error("Unexpected calendar write")

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = error("Unexpected calendar write")
    }
}
