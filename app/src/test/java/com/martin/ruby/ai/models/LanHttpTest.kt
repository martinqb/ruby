package com.martin.ruby.ai.models

import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL

/** Plain http:// to the user's PC (Ollama): only on their own network, and the small connection that does it. */
class LanHttpTest {

    private var server: HttpServer? = null

    @After
    fun stop() {
        server?.stop(0)
    }

    @Test
    fun onlyTheUsersOwnNetwork_isLocal() {
        for (ip in listOf("192.168.1.20", "10.0.0.5", "172.16.0.1", "172.31.255.254", "100.101.102.103", "127.0.0.1", "169.254.1.1", "fd7a:115c:a1e0::1")) {
            assertTrue(ip, LocalAddress.isLocalLiteral(ip))
        }
        for (ip in listOf("8.8.8.8", "172.32.0.1", "172.15.0.1", "100.128.0.1", "192.169.1.1", "2001:4860:4860::8888", "example.com", "999.1.1.1")) {
            assertFalse(ip, LocalAddress.isLocalLiteral(ip))
        }
    }

    @Test
    fun plainHttp_isRefused_outsideTheUsersNetwork() {
        assertEquals(InetAddress.getByName("192.168.1.20"), LocalAddress.cleartextTarget(URL("http://192.168.1.20:11434/v1/models")))
        assertNull(LocalAddress.cleartextTarget(URL("https://openrouter.ai/api/v1/models"))) // https: Android's own connection
        assertNull(LocalAddress.cleartextTarget(URL("http://127.0.0.1:18080/v1/models"))) // the phone: allowed by the network config
        val refused = runCatching { LocalAddress.cleartextTarget(URL("http://8.8.8.8/v1/models")) }.exceptionOrNull()
        assertTrue(refused is LocalAddress.NotLocal)
        assertTrue(refused!!.message!!.startsWith("Ruby only uses plain http:// for addresses on your own network"))
    }

    @Test
    fun theOllamaAddress_andTheModelName_asTyped() {
        val base = "http://192.168.1.20:11434/v1"
        assertNull(ModelCatalog.baseUrlProblem(base))
        assertEquals("http://192.168.1.20:11434/v1/chat/completions", ModelCatalog.chatUrl(base))
        assertEquals("http://192.168.1.20:11434/v1/models", ModelCatalog.chatUrl("$base/").replace("chat/completions", "models"))
        assertEquals("http://192.168.1.20:11434/v1/models", ModelCatalog.modelsUrl(base))
        assertEquals("qwen3:8b", OpenAiChat.request("qwen3:8b", JSONArray(), emptyList(), stream = true, noThinking = false).getString("model"))
        assertEquals("qwen3:8b", ModelCatalog.pcSuggestions(personalBuild = false).first().model)
    }

    @Test
    fun localNetworkAccess_isNeededForThePc_onAndroid17() {
        assertTrue(LocalNetworkPermission.neededFor("http://192.168.1.20:11434/v1", sdk = 37))
        assertTrue(LocalNetworkPermission.neededFor("http://my-pc.local:11434/v1", sdk = 37))
        assertFalse(LocalNetworkPermission.neededFor("http://192.168.1.20:11434/v1", sdk = 36))
        assertFalse(LocalNetworkPermission.neededFor("http://127.0.0.1:18080/v1", sdk = 37))
        assertFalse(LocalNetworkPermission.neededFor("https://openrouter.ai/api/v1", sdk = 37))
    }

    @Test
    fun theServicesOwnError_isShown() {
        assertEquals("model 'qwen3:8' not found", OpenAiChat.errorDetail("""{"error":{"message":"model 'qwen3:8' not found","type":"api_error"}}"""))
        assertEquals("boom", OpenAiChat.errorDetail("""{"error":"boom"}"""))
        assertEquals("404 page not found", OpenAiChat.errorDetail("404 page not found"))
        assertNull(OpenAiChat.errorDetail(""))
    }

    private fun start(): Int {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/v1/models") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")
            val body = """{"data":[{"id":"qwen3:8b"}],"auth":${JSONObject.quote(auth ?: "none")}}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        s.createContext("/v1/chat/completions") { ex ->
            val sent = JSONObject(ex.requestBody.bufferedReader().readText())
            if (sent.getString("model") != "qwen3:8b") {
                val body = """{"error":{"message":"model not found"}}""".toByteArray()
                ex.sendResponseHeaders(404, body.size.toLong())
                ex.responseBody.use { it.write(body) }
                return@createContext
            }
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(200, 0) // chunked
            ex.responseBody.use { out ->
                for (piece in listOf("Hel", "lo ", "Martin")) {
                    out.write("data: {\"choices\":[{\"delta\":{\"content\":\"$piece\"}}]}\n\n".toByteArray())
                    out.flush()
                }
                out.write("data: [DONE]\n\n".toByteArray())
            }
        }
        s.start()
        server = s
        return s.address.port
    }

    private fun connection(port: Int, path: String, method: String): LanHttpConnection =
        LanHttpConnection(URL("http://127.0.0.1:$port$path"), InetAddress.getByName("127.0.0.1")).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 60_000
        }

    @Test
    fun theSmallConnection_getsTheModelList_withNoKey() {
        val port = start()
        val c = connection(port, "/v1/models", "GET")
        assertEquals(200, c.responseCode)
        val json = JSONObject(c.inputStream.bufferedReader().readText())
        assertEquals(listOf("qwen3:8b"), OpenAiChat.parseModelIds(json.toString()))
        assertEquals("none", json.getString("auth")) // an empty key sends no Authorization header
        c.disconnect()
    }

    @Test
    fun theSmallConnection_streamsAChunkedReply_andReadsErrors() {
        val port = start()
        val c = connection(port, "/v1/chat/completions", "POST")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.write(OpenAiChat.request("qwen3:8b", JSONArray(), emptyList(), stream = true, noThinking = false).toString().toByteArray())
        assertEquals(200, c.responseCode)
        assertTrue(c.contentType!!.contains("event-stream"))
        val acc = OpenAiChat.StreamAccumulator()
        c.inputStream.bufferedReader().lineSequence().forEach { acc.feed(it) }
        assertEquals("Hello Martin", acc.text)

        val bad = connection(port, "/v1/chat/completions", "POST")
        bad.doOutput = true
        bad.outputStream.write(OpenAiChat.request("qwen3:8", JSONArray(), emptyList(), stream = true, noThinking = false).toString().toByteArray())
        assertEquals(404, bad.responseCode)
        assertEquals("model not found", OpenAiChat.errorDetail(bad.errorStream!!.bufferedReader().readText()))
    }
}
