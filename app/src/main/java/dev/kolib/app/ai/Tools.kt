package dev.kolib.app.ai

import dev.kolib.app.log.AppLog
import org.json.JSONArray
import org.json.JSONObject

/**
 * Something a model may do while it answers: look through the library, say. Its [name] and [description] (what
 * it's for, for the model), its [parameters] (a JSON schema), what the screen says while it's at it ([doing]), and
 * what it does ([run]: the arguments the model gave, to what it found, as text for the model to read).
 */
class AiTool(
    val name: String,
    val description: String,
    val parameters: JSONObject,
    val doing: (JSONObject) -> String,
    val run: (JSONObject) -> String,
) {
    fun json(): JSONObject = JSONObject().put("type", "function")
        .put("function", JSONObject().put("name", name).put("description", description).put("parameters", parameters))
}

/** A conversation in which the model may use tools before it answers. */
object ToolChat {
    /** How many times a model may use its tools in one answer before it must answer with what it has. */
    const val ROUNDS = 4

    /** [messages] as JSON, as the model's given them: the same for reading ahead as for answering. */
    fun json(messages: List<AiMessage>): JSONArray = JSONArray().apply { messages.forEach { put(JSONObject().put("role", it.role).put("content", it.content)) } }

    /** [tools] as JSON, as the model's offered them. */
    @JvmName("toolsJson")
    fun json(tools: List<AiTool>): JSONArray = JSONArray().apply { tools.forEach { put(it.json()) } }

    /**
     * Has [engine] answer [messages], using [tools] as it decides to, up to [ROUNDS] times; its answer goes to
     * [onText] as it's written. [onDoing] hears what a tool's doing as it's used; [onTake] that the words written
     * so far were said on the way to using a tool, and aren't the answer.
     */
    fun answer(
        engine: AiEngine, messages: List<AiMessage>, tools: List<AiTool>, maxTokens: Int, temperature: Float,
        onProgress: (Float) -> Unit, onDoing: (String) -> Unit, onTake: () -> Unit, onText: (String) -> Unit,
    ): AiEnd {
        val conversation = json(messages)
        val offered = json(tools)
        for (round in 0 until ROUNDS) {
            // The last time, no tools: it answers with what it has.
            val now = if (round == ROUNDS - 1) JSONArray() else offered
            var said = false
            val (end, reply) = engine.chat(conversation, now, maxTokens, temperature, onProgress) {
                said = true
                onText(it)
            }
            if (end != AiEnd.DONE && end != AiEnd.LENGTH) return end
            val calls = reply?.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) return end
            if (said) onTake()
            // Each call gets a name to answer to, where the model didn't give one.
            for (i in 0 until calls.length()) {
                val call = calls.optJSONObject(i) ?: continue
                if (call.optString("id").isBlank()) call.put("id", "call_${round}_$i")
            }
            reply.put("content", reply.optString("content"))
            conversation.put(reply)
            for (i in 0 until calls.length()) {
                val call = calls.optJSONObject(i) ?: continue
                val function = call.optJSONObject("function")
                val name = function?.optString("name").orEmpty()
                val args = runCatching { JSONObject(function?.optString("arguments").orEmpty().ifBlank { "{}" }) }.getOrDefault(JSONObject())
                val tool = tools.firstOrNull { it.name == name }
                val result = if (tool == null) "There's no tool called “$name”." else {
                    onDoing(tool.doing(args))
                    runCatching { tool.run(args) }.getOrElse { e ->
                        AppLog.w("AI", "The tool $name failed", e)
                        "That didn't work: ${e.message ?: "something went wrong"}."
                    }
                }
                conversation.put(JSONObject().put("role", "tool").put("tool_call_id", call.optString("id")).put("name", name).put("content", result))
            }
        }
        return AiEnd.DONE
    }
}
