package com.kladde.app.social

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextShareConfirmationTest {
    @Test
    fun onlyTheLatestOwnerPreviewCanBeSharedOnceWithoutChangingItsText() {
        TextShareConfirmation { true }.use { sharing ->
            val stale = checkNotNull(sharing.request())
            val current = checkNotNull(sharing.request())
            assertNull(sharing.present(stale, "Previous private entry"))
            val preview = checkNotNull(sharing.present(current, "  Selected 🫖\n"))
            assertNull(sharing.consume(EntrySharePreview.TextOnly("  Selected 🫖\n")))
            assertEquals("  Selected 🫖\n", sharing.consume(preview))
            assertEquals("", preview.text)
            assertNull(sharing.consume(preview))
            assertNull(sharing.present(current, "Duplicate read"))
        }
    }

    @Test
    fun replacingADisplayedPreviewRevokesOnlyThatPreview() {
        TextShareConfirmation { true }.use { sharing ->
            val displayed = checkNotNull(sharing.present(checkNotNull(sharing.request()), "fixture old"))
            val replacement = checkNotNull(sharing.request())
            assertEquals("", displayed.text)
            assertNull(sharing.consume(displayed))

            val current = checkNotNull(sharing.present(replacement, " fixture current 🟦\n"))
            sharing.cancel(displayed)
            assertNull(sharing.consume(displayed))
            assertEquals(" fixture current 🟦\n", sharing.consume(current))
            assertNull(sharing.consume(current))
        }
    }

    @Test
    fun cancellationAndLockClearPendingAndInFlightPreviews() {
        var unlocked = true
        TextShareConfirmation { unlocked }.use { sharing ->
            val cancelled = checkNotNull(sharing.present(checkNotNull(sharing.request()), "Cancelled"))
            sharing.cancel(cancelled)
            assertEquals("", cancelled.text)
            assertNull(sharing.consume(cancelled))

            val invalidated = checkNotNull(sharing.present(checkNotNull(sharing.request()), "Locked"))
            unlocked = false
            assertNull(sharing.consume(invalidated))
            assertNull(sharing.request())
            unlocked = true

            val working = checkNotNull(sharing.present(checkNotNull(sharing.request()), "New request"))
            assertEquals("New request", sharing.consume(working))
            val inFlight = checkNotNull(sharing.request())
            sharing.close()
            assertNull(sharing.present(inFlight, "Closed session"))
            assertNull(sharing.request())
        }
    }

    @Test
    fun onlyTheDisplayedApprovedTextCanBeConfirmed() {
        TextShareConfirmation { true }.use { sharing ->
            val discarded = EntrySharePreview.TextOnly("fixture full, with omitted details")
            val approvedText = "  fixture approved — 🙂\n"
            val current: EntrySharePreview.TextOnly =
                checkNotNull(
                    sharing.present(checkNotNull(sharing.request()), approvedText),
                )

            assertEquals(approvedText, current.text)
            assertNull(sharing.consume(discarded))
            assertNull(sharing.consume(EntrySharePreview.TextOnly(approvedText)))
            assertNull(sharing.consume(EntrySharePreview.Unavailable))
            sharing.cancel(discarded)
            assertEquals(current.text, sharing.consume(current))
            assertEquals("", current.text)
            assertNull(sharing.consume(current))
        }
    }

    @Test
    fun oversizedBlankAndMissingTextProduceNoSharePreview() {
        TextShareConfirmation { true }.use { sharing ->
            for (body in listOf(null, " \n", "A".repeat(65_537))) {
                assertNull(sharing.present(checkNotNull(sharing.request()), body))
            }
            val preview = checkNotNull(sharing.present(checkNotNull(sharing.request()), "Available"))
            assertEquals("Available", sharing.consume(preview))
        }
    }
}
