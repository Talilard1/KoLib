package dev.kolib.app.ai

/** One turn of a conversation with a language model. */
data class AiMessage(val role: String, val content: String) {
    companion object {
        fun system(text: String) = AiMessage("system", text)
        fun user(text: String) = AiMessage("user", text)
        fun assistant(text: String) = AiMessage("assistant", text)
    }
}

/** A picture for a model to look at: three bytes a pixel (red, green, blue), row by row. */
class Picture(val rgb: ByteArray, val width: Int, val height: Int) {
    companion object {
        /** Where the picture goes in a message: the model sees it there. */
        const val MARK = "\u0001KL-PICTURE\u0001"

        /** [bitmap] as a picture, made smaller where it's bigger than a model looks at ([most] pixels on its longer side). */
        fun of(bitmap: android.graphics.Bitmap, most: Int = 1024): Picture {
            val scale = minOf(1f, most.toFloat() / maxOf(bitmap.width, bitmap.height))
            val b = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true) else bitmap
            val pixels = IntArray(b.width * b.height)
            b.getPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
            val rgb = ByteArray(pixels.size * 3)
            for (i in pixels.indices) {
                val p = pixels[i]
                rgb[i * 3] = (p shr 16 and 0xFF).toByte()
                rgb[i * 3 + 1] = (p shr 8 and 0xFF).toByte()
                rgb[i * 3 + 2] = (p and 0xFF).toByte()
            }
            return Picture(rgb, b.width, b.height)
        }
    }
}

/** How a reply ended. */
enum class AiEnd {
    /** The model finished what it had to say. */
    DONE,
    /** It reached the most it was asked to write. */
    LENGTH,
    /** Stopped by the reader. */
    CANCELLED,
    /** What was asked is more than the model can hold. */
    TOO_LONG,
    /** Something went wrong; the engine's [AiEngine.lastError] may say what. */
    FAILED,
}

/** A language model that answers conversations: one on this device, or one on a server of the user's. */
interface AiEngine {
    /** How many tokens (pieces of words) the model can hold at once: the prompt and its answer together. */
    val contextTokens: Int

    /** How many tokens [text] is for this model (a close guess where the engine can't count). */
    fun countTokens(text: String): Int

    /**
     * Answers [messages], at most [maxTokens] long. Blocks until it's done: call it off the main thread.
     * [onProgress] hears how much of the prompt has been read (0 to 1), [onText] gets the answer as it's written.
     */
    fun generate(messages: List<AiMessage>, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit, onText: (String) -> Unit): AiEnd

    /**
     * Reads [messages] ahead, as a question asked after them will be read, so that then only the question is left
     * to read: while the reader is still typing it, say. Blocks like [generate]. Engines that can't keep what
     * they've read (a server) do nothing.
     */
    fun prefill(messages: List<AiMessage>): AiEnd = AiEnd.DONE

    /** Reading ahead gives way, from any thread: it stops at its next step, and what it has read stays read. */
    fun yieldAhead() {}

    /**
     * Reads ahead (see [prefill]) a conversation [chat] will be given with [tools]: with none, as [prefill] does.
     */
    fun prefill(messages: List<AiMessage>, tools: List<AiTool>): AiEnd = if (tools.isEmpty()) prefill(messages) else AiEnd.DONE

    /**
     * Answers [messages] about [picture], which is where one of them has [Picture.MARK]: the model looks at it with
     * [eyes] (its projector file). Fails where the model can't see pictures.
     */
    fun see(
        messages: List<AiMessage>, picture: Picture, eyes: java.io.File, maxTokens: Int, temperature: Float,
        onProgress: (Float) -> Unit, onText: (String) -> Unit,
    ): AiEnd = AiEnd.FAILED

    /** How many tokens the model holds read: what it keeps from one question to the next. */
    val heldTokens: Int get() = 0

    /** Keeps what the model holds read in [file], to take up again with [restore]. False where it can't. */
    fun keep(file: java.io.File): Boolean = false

    /** Takes up what was kept in [file] (see [keep]): what it held before goes. False (holding nothing) where it can't. */
    fun restore(file: java.io.File): Boolean = false

    /**
     * What comes next is work in the background ([on]): done gently, so the device stays smooth to use. Off, it's a
     * question being waited for, done as fast as the device can.
     */
    fun gentle(on: Boolean) {}

    /** How warm the device is: the warmer, the more gently the model works, so the device can cool (see [Warmth]). */
    fun warmth(level: Warmth) {}

    /** Whether the model can be given tools to call (see [chat]). */
    val canUseTools: Boolean get() = false

    /**
     * Answers [messages] (JSON, in OpenAI's shape: tool calls and their results among them), with [tools] it may
     * call (OpenAI's shape too; none, it just answers). Its words go to [onText] as it writes them, until it starts
     * calling a tool. Returns how it ended, and its reply as JSON: its "content", and any "tool_calls".
     */
    fun chat(
        messages: org.json.JSONArray, tools: org.json.JSONArray, maxTokens: Int, temperature: Float,
        onProgress: (Float) -> Unit, onText: (String) -> Unit,
    ): Pair<AiEnd, org.json.JSONObject?> = AiEnd.FAILED to null

    /** Stops the answer being written, from any thread. */
    fun stop()

    /**
     * Stops the whole of what's being asked, from any thread: the answer being written, and every one after it until
     * [begin] (an answer that uses tools is several, one after another). [stop] alone stops only the one.
     */
    fun cancel() = stop()

    /** Something new is asked: what [cancel] stopped is over. */
    fun begin() {}

    /** Lets go of the model. */
    fun close()

    /** What went wrong the last time, if anything. */
    val lastError: String?
}

/** Why a model couldn't be made ready. */
open class AiException(message: String) : Exception(message)

/** Text a model wrote, without any thinking out loud it left in (some models do, between marks like these). */
fun cleanAnswer(text: String): String {
    var t = text
    for ((open, close) in listOf("<think>" to "</think>", "<|channel>thought" to "<channel|>", "<thinking>" to "</thinking>")) {
        while (true) {
            val a = t.indexOf(open)
            if (a < 0) break
            val b = t.indexOf(close, a + open.length)
            t = if (b < 0) t.substring(0, a) else t.substring(0, a) + t.substring(b + close.length)
        }
    }
    return t.trim()
}
