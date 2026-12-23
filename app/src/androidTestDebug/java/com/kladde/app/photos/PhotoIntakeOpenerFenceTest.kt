package com.kladde.app.photos

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.InputStream

@RunWith(AndroidJUnit4::class)
class PhotoIntakeOpenerFenceTest {
    @Test
    fun rejectedSelectionsNeverOpenASourceOrTouchTheReplacementDraft() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                VaultSession("synthetic-photo-intake", ByteArray(32)).use { session ->
                    val entries = EntriesRepository(database)
                    val intake = PhotoIntake(database, session)
                    val selected = listOf(Uri.parse("content://fictional.fixture/chosen"))
                    val doNotOpen: (Uri) -> InputStream? = { error("Rejected selection reached the opener") }

                    val original = checkNotNull(entries.begin(DraftSlot.New))
                    val retired = checkNotNull(intake.begin(original.stamp.id, PhotoSource.PICKER))
                    assertTrue(entries.discard(original.stamp.id))
                    val replacement = checkNotNull(entries.begin(DraftSlot.New))
                    val replacementId = replacement.stamp.id
                    assertNotEquals(original.stamp.id, replacementId)

                    val missing = checkNotNull(intake.begin(DraftId("981943a4-bef6-4d11-b978-b73cc596ef31"), PhotoSource.PICKER))
                    val discarded = listOf(PhotoItem.Rejected(PhotoRejection.DRAFT_CLOSED))
                    assertEquals(discarded, intake.attachSelected(retired, selected, doNotOpen))
                    assertEquals(discarded, intake.attachSelected(missing, selected, doNotOpen))

                    val wrongSource = checkNotNull(intake.begin(replacementId, PhotoSource.CAMERA))
                    assertTrue(intake.attachSelected(wrongSource, selected, doNotOpen).isEmpty())

                    val overLimit = checkNotNull(intake.begin(replacementId, PhotoSource.PICKER))
                    val oversizedSelection = List(MAX_SELECTED_PHOTOS + 1) { Uri.parse("content://fictional.fixture/$it") }
                    assertTrue(intake.attachSelected(overLimit, oversizedSelection, doNotOpen).isEmpty())

                    val invalid = checkNotNull(intake.begin(replacementId, PhotoSource.PICKER))
                    val invalidSelection = listOf(Uri.parse("fixture:wrong-scheme"), Uri.parse("content:///no-authority"))
                    val invalidResults = List(2) { PhotoItem.Rejected(PhotoRejection.SOURCE_UNAVAILABLE) }
                    assertEquals(invalidResults, intake.attachSelected(invalid, invalidSelection, doNotOpen))
                    assertTrue(intake.attachSelected(invalid, selected, doNotOpen).isEmpty())
                    assertEquals(replacement, entries.recover(DraftSlot.New))
                }
            } finally {
                database.close()
            }
        }
}
