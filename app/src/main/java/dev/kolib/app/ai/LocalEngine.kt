package dev.kolib.app.ai

import android.content.Context
import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import java.io.File

/** A chip (the graphics chip or the AI chip) couldn't open a model (the processor still may). */
class GpuException(message: String) : AiException(message)

/**
 * A model in a file on this device, run by llama.cpp on the [runner] it was opened on. On a chip, [guard] hears work
 * start and end, so that if the chip takes KoLib down, the next opening knows.
 */
class LocalEngine private constructor(
    private var handle: Long,
    override val contextTokens: Int,
    val runner: Runner,
    private val guard: (Boolean) -> Unit = {},
) : AiEngine {

    /** How fast the last prompt was read, in tokens a second: what a prompt of a given length will take. */
    @Volatile
    var readSpeed: Float? = null
        private set

    /** How fast the last answer was written, in tokens a second. */
    @Volatile
    var writeSpeed: Float? = null
        private set

    /** How many tokens the last answer or reading ahead read (what it held already, it didn't). */
    val lastReadTokens: Int get() = handle.let { if (it == 0L) 0 else LlamaNative.lastRead(it) }

    private inline fun <T> guarded(work: () -> T): T {
        if (runner != Runner.CPU) guard(true)
        try {
            return work()
        } finally {
            if (runner != Runner.CPU) guard(false)
        }
    }

    override var lastError: String? = null
        private set

    override fun countTokens(text: String): Int =
        if (handle == 0L) Tokens.guess(text) else LlamaNative.countTokens(handle, text.toByteArray(Charsets.UTF_8))

    override fun generate(messages: List<AiMessage>, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit, onText: (String) -> Unit): AiEnd {
        val h = handle
        if (h == 0L) return AiEnd.FAILED
        lastError = null
        val started = System.nanoTime()
        var readIn = 0L
        var pieces = 0
        val sink = object : LlamaNative.Sink {
            override fun progress(p: Float): Boolean {
                if (p >= 1f && readIn == 0L) readIn = System.nanoTime() - started
                onProgress(p)
                return true
            }

            override fun text(utf8: ByteArray): Boolean {
                pieces++
                onText(String(utf8, Charsets.UTF_8))
                return true
            }
        }
        val code = guarded {
            LlamaNative.generate(
                h, messages.map { it.role }.toTypedArray(), messages.map { it.content.toByteArray(Charsets.UTF_8) }.toTypedArray(),
                maxTokens, temperature, sink,
            )
        }
        noteSpeeds(h, started, readIn, pieces)
        return ended(h, code)
    }

    override fun prefill(messages: List<AiMessage>): AiEnd {
        val h = handle
        if (h == 0L || messages.isEmpty()) return AiEnd.FAILED
        lastError = null
        val started = System.nanoTime()
        val code = guarded {
            LlamaNative.prefill(h, messages.map { it.role }.toTypedArray(), messages.map { it.content.toByteArray(Charsets.UTF_8) }.toTypedArray())
        }
        val took = System.nanoTime() - started
        val read = LlamaNative.lastRead(h)
        if (code == 0 && took > 300_000_000L && read > 200) readSpeed = read / (took / 1e9f)
        return ended(h, code)
    }

    /**
     * How fast an answer that began at [started] read (taking [readIn] nanoseconds) and wrote ([pieces] tokens). Only
     * what it actually read counts (what it held already, it didn't), and only enough to tell: a little is over
     * before the clock has anything to measure.
     */
    private fun noteSpeeds(h: Long, started: Long, readIn: Long, pieces: Int) {
        val read = LlamaNative.lastRead(h)
        if (readIn > 300_000_000L && read > 200) readSpeed = read / (readIn / 1e9f)
        val writing = System.nanoTime() - started - readIn
        if (readIn > 0L && pieces > 8 && writing > 300_000_000L) writeSpeed = (pieces - 1) / (writing / 1e9f)
    }

    override val canUseTools: Boolean get() = true

    override fun gentle(on: Boolean) {
        val h = handle
        // On the graphics chip, which draws the screen too, it rests longer between steps.
        if (h != 0L) LlamaNative.setGentle(h, if (!on) 0 else if (runner != Runner.CPU) 30 else 3)
    }

    override fun warmth(level: Warmth) {
        val h = handle
        if (h != 0L) LlamaNative.setWarmth(h, level.ordinal)
    }

    /** The projector file the model looks at pictures with, once it's been given it. */
    private var eyes: File? = null

    override fun see(
        messages: List<AiMessage>, picture: Picture, eyes: File, maxTokens: Int, temperature: Float,
        onProgress: (Float) -> Unit, onText: (String) -> Unit,
    ): AiEnd {
        val h = handle
        if (h == 0L) return AiEnd.FAILED
        lastError = null
        if (this.eyes != eyes) {
            AppLog.i("AI", "Giving the model its eyes: ${eyes.name} (${eyes.length() / 1_000_000} MB)")
            if (!guarded { LlamaNative.attachVision(h, eyes.absolutePath) }) {
                lastError = String(LlamaNative.error(h), Charsets.UTF_8).ifBlank { null }
                AppLog.w("AI", "The model couldn't be given its eyes: $lastError")
                return AiEnd.FAILED
            }
            this.eyes = eyes
        }
        val started = System.nanoTime()
        var readIn = 0L
        var pieces = 0
        val sink = object : LlamaNative.Sink {
            override fun progress(p: Float): Boolean {
                if (p >= 1f && readIn == 0L) readIn = System.nanoTime() - started
                onProgress(p)
                return true
            }

            override fun text(utf8: ByteArray): Boolean {
                pieces++
                onText(String(utf8, Charsets.UTF_8))
                return true
            }
        }
        val code = guarded {
            LlamaNative.see(
                h, messages.map { it.role }.toTypedArray(), messages.map { it.content.toByteArray(Charsets.UTF_8) }.toTypedArray(),
                picture.rgb, picture.width, picture.height, maxTokens, temperature, sink,
            )
        }
        noteSpeeds(h, started, readIn, pieces)
        return ended(h, code)
    }

    override val heldTokens: Int get() = handle.let { if (it == 0L) 0 else LlamaNative.held(it) }

    override fun keep(file: File): Boolean {
        val h = handle
        return h != 0L && guarded { LlamaNative.saveState(h, file.absolutePath) }
    }

    override fun restore(file: File): Boolean {
        val h = handle
        return h != 0L && guarded { LlamaNative.loadState(h, file.absolutePath) }
    }

    override fun prefill(messages: List<AiMessage>, tools: List<AiTool>): AiEnd {
        if (tools.isEmpty()) return prefill(messages)
        val h = handle
        if (h == 0L || messages.isEmpty()) return AiEnd.FAILED
        lastError = null
        val started = System.nanoTime()
        val code = guarded {
            LlamaNative.prefillChat(h, ToolChat.json(messages).toString().toByteArray(Charsets.UTF_8), ToolChat.json(tools).toString().toByteArray(Charsets.UTF_8))
        }
        val took = System.nanoTime() - started
        val read = LlamaNative.lastRead(h)
        if (code == 0 && took > 300_000_000L && read > 200) readSpeed = read / (took / 1e9f)
        return ended(h, code)
    }

    override fun chat(
        messages: org.json.JSONArray, tools: org.json.JSONArray, maxTokens: Int, temperature: Float,
        onProgress: (Float) -> Unit, onText: (String) -> Unit,
    ): Pair<AiEnd, org.json.JSONObject?> {
        val h = handle
        if (h == 0L) return AiEnd.FAILED to null
        // Stopped while a tool was being used, between the steps of one answer: the answer stops there.
        if (cancelled) return AiEnd.CANCELLED to null
        lastError = null
        val started = System.nanoTime()
        var readIn = 0L
        var pieces = 0
        val sink = object : LlamaNative.Sink {
            override fun progress(p: Float): Boolean {
                if (p >= 1f && readIn == 0L) readIn = System.nanoTime() - started
                onProgress(p)
                return true
            }

            override fun text(utf8: ByteArray): Boolean {
                pieces++
                onText(String(utf8, Charsets.UTF_8))
                return true
            }
        }
        val code = guarded {
            LlamaNative.chat(
                h, messages.toString().toByteArray(Charsets.UTF_8),
                if (tools.length() == 0) ByteArray(0) else tools.toString().toByteArray(Charsets.UTF_8),
                maxTokens, temperature, false, sink,
            )
        }
        noteSpeeds(h, started, readIn, pieces)
        val end = ended(h, code)
        val reply = runCatching { org.json.JSONObject(String(LlamaNative.lastReply(h), Charsets.UTF_8)) }.getOrNull()
        return end to reply
    }

    override fun yieldAhead() {
        val h = handle
        if (h != 0L) LlamaNative.yieldAhead(h)
    }

    private fun ended(h: Long, code: Int): AiEnd = when (code) {
        0 -> AiEnd.DONE
        1 -> AiEnd.LENGTH
        2 -> AiEnd.CANCELLED
        3 -> AiEnd.TOO_LONG
        else -> {
            lastError = String(LlamaNative.error(h), Charsets.UTF_8).ifBlank { null }
            AiEnd.FAILED
        }
    }

    override fun stop() {
        val h = handle
        if (h != 0L) LlamaNative.stop(h)
    }

    /** What's asked was stopped: no more of its steps are answered until [begin]. */
    @Volatile
    private var cancelled = false

    override fun cancel() {
        cancelled = true
        stop()
    }

    override fun begin() {
        cancelled = false
    }

    /** Whether the model guesses ahead now. */
    val guessing: Boolean get() = handle.let { it != 0L && LlamaNative.guessing(it) }

    /** What it guesses with (see [Guessing]), while it guesses. */
    val guessesWith: Guessing get() = handle.let { h ->
        if (h == 0L || !LlamaNative.guessing(h)) Guessing.NONE
        else if (LlamaNative.guesses(h).getOrElse(5) { 0L } == 2L) Guessing.OWN else Guessing.WORDS
    }

    /** Whether it stopped guessing for good, as answers came slower with its guesses than without. */
    val guessingSlower: Boolean get() = handle.let { it != 0L && LlamaNative.guesses(it).getOrElse(4) { 0L } == 1L }

    @Synchronized
    override fun close() {
        val h = handle
        handle = 0L
        if (h != 0L) {
            val counts = LlamaNative.guesses(h)
            val guessed = counts.getOrElse(0) { 0L }
            val right = counts.getOrElse(1) { 0L }
            if (guessed > 0) {
                val with = counts.getOrElse(2) { 0L }
                val without = counts.getOrElse(3) { 0L }
                AppLog.i("AI", "It guessed $guessed tokens ahead" + (if (counts.getOrElse(5) { 0L } == 2L) ", with its own guesser" else ", from the words") +
                    "; ${right * 100 / guessed}% were right" +
                    if (with > 0 && without > 0) {
                        ". A token took ${with / 1000.0} ms with its guesses, ${without / 1000.0} ms without"
                    } else "")
            }
            if (counts.getOrElse(4) { 0L } == 1L) AppLog.i("AI", "It stopped guessing ahead, as answers came slower with it")
            val note = String(LlamaNative.guessNote(h), Charsets.UTF_8)
            if (note.isNotEmpty()) AppLog.w("AI", "Guessing ahead: $note")
            LlamaNative.unload(h)
        }
    }

    companion object {
        /** The chips models can run on here besides the processor: none where llama.cpp found none it can use. */
        fun chips(context: Context): List<Chip> =
            if (!LlamaNative.available(context)) emptyList() else Chip.list(String(LlamaNative.accelerators(), Charsets.UTF_8))

        /**
         * Opens the model in [file], holding up to [wantContext] tokens (or as many as the model was made for, if
         * that's fewer), on [runner]. Throws [GpuException] where the chip can't open it (or there's no such chip).
         */
        fun open(
            context: Context, file: File, wantContext: Int, runner: Runner = Runner.CPU, guess: Boolean = false, guesser: File? = null,
            guard: (Boolean) -> Unit = {},
        ): LocalEngine {
            if (!LlamaNative.available(context)) throw AiException(tr("This device can't run AI models itself. You can still use a server of your own."))
            if (!file.isFile) throw AiException(tr("The model's file is missing. Download it again."))
            val onChip = runner != Runner.CPU
            val chip = if (onChip) chips(context).firstOrNull { it.runner == runner } else null
            if (onChip && chip == null) throw GpuException(cantOpen(runner))
            val copy = if (onChip) {
                AppLog.i("AI", "Opening ${file.name} (${file.length() / 1_000_000} MB) on ${chip!!.name} (${chip.about})")
                false
            } else {
                val copied = LlamaNative.copiedSize(file.absolutePath)
                val room = copyRoom(Device.memory(context), Device.available(context))
                (copied in 0..room).also { copy ->
                    AppLog.i(
                        "AI", "Opening ${file.name} (${file.length() / 1_000_000} MB) on the processor: " +
                            (if (copy) "its weights copied into a faster order (${copied / 1_000_000} MB)"
                            else "its weights used from the file (${copied / 1_000_000} MB would be copied; room for ${room / 1_000_000} MB)"),
                    )
                }
            }
            if (onChip) guard(true)
            val handle = try {
                LlamaNative.load(file.absolutePath, wantContext, Device.threads(), Device.readingThreads(), copy, chip?.index ?: -1, guess, guesser?.absolutePath)
            } finally {
                if (onChip) guard(false)
            }
            if (handle == 0L) {
                val why = String(LlamaNative.loadError(), Charsets.UTF_8)
                AppLog.w("AI", "Opening ${file.name} failed: $why")
                if (onChip) throw GpuException(cantOpen(runner))
                throw AiException(
                    if (why == "memory") tr("There isn't enough free memory for this model. Close other apps, or choose a smaller model.")
                    else tr("This model couldn't be opened. Its file may be damaged, or it's a kind KoLib can't run."),
                )
            }
            if (guess) {
                val with = LlamaNative.guesses(handle).getOrElse(5) { 0L }
                val note = String(LlamaNative.guessNote(handle), Charsets.UTF_8)
                AppLog.i("AI", when {
                    !LlamaNative.guessing(handle) -> "It can't guess ahead"
                    with == 2L -> "It guesses ahead with its own guesser" + (guesser?.let { " (${it.name})" } ?: ", in its file")
                    else -> "It guesses ahead from the words"
                } + if (note.isNotEmpty()) " ($note)" else "")
            }
            val held = String(LlamaNative.describe(handle), Charsets.UTF_8).substringAfterLast('\n').trim().toIntOrNull() ?: wantContext
            return LocalEngine(handle, held, runner, guard)
        }

        /** What's said when [runner]'s chip can't open a model. */
        private fun cantOpen(runner: Runner) =
            if (runner == Runner.NPU) tr("The AI chip couldn't open this model.") else tr("The graphics chip couldn't open this model.")
    }
}

/**
 * How many bytes of a model's weights may be copied into an order that's faster to work through, on a device with
 * [total] bytes of memory of which [available] are free now. The copy is held in memory beside the file, so only as
 * much as leaves enough to spare. (On an 8 GB tablet, 2.2 GB copied ran well; 2.9 GB took over 6 GB at its peak,
 * enough for Android to close the app.)
 */
fun copyRoom(total: Long, available: Long): Long =
    if (total <= 0) 0 else minOf((total * 0.32).toLong(), available - 500_000_000L).coerceAtLeast(0)

/** Counting tokens without a model: close enough to keep a prompt inside what a model can hold. */
object Tokens {
    /** About how many tokens [text] is: a little over one for every four letters; one for each Chinese, Japanese or Korean character. */
    fun guess(text: String): Int {
        var wide = 0
        for (c in text) if (c.code >= 0x2E80) wide++
        return wide + ((text.length - wide) / 3.5f).toInt() + 1
    }
}

/** What a model guesses its next words with: nothing, the words said so far, or its own guesser as well. */
enum class Guessing { NONE, WORDS, OWN }
