package com.kladde.app.people

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class PersonHistoryDaoTest {
    @Test
    fun sameNameHistoryCountsLinkedEntriesInSavedDayAndBreaksTiesById() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val people = db.peopleDao()
                val first = PersonEntity("first", "rowan", "rowan", "Rowan", createdMs = 0, updatedMs = 0)
                val second = PersonEntity("second", "rowan-west", "rowan-west", "Rowan", createdMs = 0, updatedMs = 0)
                people.insertPerson(first)
                people.insertPerson(second)

                val day = "2026-10-21"
                val at = Instant.parse("2026-10-21T00:00:00Z").toEpochMilli()

                fun row(
                    id: String,
                    text: String,
                ) = EntryEntity(id, text, at, "UTC", 0, day, 0, createdMs = at, updatedMs = at)

                val olderId = row("a", "@rowan @rowan twice")
                val laterId = row("b", "@rowan tie")
                val other = row("c", "@rowan-west only")
                val unlinked = row("d", "@rowan unlinked")
                val entries = db.entryDao()
                for (entry in listOf(olderId, laterId, other, unlinked)) entries.insert(entry)
                people.insertMentions(
                    listOf(
                        MentionEntity(olderId.id, 0, 6, first.id),
                        MentionEntity(olderId.id, 7, 13, first.id),
                        MentionEntity(laterId.id, 0, 6, first.id),
                        MentionEntity(other.id, 0, 11, second.id),
                    ),
                )

                val history = db.peopleQueries()
                assertEquals(
                    mapOf("first" to 2, "second" to 1),
                    history.observeDirectory().first().associate {
                        it.person.id to it.entryCount
                    },
                )
                assertEquals(listOf("b", "a"), history.observeHistory(first.id, day).first().map { it.id })
                assertEquals(listOf("c"), history.observeHistory(second.id, day).first().map { it.id })

                assertEquals(
                    listOf(PersonHistoryBody("a", olderId.body)),
                    history.observeHistoryBodies(first.id, day, listOf("a", "c", "d")).first(),
                )

                people.updatePerson(first.copy(handle = "elm", handleKey = "elm", displayName = "Elm"))
                entries.update(laterId.copy(localDay = "2026-10-20", occurredMs = at - 86_400_000))
                assertEquals(listOf(PersonActivity(day, 1), PersonActivity("2026-10-20", 1)), history.activity(first.id))
                assertEquals(listOf("a"), history.observeHistory(first.id, day).first().map { it.id })
                assertEquals(listOf("b"), history.observeHistory(first.id, "2026-10-20").first().map { it.id })
                assertEquals(listOf("c"), history.observeHistory(second.id, day).first().map { it.id })

                assertEquals(
                    emptyList<PersonHistoryBody>(),
                    history.observeHistoryBodies(first.id, day, listOf(laterId.id)).first(),
                )
                assertEquals(
                    listOf(PersonHistoryBody(laterId.id, laterId.body)),
                    history.observeHistoryBodies(first.id, "2026-10-20", listOf(laterId.id)).first(),
                )

                people.deletePersonById(first.id)
                assertEquals(emptyList<String>(), history.observeHistory(first.id, null).first().map { it.id })
                assertEquals(listOf("c"), history.observeHistory(second.id, null).first().map { it.id })
                assertEquals("@rowan @rowan twice", entries.getById(olderId.id)?.body)
            } finally {
                db.close()
            }
        }
}
