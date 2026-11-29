package com.martin.ruby.ai.models

import android.content.Context
import android.os.SystemClock
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import com.martin.ruby.chat.ChatTurn
import com.martin.ruby.chat.ClaudeChat
import com.martin.ruby.chat.ToolBox
import com.martin.ruby.log.SensingLog
import com.martin.ruby.reminders.ReminderTools
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Runs a .litertlm model with Google's LiteRT-LM, on the phone's GPU (the processor if the GPU
 * won't start). One model is loaded at a time, in Ruby's own process; it's closed when another
 * engine or model is chosen, or after [IDLE_MS] without use, to give the memory back.
 */
object LiteRtRunner {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var engine: Engine? = null
    private var modelId: String? = null
    private var idle: Job? = null

    /** Which processor the loaded model runs on ("GPU" or "CPU"), for the log and the Models screen. */
    @Volatile var backend: String? = null
        private set

    /** The conversation's limit (prompt and reply together). Ruby's lite prompt stays well under it. */
    const val MAX_TOKENS = 4_096
    private const val IDLE_MS = 15 * 60_000L

    /** Makes sure [model] is loaded. Throws [IllegalStateException] with a reason to show. */
    suspend fun ensure(context: Context, model: LocalModel): Engine = lock.withLock {
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            engine?.takeIf { modelId == model.id && it.isInitialized() }?.let {
                touch()
                return@withContext it
            }
            closeLocked()
            // One on-phone model at a time: llama.cpp's server lets go of its memory first.
            LocalServer.stopServer()
            if (!LocalModels.isReady(app, model)) throw IllegalStateException("${model.name} isn't downloaded yet. Download it on the Models screen.")
            val path = LocalModels.file(app, model).path
            LocalServer.report(LocalServer.Status.Loading(model.name))
            SensingLog.add("Models: loading ${model.name} with LiteRT-LM.")
            val started = SystemClock.elapsedRealtime()
            val loaded = try {
                load(path, Backend.GPU(), app).also { backend = "GPU" }
            } catch (e: Throwable) {
                SensingLog.add("Models: ${model.name} couldn't start on the GPU (${e.message?.take(200)}); trying the processor.")
                try {
                    load(path, Backend.CPU(), app).also { backend = "CPU" }
                } catch (e2: Throwable) {
                    LocalServer.report(LocalServer.Status.Failed("${model.name} couldn't load."))
                    SensingLog.add("Models: ${model.name} couldn't load: ${e2.message?.take(300)}")
                    throw IllegalStateException("${model.name} couldn't load on this phone.")
                }
            }
            // Cancel while loading: LiteRT-LM can't be stopped partway, so close it as soon as it's loaded.
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                runCatching { loaded.close() }
                SensingLog.add("Models: loading ${model.name} was cancelled; closed it (memory freed).")
                LocalServer.report(LocalServer.Status.Off)
                throw kotlinx.coroutines.CancellationException("Loading cancelled")
            }
            engine = loaded
            modelId = model.id
            SensingLog.add("Models: ${model.name} loaded on the $backend in ${(SystemClock.elapsedRealtime() - started) / 100 / 10.0} s.")
            LocalServer.report(LocalServer.Status.Running("${model.name} ($backend)"))
            touch()
            loaded
        }
    }

    private fun load(path: String, backend: Backend, app: Context): Engine =
        Engine(EngineConfig(modelPath = path, backend = backend, maxNumTokens = MAX_TOKENS, cacheDir = app.cacheDir.path))
            .also { it.initialize() }

    /** Whether [id] is the model loaded right now. */
    fun isLoaded(id: String): Boolean = modelId == id && engine != null

    /** Closes the model and frees its memory. */
    suspend fun stop() = lock.withLock { withContext(Dispatchers.IO) { closeLocked() } }

    private fun closeLocked() {
        idle?.cancel()
        engine?.let {
            try {
                it.close()
            } catch (e: Exception) {
                SensingLog.add("Models: closing the LiteRT-LM model failed: ${e.message?.take(200)}")
            }
            SensingLog.add("Models: on-phone model closed (memory freed).")
            LocalServer.report(LocalServer.Status.Off)
        }
        engine = null
        modelId = null
        backend = null
    }

    /** Used again: put off the idle stop. */
    fun touch() {
        idle?.cancel()
        idle = scope.launch {
            delay(IDLE_MS)
            SensingLog.add("Models: on-phone model unused for 15 minutes; closing it.")
            stop()
        }
    }
}

/**
 * Chat with a model loaded by [LiteRtRunner]. Each request is a fresh conversation: Ruby's
 * instructions, the earlier turns, then the newest message. Tools are the low-risk ones
 * [ModelSafety] allows, run by the phone when the model calls them.
 */
class LiteRtChat(private val engine: Engine, private val label: String) : ModelChat {

    override suspend fun reply(
        system: String,
        history: List<ChatTurn>,
        toolBox: ToolBox?,
        onFirstToken: () -> Unit,
        onText: (String) -> Unit,
    ): OpenAiChat.Reply = withContext(Dispatchers.Default) {
        val turns = history.dropWhile { !it.fromUser }
        val last = turns.lastOrNull() ?: throw ClaudeChat.ChatError("Nothing to answer.")
        val earlier = turns.dropLast(1).map { t -> if (t.fromUser) Message.user(t.text) else Message.model(t.historyText) }
        val actions = mutableListOf<String>()
        val ran = mutableListOf<String>()
        val tools = toolBox?.let { box ->
            val allowed = ModelSafety.offered(ReminderTools.SPECS.map { it.name })
            ReminderTools.SPECS.filter { it.name in allowed }.map { spec -> tool(PhoneTool(label, spec.name, OpenAiChat.toolJson(spec), box, actions, ran)) }
        }.orEmpty()
        val conversation = try {
            engine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(system),
                    initialMessages = earlier,
                    tools = tools,
                    automaticToolCalling = true,
                    thinkingConfig = ThinkingConfig(false),
                )
            )
        } catch (e: Exception) {
            SensingLog.add("Models: $label couldn't start a conversation: ${e.message?.take(300)}")
            throw ClaudeChat.ChatError("$label couldn't start. Try again.", e)
        }
        val promptChars = system.length + turns.sumOf { (if (it.fromUser) it.sent ?: it.text else it.text).length }
        val started = SystemClock.elapsedRealtime()
        var firstAt = 0L
        val sb = StringBuilder()
        var done = false
        try {
            conversation.sendMessageAsync(Message.user(last.sent ?: last.text)).collect { message ->
                if (firstAt == 0L) {
                    firstAt = SystemClock.elapsedRealtime()
                    onFirstToken()
                }
                val piece = message.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                if (piece.isNotEmpty()) {
                    // Pieces are normally new text; if one repeats everything so far, it's the whole reply.
                    if (sb.isNotEmpty() && piece.length > sb.length && piece.startsWith(sb)) sb.setLength(0)
                    sb.append(piece)
                    onText(sb.toString().trim())
                }
            }
            done = true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            SensingLog.add("Models: $label failed: ${e.message?.take(300)}")
            throw ClaudeChat.ChatError("$label stopped partway. Try again.", e)
        } finally {
            if (!done) runCatching { conversation.cancelProcess() }
            val tokens = runCatching { conversation.getTokenCount() }.getOrNull()
            ModelStats.log(
                label, promptTokens = null, estimatedPromptTokens = ModelStats.estimate(promptChars), conversationTokens = tokens,
                firstTokenMs = if (firstAt > 0) firstAt - started else null, totalMs = SystemClock.elapsedRealtime() - started,
                finished = done,
            )
            runCatching { conversation.close() }
        }
        val text = sb.toString().trim()
        if (text.isEmpty()) {
            if (actions.isNotEmpty()) return@withContext OpenAiChat.Reply(actions.joinToString("\n"), actions, ran)
            throw ClaudeChat.ChatError("$label sent back an empty reply. Try again.")
        }
        OpenAiChat.Reply(text, actions, ran)
    }

    /** The same check as for other models: asked to use a clock tool, does it call it? Nothing on the phone is changed. */
    override suspend fun canUseTools(): Boolean = withContext(Dispatchers.Default) {
        var called = false
        val clock = object : OpenApiTool {
            override fun getToolDescriptionJsonString(): String =
                """{"name":"get_current_time","description":"Gets the current time.","parameters":{"type":"object","properties":{}}}"""

            override fun execute(paramsJsonString: String): String {
                called = true
                return "It's 12:00 PM."
            }
        }
        try {
            engine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of("You can call tools. When a tool fits, call it instead of answering."),
                    tools = listOf(tool(clock)),
                    automaticToolCalling = true,
                    thinkingConfig = ThinkingConfig(false),
                )
            ).use { conversation ->
                kotlinx.coroutines.withTimeoutOrNull(60_000) {
                    conversation.sendMessageAsync(Message.user("What time is it? Use the get_current_time tool.")).collect { }
                } ?: runCatching { conversation.cancelProcess() }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            SensingLog.add("Models: tool check for $label failed: ${e.message?.take(200)}")
        }
        called
    }

    /** A reminder tool for LiteRT-LM: described like the OpenAI one, run by the phone, only if [ModelSafety] allows. */
    private class PhoneTool(
        private val label: String,
        private val name: String,
        private val openAiJson: JSONObject,
        private val box: ToolBox,
        private val actions: MutableList<String>,
        private val ran: MutableList<String>,
    ) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String = openAiJson.getJSONObject("function").toString()

        // LiteRT-LM calls this on its own thread and waits for the answer.
        override fun execute(paramsJsonString: String): String =
            runBlocking { ModelSafety.run(label, box, name, paramsJsonString, actions, ran) }
    }
}

/** The log line for each on-phone (and Cloud/PC) request: prompt size and how long the first token took. */
object ModelStats {

    /** About 4 characters to a token in English: a rough count when the runtime doesn't say. */
    fun estimate(chars: Int) = (chars + 3) / 4

    fun line(
        label: String,
        promptTokens: Int?,
        estimatedPromptTokens: Int,
        conversationTokens: Int?,
        firstTokenMs: Long?,
        totalMs: Long,
        finished: Boolean,
    ): String = buildString {
        append("Models: $label: prompt ")
        append(promptTokens?.let { "$it tokens" } ?: "about $estimatedPromptTokens tokens (estimated)")
        conversationTokens?.let { append(", $it tokens in all") }
        append(", first token ")
        append(firstTokenMs?.let { "after %.1f s".format(java.util.Locale.US, it / 1000.0) } ?: "never")
        append(", %.1f s in all".format(java.util.Locale.US, totalMs / 1000.0))
        if (!finished) append(" (stopped)")
        append(".")
    }

    fun log(
        label: String,
        promptTokens: Int?,
        estimatedPromptTokens: Int,
        conversationTokens: Int?,
        firstTokenMs: Long?,
        totalMs: Long,
        finished: Boolean,
    ) = SensingLog.add(line(label, promptTokens, estimatedPromptTokens, conversationTokens, firstTokenMs, totalMs, finished))
}
