/*
 * Copyright (C) 2026 pshaddad89 (fork addition to Dictate by DevEmperor)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.dictate.garmin

import android.Manifest
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.text.format.DateUtils
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.patrickgold.florisboard.R
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): what can happen to a memo's reminder. Used by the
 * notification, the unlock card and the Voice memos screen alike.
 */
object MemoReminders {
    private const val MORNING_HOUR = 8

    /** Before this hour, "tomorrow morning" means after the coming night's sleep: today. */
    private const val NIGHT_ENDS_HOUR = 4

    fun done(context: Context, id: Long) {
        MemoStore.get(context).update(id) { it.copy(done = true, snoozedUntil = 0) }
        alarms(context).cancel(alarm(context, id))
        MemoNotifier.cancel(context, id)
    }

    fun reopen(context: Context, id: Long) {
        MemoStore.get(context).update(id) { it.copy(done = false, dismissed = false) }
        MemoNotifier.post(context, id, alert = false)
    }

    fun snooze(context: Context, id: Long, until: Long) {
        MemoStore.get(context).update(id) { it.copy(snoozedUntil = until, dismissed = false) } ?: return
        MemoNotifier.cancel(context, id)
        setAlarm(context, id, until)
    }

    fun delete(context: Context, id: Long) {
        MemoTranscribeJob.cancel(context, id)
        alarms(context).cancel(alarm(context, id))
        MemoNotifier.cancel(context, id)
        MemoStore.get(context).delete(id)
    }

    fun inOneHour(): Long = System.currentTimeMillis() + 60 * 60 * 1000

    fun tomorrowMorning(now: LocalDateTime = LocalDateTime.now()): Long {
        val day = if (now.hour < NIGHT_ENDS_HOUR) now.toLocalDate() else now.toLocalDate().plusDays(1)
        return day.atTime(MORNING_HOUR, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    /** After the app (re)started: alarms, jobs and notifications may be gone. */
    fun restore(context: Context) {
        val now = System.currentTimeMillis()
        val shown = MemoNotifier.shown(context)
        for (memo in MemoStore.get(context).memos.value) {
            if (memo.done) continue
            if (memo.snoozedUntil > now) {
                setAlarm(context, memo.id, memo.snoozedUntil)
            } else if (!memo.dismissed && memo.id !in shown) {
                // A snooze that ran out while the phone was off still deserves a sound
                MemoNotifier.post(context, memo.id, alert = memo.snoozedUntil > 0)
            }
        }
        MemoTranscribeJob.scheduleMissing(context)
    }

    internal fun onSnoozeOver(context: Context, id: Long) {
        MemoStore.get(context).update(id) { it.copy(snoozedUntil = 0) }
        MemoNotifier.post(context, id, alert = true)
    }

    internal fun onSwipedAway(context: Context, id: Long) {
        if (MemoSettings(context).showAgain) {
            MemoNotifier.post(context, id, alert = false)
        } else {
            MemoStore.get(context).update(id) { it.copy(dismissed = true) }
        }
    }

    /** Whether Android lets snoozes end on time ("Alarms & reminders" in the app's settings). */
    fun exactAlarmsAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms(context).canScheduleExactAlarms()

    /** Without the exact alarm permission Android may run it up to about 45 minutes late per hour. */
    private fun setAlarm(context: Context, id: Long, at: Long) {
        if (exactAlarmsAllowed(context)) {
            alarms(context).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm(context, id))
        } else {
            alarms(context).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm(context, id))
        }
    }

    private fun alarms(context: Context) = context.getSystemService(AlarmManager::class.java)

    private fun alarm(context: Context, id: Long) = MemoActionReceiver.intent(context, MemoActionReceiver.WAKE, id)
}

/** FORK ADDITION (pshaddad89/DictateKeyboard): the notification's buttons, its swipe, and the snooze alarm. */
class MemoActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.schemeSpecificPart?.toLongOrNull() ?: return
        when (intent.action) {
            DONE -> MemoReminders.done(context, id)
            CHOOSE_SNOOZE -> MemoNotifier.post(context, id, alert = false, choosingSnooze = true)
            SNOOZE_HOUR -> MemoReminders.snooze(context, id, MemoReminders.inOneHour())
            SNOOZE_TOMORROW -> MemoReminders.snooze(context, id, MemoReminders.tomorrowMorning())
            SWIPED_AWAY -> MemoReminders.onSwipedAway(context, id)
            WAKE -> MemoReminders.onSnoozeOver(context, id)
        }
    }

    companion object {
        const val DONE = "garmin_memo.DONE"
        const val CHOOSE_SNOOZE = "garmin_memo.CHOOSE_SNOOZE"
        const val SNOOZE_HOUR = "garmin_memo.SNOOZE_HOUR"
        const val SNOOZE_TOMORROW = "garmin_memo.SNOOZE_TOMORROW"
        const val SWIPED_AWAY = "garmin_memo.SWIPED_AWAY"
        const val WAKE = "garmin_memo.WAKE"

        /** The memo is in the data, not an extra, so Android tells the intents of two memos apart. */
        fun intent(context: Context, action: String, id: Long): PendingIntent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, MemoActionReceiver::class.java).setAction(action).setData(memoUri(id)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

internal fun memoUri(id: Long): Uri = Uri.fromParts("memo", id.toString(), null)

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): the memo notifications.
 *
 * Memos can mention patients. VISIBILITY_PRIVATE alone hides the text only when the phone is set to hide
 * sensitive content on the lock screen, which many are not. So while the phone is locked the notification
 * simply doesn't contain the text; [onLockChanged] swaps it in and out.
 */
object MemoNotifier {
    private const val CHANNEL = "garmin_memos"
    private const val TAG = "garmin_memo"

    @Volatile
    private var locked = false

    /** Shows or updates a memo's notification, or removes it when the memo no longer needs one. */
    fun post(context: Context, id: Long, alert: Boolean, choosingSnooze: Boolean = false) {
        val store = MemoStore.get(context)
        var memo = store.get(id)
        if (memo == null || !memo.isDue() || (memo.dismissed && !alert)) {
            cancel(context, id)
            return
        }
        if (memo.dismissed) memo = store.update(id) { it.copy(dismissed = false) } ?: return
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!allowed) return
        manager(context).notify(TAG, notificationId(id), build(context, memo, alert, choosingSnooze))
    }

    fun cancel(context: Context, id: Long) = manager(context).cancel(TAG, notificationId(id))

    /** Ids of the memos that have a notification right now. */
    fun shown(context: Context): Set<Long> {
        val posted = manager(context).activeNotifications.filter { it.tag == TAG }.mapTo(HashSet()) { it.id }
        return MemoStore.get(context).memos.value.map { it.id }.filterTo(HashSet()) { notificationId(it) in posted }
    }

    fun onLockChanged(context: Context, locked: Boolean) {
        if (this.locked == locked) return
        this.locked = locked
        shown(context).forEach { post(context, it, alert = false) }
    }

    private fun build(context: Context, memo: Memo, alert: Boolean, choosingSnooze: Boolean): Notification {
        createChannel(context)
        val hideText = locked || context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val generic = base(context, memo)
            .setContentTitle(context.getString(R.string.garmin_memo__notification_public))
            .setContentText(context.getString(R.string.garmin_memo__notification_public_text))
        val builder = if (hideText) {
            generic
        } else {
            val text = MemoTranscriber.displayText(context, memo)
            val time = DateUtils.formatDateTime(context, memo.recordedAt, DateUtils.FORMAT_SHOW_TIME)
            base(context, memo)
                .setContentTitle(context.getString(R.string.garmin_memo__notification_title, time))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPublicVersion(generic.build())
        }
        if (choosingSnooze) {
            builder.addAction(action(context, memo, R.string.garmin_memo__snooze_hour, MemoActionReceiver.SNOOZE_HOUR))
            builder.addAction(
                action(context, memo, R.string.garmin_memo__snooze_tomorrow, MemoActionReceiver.SNOOZE_TOMORROW),
            )
        } else {
            builder.addAction(action(context, memo, R.string.garmin_memo__done, MemoActionReceiver.DONE))
            builder.addAction(action(context, memo, R.string.garmin_memo__snooze, MemoActionReceiver.CHOOSE_SNOOZE))
            builder.addAction(
                action(context, R.string.garmin_memo__play, MemoPlaybackService.pendingIntent(context, memo.id)),
            )
        }
        return builder.setSilent(!alert).build()
    }

    private fun base(context: Context, memo: Memo) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_dictate_tile)
        .setWhen(memo.recordedAt)
        .setShowWhen(true)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setLocalOnly(true)
        .setContentIntent(
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, VoiceMemosActivity::class.java).setData(memoUri(memo.id)),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .setDeleteIntent(MemoActionReceiver.intent(context, MemoActionReceiver.SWIPED_AWAY, memo.id))

    private fun action(context: Context, memo: Memo, label: Int, action: String) =
        action(context, label, MemoActionReceiver.intent(context, action, memo.id))

    /** On a locked phone every button asks for the unlock first. */
    private fun action(context: Context, label: Int, intent: PendingIntent) =
        NotificationCompat.Action.Builder(0, context.getString(label), intent).setAuthenticationRequired(true).build()

    private fun createChannel(context: Context) {
        if (manager(context).getNotificationChannel(CHANNEL) != null) return
        manager(context).createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.garmin_memo__channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE },
        )
    }

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    private fun notificationId(id: Long) = id.hashCode()
}
