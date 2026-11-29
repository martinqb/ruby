package com.martin.ruby.chat

import android.content.Context
import android.os.SystemClock
import com.martin.ruby.ai.AiEngine
import com.martin.ruby.ai.AiSettings
import com.martin.ruby.ai.FreeChatText
import com.martin.ruby.ai.FreeMode
import com.martin.ruby.ai.FreeReminderRunner
import com.martin.ruby.ai.FreeReminders
import com.martin.ruby.ai.models.ModelEngine
import com.martin.ruby.ai.models.ModelStore
import com.martin.ruby.decision.ContextStatus
import com.martin.ruby.log.SensingLog
import com.martin.ruby.memory.MemoryMessage
import com.martin.ruby.memory.MemoryRecall
import com.martin.ruby.memory.MemoryStore
import com.martin.ruby.memory.NotePicking
import com.martin.ruby.data.PlaceStore
import com.martin.ruby.radio.PresetStore
import com.martin.ruby.radio.Radio
import com.martin.ruby.radio.RadioCommand
import com.martin.ruby.radio.RadioCommands
import com.martin.ruby.reminders.ReminderStore
import com.martin.ruby.reminders.ReminderText
import com.martin.ruby.reminders.ReminderTools
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import com.martin.ruby.voice.VoiceSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Waiting for an on-phone model: [loading] it ("Loading Gemma 4 E2B…"), or for its first token
 * ("Thinking…"), since [since] (SystemClock.elapsedRealtime).
 */
data class Waiting(val since: Long, val loading: String? = null)

/** What the chat screen shows. */
data class ChatUi(
    val turns: List<ChatTurn> = emptyList(),
    /** The reply so far while it streams in, or null. */
    val replying: String? = null,
    val sending: Boolean = false,
    val error: String? = null,
    /** Null until checked. */
    val hasKey: Boolean? = null,
    /** Who's answering: Claude, or Free mode (Gemini Nano on the phone). */
    val engine: AiEngine = AiEngine.CLAUDE,
    /** The model behind an On-phone or Cloud/PC engine, e.g. "Qwen 3.5 9B (on phone)"; null for Claude and Free mode. */
    val modelLabel: String? = null,
    /**
     * Free mode couldn't do this reminder request and Ruby asked "Want me to use Claude for
     * this one?". Answered with [ChatSession.useClaudeForOffer] or [ChatSession.declineOffer].
     */
    val claudeOffer: String? = null,
    /** An on-phone model is loading or hasn't started answering yet: "Thinking…" with a timer and Cancel. */
    val waiting: Waiting? = null,
) {
    /** Whether the chat can be used: Free mode needs no key. */
    val canChat: Boolean get() = hasKey == true || engine != AiEngine.CLAUDE

    /** The active engine and model, for the screen: "Claude", "Free mode", "Qwen 3.5 9B (on phone)". */
    val engineLabel: String get() = modelLabel ?: engine.label
}

/**
 * The current conversation. It lives as long as the app, so leaving the chat screen (or the
 * screen rotating) doesn't lose it or cut off a reply. Every message and reply is also saved
 * to memory.
 *
 * With Claude chosen, Claude answers everything, reminders included. In Free mode, Gemini Nano
 * answers on the phone; reminders go through [FreeReminderRunner]; when Free mode can't do a
 * reminder, Ruby asks before using Claude (only if a key is set); and if Free mode isn't
 * available at all, Claude answers and says so (or, without a key, Ruby says Free mode isn't
 * available).
 *
 * A new conversation starts each time the app starts. Each message takes along a few
 * related messages from earlier conversations ([MemoryRecall]).
 */
object ChatSession {

    /** How many recent turns are sent with each message. */
    private const val MAX_TURNS_SENT = 40

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _ui = MutableStateFlow(ChatUi())
    val ui: StateFlow<ChatUi> = _ui.asStateFlow()

    private val clientLock = Mutex()
    private var chat: ClaudeChat? = null
    private var watchingEngine = false

    fun checkKey(context: Context) {
        val app = context.applicationContext
        scope.launch {
            val has = ApiKeyStore(app).hasKey()
            _ui.update { it.copy(hasKey = has) }
        }
        if (!watchingEngine) {
            watchingEngine = true
            scope.launch {
                kotlinx.coroutines.flow.combine(AiSettings(app).engine, ModelStore(app).choices) { e, m -> e to ModelEngine.label(e, m) }
                    .collect { (e, label) -> _ui.update { it.copy(engine = e, modelLabel = label) } }
            }
        }
    }

    fun saveKey(context: Context, key: String) {
        scope.launch {
            ApiKeyStore(context).save(key)
            dropClient()
            _ui.update { it.copy(hasKey = true, error = null) }
        }
    }

    fun forgetKey(context: Context) {
        scope.launch {
            ApiKeyStore(context).clear()
            dropClient()
            _ui.update { it.copy(hasKey = false, claudeOffer = null) }
        }
    }

    /** Memory ids of this conversation's messages, which recall leaves out (they're sent anyway). */
    private val conversationIds = mutableSetOf<Long>()

    /**
     * This conversation's tools, made once when it starts and sent unchanged with every
     * message. Claude's earlier thinking is only valid against the exact tools it was made
     * with; rebuilding them each message let them drift and broke the chat with a 400.
     */
    private var tools: ToolBox? = null

    /**
     * Ruby's "Opening WEBN 102.7 in iHeartRadio." reply, waiting to hear whether it really played
     * ([Radio.iHeartNews]). [speak]: the request was one whose reply is read aloud.
     */
    private class IHeartReply(val attempt: Int, var turn: ChatTurn, val speak: Boolean)

    private var iHeartReply: IHeartReply? = null
    private var watchingIHeart = false

    private fun watchIHeart(appContext: Context) {
        if (watchingIHeart) return
        watchingIHeart = true
        scope.launch { Radio.iHeartNews.collect { onIHeartNews(appContext, it) } }
    }

    /**
     * What happened in iHeartRadio: her "Opening…" reply (still the latest thing she said) becomes
     * what really happened, so it doesn't stay on screen. If it didn't play, she also says so out
     * loud when the request was spoken, and the message is kept in memory.
     */
    private suspend fun onIHeartNews(appContext: Context, news: Radio.IHeartNews) {
        val pending = iHeartReply?.takeIf { it.attempt == news.attempt } ?: return
        // Ruby has since played something else: what happened to the old station isn't the news.
        if (!news.failed && !Radio.iHeartStillCurrent(news.attempt, news.station)) {
            iHeartReply = null
            return
        }
        val updated = ChatTurn(fromUser = false, text = news.text)
        val latest = _ui.value.turns.lastOrNull() === pending.turn
        when {
            latest -> _ui.update { it.copy(turns = it.turns.dropLast(1) + updated) }
            // The chat moved on: only a failure is worth adding, and not in the middle of a reply.
            news.failed && !_ui.value.sending -> _ui.update { it.copy(turns = it.turns + updated) }
        }
        pending.turn = updated
        if (news.failed) {
            iHeartReply = null
            if (pending.speak) VoiceSession.play(news.text)
            saveToMemory(MemoryStore(appContext), MemoryMessage.ROLE_RUBY, news.text)
        } else if (!latest) {
            iHeartReply = null // her reply is no longer on screen: nothing more to keep up to date
        }
    }

    /** Starts a fresh conversation. Memory keeps the old one, and can recall it from now on. */
    fun newConversation() {
        if (_ui.value.sending) return
        iHeartReply = null
        conversationIds.clear()
        tools = null
        _ui.update { it.copy(turns = emptyList(), error = null, claudeOffer = null) }
    }

    fun dismissError() = _ui.update { it.copy(error = null) }

    /** The reply being worked on, so Cancel can stop it. */
    private var replyJob: Job? = null

    /** Cancel while an on-phone model is loading or thinking: stops it, and Ruby says nothing more. */
    fun cancelReply() {
        val job = replyJob ?: return
        SensingLog.add("Chat: the user cancelled the reply.")
        VoiceSession.stopSpeaking()
        job.cancel(CancellationException(CANCELLED))
        VoiceSession.showNote("Stopped.")
    }

    private const val CANCELLED = "Cancelled by the user"

    /** Debug builds only: the next message is sent with a changed tool list (see [ClaudeChat.reply]). */
    @Volatile var breakNextMessage = false

    /**
     * Sends [text]; returns false (and does nothing) if a reply is still coming. [spoken]
     * means the user said it rather than typed it, so the reply may be read aloud.
     */
    fun send(context: Context, text: String, spoken: Boolean = false): Boolean {
        val message = text.trim()
        if (message.isEmpty() || _ui.value.sending) return false
        val appContext = context.applicationContext
        val label = currentContextLabel()
        val speak = VoiceSession.shouldSpeak(spoken)
        _ui.update {
            it.copy(
                turns = it.turns + ChatTurn(fromUser = true, text = message),
                sending = true, replying = "", error = null, claudeOffer = null,
            )
        }

        replyJob = scope.launch {
            val memory = MemoryStore(appContext)
            // Radio commands are done on the phone, in either engine, without asking any AI.
            val radioCommand = RadioCommands.parse(
                message, Radio.anythingPlaying(appContext), PresetStore(appContext).current(), retryOffered = Radio.retryOffered(),
            )
            if (radioCommand == null) Radio.forgetRetryOffer()
            radioCommand?.let { command ->
                saveToMemory(memory, MemoryMessage.ROLE_USER, message)
                watchIHeart(appContext)
                val attemptBefore = Radio.iHeartAttempt
                val reply = when (command) {
                    is RadioCommand.Play -> Radio.play(appContext, command.station)
                    RadioCommand.Stop -> Radio.stopSaid(appContext)
                    RadioCommand.NoStations -> RadioCommands.NO_STATIONS
                }
                val rubyTurn = ChatTurn(fromUser = false, text = reply)
                _ui.update { it.copy(turns = it.turns + rubyTurn, sending = false, replying = null) }
                // Opened in iHeartRadio: this reply is updated once the phone knows whether it played.
                iHeartReply = if (Radio.iHeartAttempt != attemptBefore) IHeartReply(Radio.iHeartAttempt, rubyTurn, speak) else null
                saveToMemory(memory, MemoryMessage.ROLE_RUBY, reply)
                return@launch
            }
            // Look before saving the new message, so it doesn't find itself. Recall is the same
            // whichever engine answers; the lite prompt only sends fewer of what it found.
            val memories = recall(memory, message)
            saveToMemory(memory, MemoryMessage.ROLE_USER, message)
            val engine = AiSettings(appContext).current()
            // On-phone models get the lite prompt: at most a couple of notes, and the reminder
            // and place lists only when the message is about reminders.
            val lite = engine == AiEngine.LOCAL
            val reminderTalk = !lite || ModelEngine.aboutReminders(message)
            // The lite prompt keeps only notes that really match; the others go to every other engine.
            val pick = if (lite) NotePicking.lite(memories, message, ModelEngine.LITE_NOTES) else NotePicking.all(memories)
            val sentMemories = pick.sent
            logNotes(_ui.value.modelLabel ?: engine.label, lite, message, pick, engine)
            // A reminder whose time came while its alarm was late goes off now, so it's never
            // listed as waiting after its time.
            runCatching { ReminderStore(appContext).catchUp("a chat message was sent") }
            // The date and time go with every message, for every engine.
            val now = "${ReminderText.time(System.currentTimeMillis())} (${ZoneId.systemDefault().id})"
            val turn = ChatTurn(
                fromUser = true,
                text = message,
                // The reminders as they are right now, so Ruby never goes by stale tool results.
                sent = ClaudeChat.compose(
                    message, label, now,
                    if (reminderTalk) currentReminders(appContext) else null,
                    if (reminderTalk) currentPlaces(appContext) else null,
                    MemoryRecall.formatRecalled(sentMemories),
                    radio = Radio.note(),
                    // Every engine, every message: what became of reminders lately, so one that went
                    // off doesn't look like one never set (even after switching engines).
                    recentReminders = recentReminders(appContext),
                ),
                memoriesUsed = sentMemories.size,
            )
            _ui.update { it.copy(turns = it.turns.dropLast(1) + turn) }
            VoiceSession.replyStarted(speak)
            try {
                if (engine == AiEngine.FREE) {
                    replyFree(appContext, memory, message, turn)
                } else if (engine.usesModelsScreen) {
                    replyWithModel(appContext, memory, engine, message)
                } else {
                    replyWithClaude(appContext, memory, _ui.value.turns, note = null)
                }
            } catch (e: ClaudeChat.ChatError) {
                SensingLog.add("Chat: ${e.message}")
                VoiceSession.replyFailed(e.message ?: "I couldn't answer.")
                _ui.update { it.copy(error = e.message) }
            } catch (e: CancellationException) {
                if (e.message == CANCELLED) VoiceSession.replyFinished()
                throw e
            } catch (e: Exception) {
                // Never show raw errors; log them whole.
                ClaudeChat.logError("Chat failed", e)
                VoiceSession.replyFailed(ClaudeChat.LOST_TRAIN_OF_THOUGHT)
                _ui.update { it.copy(error = ClaudeChat.LOST_TRAIN_OF_THOUGHT) }
            } finally {
                _ui.update { it.copy(sending = false, replying = null, waiting = null) }
            }
        }
        return true
    }

    /** Claude answers [history] (ending with the user's message). [note] goes under the reply, e.g. why Claude answered. */
    private suspend fun replyWithClaude(appContext: Context, memory: MemoryStore, history: List<ChatTurn>, note: String?) {
        val client = client(appContext)
        val toolBox = tools ?: ReminderTools(appContext).also { tools = it }
        (toolBox as? ReminderTools)?.startReply(history.lastOrNull { it.fromUser }?.text)
        val alter = breakNextMessage.also { breakNextMessage = false }
        val reply = client.reply(history.takeLast(MAX_TURNS_SENT).dropWhile { !it.fromUser }, toolBox, alter) { soFar ->
            _ui.update { it.copy(replying = soFar) }
            VoiceSession.replyProgress(soFar)
        }
        val text = withSetTime(reply.text, toolBox)
        VoiceSession.replyFinished()
        _ui.update { state ->
            // If earlier thinking had to be dropped to get this reply, drop it from the
            // stored turns too, so the next message doesn't hit the same refusal.
            val earlier = if (reply.thinkingStripped) {
                state.turns.map { t -> t.transcript?.let { t.copy(transcript = it.withoutThinking()) } ?: t }
            } else {
                state.turns
            }
            val actions = listOfNotNull(note) + reply.actions
            state.copy(
                turns = earlier + ChatTurn(
                    fromUser = false, text = text, actions = actions, transcript = reply.transcript, toolActions = reply.actions,
                )
            )
        }
        saveToMemory(memory, MemoryMessage.ROLE_RUBY, text)
    }

    /**
     * An On-phone or Cloud/PC model answers, with Ruby's same instructions, memory notes and (if the
     * model can call them) reminder tools; the phone enforces the safety rules ([ModelSafety]).
     * Never handed to Claude automatically.
     */
    private suspend fun replyWithModel(appContext: Context, memory: MemoryStore, engine: AiEngine, message: String) {
        val onPhone = engine == AiEngine.LOCAL
        if (onPhone) _ui.update { it.copy(waiting = Waiting(SystemClock.elapsedRealtime(), loading = ModelEngine.localName(appContext))) }
        val ready = ModelEngine.connect(appContext, engine)
        // The lite prompt carries the reminder tools only when the message is about reminders.
        val offerTools = ready.toolsOn && (!ready.lite || ModelEngine.aboutReminders(message))
        val toolBox = if (offerTools) tools ?: ReminderTools(appContext).also { tools = it } else null
        (toolBox as? ReminderTools)?.startReply(message)
        val history = if (ready.lite) ModelEngine.liteHistory(_ui.value.turns) else _ui.value.turns.takeLast(MAX_TURNS_SENT).dropWhile { !it.fromUser }
        val system = if (ready.lite) ModelEngine.liteSystem(ready.toolsOn, offerTools) else ModelEngine.system(ready.toolsOn)
        if (onPhone) _ui.update { it.copy(waiting = Waiting(SystemClock.elapsedRealtime())) }
        val ask: suspend (() -> Unit) -> com.martin.ruby.ai.models.OpenAiChat.Reply = { onFirst ->
            ready.chat.reply(system, history, toolBox, onFirstToken = {
                onFirst()
                _ui.update { it.copy(waiting = null) }
            }) { soFar ->
                _ui.update { it.copy(replying = soFar, waiting = null) }
                VoiceSession.replyProgress(soFar)
            }
        }
        val reply = if (onPhone) withFirstTokenLimit(ready.label, ask) else ask {}
        if (onPhone) com.martin.ruby.ai.models.LocalServer.touch().also { com.martin.ruby.ai.models.LiteRtRunner.touch() }
        val text = withSetTime(reply.text, toolBox)
        VoiceSession.replyFinished()
        // A small model may say "I've set a reminder" without calling the tool: say plainly that nothing was set.
        val madeUp = reply.toolsRun.isEmpty() && ModelEngine.claimsReminder(text)
        if (madeUp) SensingLog.add("Models: ${ready.label} said a reminder was set, but no tool set one.")
        val notes = listOf("Answered by ${ready.label}") +
            (if (ready.toolsOn) emptyList() else listOf(ModelEngine.actionsOffNote(ready.label))) + reply.actions +
            (if (madeUp) listOf(ModelEngine.noReminderSetNote(ready.label)) else emptyList())
        _ui.update { it.copy(turns = it.turns + ChatTurn(fromUser = false, text = text, actions = notes, toolActions = reply.actions)) }
        saveToMemory(memory, MemoryMessage.ROLE_RUBY, text)
    }

    /**
     * [reply], plus "Set for 3:29 PM." when reminders were set in it and it doesn't already say
     * their clock time, so a wrong time is heard and seen right away. The added words are spoken too.
     */
    private fun withSetTime(reply: String, toolBox: ToolBox?): String {
        val times = (toolBox as? ReminderTools)?.timesSet().orEmpty()
        val extra = com.martin.ruby.reminders.RelativeTime.confirmation(reply, times, System.currentTimeMillis()) ?: return reply
        val text = if (reply.isBlank()) extra else reply.trimEnd() + " " + extra
        VoiceSession.replyProgress(text)
        return text
    }

    /**
     * Runs [ask], stopping it if the model hasn't started answering within
     * [ModelEngine.FIRST_TOKEN_LIMIT_MS]: then it's too slow on this phone, and Ruby says so.
     */
    private suspend fun <T> withFirstTokenLimit(label: String, ask: suspend (onFirst: () -> Unit) -> T): T = coroutineScope {
        val first = CompletableDeferred<Unit>()
        var timedOut = false
        val work = async { ask { first.complete(Unit) } }
        val timer = launch {
            delay(ModelEngine.FIRST_TOKEN_LIMIT_MS)
            if (!first.isCompleted) {
                timedOut = true
                work.cancel()
            }
        }
        try {
            work.await()
        } catch (e: CancellationException) {
            if (timedOut) {
                ensureActive()
                SensingLog.add("Chat: $label gave no first token within ${ModelEngine.FIRST_TOKEN_LIMIT_MS / 1000} s; stopped.")
                throw ClaudeChat.ChatError(ModelEngine.tooSlow(label))
            }
            throw e
        } finally {
            timer.cancel()
        }
    }

    /** Free mode: Gemini Nano answers, the phone does reminders, Claude only as the rules allow. */
    private suspend fun replyFree(appContext: Context, memory: MemoryStore, message: String, turn: ChatTurn) {
        val hasKey = ApiKeyStore(appContext).hasKey()
        if (!FreeMode.ready()) {
            if (hasKey) {
                SensingLog.add("Chat: Free mode isn't available; Claude answered.")
                replyWithClaude(appContext, memory, _ui.value.turns, note = "Answered by Claude: Free mode isn't available right now.")
                return
            }
            throw ClaudeChat.ChatError("Free mode isn't available on this phone right now, and there's no Claude key to fall back on.")
        }

        FreeReminders.kindOf(message)?.let { kind ->
            val outcome = FreeReminderRunner(appContext) { system, prompt -> FreeMode.write(system, prompt, maxTokens = 200) }
                .handle(kind, message)
            val text = outcome.couldNot?.let { FreeReminders.cantDo(it, claudeOffered = hasKey) } ?: outcome.reply
            say(text)
            _ui.update {
                it.copy(
                    turns = it.turns + ChatTurn(
                        fromUser = false, text = text, actions = listOfNotNull(outcome.action), toolActions = listOfNotNull(outcome.action),
                    ),
                    claudeOffer = if (outcome.couldNot != null && hasKey) message else null,
                )
            }
            saveToMemory(memory, MemoryMessage.ROLE_RUBY, text)
            return
        }

        val earlier = _ui.value.turns.dropLast(1).takeLast(MAX_TURNS_SENT).map { it.fromUser to it.historyText }
        val prompt = FreeChatText.prompt(earlier, turn.sent ?: message)
        val text = try {
            FreeMode.write(FreeChatText.SYSTEM_PROMPT, prompt, maxTokens = 1_000) { soFar ->
                _ui.update { it.copy(replying = soFar) }
                VoiceSession.replyProgress(soFar)
            }
        } catch (e: FreeMode.Failed) {
            SensingLog.add("Chat: Free mode failed (${e.code}): ${e.message}")
            if (hasKey) {
                VoiceSession.replyStarted(VoiceSession.ui.value.readingReply)
                replyWithClaude(appContext, memory, _ui.value.turns, note = "Answered by Claude: ${e.message?.trimEnd('.')}.")
                return
            }
            throw ClaudeChat.ChatError(e.message ?: "Free mode couldn't answer.")
        }
        VoiceSession.replyFinished()
        _ui.update { it.copy(turns = it.turns + ChatTurn(fromUser = false, text = text)) }
        saveToMemory(memory, MemoryMessage.ROLE_RUBY, text)
    }

    /** A reply written on the phone: shown and, if this reply is read aloud, spoken. */
    private fun say(text: String) {
        VoiceSession.replyProgress(text)
        VoiceSession.replyFinished()
    }

    /** "Yes": Claude does the reminder request Free mode couldn't. */
    fun useClaudeForOffer(context: Context) {
        val message = _ui.value.claudeOffer ?: return
        if (_ui.value.sending) return
        val appContext = context.applicationContext
        // Claude sees the conversation up to and including that request.
        val turns = _ui.value.turns
        val index = turns.indexOfLast { it.fromUser && it.text == message }
        if (index < 0) return
        _ui.update { it.copy(claudeOffer = null, sending = true, replying = "", error = null) }
        scope.launch {
            VoiceSession.replyStarted(false)
            try {
                replyWithClaude(appContext, MemoryStore(appContext), turns.subList(0, index + 1), note = "Done by Claude, as you asked.")
            } catch (e: ClaudeChat.ChatError) {
                _ui.update { it.copy(error = e.message) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ClaudeChat.logError("Chat failed", e)
                _ui.update { it.copy(error = ClaudeChat.LOST_TRAIN_OF_THOUGHT) }
            } finally {
                _ui.update { it.copy(sending = false, replying = null) }
            }
        }
    }

    /** "No thanks": nothing goes to Claude. */
    fun declineOffer() = _ui.update { it.copy(claudeOffer = null) }

    /**
     * The same label memory uses: the strongest state of the last 10 seconds (so taking the
     * phone out to type doesn't turn "Walking" into "Moving"), or failing that the current one.
     */
    private fun currentContextLabel(): String? =
        (ContextStatus.strongestRecent(SystemClock.elapsedRealtime()) ?: ContextStatus.reading.value?.state)?.label

    /**
     * The waiting reminders, read fresh for this message. Null (no note) if memory can't be
     * opened; Ruby's instructions then fall back to calling list_reminders.
     */
    private suspend fun currentReminders(context: Context): String? = try {
        ReminderText.snapshot(ReminderStore(context).pending())
    } catch (e: Exception) {
        SensingLog.add("Couldn't read reminders for the chat: ${e.message}")
        null
    }

    /** What became of reminders in the last few hours, or null if none (or memory can't be opened). */
    private suspend fun recentReminders(context: Context): String? = try {
        ReminderText.recentNote(ReminderStore(context).recent(), System.currentTimeMillis())
    } catch (e: Exception) {
        null
    }

    /**
     * The saved places' names, read fresh for this message, e.g. "Saved places: Home, Work."
     * They go in the message rather than the tools, so the tools never change mid-chat.
     */
    private suspend fun currentPlaces(context: Context): String? = try {
        val names = PlaceStore(context).places.first().map { it.name }
        "Saved places: " + (names.joinToString(", ").ifEmpty { "none" }) + "."
    } catch (e: Exception) {
        null
    }

    /**
     * Exactly which memory and project knowledge notes go with this message, where each came
     * from, and which were left out, so the answer can be checked against them. On the on-screen
     * log and in logcat ("RubyNotes"). Free mode's reminder requests don't use the notes.
     */
    private fun logNotes(label: String, lite: Boolean, message: String, pick: NotePicking.Pick, engine: AiEngine) {
        val lines = NotePicking.log(label, lite, message, pick).toMutableList()
        if (engine == AiEngine.FREE && FreeReminders.kindOf(message) != null && pick.sent.isNotEmpty()) {
            lines[0] += " (Free mode's reminder helper answers this one and doesn't use them.)"
        }
        // Newest first on screen, so add the details first and the heading last (it shows on top).
        lines.asReversed().forEach(SensingLog::add)
        lines.forEach { android.util.Log.i("RubyNotes", it) }
    }

    /** Related past messages, or none if memory can't be searched (the chat still works). */
    private suspend fun recall(memory: MemoryStore, message: String): List<MemoryRecall.Recalled> = try {
        memory.recall(message, exclude = conversationIds.toSet()).also {
            if (it.isNotEmpty()) SensingLog.add("Chat: sending ${it.size} related memories along.")
        }
    } catch (e: Exception) {
        SensingLog.add("Couldn't search memory for the chat: ${e.message}")
        emptyList()
    }

    private suspend fun saveToMemory(memory: MemoryStore, role: String, text: String) {
        try {
            conversationIds += memory.add(role, text)
        } catch (e: Exception) {
            // The chat still works if memory can't be opened; the Memory screen explains why.
            SensingLog.add("Couldn't save a chat message to memory: ${e.message}")
        }
    }

    private suspend fun client(context: Context): ClaudeChat = clientLock.withLock {
        chat ?: run {
            val key = ApiKeyStore(context).load()
                ?: throw ClaudeChat.ChatError("No API key saved. Add one to start chatting.")
            ClaudeChat(key).also { chat = it }
        }
    }

    private suspend fun dropClient() = clientLock.withLock {
        chat?.let { old -> withContext(Dispatchers.IO) { old.close() } }
        chat = null
    }
}
