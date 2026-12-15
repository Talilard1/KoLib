package dev.kolib.app.ai

import dev.kolib.app.tr
import dev.kolib.app.log.AppLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * A model on a server of the user's own, spoken to the way most of them understand (the "OpenAI-compatible"
 * chat API): Ollama, LM Studio or llama.cpp on a computer at home, or a service the user has a key for.
 */
class ServerEngine(private val address: String, private val key: String, private val model: String, override val contextTokens: Int = 8192) : AiEngine {

    @Volatile
    private var connection: HttpURLConnection? = null

    @Volatile
    private var stopped = false

    override var lastError: String? = null
        private set

    override fun countTokens(text: String): Int = Tokens.guess(text)

    override fun generate(messages: List<AiMessage>, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit, onText: (String) -> Unit): AiEnd =
        send(JSONArray(messages.map { JSONObject().put("role", it.role).put("content", it.content) }), JSONArray(), maxTokens, temperature, onProgress, onText).first

    /** A server whose model has turned tools down: from then on it isn't offered them. */
    @Volatile
    private var toolsRefused = false

    override val canUseTools: Boolean get() = !toolsRefused

    override fun chat(
        messages: JSONArray, tools: JSONArray, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit, onText: (String) -> Unit,
    ): Pair<AiEnd, JSONObject?> {
        val offered = if (toolsRefused) JSONArray() else tools
        val first = send(messages, offered, maxTokens, temperature, onProgress, onText, toolsAsked = offered.length() > 0)
        // A model that can't use tools says so with an error, before any answer: it's asked again without them.
        if (first.first == AiEnd.FAILED && offered.length() > 0 && refusedTools && !hasToolTurns(messages)) {
            toolsRefused = true
            AppLog.i("AI", "The server's model doesn't take tools: asking without them.")
            return send(messages, JSONArray(), maxTokens, temperature, onProgress, onText)
        }
        return first
    }

    /** The last request failed because it offered tools. */
    @Volatile
    private var refusedTools = false

    private fun hasToolTurns(messages: JSONArray) = (0 until messages.length()).any { messages.optJSONObject(it)?.optString("role") == "tool" }

    /**
     * Sends [messages] (offering [tools], if any) and reads the answer as it comes: its words go to [onText] until the
     * model starts calling a tool. Returns how it ended and the reply, with any tool calls, as [chat] gives them.
     */
    private fun send(
        messages: JSONArray, tools: JSONArray, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit, onText: (String) -> Unit,
        toolsAsked: Boolean = false,
    ): Pair<AiEnd, JSONObject?> {
        stopped = false
        lastError = null
        refusedTools = false
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("max_tokens", maxTokens)
            .put("temperature", temperature.toDouble())
            .put("stream", true)
        if (tools.length() > 0) body.put("tools", tools)
        var c: HttpURLConnection? = null
        try {
            c = (URL(chatUrl(address)).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 180_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "text/event-stream")
                if (key.isNotBlank()) setRequestProperty("Authorization", "Bearer ${key.trim()}")
            }
            connection = c
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code !in 200..299) {
                val said = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
                if (toolsAsked && code >= 400 && said.contains("tool", ignoreCase = true)) refusedTools = true
                lastError = errorIn(said) ?: tr("The server answered with error {0}.", code)
                return AiEnd.FAILED to null
            }
            onProgress(1f)
            var end = AiEnd.DONE
            var thinking = false
            val content = StringBuilder()
            // Tool calls come in pieces, each with its place in the list: its name first, its arguments bit by bit.
            val calls = java.util.TreeMap<Int, JSONObject>()
            c.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (stopped) return AiEnd.CANCELLED to null
                    if (!line.startsWith("data:")) continue
                    val data = line.substring(5).trim()
                    if (data == "[DONE]") break
                    val choice = runCatching { JSONObject(data).optJSONArray("choices")?.optJSONObject(0) }.getOrNull() ?: continue
                    val delta = choice.optJSONObject("delta")
                    delta?.optJSONArray("tool_calls")?.let { pieces ->
                        for (i in 0 until pieces.length()) {
                            val piece = pieces.optJSONObject(i) ?: continue
                            val call = calls.getOrPut(piece.optInt("index", calls.size)) {
                                JSONObject().put("type", "function").put("function", JSONObject().put("name", "").put("arguments", ""))
                            }
                            piece.optString("id").takeIf { it.isNotBlank() }?.let { call.put("id", it) }
                            val f = call.getJSONObject("function")
                            piece.optJSONObject("function")?.let { p ->
                                p.optString("name").takeIf { it.isNotEmpty() }?.let { f.put("name", f.getString("name") + it) }
                                if (!p.isNull("arguments")) {
                                    // Most send the arguments as text in pieces; some as an object, whole.
                                    val args = p.opt("arguments")
                                    f.put("arguments", f.getString("arguments") + if (args is JSONObject) args.toString() else args?.toString().orEmpty())
                                }
                            }
                        }
                    }
                    val piece = delta?.takeIf { !it.isNull("content") }?.optString("content").orEmpty()
                    if (piece.isNotEmpty()) {
                        // Thinking out loud some models send along with the answer: not the answer.
                        if (piece.contains("<think>")) thinking = true
                        if (!thinking) {
                            content.append(piece)
                            // Once it's calling a tool, what it says isn't the answer.
                            if (calls.isEmpty()) onText(piece)
                        }
                        if (piece.contains("</think>")) thinking = false
                    }
                    if (choice.optString("finish_reason") == "length") end = AiEnd.LENGTH
                }
            }
            val reply = JSONObject().put("role", "assistant").put("content", content.toString())
            if (calls.isNotEmpty()) reply.put("tool_calls", JSONArray(calls.values.filter { it.getJSONObject("function").getString("name").isNotBlank() }))
            return end to reply
        } catch (e: IOException) {
            if (stopped) return AiEnd.CANCELLED to null
            lastError = tr("Couldn't reach the server: {0}", e.message ?: e.javaClass.simpleName)
            return AiEnd.FAILED to null
        } catch (e: Exception) {
            lastError = e.message
            return AiEnd.FAILED to null
        } finally {
            connection = null
            runCatching { c?.disconnect() }
        }
    }

    override fun stop() {
        stopped = true
        val c = connection
        if (c != null) Thread { runCatching { c.disconnect() } }.start()
    }

    override fun close() = stop()

    companion object {
        /** Where chats are sent on a server at [address]: "http://192.168.1.20:11434" and "https://host/v1" both work. */
        fun chatUrl(address: String): String {
            var a = address.trim().trimEnd('/')
            if (!a.contains("://")) a = "http://$a"
            if (a.endsWith("/chat/completions")) return a
            if (!Regex("/v\\d+$").containsMatchIn(a)) a += "/v1"
            return "$a/chat/completions"
        }

        /** The models a server at [address] offers, by name; empty if it doesn't say. */
        fun models(address: String, key: String): List<String> {
            val url = chatUrl(address).removeSuffix("/chat/completions") + "/models"
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                if (key.isNotBlank()) setRequestProperty("Authorization", "Bearer ${key.trim()}")
            }
            try {
                if (c.responseCode !in 200..299) throw IOException(tr("The server answered with error {0}.", c.responseCode))
                val data = JSONObject(c.inputStream.bufferedReader().readText()).optJSONArray("data") ?: return emptyList()
                return (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id")?.takeIf { id -> id.isNotBlank() } }
            } finally {
                c.disconnect()
            }
        }

        private fun errorIn(body: String): String? = runCatching {
            val o = JSONObject(body)
            o.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() } ?: o.optString("error").takeIf { it.isNotBlank() && !it.startsWith("{") }
        }.getOrNull()
    }
}
