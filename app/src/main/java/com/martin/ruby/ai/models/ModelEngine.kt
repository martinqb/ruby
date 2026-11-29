package com.martin.ruby.ai.models

import android.content.Context
import com.martin.ruby.ai.AiEngine
import com.martin.ruby.ai.FreeReminders
import com.martin.ruby.chat.ChatTurn
import com.martin.ruby.chat.ClaudeChat
import com.martin.ruby.chat.ToolBox
import com.martin.ruby.log.SensingLog
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A model other than Claude and Free mode that Ruby can chat with (on the phone, or a cloud or PC service). */
interface ModelChat {
    /**
     * Answers [history] (ending with the user's newest message, already composed with Ruby's
     * notes). With [toolBox], the model may call the low-risk tools [ModelSafety] allows; the phone
     * runs them. [onFirstToken] is called once, when the model starts answering (text or a tool
     * call); [onText] with the reply so far. Throws [ClaudeChat.ChatError].
     */
    suspend fun reply(
        system: String,
        history: List<ChatTurn>,
        toolBox: ToolBox?,
        onFirstToken: () -> Unit = {},
        onText: (String) -> Unit,
    ): OpenAiChat.Reply

    /** Whether this model really calls a tool when asked to (one short test request). */
    suspend fun canUseTools(): Boolean
}

/**
 * The model behind the "On-phone model" and "Cloud or PC model" engines, ready to chat: which one,
 * what to call it, whether it can use tools (checked once per model and remembered), and whether
 * it gets Ruby's lite prompt (on-phone models).
 */
object ModelEngine {

    data class Ready(val chat: ModelChat, val label: String, val toolsOn: Boolean, val lite: Boolean)

    /** With the lite prompt: at most this many memory or project knowledge notes go with a message. */
    const val LITE_NOTES = 2

    /** With the lite prompt: how many recent turns go with a message (the newest included). */
    const val LITE_TURNS = 6

    /** What's on screen for the active engine, e.g. "Gemma 4 E2B (on phone)". Null for Claude and Free mode. */
    fun label(engine: AiEngine, choices: ModelChoices): String? = when (engine) {
        AiEngine.LOCAL -> choices.localModel?.let { "${it.name} (on phone)" } ?: "On-phone model (none chosen)"
        AiEngine.REMOTE -> choices.remoteEndpoint?.let { e -> (e.model.ifBlank { e.name }) + " (${e.name})" } ?: "Cloud or PC model (none chosen)"
        else -> null
    }

    /** The chosen on-phone model's name, for "Loading Gemma 4 E2B…" (null if none is chosen). */
    suspend fun localName(context: Context): String? = ModelStore(context).current().localModel?.name

    /** Gets the chosen model ready (loading an on-phone one if needed). Throws [ClaudeChat.ChatError]. */
    suspend fun connect(context: Context, engine: AiEngine): Ready {
        val store = ModelStore(context)
        val choices = store.current()
        return when (engine) {
            AiEngine.LOCAL -> {
                val model = choices.localModel ?: throw ClaudeChat.ChatError("No on-phone model chosen. Pick one on the Models screen.")
                val label = "${model.name} on the phone"
                when (model.runtime) {
                    Runtime.LITERT_LM -> {
                        val loaded = try {
                            LiteRtRunner.ensure(context, model)
                        } catch (e: IllegalStateException) {
                            throw ClaudeChat.ChatError(e.message ?: "The on-phone model couldn't start.")
                        }
                        val chat = LiteRtChat(loaded, label)
                        Ready(chat, label, toolsFor(store, ModelChoices.localKey(model), choices, chat), lite = true)
                    }
                    Runtime.LLAMA_CPP -> {
                        try {
                            LocalServer.ensure(context, model)
                        } catch (e: IllegalStateException) {
                            throw ClaudeChat.ChatError(e.message ?: "The on-phone model couldn't start.")
                        }
                        val chat = OpenAiChat(LocalServer.baseUrl(), LocalServer.apiKey(), model.id, label, local = true)
                        Ready(chat, label, toolsFor(store, ModelChoices.localKey(model), choices, chat), lite = true)
                    }
                }
            }
            AiEngine.REMOTE -> {
                val e = choices.remoteEndpoint ?: throw ClaudeChat.ChatError("No cloud or PC model chosen. Pick one on the Models screen.")
                ModelCatalog.baseUrlProblem(e.baseUrl)?.let { throw ClaudeChat.ChatError("${e.name}: $it") }
                if (e.model.isBlank()) throw ClaudeChat.ChatError("${e.name} needs a model name. Add it on the Models screen.")
                val key = store.loadKey(e.id)
                if (e.needsKey && key.isNullOrBlank()) throw ClaudeChat.ChatError("${e.name} needs an API key. Add it on the Models screen.")
                if (LocalNetworkPermission.neededFor(e.baseUrl) && !LocalNetworkPermission.granted(context)) {
                    throw ClaudeChat.ChatError(LocalNetworkPermission.ASK.replace("when Android asks", "on the Models screen (Test connection)"))
                }
                val chat = OpenAiChat(e.baseUrl, key, e.model, "${e.model} on ${e.name}")
                Ready(chat, "${e.model} on ${e.name}", toolsFor(store, ModelChoices.remoteKey(e), choices, chat), lite = false)
            }
            else -> throw ClaudeChat.ChatError("That engine doesn't use a model from the Models screen.")
        }
    }

    private suspend fun toolsFor(store: ModelStore, key: String, choices: ModelChoices, chat: ModelChat): Boolean =
        choices.tools[key] ?: checked(store, key, chat)

    private suspend fun checked(store: ModelStore, key: String, chat: ModelChat): Boolean = chat.canUseTools().also { works ->
        SensingLog.add("Models: $key " + if (works) "can use tools." else "can't use tools; actions are off with it.")
        store.setTools(key, works)
    }

    /**
     * "Check again" on the Models screen: loads [model] if needed and tests its tool calling
     * once more, remembering the answer. Returns what to show. Throws [ClaudeChat.ChatError].
     */
    suspend fun checkTools(context: Context, model: LocalModel): String {
        val store = ModelStore(context)
        val label = "${model.name} on the phone"
        val chat: ModelChat = try {
            when (model.runtime) {
                Runtime.LITERT_LM -> LiteRtChat(LiteRtRunner.ensure(context, model), label)
                Runtime.LLAMA_CPP -> {
                    LocalServer.ensure(context, model)
                    OpenAiChat(LocalServer.baseUrl(), LocalServer.apiKey(), model.id, label, local = true)
                }
            }
        } catch (e: IllegalStateException) {
            throw ClaudeChat.ChatError(e.message ?: "The on-phone model couldn't start.")
        }
        LocalServer.touch()
        LiteRtRunner.touch()
        return toolsWords(checked(store, ModelChoices.localKey(model), chat))
    }

    /** "Check again" for a Cloud or PC entry. Throws [ClaudeChat.ChatError]. */
    suspend fun checkTools(context: Context, e: RemoteEndpoint): String {
        val store = ModelStore(context)
        if (e.model.isBlank()) throw ClaudeChat.ChatError("Add a model name first.")
        if (LocalNetworkPermission.neededFor(e.baseUrl) && !LocalNetworkPermission.granted(context)) {
            throw ClaudeChat.ChatError(LocalNetworkPermission.ASK)
        }
        return toolsWords(checked(store, ModelChoices.remoteKey(e), OpenAiChat(e.baseUrl, store.loadKey(e.id), e.model, "${e.model} on ${e.name}")))
    }

    fun toolsWords(works: Boolean) = if (works) "Can use tools: reminders work." else "Can't use tools: actions are off with this model."

    /** The current date and time, as every model's instructions state it ("Saturday, November 28, 2026, 5:20 PM (America/New_York)"). */
    fun dateTime(now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())): String =
        DATE_TIME.format(now) + " (${now.zone.id})"

    private val DATE_TIME = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy, h:mm a", Locale.US)

    /**
     * Ruby's instructions for a Cloud or PC model: exactly Claude's, so her personality, memory and
     * rules are the same, plus the date and time and what this model can't do.
     */
    fun system(toolsOn: Boolean, now: String = dateTime()): String = ClaudeChat.SYSTEM_PROMPT + "\n\n" +
        "The current date and time is $now. Use it for any question about the time or date.\n\n" + if (toolsOn) {
            "With this model, Ruby can use her reminder tools, but nothing that needs the user's yes on the phone: " +
                "those are turned down by the phone. Web search, skills and thinking are only available with Claude."
        } else {
            "With this model Ruby can't use her tools: she can't set, list or cancel reminders. If the user asks for one, " +
                "say plainly that actions are off with this model and suggest switching to Claude. Never say a reminder is set. " +
                "Web search, skills and thinking are only available with Claude."
        }

    /**
     * Ruby's lite instructions for on-phone models: a small model on a phone has to read the whole
     * prompt before its first word, so this is short (under 300 tokens, less than a third of the
     * full prompt). [toolsOffered]: the reminder tools go with this message; [toolsOn]: the model can
     * use tools at all.
     */
    fun liteSystem(toolsOn: Boolean, toolsOffered: Boolean, now: String = dateTime()): String = buildString {
        append(
            "You are Ruby, a warm, friendly personal assistant on the user's phone. Reply in plain spoken English, " +
                "short: one to three sentences unless asked for more. No markdown, lists or emoji. Don't make things up; " +
                "if you don't know, say so.\n"
        )
        append("The current date and time is $now. Use it for any question about the time or date.\n")
        append(
            "Each message starts with notes in square brackets from the phone: what the user is doing right now, the time, " +
                "and sometimes their reminders, the radio, or a few notes from memory. Use them only when they help, and never " +
                "read them out.\n"
        )
        append(
            when {
                toolsOffered -> "To set, list or cancel a reminder, call the reminder tools. Only say a reminder is set after the " +
                    "tool says so."
                toolsOn -> "If the user asks about reminders, the phone will give you the tools for it."
                else -> "With this model you can't set, list or cancel reminders. If asked, say so and suggest Claude. Never say " +
                    "a reminder is set."
            }
        )
    }

    /** Whether a message is about reminders, so the lite prompt carries the reminder tools (and the reminder list). */
    fun aboutReminders(message: String): Boolean =
        FreeReminders.kindOf(message) != null || REMINDER_TALK.containsMatchIn(message.lowercase(Locale.ROOT))

    /** "remind", "reminders", and the other ways people ask for one: "wake me", "an alarm", "don't forget", "ping me". */
    private val REMINDER_TALK = Regex(
        "\\bremind(s|ed|er|ers|ing)?\\b|\\bwake me\\b|\\balarms?\\b|\\bdon'?t (let me )?forget\\b|\\b(ping|nudge|alert) me\\b"
    )

    /**
     * Whether a reply says a reminder was set, added or scheduled. When no tool did it, a small
     * model made it up: Ruby then says plainly under the reply that nothing was set.
     */
    fun claimsReminder(reply: String): Boolean {
        val r = reply.lowercase(Locale.ROOT)
        return Regex("\\b(remind|alarm)").containsMatchIn(r) &&
            Regex("\\b(set|added|created|scheduled|saved)\\b").containsMatchIn(r) &&
            !Regex("\\b(can'?t|cannot|couldn'?t|unable|not able|wasn'?t|isn'?t|didn'?t|no reminder|want me|should i|shall i|would you like|do you want)\\b").containsMatchIn(r)
    }

    /** Shown under a reply that claims a reminder no tool set. */
    fun noReminderSetNote(label: String) =
        "No reminder was actually set: $label said so without using the reminder tool. Try asking again, or use Claude."

    /**
     * The turns sent with the lite prompt: the last [LITE_TURNS], with only the newest message's
     * notes (earlier ones go as they were typed, to keep the prompt short).
     */
    fun liteHistory(turns: List<ChatTurn>): List<ChatTurn> {
        val recent = turns.takeLast(LITE_TURNS).dropWhile { !it.fromUser }
        return recent.mapIndexed { i, t -> if (i < recent.lastIndex && t.fromUser) t.copy(sent = null) else t }
    }

    /** Shown under her reply when this model can't use tools. */
    fun actionsOffNote(label: String) = "Actions are off: $label can't use tools, so Ruby can't set reminders with it."

    /** How long an on-phone model may take to start answering before Ruby stops it. */
    const val FIRST_TOKEN_LIMIT_MS = 60_000L

    fun tooSlow(label: String) =
        "$label didn't start answering within ${FIRST_TOKEN_LIMIT_MS / 1000} seconds, so Ruby stopped it: it's too slow on " +
            "this phone. Try a smaller model, or Claude."
}
