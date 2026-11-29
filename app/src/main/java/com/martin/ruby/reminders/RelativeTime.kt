package com.martin.ruby.reminders

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * "In 3 minutes", "in an hour and a half", "20 minutes from now": amounts of time the user said,
 * read on the phone, so the clock time comes from the phone's own clock and time zone instead of
 * a model's arithmetic (Nov 29, 2026: Gemma 4 E2B set "in 3 minutes" at 3:26 PM for 5:29 PM).
 */
object RelativeTime {

    private const val SECOND = 1_000L
    private const val MINUTE = 60 * SECOND
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    private val UNITS = mapOf(
        "s" to SECOND, "sec" to SECOND, "secs" to SECOND, "second" to SECOND, "seconds" to SECOND,
        "m" to MINUTE, "min" to MINUTE, "mins" to MINUTE, "minute" to MINUTE, "minutes" to MINUTE,
        "h" to HOUR, "hr" to HOUR, "hrs" to HOUR, "hour" to HOUR, "hours" to HOUR,
        "day" to DAY, "days" to DAY, "week" to 7 * DAY, "weeks" to 7 * DAY,
    )

    private val SMALL = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    ).withIndex().associate { (i, w) -> w to i.toDouble() }
    private val TENS = mapOf("twenty" to 20.0, "thirty" to 30.0, "forty" to 40.0, "fifty" to 50.0, "sixty" to 60.0, "ninety" to 90.0)

    /** The amounts of time the user said from now, in millis, each once, in the order said. */
    fun amounts(message: String): List<Long> {
        val t = TOKEN.findAll(message.lowercase(Locale.ROOT).replace('-', ' ')).map { it.value }.toList()
        val found = mutableListOf<Long>()
        var i = 0
        while (i < t.size) {
            val trigger = t[i] == "in" || t[i] == "after"
            val start = if (trigger) i + 1 else i
            val read = amountAt(t, start)
            val fromNow = read != null && t.getOrNull(read.second) == "from" && t.getOrNull(read.second + 1) == "now"
            if (read != null && read.first > 0 && (trigger || fromNow)) {
                if (read.first !in found) found += read.first
                i = read.second
            } else {
                i++
            }
        }
        return found
    }

    /**
     * Whether the message also names a clock time or a day ("at 5", "5:30", "tomorrow", "Friday"),
     * so an amount in it might not be what a given reminder is for.
     */
    fun namesAClockTime(message: String): Boolean = CLOCK.containsMatchIn(message.lowercase(Locale.ROOT))

    /** "3 minutes", "1 hour 30 minutes", "2 days": an amount as words, for the tool result. */
    fun words(millis: Long): String {
        val parts = mutableListOf<String>()
        var left = (millis + SECOND / 2) / SECOND * SECOND
        for ((size, name) in listOf(DAY to "day", HOUR to "hour", MINUTE to "minute", SECOND to "second")) {
            val n = left / size
            if (n > 0) parts += "$n $name" + if (n == 1L) "" else "s"
            left -= n * size
        }
        return parts.joinToString(" ").ifEmpty { "0 seconds" }
    }

    /**
     * The sentence Ruby adds after a reply that set reminders, so the time is heard and seen
     * ("Set for 3:29 PM."), unless the reply already says that clock time. Null if nothing to add.
     */
    fun confirmation(reply: String, dueTimes: List<Long>, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
        if (dueTimes.isEmpty()) return null
        val missing = dueTimes.distinct().filter { due ->
            val clock = Instant.ofEpochMilli(due).atZone(zone)
            val h = clock.hour % 12
            val said = String.format(Locale.US, "%d:%02d", if (h == 0) 12 else h, clock.minute)
            !Regex("(^|[^\\d])" + Regex.escape(said) + "(?!\\d)").containsMatchIn(reply)
        }
        if (missing.isEmpty()) return null
        return "Set for " + missing.joinToString(" and ") { ReminderText.shortTime(it, nowMillis, zone) } + "."
    }

    /** An amount starting at token [i]: (millis, the token after it), or null. */
    private fun amountAt(t: List<String>, i: Int): Pair<Long, Int>? {
        var j = i
        var total = 0.0
        var parts = 0
        while (j < t.size) {
            // "half an hour", "a half hour", "a quarter of an hour"
            var k = j
            if (t.getOrNull(k) == "a" || t.getOrNull(k) == "an") k++
            val fraction = when (t.getOrNull(k)) { "half" -> 0.5; "quarter" -> 0.25; else -> null }
            if (fraction != null) {
                var m = k + 1
                if (t.getOrNull(m) == "of") m++
                if (t.getOrNull(m) == "an" || t.getOrNull(m) == "a") m++
                if (t.getOrNull(m) == "hour") {
                    total += fraction * HOUR; parts++; j = m + 1
                    if (!next(t, j)) break else { j = skipJoin(t, j); continue }
                }
            }
            var (number, afterNumber) = number(t, j) ?: break
            // "2 and a half hours"
            if (t.getOrNull(afterNumber) == "and" && t.getOrNull(afterNumber + 1) == "a" && t.getOrNull(afterNumber + 2) == "half" &&
                UNITS.containsKey(t.getOrNull(afterNumber + 3))
            ) {
                number += 0.5; afterNumber += 3
            }
            val unit = UNITS[t.getOrNull(afterNumber) ?: break] ?: break
            total += number * unit
            parts++
            j = afterNumber + 1
            // "an hour and a half", "2 and a half hours" (the latter read as 2 hours, then "and a half")
            if (t.getOrNull(j) == "and" && t.getOrNull(j + 1) == "a" && t.getOrNull(j + 2) == "half") {
                total += unit / 2.0; j += 3
            }
            if (!next(t, j)) break
            j = skipJoin(t, j)
        }
        return if (parts == 0) null else Pair(total.toLong(), j)
    }

    /** Whether another part of the same amount follows ("1 hour and 30 minutes", "1 hour, 30 minutes"). */
    private fun next(t: List<String>, j: Int): Boolean {
        val k = skipJoin(t, j)
        return number(t, k)?.let { (_, after) -> UNITS.containsKey(t.getOrNull(after)) } ?: false
    }

    private fun skipJoin(t: List<String>, j: Int) = if (t.getOrNull(j) == "and" || t.getOrNull(j) == ",") j + 1 else j

    /** A number at token [j] (digits, words, "a", "an", "a couple of"): (value, the token after it). */
    private fun number(t: List<String>, j: Int): Pair<Double, Int>? {
        val w = t.getOrNull(j) ?: return null
        w.toDoubleOrNull()?.let { return it to j + 1 }
        if (w == "a" || w == "an") {
            if (t.getOrNull(j + 1) == "couple") return 2.0 to (if (t.getOrNull(j + 2) == "of") j + 3 else j + 2)
            return 1.0 to j + 1
        }
        if (w == "couple") return 2.0 to (if (t.getOrNull(j + 1) == "of") j + 2 else j + 1)
        SMALL[w]?.let { return it to j + 1 }
        TENS[w]?.let { tens ->
            val unit = SMALL[t.getOrNull(j + 1) ?: ""]?.takeIf { it in 1.0..9.0 }
            return if (unit != null) (tens + unit) to j + 2 else tens to j + 1
        }
        return null
    }

    private val TOKEN = Regex("\\d+(\\.\\d+)?|[a-z]+|,")

    // "at 5", "5:30", "5 pm", "tomorrow", "tonight", a weekday, "noon", "o'clock", "this evening".
    private val CLOCK = Regex(
        "\\bat \\d|\\d:\\d\\d|\\d\\s*(am|pm|a\\.m|p\\.m)\\b|\\b(tomorrow|tonight|today at|noon|midnight|o'?clock|" +
            "monday|tuesday|wednesday|thursday|friday|saturday|sunday|next week|this (morning|afternoon|evening))\\b"
    )
}
