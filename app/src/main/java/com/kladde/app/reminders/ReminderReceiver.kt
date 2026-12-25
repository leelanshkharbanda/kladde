package com.kladde.app.reminders

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import androidx.core.app.RemoteInput
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.inbox.CaptureGrant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Receives internal inexact reminder alarms, authenticated inline replies, and system
 * schedule-change events. directBootAware is false and exported is false so this never runs
 * before first device unlock or accepts external broadcasts.
 */
internal class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        val action = intent?.action ?: return
        when (action) {
            ReminderScheduler.ACTION_REMINDER_TRIGGER -> handleTrigger(context, intent)

            ReminderScheduler.ACTION_REMINDER_INLINE_REPLY -> handleInlineReply(context, intent)

            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED,
            NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED,
            -> ReminderScheduler.rescheduleAll(context)
        }
    }

    private fun handleTrigger(
        context: Context,
        intent: Intent,
    ) {
        val id = intent.getStringExtra(ReminderScheduler.EXTRA_REMINDER_ID) ?: return
        val revision = intent.getIntExtra(ReminderScheduler.EXTRA_REMINDER_REVISION, -1)
        if (revision <= 0) return

        val app = context.applicationContext
        if (!ReminderRules.shouldFire(ReminderScheduleMirror(app).find(id), id, revision) ||
            !ReminderScheduler.areNotificationsAllowed(app)
        ) {
            return
        }

        val mirroredGrant = InlineReplyGrantMirror.credentialProtected(app)?.load()
        if (mirroredGrant == null) {
            finishTrigger(app, id, revision, null)
            return
        }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val admitted =
                    try {
                        withTimeoutOrNull(3_000L) { AndroidCaptureInboxHost.isAdmitted(app, mirroredGrant) } == true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                // Settings also syncs schedule edits on main. Read and deliver in the same turn.
                withContext(Dispatchers.Main.immediate) {
                    finishTrigger(app, id, revision, mirroredGrant.takeIf { admitted })
                }
            } finally {
                pending.finish()
            }
        }
    }

    private fun finishTrigger(
        app: Context,
        id: String,
        revision: Int,
        admitted: CaptureGrant?,
    ) {
        deliverCurrentReminder(
            id,
            revision,
            current = { ReminderScheduleMirror(app).find(id) },
            canNotify = { ReminderScheduler.areNotificationsAllowed(app) },
        ) { schedule ->
            val inline = admitted?.takeIf { InlineReplyGrantMirror.credentialProtected(app)?.load() == it }
            ReminderScheduler.postGenericNotification(app, schedule, inline)
            ReminderScheduler.scheduleNext(app, schedule)
        }
    }

    private fun handleInlineReply(
        context: Context,
        intent: Intent,
    ) {
        val app = context.applicationContext
        val parsed = ReminderInlineReplyIntent.parse(app, intent) ?: return
        val rawText =
            RemoteInput
                .getResultsFromIntent(intent)
                ?.getCharSequence(ReminderScheduler.KEY_INLINE_REPLY_TEXT)
                ?.toString()
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val outcome =
                    withTimeoutOrNull(5_000L) {
                        acceptInlineReplySubmission(
                            grant = parsed.grant,
                            operationId = parsed.operationId,
                            rawText = rawText,
                            isUserUnlocked = {
                                !context.isDeviceProtectedStorage &&
                                    !app.isDeviceProtectedStorage &&
                                    app.getSystemService(UserManager::class.java)?.isUserUnlocked == true
                            },
                            currentGrant = { InlineReplyGrantMirror.credentialProtected(app)?.load() },
                            isAdmitted = { AndroidCaptureInboxHost.isAdmitted(app, it) },
                            enqueue = { grant, op, bytes -> AndroidCaptureInboxHost.enqueue(app, grant, op, bytes) },
                        )
                    }
                when (outcome) {
                    InlineReplyOutcome.Queued,
                    InlineReplyOutcome.AlreadyQueued,
                    InlineReplyOutcome.Inactive,
                    -> ReminderScheduler.dismissNotification(app, parsed.scheduleId)

                    InlineReplyOutcome.Full -> ReminderScheduler.postInlineReplyFull(app, parsed.scheduleId)

                    InlineReplyOutcome.Invalid,
                    InlineReplyOutcome.StorageUnavailable,
                    null,
                    -> ReminderScheduler.postInlineReplyFailed(app, parsed.scheduleId)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ReminderScheduler.postInlineReplyFailed(app, parsed.scheduleId)
            } finally {
                pending.finish()
            }
        }
    }
}
