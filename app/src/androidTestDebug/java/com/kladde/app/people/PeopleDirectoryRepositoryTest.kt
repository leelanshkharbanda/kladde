package com.kladde.app.people

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.KladdeDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PeopleDirectoryRepositoryTest {
    @Test
    fun repeatedDisplayNamesStaySeparateAndRenamingCannotTakeANormalizedHandle() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val people = PeopleRepository(database)
                val first = (people.create(" @nilo ", " Nila ") as PersonWriteResult.Saved).personId
                val second = (people.create("nilanorth", "Nila") as PersonWriteResult.Saved).personId
                assertEquals(PersonWriteResult.InvalidHandle, people.create("nilo@example.test", null))
                assertEquals(PersonWriteResult.HandleTaken(first), people.update(second, "ＮＩＬＯ", "Nila"))
                assertEquals(
                    setOf(first, second),
                    people
                        .observeDirectory("ＮＩＬＡ")
                        .first()
                        .map { it.person.id }
                        .toSet(),
                )
                assertEquals(listOf(first), people.observeDirectory("@nilo").first().map { it.person.id })
                assertEquals(PersonWriteResult.Saved(first), people.update(first, "elm", "Nila"))
                assertEquals(
                    "elm",
                    people
                        .observeProfile(first)
                        .first()
                        ?.person
                        ?.handle,
                )
                assertEquals(
                    "nilanorth",
                    people
                        .observeProfile(second)
                        .first()
                        ?.person
                        ?.handle,
                )
                assertEquals(emptyList<PersonDirectoryRow>(), people.observeDirectory("%").first())
            } finally {
                database.close()
            }
        }
}
