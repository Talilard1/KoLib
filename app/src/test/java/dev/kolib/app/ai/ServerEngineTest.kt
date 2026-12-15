package dev.kolib.app.ai

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class ServerEngineTest {
    private lateinit var server: ServerSocket
    private val bodies = ArrayList<JSONObject>()
    private val keys = ArrayList<String?>()
    private var answer: (JSONObject) -> Pair<Int, String> = { 200 to "" }

    private fun events(vararg pieces: String, finish: String = "stop") =
        pieces.joinToString("") { "data: " + JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("delta", JSONObject().put("content", it)))) + "\n\n" } +
            "data: " + JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("delta", JSONObject()).put("finish_reason", finish))) + "\n\ndata: [DONE]\n\n"

    /** A little server: it reads one request at a time and answers as [answer] says. */
    @Before
    fun start() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { s ->
                    val input = s.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) {
                        val b = input.read()
                        if (b < 0) break
                        head.append(b.toChar())
                    }
                    val lines = head.toString().split("\r\n")
                    val path = lines.first().split(" ").getOrElse(1) { "" }
                    val headers = lines.drop(1).filter { it.contains(':') }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
                    val length = headers["content-length"]?.toIntOrNull() ?: 0
                    val body = ByteArray(length)
                    var got = 0
                    while (got < length) {
                        val n = input.read(body, got, length - got)
                        if (n < 0) break
                        got += n
                    }
                    val (code, text) = if (path.endsWith("/models")) 200 to """{"data":[{"id":"gemma3:4b"},{"id":"qwen3:8b"}]}""" else {
                        val json = JSONObject(String(body, Charsets.UTF_8))
                        bodies += json
                        keys += headers["authorization"]
                        answer(json)
                    }
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    s.getOutputStream().apply {
                        write("HTTP/1.1 $code X\r\nContent-Type: ${if (code == 200) "text/event-stream" else "application/json"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(bytes)
                        flush()
                    }
                }
            }
        }
    }

    @After
    fun stop() = server.close()

    private val address get() = "http://127.0.0.1:${server.localPort}"

    @Test
    fun aServersAddressCanBeWrittenAnyOfTheUsualWays() {
        assertEquals("http://192.168.1.20:11434/v1/chat/completions", ServerEngine.chatUrl("192.168.1.20:11434"))
        assertEquals("http://192.168.1.20:11434/v1/chat/completions", ServerEngine.chatUrl(" http://192.168.1.20:11434/ "))
        assertEquals("https://api.example.com/v1/chat/completions", ServerEngine.chatUrl("https://api.example.com/v1"))
        assertEquals("https://host/api/v3/chat/completions", ServerEngine.chatUrl("https://host/api/v3"))
        assertEquals("https://host/v1/chat/completions", ServerEngine.chatUrl("https://host/v1/chat/completions"))
    }

    @Test
    fun anAnswerComesAsItsWritten() {
        answer = { 200 to events("The house ", "loomed ", "over the valley.") }
        val engine = ServerEngine(address, " secret ", "gemma3:4b")
        val pieces = ArrayList<String>()
        var read = 0f
        val end = engine.generate(listOf(AiMessage.system("Be brief."), AiMessage.user("What does brooded mean?")), 120, 0.2f, { read = it }) { pieces += it }
        assertEquals(AiEnd.DONE, end)
        assertEquals(listOf("The house ", "loomed ", "over the valley."), pieces)
        assertEquals(1f, read)
        val sent = bodies.single()
        assertEquals("gemma3:4b", sent.getString("model"))
        assertTrue(sent.getBoolean("stream"))
        assertEquals(120, sent.getInt("max_tokens"))
        assertEquals("system", sent.getJSONArray("messages").getJSONObject(0).getString("role"))
        assertEquals("What does brooded mean?", sent.getJSONArray("messages").getJSONObject(1).getString("content"))
        assertEquals("Bearer secret", keys.single())
    }

    @Test
    fun anAnswerCutShortSaysSoAndThinkingIsLeftOut() {
        answer = { 200 to events("<think>hmm", " let me see</think>", "It means ", "to loom", finish = "length") }
        val engine = ServerEngine(address, "", "m")
        val said = StringBuilder()
        assertEquals(AiEnd.LENGTH, engine.generate(listOf(AiMessage.user("?")), 4, 0.2f, {}) { said.append(it) })
        assertEquals("It means to loom", said.toString())
        assertEquals(null, keys.single())
    }

    @Test
    fun aServersErrorIsPassedOn() {
        answer = { 404 to """{"error":{"message":"model 'nope' not found"}}""" }
        val engine = ServerEngine(address, "", "nope")
        assertEquals(AiEnd.FAILED, engine.generate(listOf(AiMessage.user("?")), 10, 0.2f, {}) {})
        assertEquals("model 'nope' not found", engine.lastError)
        // No server there at all.
        val nobody = ServerEngine("http://127.0.0.1:9", "", "m")
        assertEquals(AiEnd.FAILED, nobody.generate(listOf(AiMessage.user("?")), 10, 0.2f, {}) {})
        assertTrue(nobody.lastError!!.isNotBlank())
    }

    @Test
    fun aServerSaysWhichModelsItHas() {
        assertEquals(listOf("gemma3:4b", "qwen3:8b"), ServerEngine.models(address, ""))
    }

    /** A model's call of a tool, sent as most servers send it: its name, then its arguments in pieces. */
    private fun toolCall(name: String, vararg args: String, before: String = ""): String {
        fun event(delta: JSONObject, finish: String? = null) = "data: " + JSONObject().put("choices", org.json.JSONArray().put(
            JSONObject().put("delta", delta).apply { if (finish != null) put("finish_reason", finish) },
        )) + "\n\n"
        fun piece(f: JSONObject, id: String? = null) = JSONObject().put("tool_calls", org.json.JSONArray().put(
            JSONObject().put("index", 0).put("type", "function").put("function", f).apply { if (id != null) put("id", id) },
        ))
        return (if (before.isNotEmpty()) event(JSONObject().put("content", before)) else "") +
            event(piece(JSONObject().put("name", name).put("arguments", ""), id = "call_1")) +
            args.joinToString("") { event(piece(JSONObject().put("arguments", it))) } +
            event(JSONObject(), "tool_calls") + "data: [DONE]\n\n"
    }

    @Test
    fun aServersModelUsesTools() {
        answer = { body ->
            val last = body.getJSONArray("messages").let { it.getJSONObject(it.length() - 1) }
            if (last.optString("role") == "tool") 200 to events("You have ", last.getString("content"), ".")
            else 200 to toolCall("find_books", "{\"words\":", "\"Dune\"}", before = "Let me look. ")
        }
        val engine = ServerEngine(address, "", "qwen3:8b")
        assertTrue(engine.canUseTools)
        val tool = AiTool("find_books", "Looks through the library", JSONObject().put("type", "object"), { "Looking…" }) { args -> "Dune, by Frank Herbert (${args.getString("words")})" }
        val said = StringBuilder()
        val end = ToolChat.answer(engine, listOf(AiMessage.user("Do I have Dune?")), listOf(tool), 200, 0.5f, {}, {}, { said.clear() }) { said.append(it) }
        assertEquals(AiEnd.DONE, end)
        assertEquals("You have Dune, by Frank Herbert (Dune).", said.toString())
        // The tools went with the question, and the call and its result with the next.
        assertEquals("find_books", bodies[0].getJSONArray("tools").getJSONObject(0).getJSONObject("function").getString("name"))
        val second = bodies[1].getJSONArray("messages")
        val call = second.getJSONObject(1).getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("call_1", call.getString("id"))
        assertEquals("{\"words\":\"Dune\"}", call.getJSONObject("function").getString("arguments"))
        assertEquals("call_1", second.getJSONObject(2).getString("tool_call_id"))
    }

    @Test
    fun aModelThatCantUseToolsIsAskedWithoutThem() {
        answer = { body ->
            if (body.has("tools")) 400 to """{"error":{"message":"gemma2:2b does not support tools"}}""" else 200 to events("No tools here.")
        }
        val engine = ServerEngine(address, "", "gemma2:2b")
        val tool = AiTool("find_books", "Looks", JSONObject().put("type", "object"), { "" }) { "" }
        val said = StringBuilder()
        assertEquals(AiEnd.DONE, ToolChat.answer(engine, listOf(AiMessage.user("?")), listOf(tool), 50, 0.5f, {}, {}, {}) { said.append(it) })
        assertEquals("No tools here.", said.toString())
        assertEquals(false, engine.canUseTools)
        assertEquals(listOf(true, false), bodies.map { it.has("tools") })
    }
}
