package com.kladde.app.reminders

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.kladde.app.MainActivity
import com.kladde.app.R
import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.navigation.ExternalJournalAction
import com.kladde.app.restore.restoreBlocksReminders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

internal object ReminderScheduler {
    const val CHANNEL_ID = "kladde_reminders"
    const val NOTIFICATION_TAG = "kladde_reminder"

    const val ACTION_REMINDER_TRIGGER = "com.kladde.app.action.REMINDER_TRIGGER"
    const val ACTION_REMINDER_INLINE_REPLY = "com.kladde.app.action.REMINDER_INLINE_REPLY"

    const val EXTRA_REMINDER_ID = "com.kladde.app.extra.REMINDER_ID"
    const val EXTRA_REMINDER_REVISION = "com.kladde.app.extra.REMINDER_REVISION"
    const val KEY_INLINE_REPLY_TEXT = "kladde_inline_reply_text"

    fun areNotificationsAllowed(context: Context): Boolean {
        val granted =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        if (!granted || !NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val channel =
            context
                .getSystemService(NotificationManager::class.java)
                ?.getNotificationChannel(CHANNEL_ID)
        return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.reminder_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.reminder_channel_description)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
        manager.createNotificationChannel(channel)
    }

    suspend fun syncSchedules(
        context: Context,
        current: List<ReminderSchedule>,
        now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault()),
    ) {
        val appContext = context.applicationContext
        val mirror = ReminderScheduleMirror(appContext)
        if (changedReminderIds(mirror.loadAll(), current).isEmpty()) return

        // Keep the updated mirror and stale-alarm cancellation on the receiver's main dispatcher.
        withContext(Dispatchers.Main.immediate) {
            syncReminderProjection(
                previous = mirror.loadAll(),
                current = current,
                persist = mirror::saveAll,
                cancel = { cancel(appContext, it.id, it.revision) },
                dismiss = { dismissNotification(appContext, it) },
                reschedule = {
                    if (it.enabled && areNotificationsAllowed(appContext)) {
                        scheduleNext(appContext, it, now)
                    } else {
                        cancel(appContext, it.id, it.revision)
                    }
                },
            )
        }
    }

    fun rescheduleAll(
        context: Context,
        now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault()),
    ) {
        val appContext = context.applicationContext
        val schedules = ReminderScheduleMirror(appContext).loadAll()
        val allowed = areNotificationsAllowed(appContext)
        for (schedule in schedules) {
            if (schedule.enabled && allowed) {
                scheduleNext(appContext, schedule, now)
            } else {
                cancel(appContext, schedule.id, schedule.revision)
            }
        }
    }

    fun scheduleNext(
        context: Context,
        schedule: ReminderSchedule,
        now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault()),
    ): ZonedDateTime? {
        if (!schedule.enabled || restoreBlocksReminders(context)) {
            cancel(context, schedule.id, schedule.revision)
            return null
        }
        val next =
            ReminderSchedulerLogic.nextTriggerInstant(
                now = now,
                minuteOfDay = schedule.minute,
                weekdaysMask = schedule.weekdays,
            ) ?: return null
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return null
        val pending = triggerPendingIntent(context, schedule.id, schedule.revision)
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            next.toInstant().toEpochMilli(),
            pending,
        )
        return next
    }

    fun cancel(
        context: Context,
        id: String,
        revision: Int,
    ) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val existing = existingTriggerPendingIntent(context, id, revision) ?: return
        alarmManager.cancel(existing)
        existing.cancel()
    }

    fun postGenericNotification(
        context: Context,
        schedule: ReminderSchedule,
        inlineGrant: CaptureGrant?,
    ): Boolean {
        if (restoreBlocksReminders(context) || !areNotificationsAllowed(context)) return false
        ensureChannel(context)

        val openIntent =
            Intent(context, MainActivity::class.java).apply {
                action = ExternalJournalAction.NEW_ENTRY
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        val contentIntent =
            PendingIntent.getActivity(
                context,
                ReminderRules.notificationId(schedule.id),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_quick_capture)
                .setContentTitle(context.getString(R.string.reminder_notification_title))
                .setContentText(context.getString(R.string.reminder_notification_text))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentIntent)

        if (inlineGrant != null) {
            val operationId = UUID.randomUUID()
            val replyIntent = ReminderInlineReplyIntent.build(context, inlineGrant, operationId, schedule.id)
            val replyPendingIntent =
                PendingIntent.getBroadcast(
                    context,
                    ReminderRules.notificationId(schedule.id),
                    replyIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
            val remoteInput =
                RemoteInput
                    .Builder(KEY_INLINE_REPLY_TEXT)
                    .setLabel(context.getString(R.string.reminder_inline_reply_hint))
                    .build()
            val replyAction =
                NotificationCompat.Action
                    .Builder(
                        R.drawable.ic_quick_capture,
                        context.getString(R.string.reminder_inline_reply_action),
                        replyPendingIntent,
                    ).addRemoteInput(remoteInput)
                    .setAuthenticationRequired(true)
                    .setAllowGeneratedReplies(false)
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                    .setShowsUserInterface(false)
                    .build()
            builder.addAction(replyAction)
        }

        val notification = builder.build()

        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        manager.notify(NOTIFICATION_TAG, ReminderRules.notificationId(schedule.id), notification)
        return true
    }

    fun dismissNotification(
        context: Context,
        scheduleId: String,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIFICATION_TAG, ReminderRules.notificationId(scheduleId))
    }

    fun postInlineReplyFull(
        context: Context,
        scheduleId: String,
    ) {
        postInlineStatusNotification(
            context = context,
            scheduleId = scheduleId,
            titleRes = R.string.reminder_inline_full_title,
            textRes = R.string.reminder_inline_full_body,
        )
    }

    fun postInlineReplyFailed(
        context: Context,
        scheduleId: String,
    ) {
        postInlineStatusNotification(
            context = context,
            scheduleId = scheduleId,
            titleRes = R.string.reminder_inline_failed_title,
            textRes = R.string.reminder_inline_failed_body,
        )
    }

    private fun postInlineStatusNotification(
        context: Context,
        scheduleId: String,
        titleRes: Int,
        textRes: Int,
    ) {
        if (!areNotificationsAllowed(context)) {
            dismissNotification(context, scheduleId)
            return
        }
        ensureChannel(context)
        val openIntent =
            Intent(context, MainActivity::class.java).apply {
                action = ExternalJournalAction.NEW_ENTRY
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        val contentIntent =
            PendingIntent.getActivity(
                context,
                ReminderRules.notificationId(scheduleId),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val notification =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_quick_capture)
                .setContentTitle(context.getString(titleRes))
                .setContentText(context.getString(textRes))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentIntent)
                .build()
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_TAG, ReminderRules.notificationId(scheduleId), notification)
    }

    fun clearDeliveredNotifications(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        for (active in manager.activeNotifications) {
            if (active.tag == NOTIFICATION_TAG) {
                manager.cancel(active.tag, active.id)
            }
        }
    }

    private fun triggerIntent(
        context: Context,
        id: String,
        revision: Int,
    ): Intent =
        Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION_REMINDER_TRIGGER
            putExtra(EXTRA_REMINDER_ID, id)
            putExtra(EXTRA_REMINDER_REVISION, revision)
        }

    private fun triggerPendingIntent(
        context: Context,
        id: String,
        revision: Int,
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            ReminderRules.requestCode(id, revision),
            triggerIntent(context, id, revision),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun existingTriggerPendingIntent(
        context: Context,
        id: String,
        revision: Int,
    ): PendingIntent? =
        PendingIntent.getBroadcast(
            context,
            ReminderRules.requestCode(id, revision),
            triggerIntent(context, id, revision),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
}
