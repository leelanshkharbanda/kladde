package com.kladde.app.detail

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.EntriesRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EntryDeletionPromptTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun sameFrameDismissKeepsPendingDeleteAndMissingNeverReportsSuccess() {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KladdeDatabase::class.java).build()
        val visible = mutableStateOf(true)
        try {
            val original =
                EntryEntity(
                    "68b1ba4a-2f07-4a50-a033-e81de12c273a",
                    "A synthetic saved entry.",
                    occurredMs = 1796922600000L,
                    zoneId = "Europe/Berlin",
                    offsetSec = 3600,
                    localDay = "2026-12-10",
                    minute = 1090,
                    createdMs = 1796922600000L,
                    updatedMs = 1796922600000L,
                )
            runBlocking { db.entryDao().insert(original) }
            val detail = DetailRepository(db)
            val entries = EntriesRepository(db)
            var closed = 0
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) {
                        EntryDetailScreen(
                            original.id,
                            detail,
                            entries,
                            onClose = { closed++ },
                            onEdit = {},
                        )
                    }
                }
            }
            compose.waitUntil(8_000) { compose.onAllNodesWithText(original.body).fetchSemanticsNodes().isNotEmpty() }
            openDelete()
            val firstConfirm = click(R.string.detail_delete)
            val firstDismiss = click(R.string.action_cancel)

            runBlocking { db.entryDao().update(original.copy(revision = 2)) }
            withTransactionHeld(db) {
                compose.runOnIdle {
                    firstConfirm()
                    firstDismiss()
                }
                compose.onNodeWithText(label(R.string.detail_deleting)).assertIsDisplayed()
            }
            waitForText(R.string.detail_delete_changed)
            compose.onNodeWithText(label(R.string.action_cancel)).performClick()
            compose.onNodeWithText(label(R.string.detail_delete_changed)).assertDoesNotExist()
            runBlocking { assertEquals(2, db.entryDao().getById(original.id)?.revision) }

            openDelete()
            withTransactionHeld(db, commit = { db.entryDao().deleteById(original.id) }) {
                compose.onNodeWithText(label(R.string.detail_delete)).performClick()
                compose.onNodeWithText(label(R.string.detail_deleting)).assertIsDisplayed()
            }
            waitForText(R.string.detail_unavailable)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(label(R.string.detail_deleting)).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText(label(R.string.detail_unavailable)).assertIsDisplayed()
            compose.runOnIdle { assertEquals(0, closed) }
            compose.onNodeWithText(label(R.string.action_back)).performClick()
            compose.runOnIdle { assertEquals(1, closed) }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            db.close()
        }
    }

    private fun openDelete() {
        compose.onNodeWithContentDescription(label(R.string.feed_entry_options)).performClick()
        compose.onNodeWithText(label(R.string.detail_delete)).performClick()
        waitForText(R.string.detail_delete_warning)
    }

    private fun withTransactionHeld(
        db: KladdeDatabase,
        commit: suspend () -> Unit = {},
        use: () -> Unit,
    ) {
        val scope = CoroutineScope(Dispatchers.IO)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transaction =
            scope.launch {
                db.withTransaction {
                    entered.complete(Unit)
                    release.await()
                    commit()
                }
            }
        try {
            runBlocking { withTimeout(8_000) { entered.await() } }
            use()
        } finally {
            release.complete(Unit)
            try {
                runBlocking { withTimeout(8_000) { transaction.join() } }
            } finally {
                scope.cancel()
            }
        }
    }

    private fun waitForText(id: Int) {
        val text = label(id)
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(id: Int): () -> Boolean =
        checkNotNull(
            compose
                .onNode(hasText(label(id)) and hasClickAction())
                .fetchSemanticsNode()
                .config[SemanticsActions.OnClick]
                .action,
        )

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
}
