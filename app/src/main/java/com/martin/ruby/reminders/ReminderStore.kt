package com.martin.ruby.reminders

import android.content.Context
import com.martin.ruby.log.SensingLog
import com.martin.ruby.memory.MemoryDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/** Adding, firing and finishing reminders. Everything else in the app goes through here. */
class ReminderStore(context: Context) {

    private val appContext = context.applicationContext

    private suspend fun dao(): ReminderDao =
        withContext(Dispatchers.IO) { MemoryDatabase.get(appContext).reminderDao() }

    /** For the Reminders screen: open ones, plus finished ones from the last week. */
    fun forScreen(): Flow<List<Reminder>> = flow {
        val dao = try {
            dao()
        } catch (e: Exception) {
            emit(emptyList())
            return@flow
        }
        emitAll(dao.forScreen(System.currentTimeMillis() - WEEK_MILLIS))
    }.flowOn(Dispatchers.IO)

    suspend fun pending(): List<Reminder> = dao().pendingNow()

    /**
     * The reminders that went off or ended in the last [windowMillis] (6 hours unless said):
     * gone off, snoozed, done, dismissed or cancelled. Newest first.
     */
    suspend fun recent(windowMillis: Long = RECENT_MILLIS, now: Long = System.currentTimeMillis()): List<Reminder> =
        dao().recent(now - windowMillis, RECENT_MAX)

    suspend fun get(id: Long): Reminder? = dao().get(id)

    /** Saves a reminder for a time ([dueMillis]) or a place, and schedules it. */
    suspend fun add(text: String, dueMillis: Long?, place: String?): Reminder {
        require((dueMillis == null) != (place == null)) { "A reminder needs a time or a place, not both." }
        val reminder = Reminder(text = text, dueMillis = dueMillis, place = place, createdMillis = System.currentTimeMillis())
        val saved = reminder.copy(id = dao().insert(reminder))
        ReminderAlarms.schedule(appContext, saved)
        SensingLog.add(
            "Reminder ${saved.id} set: \"$text\" " + if (place != null) "at $place." else
                "for ${ReminderText.time(dueMillis!!)}. ${ReminderAlarms.health(appContext).summary()}"
        )
        return saved
    }

    /** Cancels a reminder that hasn't gone off. Returns false if it wasn't waiting. */
    suspend fun cancel(id: Long): Boolean {
        val reminder = dao().get(id) ?: return false
        if (reminder.state != Reminder.STATE_PENDING && reminder.state != Reminder.STATE_FIRED) return false
        ReminderAlarms.cancel(appContext, id)
        ReminderNotifier.dismiss(appContext, id)
        dao().end(id, Reminder.STATE_CANCELLED, System.currentTimeMillis())
        SensingLog.add("Reminder $id cancelled.")
        return true
    }

    suspend fun done(id: Long) {
        ReminderAlarms.cancel(appContext, id)
        ReminderNotifier.dismiss(appContext, id)
        dao().end(id, Reminder.STATE_DONE, System.currentTimeMillis())
        SensingLog.add("Reminder $id marked done.")
    }

    /** Its notification was swiped away without Done. Only a reminder that went off can be dismissed. */
    suspend fun dismissed(id: Long) {
        val reminder = dao().get(id) ?: return
        if (reminder.state != Reminder.STATE_FIRED) return
        dao().end(id, Reminder.STATE_DISMISSED, System.currentTimeMillis())
        SensingLog.add("Reminder $id dismissed (notification swiped away).")
    }

    suspend fun snooze(id: Long, minutes: Int = ReminderNotifier.SNOOZE_MINUTES) {
        val due = System.currentTimeMillis() + minutes * 60_000L
        dao().reschedule(id, due)
        ReminderNotifier.dismiss(appContext, id)
        dao().get(id)?.let { ReminderAlarms.schedule(appContext, it) }
        SensingLog.add("Reminder $id snoozed until ${ReminderText.time(due)}.")
    }

    /**
     * The alarm for [id] went off (or [how] says what else found it due): show it, unless it was
     * cancelled or already shown. Logs how late it was and whether the notification could show.
     */
    suspend fun fire(id: Long, late: Boolean = false, how: String = "its alarm") {
        val reminder = dao().get(id) ?: return
        if (reminder.state != Reminder.STATE_PENDING) return
        val now = System.currentTimeMillis()
        dao().setState(id, Reminder.STATE_FIRED, now)
        val shown = ReminderNotifier.show(appContext, reminder, late)
        val lateness = reminder.dueMillis?.let { " ${ReminderText.lateness(now - it)}" } ?: ""
        SensingLog.add(
            "Reminder $id went off ($how)$lateness." +
                if (shown == null) "" else " Its notification couldn't show: $shown"
        )
    }

    /** The decision engine says the user just arrived at [place]. */
    suspend fun arrivedAt(place: String) {
        dao().pendingAt(place).forEach { fire(it.id, how = "arrived at $place") }
    }

    /**
     * Fires every time reminder whose time has come but is still waiting (its alarm was late,
     * or Android lost it), so a reminder is never listed as waiting after its time. Called when
     * Ruby opens, before each chat message, when reminders are listed, and every 15 minutes.
     */
    suspend fun catchUp(how: String) {
        val now = System.currentTimeMillis()
        dao().overdue(now - GRACE_MILLIS).forEach { r ->
            fire(r.id, late = now - r.dueMillis!! > LATE_MILLIS, how = "caught up when $how; its alarm hadn't gone off")
        }
    }

    /**
     * Schedules every waiting time reminder again, e.g. after a restart (Android forgets
     * alarms then) or a restore. Ones whose time passed meanwhile go off now.
     */
    suspend fun rescheduleAll() {
        val now = System.currentTimeMillis()
        var scheduled = 0
        dao().pendingNow().filter { it.dueMillis != null }.forEach { reminder ->
            if (reminder.dueMillis!! <= now) {
                fire(reminder.id, late = now - reminder.dueMillis > LATE_MILLIS, how = "rescheduling")
            } else {
                ReminderAlarms.schedule(appContext, reminder)
                scheduled++
            }
        }
        SensingLog.add("Reminders: $scheduled waiting time reminders scheduled with Android. ${ReminderAlarms.health(appContext).summary()}")
    }

    companion object {
        private const val WEEK_MILLIS = 7 * 24 * 3_600_000L

        /** More than this late counts as missed (the phone was off, say). */
        private const val LATE_MILLIS = 5 * 60_000L

        /** The alarm gets this long before a catch-up fires a reminder instead, so the two don't race. */
        private const val GRACE_MILLIS = 30_000L

        /** How far back "recent reminders" go. */
        const val RECENT_MILLIS = 6 * 3_600_000L
        private const val RECENT_MAX = 10
    }
}
