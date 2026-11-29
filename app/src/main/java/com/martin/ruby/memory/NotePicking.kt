package com.martin.ruby.memory

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Which recalled notes go with a message, and the log of exactly what was sent and why. Recall
 * ([MemoryRecall]) finds notes by keyword, best first; for the lite prompt (small on-phone
 * models) this keeps only notes that really match, since a small model takes any note as fact.
 * Kept free of Android so it's easy to test.
 */
object NotePicking {

    /** A recalled note that wasn't sent, and why. */
    data class LeftOut(val item: MemoryRecall.Recalled, val why: String)

    data class Pick(val sent: List<MemoryRecall.Recalled>, val leftOut: List<LeftOut>)

    /** Every recalled note goes (Claude, Free mode, Cloud or PC models): recall already chose at most 5. */
    fun all(items: List<MemoryRecall.Recalled>) = Pick(items, emptyList())

    /**
     * The lite prompt's notes, at most [max], best first. A note must share at least 2 of the
     * message's meaningful words (1 when the message has only one), so one common word like
     * "time" isn't enough. Left out as well: the same question asked before (it adds nothing),
     * and Ruby's own old replies with a clock time in them unless they match 2 words (an old
     * "It's 3:15 PM" is a stale fact a small model may repeat).
     */
    fun lite(items: List<MemoryRecall.Recalled>, message: String, max: Int): Pick {
        val words = MemoryRecall.words(message)
        val need = if (words.size >= 2) 2 else 1
        val sent = mutableListOf<MemoryRecall.Recalled>()
        val leftOut = mutableListOf<LeftOut>()
        for (item in items) {
            val text = textOf(item)
            val hits = matched(words, text)
            val why = when {
                hits.size < need -> "matches only ${hits.size} of the message's words" + hits.joinToString(", ", " (", ")").takeIf { hits.isNotEmpty() }.orEmpty()
                item is MemoryRecall.Recalled.Message && item.message.role == MemoryMessage.ROLE_USER && sameQuestion(words, text) ->
                    "the same question asked before"
                item is MemoryRecall.Recalled.Message && item.message.role == MemoryMessage.ROLE_RUBY && CLOCK.containsMatchIn(text) && hits.size < 2 ->
                    "an old reply of Ruby's with a time in it"
                sent.size >= max -> "the lite prompt takes at most $max"
                else -> null
            }
            if (why == null) sent += item else leftOut += LeftOut(item, why)
        }
        return Pick(sent, leftOut)
    }

    /** The message's [words] found in [text] (matching word starts, so "reminders" matches "remind"). */
    fun matched(words: List<String>, text: String): List<String> {
        val tokens = text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        return words.filter { w ->
            val stem = stem(w)
            tokens.any { t -> t.startsWith(stem) || (t.length >= 4 && w.startsWith(stem(t))) }
        }
    }

    private fun stem(word: String): String {
        if (word.all(Char::isDigit)) return word
        for (end in listOf("ings", "ing", "ers", "ies", "ed", "er", "es", "s")) {
            if (word.endsWith(end) && word.length - end.length >= 3) return word.dropLast(end.length)
        }
        return word
    }

    /** Whether a past user message is just this question again (all its meaningful words are in [words]). */
    private fun sameQuestion(words: List<String>, text: String): Boolean {
        val theirs = MemoryRecall.words(text)
        return theirs.isNotEmpty() && theirs.all { t -> matched(words, t).isNotEmpty() }
    }

    private val CLOCK = Regex("\\b\\d{1,2}:\\d{2}\\b|\\b\\d{1,2} ?([ap]\\.?m\\.?)(?![a-z])", RegexOption.IGNORE_CASE)

    private fun textOf(item: MemoryRecall.Recalled): String = when (item) {
        is MemoryRecall.Recalled.Message -> item.message.text
        is MemoryRecall.Recalled.Summary -> item.summary.text
    }

    /**
     * The log for one message: which notes went to [engine], where each came from (memory id,
     * date, who said it; a day summary; or a project knowledge section), the words it matched,
     * and how it starts; then the ones left out and why.
     */
    fun log(engine: String, lite: Boolean, message: String, pick: Pick, zone: ZoneId = ZoneId.systemDefault()): List<String> {
        val words = MemoryRecall.words(message)
        val head = "Notes: ${pick.sent.size} sent to $engine" + (if (lite) " (lite prompt)" else "") +
            (if (pick.leftOut.isNotEmpty()) ", ${pick.leftOut.size} left out" else "") +
            ". Searched for: " + (words.joinToString(", ").ifEmpty { "nothing (no meaningful words)" }) + "."
        return listOf(head) +
            pick.sent.mapIndexed { i, item -> "Notes: sent ${i + 1}: ${describe(item, words, zone)}" } +
            pick.leftOut.map { "Notes: left out (${it.why}): ${describe(it.item, words, zone)}" }
    }

    /** One note, for the log: e.g. "memory #812, Fri, Nov 27, 6:02 PM, the user said; matched remind, call: "remind me to call…"". */
    fun describe(item: MemoryRecall.Recalled, words: List<String>, zone: ZoneId = ZoneId.systemDefault()): String {
        val text = textOf(item)
        val source = when (item) {
            is MemoryRecall.Recalled.Message -> {
                val m = item.message
                if (m.isKnowledge) {
                    "project knowledge" + (KNOWLEDGE_SECTION.find(m.text)?.groupValues?.get(1)?.let { ", section \"$it\"" } ?: "") + " (#${m.id})"
                } else {
                    val who = if (m.role == MemoryMessage.ROLE_RUBY) "Ruby said" else "the user said"
                    "memory #${m.id}, ${WHEN.format(Instant.ofEpochMilli(m.timeMillis).atZone(zone))}, $who"
                }
            }
            is MemoryRecall.Recalled.Summary ->
                "day summary of ${DAY.format(LocalDate.parse(item.summary.day))} (#${item.summary.id})"
        }
        val hits = matched(words, text)
        val start = (if (item is MemoryRecall.Recalled.Message && item.message.isKnowledge) text.substringAfter(":\n", text) else text)
            .replace(Regex("\\s+"), " ").trim()
        return "$source; matched " + (hits.joinToString(", ").ifEmpty { "nothing (found by the search's word forms)" }) +
            ": \"" + (if (start.length > 80) start.take(80).trimEnd() + "…" else start) + "\""
    }

    private val KNOWLEDGE_SECTION = Regex("section \"([^\"]+)\"")
    private val WHEN = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy, h:mm a", Locale.US)
    private val DAY = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US)
}
