package com.kladde.app.social

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.entries.DeleteResult
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.TextSelection
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class ReplyDraftIdentityTest {
    @Test
    fun identicalBodiesDoNotShareReplyDraftsAndOnlyTheDeletedRootClosesItsDraft() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val moment = EntryMoment.fromInstant(Instant.EPOCH, ZoneOffset.UTC)
                val root =
                    EntryEntity(
                        "10000000-0000-4000-8000-000000000001",
                        "Same saved body",
                        0L,
                        "Z",
                        0,
                        "1970-01-01",
                        0,
                        createdMs = 1,
                        updatedMs = 1,
                    )
                val other = root.copy(id = "10000000-0000-4000-8000-000000000002")
                val child = root.copy(id = "10000000-0000-4000-8000-000000000003", body = "Published reply", parentId = root.id)
                db.entryDao().insert(root)
                db.entryDao().insert(other)
                db.entryDao().insert(child)

                val social = SocialRepository(db)
                val thread = requireNotNull(social.observeThread(child.id).first())
                assertEquals(root, thread.quote)

                val navigation = KladdeNavigationState().apply { setPrivateVisible(true) }
                val childDetail = KladdeRoute.EntryDetail(child.id)
                navigation.navigate(childDetail)
                navigation.navigate(KladdeRoute.EntryReply(thread.root.id))
                val route = navigation.visible.value.route as KladdeRoute.EntryReply
                assertEquals(KladdeRoute.EntryReply(root.id), route)

                val entries = EntriesRepository(db)
                val east = DraftSlot.Reply(route.rootId)
                val west = DraftSlot.Reply(other.id)
                val first = requireNotNull(entries.begin(east, moment))
                val second = requireNotNull(entries.begin(west, moment))
                assertNotEquals(first.stamp.id, second.stamp.id)
                assertNull(entries.begin(DraftSlot.Reply(thread.selected.id), moment))

                val eastSaved =
                    requireNotNull(
                        entries.autosave(
                            first.stamp.id,
                            1,
                            first.payload.copy(body = "East draft", selection = TextSelection(4, 4)),
                        ),
                    )
                val westSaved =
                    requireNotNull(
                        entries.autosave(
                            second.stamp.id,
                            1,
                            second.payload.copy(body = "West draft", selection = TextSelection(1, 4)),
                        ),
                    )
                val reopened = EntriesRepository(db)
                assertEquals(eastSaved, reopened.begin(east, moment))
                assertEquals(westSaved, reopened.recover(west))

                val confirmed = requireNotNull(reopened.deletionImpact(root.id))
                assertEquals(1, confirmed.affectedDraftCount)
                assertEquals(1, confirmed.survivingReplyCount)
                assertEquals(DeleteResult.DELETED, reopened.deleteConfirmed(confirmed))
                assertNull(reopened.recover(east))
                assertNull(reopened.begin(east, moment))
                assertNull(reopened.autosave(eastSaved.stamp.id, 2, eastSaved.payload))

                assertEquals(other, reopened.getEntry(other.id))
                assertEquals(westSaved, reopened.recover(west))
                assertNull(social.observeThread(root.id).first())
                assertEquals(route, navigation.visible.value.route)

                navigation.back()
                assertEquals(childDetail, navigation.visible.value.route)
                val detached = requireNotNull(social.observeThread(child.id).first())
                assertEquals(child.id, detached.root.id)
                assertNull(detached.quote)
                navigation.navigate(KladdeRoute.EntryReply(detached.root.id))
                val promotedRoute = navigation.visible.value.route as KladdeRoute.EntryReply
                assertEquals(KladdeRoute.EntryReply(child.id), promotedRoute)
                val promoted = requireNotNull(reopened.begin(DraftSlot.Reply(promotedRoute.rootId), moment))
                assertNotEquals(first.stamp.id, promoted.stamp.id)
                assertNotEquals(second.stamp.id, promoted.stamp.id)
            } finally {
                db.close()
            }
        }
}
