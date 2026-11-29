package com.martin.ruby.reminders

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.martin.ruby.MainActivity
import com.martin.ruby.R

/** The notification a reminder shows, with Done and (for time reminders) Snooze. */
object ReminderNotifier {

    private const val CHANNEL_ID = "reminders"

    /** Notification ids for reminders start here, so they don't clash with Ruby's others. */
    private const val ID_BASE = 100_000

    const val SNOOZE_MINUTES = 10

    /**
     * Shows [reminder]'s notification. Returns null if it went up, or why it couldn't (the
     * Reminders screen still lists it), for the log.
     */
    fun show(context: Context, reminder: Reminder, late: Boolean): String? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return "notifications aren't allowed for Ruby."
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Reminders you asked Ruby for."
            }
        )
        if (!manager.areNotificationsEnabled()) return "notifications are turned off for Ruby."
        if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) {
            return "the Reminders notification category is turned off in Ruby's notification settings."
        }
        val title = when {
            reminder.place != null -> "Reminder: you're at ${reminder.place}"
            late -> "Reminder (missed while the phone was off)"
            else -> "Reminder"
        }
        val open = PendingIntent.getActivity(
            context,
            notificationId(reminder.id),
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_REMINDERS, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(reminder.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reminder.text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            // Its own group, so Android doesn't bundle it under "Context sensing on", where
            // Done and Snooze only show after opening the bundle and then the reminder.
            .setGroup("reminder-${reminder.id}")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            // Swiped away: noted, so "recent reminders" can say it was dismissed.
            .setDeleteIntent(action(context, reminder.id, ReminderReceiver.ACTION_DISMISSED))
            .addAction(0, "Done", action(context, reminder.id, ReminderReceiver.ACTION_DONE))
        if (reminder.dueMillis != null) {
            builder.addAction(0, "Snooze $SNOOZE_MINUTES min", action(context, reminder.id, ReminderReceiver.ACTION_SNOOZE))
        }
        manager.notify(notificationId(reminder.id), builder.build())
        return null
    }

    /** Whether notifications can show at all, for the Reminders screen's health line. */
    fun canShow(context: Context): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun dismiss(context: Context, id: Long) {
        context.getSystemService(NotificationManager::class.java).cancel(notificationId(id))
    }

    private fun action(context: Context, id: Long, action: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        // Different request codes per action, or Android would reuse one PendingIntent for both.
        notificationId(id) * 4 + when (action) {
            ReminderReceiver.ACTION_DONE -> 1
            ReminderReceiver.ACTION_SNOOZE -> 2
            else -> 3
        },
        Intent(context, ReminderReceiver::class.java).setAction(action).putExtra(ReminderReceiver.EXTRA_ID, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notificationId(id: Long) = ID_BASE + id.toInt()
}
