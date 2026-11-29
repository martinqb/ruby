package com.martin.ruby.reminders

import android.content.Context
import com.anthropic.core.JsonValue
import com.anthropic.models.beta.messages.BetaTool
import com.martin.ruby.chat.ToolBox
import com.martin.ruby.chat.ToolOutcome
import com.martin.ruby.data.PlaceStore
import com.martin.ruby.log.SensingLog
import kotlinx.coroutines.flow.first

/**
 * The reminder tools Claude can call: set, list and cancel.
 *
 * The tool definitions ([DEFINITIONS]) are fixed text, the same in every request. Claude's
 * earlier thinking is only valid against the exact tools it was made with, so anything that
 * changes (like the saved places) must not go in them: the places go in each message's
 * note instead, and [run] checks against the places as they are when it runs.
 */
class ReminderTools(context: Context) : ToolBox {

    private val appContext = context.applicationContext
    private val store = ReminderStore(appContext)

    override val tools: List<BetaTool> get() = DEFINITIONS

    /** The user's message this reply is for, so "in 3 minutes" is read by the phone, not the model. */
    @Volatile private var message: String? = null

    /** When the reminders set during this reply are due, for [RelativeTime.confirmation]. */
    private val setTimes = java.util.Collections.synchronizedList(mutableListOf<Long>())

    /** Call before each reply: the user's newest message. */
    fun startReply(userMessage: String?) {
        message = userMessage
        setTimes.clear()
    }

    /** The due times of reminders set since [startReply]. */
    fun timesSet(): List<Long> = synchronized(setTimes) { setTimes.toList() }

    override suspend fun run(name: String, input: Map<*, *>): ToolOutcome = try {
        when (name) {
            SET -> set(input)
            LIST -> list()
            CANCEL -> cancel(input)
            else -> ToolOutcome("There's no tool called $name.", isError = true)
        }
    } catch (e: Exception) {
        SensingLog.add("Tool $name failed: ${e.message}")
        ToolOutcome("That didn't work on the phone: ${e.message ?: e.javaClass.simpleName}", isError = true)
    }

    private suspend fun set(input: Map<*, *>): ToolOutcome {
        val text = (input["text"] as? String)?.trim().orEmpty()
        val at = (input["at"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val inMinutes = when (val v = input["in_minutes"]) {
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
            else -> null
        }
        val placeAsked = (input["place"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        if (text.isEmpty()) return ToolOutcome("`text` is missing.", isError = true)
        val now = System.currentTimeMillis()
        val said = message?.let { RelativeTime.amounts(it) }.orEmpty()
        val timeGiven = at != null || inMinutes != null
        if (placeAsked != null && timeGiven) return ToolOutcome("Give a time (`in_minutes` or `at`) or a `place`, not both.", isError = true)
        if (placeAsked == null && !timeGiven && said.size != 1) {
            return ToolOutcome("Give `in_minutes` (for \"in 10 minutes\"), `at` (a clock time) or `place`.", isError = true)
        }

        if (placeAsked != null) {
            // The places as they are now, not when the conversation started.
            val savedPlaces = PlaceStore(appContext).places.first().map { it.name }
            val place = savedPlaces.firstOrNull { it.equals(placeAsked, ignoreCase = true) }
                ?: return ToolOutcome(
                    "\"$placeAsked\" isn't a saved place. Saved places: " +
                        (savedPlaces.joinToString(", ").ifEmpty { "none yet (the user can add them on the Places screen)" }) + ".",
                    isError = true,
                )
            alreadySet(text, dueMillis = null, place = place)?.let { return it }
            val r = store.add(text, dueMillis = null, place = place)
            return ToolOutcome(
                "Reminder ${r.id} set for the next time they arrive at $place: $text.",
                action = "Reminder set: $text, when you get to $place",
            )
        }

        val due = when (val d = ReminderText.dueFor(at, inMinutes, said, message?.let { RelativeTime.namesAClockTime(it) } ?: false, now)) {
            is ReminderText.Parsed.Bad -> {
                log("set_reminder(at=$at, in_minutes=$inMinutes) not set: ${d.why}")
                return ToolOutcome(d.why, isError = true)
            }
            is ReminderText.Parsed.Ok -> d.millis
        }
        log(
            "set_reminder(at=$at, in_minutes=$inMinutes); the user said " +
                (if (said.isEmpty()) "no amount of time" else said.joinToString(" / ") { "in " + RelativeTime.words(it) }) +
                "; set for ${ReminderText.time(due)} by the phone's clock (${java.time.ZoneId.systemDefault().id})"
        )
        alreadySet(text, dueMillis = due, place = null)?.let { return it }
        val r = store.add(text, dueMillis = due, place = null)
        setTimes += due
        val time = ReminderText.time(due)
        val clock = ReminderText.shortTime(due, now)
        return ToolOutcome(
            "Reminder ${r.id} set for $clock (${time}, in ${RelativeTime.words(due - now)}): $text. " +
                "Tell the user the time it's set for: $clock." +
                if (ReminderAlarms.canBeExact(appContext)) "" else
                    " Exact timing is off on this phone, so it may be a few minutes late.",
            action = "Reminder set: $text, $time",
        )
    }

    private fun log(line: String) {
        SensingLog.add("Reminders: $line")
        runCatching { android.util.Log.i("RubyReminders", line) }
    }

    /**
     * If the same reminder is already waiting, says so instead of making a second one. Not an
     * error: the user's reminder exists, which is what they asked for.
     */
    private suspend fun alreadySet(text: String, dueMillis: Long?, place: String?): ToolOutcome? {
        val existing = ReminderText.duplicateOf(store.pending(), text, dueMillis, place) ?: return null
        val whenText = existing.place?.let { "for the next time they arrive at $it" }
            ?: "for ${ReminderText.time(existing.dueMillis!!)}"
        SensingLog.add("Reminder ${existing.id} was already set; didn't make a duplicate.")
        return ToolOutcome("Reminder ${existing.id} is already set $whenText: ${existing.text}. No duplicate was made.")
    }

    /** The waiting reminders (with ids, to cancel), then what became of recent ones. */
    private suspend fun list(): ToolOutcome {
        store.catchUp("reminders were listed")
        val now = System.currentTimeMillis()
        val waiting = store.pending().filter { it.dueMillis == null || it.dueMillis > now }
        val text = (if (waiting.isEmpty()) "No reminders are waiting." else "Waiting:\n" + waiting.joinToString("\n") { r ->
            val whenText = r.place?.let { "on arriving at $it" } ?: ReminderText.time(r.dueMillis!!)
            "${r.id}: ${r.text} ($whenText)"
        }) + (ReminderText.recentNote(store.recent(), now)?.let { "\n$it" } ?: "\nNo reminders went off or ended in the last 6 hours.")
        return ToolOutcome(text)
    }

    private suspend fun cancel(input: Map<*, *>): ToolOutcome {
        val id = (input["id"] as? Number)?.toLong() ?: return ToolOutcome("`id` must be a number.", isError = true)
        val reminder = store.get(id) ?: return ToolOutcome("There's no reminder $id.", isError = true)
        return if (store.cancel(id)) {
            ToolOutcome("Reminder $id cancelled: ${reminder.text}.", action = "Reminder cancelled: ${reminder.text}")
        } else {
            ToolOutcome("Reminder $id wasn't waiting (it's ${reminder.state}).", isError = true)
        }
    }

    companion object {
        const val SET = "set_reminder"
        const val LIST = "list_reminders"
        const val CANCEL = "cancel_reminder"

        /**
         * The tool definitions: fixed text, built once, identical in every request. Never put
         * anything that can change (places, the time, the user's state) in here.
         */
        val DEFINITIONS: List<BetaTool> by lazy { SPECS.map { tool(it.name, it.description, it.properties, it.required) } }

        /**
         * The same tools as plain data, for other AI models (OpenAI-style function tools), so
         * Claude's and theirs never drift apart.
         */
        val SPECS: List<ToolSpec> = listOf(
            ToolSpec(
                SET,
                "Set a reminder for the user. Give one of `in_minutes` (an amount of time from now), `at` (a " +
                    "clock time) or `place` (arriving at a saved place). Ruby shows it as a notification then.",
                mapOf(
                    "text" to mapOf(
                        "type" to "string",
                        "description" to "What to remind them of, short and in their words, e.g. \"Call Mom\".",
                    ),
                    "at" to mapOf(
                        "type" to "string",
                        "description" to "Only for a clock time or date the user named (\"at 5 PM\", \"tomorrow at 9\"): " +
                            "local date and time in the phone's time zone, as YYYY-MM-DDTHH:MM on a 24-hour clock. " +
                            "For \"in 10 minutes\" or \"in 2 hours\", give `in_minutes` instead.",
                    ),
                    "in_minutes" to mapOf(
                        "type" to "number",
                        "description" to "For a reminder after an amount of time (\"in 3 minutes\", \"in an hour\"): " +
                            "how many minutes from now, e.g. 3 or 60. The phone works out the clock time.",
                    ),
                    "place" to mapOf(
                        "type" to "string",
                        "description" to "The name of one of the user's saved places, as listed in the " +
                            "\"Saved places\" note on their newest message. Fires the next time they arrive there.",
                    ),
                ),
                required = listOf("text"),
            ),
            ToolSpec(
                LIST,
                "List the reminders waiting to go off, with their ids, and what became of the ones from the last " +
                    "few hours (went off, snoozed, done, dismissed or cancelled, with times).",
                emptyMap(),
                required = emptyList(),
            ),
            ToolSpec(
                CANCEL,
                "Cancel a reminder by id (from list_reminders), for example when the user no longer needs it.",
                mapOf("id" to mapOf("type" to "integer", "description" to "The reminder's id.")),
                required = listOf("id"),
            ),
        )

        private fun tool(name: String, description: String, properties: Map<String, Any>, required: List<String>): BetaTool =
            BetaTool.builder()
                .name(name)
                .description(description)
                .inputSchema(
                    BetaTool.InputSchema.builder()
                        .properties(
                            BetaTool.InputSchema.Properties.builder().apply {
                                properties.forEach { (key, schema) -> putAdditionalProperty(key, JsonValue.from(schema)) }
                            }.build()
                        )
                        .required(required)
                        .build()
                )
                // Inputs stream as they're written; run() checks every field itself.
                .eagerInputStreaming(true)
                .build()
    }
}

/** A tool as plain data: its name, description, JSON-schema properties and required fields. */
data class ToolSpec(val name: String, val description: String, val properties: Map<String, Any>, val required: List<String>)
