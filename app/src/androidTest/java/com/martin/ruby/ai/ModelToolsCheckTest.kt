package com.martin.ruby.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import com.martin.ruby.ai.models.LiteRtRunner
import com.martin.ruby.ai.models.LocalModels
import com.martin.ruby.ai.models.LocalServer
import com.martin.ruby.ai.models.ModelCatalog
import com.martin.ruby.ai.models.ModelEngine
import com.martin.ruby.ai.models.OpenAiChat
import com.martin.ruby.reminders.ReminderTools
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

/**
 * Why on-phone models do or don't call Ruby's reminder tools. Reports only, to the log
 * ("ModelTools"): the prompt each runtime really builds, and the model's raw answer. No reminder
 * is ever set (the tools here only record the call). Needs the models downloaded already.
 */
@OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
@RunWith(AndroidJUnit4::class)
class ModelToolsCheckTest {

    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val ask = "Remind me to call Mom at 5 PM today."

    private fun log(text: String) = text.chunked(3_000).forEach { Log.i(TAG, it) }

    private class Recorder(private val name: String, private val json: JSONObject, private val calls: MutableList<String>) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String = json.getJSONObject("function").toString()
        override fun execute(paramsJsonString: String): String {
            calls += "$name($paramsJsonString)"
            return if (name == ReminderTools.SET) "Reminder 99 set: call Mom, today at 5:00 PM." else "No reminders."
        }
    }

    @Test
    fun gemma_withLiteRtLm() = runBlocking {
        val model = ModelCatalog.GEMMA_4_E2B
        if (!LocalModels.isReady(app, model)) return@runBlocking log("Gemma 4 E2B isn't downloaded; skipped.")
        val engine = LiteRtRunner.ensure(app, model)
        for ((name, system) in listOf(
            "lite prompt" to ModelEngine.liteSystem(toolsOn = true, toolsOffered = true),
            "no system prompt" to null,
        )) {
            for (thinkingOff in listOf(true, false)) {
                val calls = mutableListOf<String>()
                val tools = ReminderTools.SPECS.map { tool(Recorder(it.name, OpenAiChat.toolJson(it), calls)) }
                val conversation = engine.createConversation(
                    ConversationConfig(
                        systemInstruction = system?.let { Contents.of(it) },
                        tools = tools,
                        automaticToolCalling = true,
                        thinkingConfig = if (thinkingOff) ThinkingConfig(false) else null,
                    )
                )
                log("== Gemma, $name, thinking ${if (thinkingOff) "off" else "default"}")
                log("Preface: " + runCatching { conversation.renderPrefaceIntoString() }.getOrElse { "(couldn't render: $it)" })
                log("User turn: " + runCatching { conversation.renderMessageIntoString(Message.user(ask)) }.getOrElse { "(couldn't render: $it)" })
                val replies = mutableListOf<String>()
                try {
                    conversation.sendMessageAsync(Message.user(ask)).collect { m ->
                        replies += "role=${m.role} text=${m.contents} toolCalls=${m.toolCalls} channels=${m.channels}"
                    }
                } catch (e: Exception) {
                    replies += "ERROR: $e"
                }
                log("Pieces (${replies.size}): " + replies.joinToString(" | ").take(6_000))
                log("Tool calls run: $calls")
                conversation.close()
            }
        }
        LiteRtRunner.stop()
    }

    /** Ruby's own path: LiteRtChat, a message with the phone's notes, earlier turns, and a tool box that only records. */
    @Test
    fun gemma_throughRubysChat() = runBlocking {
        val model = ModelCatalog.GEMMA_4_E2B
        if (!LocalModels.isReady(app, model)) return@runBlocking log("Gemma 4 E2B isn't downloaded; skipped.")
        val engine = LiteRtRunner.ensure(app, model)
        val chat = com.martin.ruby.ai.models.LiteRtChat(engine, "Gemma 4 E2B on the phone")
        val calls = mutableListOf<String>()
        val box = object : com.martin.ruby.chat.ToolBox {
            override val tools = emptyList<com.anthropic.models.beta.messages.BetaTool>()
            override suspend fun run(name: String, input: Map<*, *>): com.martin.ruby.chat.ToolOutcome {
                calls += "$name($input)"
                return com.martin.ruby.chat.ToolOutcome("Reminder 99 set: call Mom, today at 5:00 PM.", action = "Reminder set: Call Mom, today at 5:00 PM")
            }
        }
        val now = "Sat, Nov 28, 2026, 7:40 PM (America/New_York)"
        val sent = com.martin.ruby.chat.ClaudeChat.compose(
            ask, "Home", now, "Reminders waiting: none.", "Saved places: Home, Work.",
            "From Ruby's memory (past messages and day summaries that may be related; use them only if they help):\n" +
                "- Fri, Nov 27, 2026, 6:02 PM, the user said: remind me to call the dentist tomorrow",
        )
        val user = com.martin.ruby.chat.ChatTurn(fromUser = true, text = ask, sent = sent)
        for ((name, history) in listOf(
            "first message" to listOf(user),
            "after two turns" to listOf(
                com.martin.ruby.chat.ChatTurn(fromUser = true, text = "What time is it?"),
                com.martin.ruby.chat.ChatTurn(fromUser = false, text = "It's 7:39 PM."),
                user,
            ),
        )) {
            calls.clear()
            val system = ModelEngine.liteSystem(toolsOn = true, toolsOffered = true)
            val reply = runCatching { chat.reply(system, ModelEngine.liteHistory(history), box) {} }
            log("== Ruby's chat, $name: reply=${reply.getOrNull()?.text ?: reply.exceptionOrNull()} actions=${reply.getOrNull()?.actions} tool calls=$calls")
        }
        LiteRtRunner.stop()
    }

    /** The tool check the Models screen's "Check now" runs for Gemma (nothing on the phone changes). */
    @Test
    fun gemma_toolCheck() = runBlocking {
        val model = ModelCatalog.GEMMA_4_E2B
        if (!LocalModels.isReady(app, model)) return@runBlocking log("Gemma 4 E2B isn't downloaded; skipped.")
        val chat = com.martin.ruby.ai.models.LiteRtChat(LiteRtRunner.ensure(app, model), "Gemma 4 E2B on the phone")
        val started = android.os.SystemClock.elapsedRealtime()
        log("== Gemma tool check: ${chat.canUseTools()} in ${android.os.SystemClock.elapsedRealtime() - started} ms")
        LiteRtRunner.stop()
    }

    /** Ruby's real reminder tools, read-only: list_reminders runs for real; set and cancel are only recorded. */
    @Test
    fun gemma_withTheRealTools_readOnly() = runBlocking {
        val model = ModelCatalog.GEMMA_4_E2B
        if (!LocalModels.isReady(app, model)) return@runBlocking log("Gemma 4 E2B isn't downloaded; skipped.")
        val engine = LiteRtRunner.ensure(app, model)
        val chat = com.martin.ruby.ai.models.LiteRtChat(engine, "Gemma 4 E2B on the phone")
        val real = ReminderTools(app)
        val calls = mutableListOf<String>()
        val box = object : com.martin.ruby.chat.ToolBox {
            override val tools = real.tools
            override suspend fun run(name: String, input: Map<*, *>): com.martin.ruby.chat.ToolOutcome {
                calls += "$name($input)"
                return if (name == ReminderTools.LIST) real.run(name, input).also { calls += "-> ${it.result.take(200)}" }
                else com.martin.ruby.chat.ToolOutcome("(test: not run)")
            }
        }
        val question = "What reminders do I have?"
        val user = com.martin.ruby.chat.ChatTurn(fromUser = true, text = question, sent = "[Right now: Home · Sat, Nov 28, 2026, 8:25 PM (America/New_York)]\n$question")
        val reply = runCatching { chat.reply(ModelEngine.liteSystem(toolsOn = true, toolsOffered = true), listOf(user), box) {} }
        log("== Real tools: reply=${reply.getOrNull()?.text ?: reply.exceptionOrNull()} tool calls=$calls")
        for (m in listOf("Remind me to call Mom at 5 PM", "Set a reminder for 8 to take the trash out", "Can you remind me tomorrow about the dentist?",
            "Don't let me forget the milk when I get home", "Please add a reminder: pay rent on Monday", "Wake me up at 7", "I need a reminder to stretch in 20 minutes")) {
            log("aboutReminders(\"$m\") = ${ModelEngine.aboutReminders(m)}")
        }
        LiteRtRunner.stop()
    }

    @Test
    fun hermes_withLlamaCpp() = runBlocking {
        val model = ModelCatalog.HERMES_3_LLAMA_3_2_3B
        if (!LocalModels.isReady(app, model)) return@runBlocking log("Hermes 3 isn't downloaded; skipped.")
        LocalServer.ensure(app, model)
        val base = LocalServer.baseUrl().removeSuffix("/v1")
        log("Props: " + get("$base/props").take(6_000))
        val clock = com.martin.ruby.reminders.ToolSpec("get_current_time", "Gets the current time.", emptyMap(), emptyList())
        val tries = listOf(
            "Ruby's tool check" to (JSONArray()
                .put(JSONObject().put("role", "system").put("content", "You can call tools. When a tool fits, call it instead of answering."))
                .put(JSONObject().put("role", "user").put("content", "What time is it? Use the get_current_time tool.")) to listOf(clock)),
            "a reminder" to (JSONArray()
                .put(JSONObject().put("role", "system").put("content", ModelEngine.liteSystem(toolsOn = true, toolsOffered = true)))
                .put(JSONObject().put("role", "user").put("content", ask)) to ReminderTools.SPECS),
        )
        for ((name, pair) in tries) {
            val (messages, tools) = pair
            val body = OpenAiChat.request(model.id, messages, tools, stream = false, noThinking = true, maxTokens = 256)
            log("== Hermes, $name: " + post("$base/v1/chat/completions", body).take(4_000))
            // The prompt llama.cpp really builds from that request (its chat template, tools included).
            log("Template applied: " + post("$base/apply-template", JSONObject().put("messages", messages).put("tools", body.optJSONArray("tools"))).take(6_000))
        }
        LocalServer.stop()
    }

    private fun get(url: String): String = call(url, null)

    private fun post(url: String, body: JSONObject): String = call(url, body.toString())

    private fun call(url: String, body: String?): String = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("Authorization", "Bearer ${LocalServer.apiKey()}")
        c.readTimeout = 180_000
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        "$code $text"
    } catch (e: Exception) {
        "FAILED: $e"
    }

    companion object {
        private const val TAG = "ModelTools"
    }
}
