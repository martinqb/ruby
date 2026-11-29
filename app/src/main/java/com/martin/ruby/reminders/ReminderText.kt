package com.martin.ruby.reminders

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** Reading and writing reminder times. Kept free of Android so it's easy to test. */
object ReminderText {

    private val SHOWN = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy, h:mm a", Locale.US)

    /** Like "Tue, Nov 24, 2026, 5:00 PM", in the phone's time zone. */
    fun time(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        SHOWN.format(Instant.ofEpochMilli(millis).atZone(zone))

    /** At most this many reminders go in [snapshot]; the rest are counted. */
    const val SNAPSHOT_MAX = 20

    /**
     * The reminders waiting right now, for the note on each chat message, e.g.
     * "Waiting reminders: 3: Check the oven (Mon, Nov 23, 2026, 1:25 PM); 4: Buy milk (on
     * arriving at Store)". Read fresh for every message, so it's never out of date the way
     * earlier tool results in the conversation can be.
     */
    fun snapshot(pending: List<Reminder>, zone: ZoneId = ZoneId.systemDefault(), nowMillis: Long = System.currentTimeMillis()): String {
        // A time reminder whose time has passed is never "waiting", even if its alarm hasn't gone
        // off yet (ReminderStore.catchUp fires it); it shows under recent reminders once it has.
        val waiting = pending.filter { it.state == Reminder.STATE_PENDING && (it.dueMillis == null || it.dueMillis > nowMillis) }
        if (waiting.isEmpty()) return "Waiting reminders: none."
        val shown = waiting.take(SNAPSHOT_MAX).joinToString("; ") { r ->
            val whenText = r.place?.let { "on arriving at $it" } ?: time(r.dueMillis!!, zone)
            "${r.id}: ${r.text.replace(Regex("\\s+"), " ").trim()} ($whenText)"
        }
        val more = waiting.size - SNAPSHOT_MAX
        return "Waiting reminders: $shown" + if (more > 0) "; and $more more (use list_reminders)." else "."
    }

    private val CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val DAY_CLOCK = DateTimeFormatter.ofPattern("EEE h:mm a", Locale.US)

    /** "8:49 PM" today, "Fri 8:49 PM" on another day. */
    fun shortTime(millis: Long, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli(millis).atZone(zone)
        val sameDay = t.toLocalDate() == Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        return (if (sameDay) CLOCK else DAY_CLOCK).format(t)
    }

    /** How late a reminder went off, for the log: "on time", "12 s late", "8 min late". */
    fun lateness(lateMillis: Long): String = when {
        lateMillis < 5_000 -> "on time"
        lateMillis < 90_000 -> "${lateMillis / 1_000} s late"
        lateMillis < 2 * 3_600_000 -> "${lateMillis / 60_000} min late"
        else -> "${lateMillis / 3_600_000} h late"
    }

    /**
     * What became of a reminder that went off or ended, e.g. "went off 8:49 PM, dismissed
     * 8:52 PM", "went off 8:49 PM, snoozed until 8:59 PM", "cancelled 8:40 PM before it went off".
     */
    fun status(r: Reminder, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        fun t(m: Long) = shortTime(m, nowMillis, zone)
        val fired = r.firedMillis
        val wentOff = fired?.let { f ->
            val late = r.dueMillis != null && r.state != Reminder.STATE_PENDING && f - r.dueMillis > 5 * 60_000
            if (late) "went off late at ${t(f)}" else "went off ${t(f)}"
        }
        val ended = r.endedMillis?.let { " ${t(it)}" } ?: ""
        return when (r.state) {
            Reminder.STATE_FIRED -> "$wentOff, not marked done yet"
            Reminder.STATE_DONE -> if (wentOff != null) "$wentOff, marked done$ended" else "marked done$ended"
            Reminder.STATE_DISMISSED -> "$wentOff, dismissed$ended"
            Reminder.STATE_CANCELLED -> if (wentOff != null) "$wentOff, cancelled$ended" else "cancelled$ended before it went off"
            else -> if (fired != null && r.dueMillis != null) "${wentOff ?: "went off"}, snoozed until ${t(r.dueMillis)}" else "waiting"
        }
    }

    /**
     * The reminders that went off or ended lately, for the note on each chat message, so a model
     * (whichever engine) can tell a reminder that already went off from one never set, e.g.
     * "Recent reminders (last 6 hours; not waiting any more unless snoozed): 7: call Tom (due 8:49 PM),
     * went off 8:49 PM, dismissed 8:52 PM." Null when there are none.
     */
    fun recentNote(recent: List<Reminder>, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
        if (recent.isEmpty()) return null
        val items = recent.joinToString("; ") { r ->
            val due = r.place?.let { "on arriving at $it" } ?: "due ${shortTime(r.dueMillis!!, nowMillis, zone)}"
            // A snoozed one's due time is its new time; say what it was for by its status instead.
            val what = if (r.state == Reminder.STATE_PENDING) "" else " ($due)"
            "${r.id}: ${r.text.replace(Regex("\\s+"), " ").trim()}$what, ${status(r, nowMillis, zone)}"
        }
        return "Recent reminders (last 6 hours; already went off or ended, so not waiting unless snoozed): $items."
    }

    /** Two time reminders this close together count as the same time. */
    const val SAME_TIME_MILLIS = 2 * 60_000L

    /**
     * A waiting reminder in [pending] that's the same as a new one would be: the same text
     * (ignoring case, spacing and a final period) and the same place, or a time within
     * [SAME_TIME_MILLIS]. Null if there's none.
     */
    fun duplicateOf(pending: List<Reminder>, text: String, dueMillis: Long?, place: String?): Reminder? {
        fun norm(s: String) = s.trim().trimEnd('.', '!').replace(Regex("\\s+"), " ").lowercase()
        val wanted = norm(text)
        return pending.firstOrNull { r ->
            r.state == Reminder.STATE_PENDING && norm(r.text) == wanted && when {
                place != null -> r.place.equals(place, ignoreCase = true)
                dueMillis != null -> r.dueMillis != null && kotlin.math.abs(r.dueMillis - dueMillis) <= SAME_TIME_MILLIS
                else -> false
            }
        }
    }

    /** "2026-11-24 17:00", "2026-11-24t17:00Z" or "2026-11-24T17:00:00.000-05:00" as "2026-11-24T17:00...". */
    private fun lenient(text: String): String = text.trim()
        .replace(Regex("^(\\d{4}-\\d{2}-\\d{2})[ tT]+(\\d)"), "$1T$2")
        .replace(Regex("(Z|[+-]\\d{2}:?\\d{2})$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("(\\d{2}:\\d{2}(:\\d{2})?)\\.\\d+$"), "$1")

    /**
     * When a time reminder is due, from what the model sent ([at], [inMinutes]) and the amounts of
     * time the user said ([said], from [RelativeTime.amounts]); the phone's clock does the math.
     * - The user said one amount and no clock time or day: that amount from now, whatever the
     *   model sent (a small model's arithmetic or hour can be off).
     * - Otherwise the model's time, moved to the amount the user said if it's within 2 minutes of one.
     * - Several amounts and a model time that matches none: an error asking for `in_minutes`.
     */
    fun dueFor(
        at: String?, inMinutes: Double?, said: List<Long>, namesClock: Boolean, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault(),
    ): Parsed {
        if (said.size == 1 && !namesClock) return Parsed.Ok(nowMillis + said[0])
        val fromModel: Parsed? = when {
            inMinutes != null -> when {
                inMinutes.isNaN() || inMinutes <= 0 -> Parsed.Bad("`in_minutes` must be more than 0.")
                inMinutes > 2 * 366.0 * 24 * 60 -> Parsed.Bad("That's more than two years away.")
                else -> Parsed.Ok(nowMillis + (inMinutes * 60_000).toLong())
            }
            at != null -> parse(at, nowMillis, zone)
            else -> null
        }
        val wanted = (fromModel as? Parsed.Ok)?.millis
        if (wanted != null) {
            said.map { nowMillis + it }.minByOrNull { kotlin.math.abs(it - wanted) }
                ?.takeIf { kotlin.math.abs(it - wanted) <= 2 * 60_000 }
                ?.let { return Parsed.Ok(it) }
        }
        if (said.size > 1 && !namesClock) {
            return Parsed.Bad(
                "The user said " + said.joinToString(" and ") { "in " + RelativeTime.words(it) } +
                    "; give `in_minutes` for this reminder."
            )
        }
        return fromModel ?: if (said.size == 1) Parsed.Ok(nowMillis + said[0]) else Parsed.Bad("Give `in_minutes`, `at` or `place`.")
    }

    /** Either the time in millis, or why the text isn't a usable reminder time. */
    sealed interface Parsed {
        data class Ok(val millis: Long) : Parsed
        data class Bad(val why: String) : Parsed
    }

    /**
     * Reads a local date and time like "2026-11-24T17:00" (seconds optional) in [zone].
     * It must be in the future (a minute's slack allowed) and within two years. Small models
     * also write "2026-11-24 17:00" or add a zone ("Z", "+00:00", "-05:00") to a time they mean
     * as local; those are read as the same local time.
     */
    fun parse(text: String, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Parsed {
        val local = try {
            LocalDateTime.parse(lenient(text))
        } catch (e: DateTimeParseException) {
            return Parsed.Bad("\"$text\" isn't a date and time like 2026-11-24T17:00.")
        }
        // In a clock change's gap or overlap, atZone picks the sensible nearby time.
        val millis = local.atZone(zone).toInstant().toEpochMilli()
        return when {
            millis < nowMillis - 60_000 -> Parsed.Bad("${time(millis, zone)} is in the past. It's now ${time(nowMillis, zone)}.")
            millis > nowMillis + 2 * 366L * 24 * 3_600_000 -> Parsed.Bad("That's more than two years away.")
            else -> Parsed.Ok(maxOf(millis, nowMillis))
        }
    }
}
