package com.martin.ruby.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Wakes the phone when a time reminder is due, using Android's alarm scheduler.
 *
 * Exact timing: on Android 13+ Ruby declares USE_EXACT_ALARM, which Android grants at install
 * with nothing to turn on (on Nov 28, 2026 a fresh install after a wipe had no exact alarms, so
 * reminders were inexact and hadn't gone off while tested). Android 12 uses
 * SCHEDULE_EXACT_ALARM, which the user allows in Settings. Without either, the alarm is inexact.
 * Play allows USE_EXACT_ALARM only for alarm and calendar apps: revisit for a public build.
 */
object ReminderAlarms {

    fun canBeExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun schedule(context: Context, reminder: Reminder) {
        val due = reminder.dueMillis ?: return
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = fireIntent(context, reminder.id)
        if (canBeExact(context)) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, intent)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, intent)
        }
    }

    /** What decides whether reminders go off on time, for the log and the Reminders screen. */
    data class Health(val exact: Boolean, val batteryOptimized: Boolean, val bucket: String?, val notifications: Boolean) {
        fun summary(): String =
            "Exact alarms: ${if (exact) "yes" else "no"}; battery: ${if (batteryOptimized) "optimized" else "unrestricted"}" +
                (bucket?.let { "; app standby: $it" } ?: "") + "; notifications: ${if (notifications) "on" else "off"}."

        /** Why reminders might be late or unseen, or null if nothing stands in the way. */
        fun problem(): String? = when {
            !notifications -> "Notifications are off for Ruby, so reminders can't show."
            !exact -> "Exact alarms aren't allowed, so reminders can be many minutes late."
            bucket == "restricted" -> "Android has restricted Ruby's background use, which can hold reminders back."
            else -> null
        }
    }

    /**
     * Android's app standby bucket by name. 5 is "exempt": Android never holds the app back, which
     * is what an app with unrestricted battery (or exact alarms granted) gets; it isn't in the
     * public API, so it used to show as "other". 45 is restricted (Android 12+), 50 never used.
     */
    fun bucketName(bucket: Int): String = when (bucket) {
        5 -> "exempt (never held back)"
        android.app.usage.UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "active"
        android.app.usage.UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "working set (used often)"
        android.app.usage.UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "frequent"
        android.app.usage.UsageStatsManager.STANDBY_BUCKET_RARE -> "rare (background work can wait)"
        45 -> "restricted"
        50 -> "never used"
        else -> "bucket $bucket"
    }

    fun health(context: Context): Health {
        val bucket = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            context.getSystemService(android.app.usage.UsageStatsManager::class.java)?.appStandbyBucket?.let { bucketName(it) }
        } else {
            null
        }
        return Health(
            exact = canBeExact(context),
            batteryOptimized = com.martin.ruby.sensing.BackgroundSensing.isBatteryOptimized(context),
            bucket = bucket,
            notifications = ReminderNotifier.canShow(context),
        )
    }

    fun cancel(context: Context, id: Long) {
        context.getSystemService(AlarmManager::class.java).cancel(fireIntent(context, id))
    }

    private fun fireIntent(context: Context, id: Long): PendingIntent = PendingIntent.getBroadcast(
        context,
        id.toInt(),
        Intent(context, ReminderReceiver::class.java)
            .setAction(ReminderReceiver.ACTION_FIRE)
            .putExtra(ReminderReceiver.EXTRA_ID, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
