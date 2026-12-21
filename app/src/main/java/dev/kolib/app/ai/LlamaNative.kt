package dev.kolib.app.ai

import android.content.Context
import dev.kolib.app.log.AppLog

/**
 * llama.cpp, built into the app for 64-bit devices (app/src/main/cpp). Text crosses as UTF-8 bytes, so any
 * character survives the trip.
 */
internal object LlamaNative {
    /** Hears a reply as it's made; any of them returns false to stop it. Called by name from the native side. */
    interface Sink {
        fun progress(p: Float): Boolean
        fun text(utf8: ByteArray): Boolean
        /** What the model thinks to itself before it answers, where it does ([chat] only). */
        fun thought(utf8: ByteArray): Boolean = true
    }

    private var state = 0

    /**
     * Whether this build of the app has the libraries for this device, without loading them: loading them (and
     * the graphics chip's driver with them) takes a moment, so it's done on the AI's own thread, when a model's opened.
     */
    fun present(context: Context): Boolean =
        android.os.Build.SUPPORTED_64_BIT_ABIS.isNotEmpty() &&
            java.io.File(context.applicationInfo.nativeLibraryDir, "libkolib-llm.so").isFile

    /** Whether this build of the app, on this device, can run models: the libraries are there and load. */
    @Synchronized
    fun available(context: Context): Boolean {
        if (state == 0) {
            state = try {
                System.loadLibrary("kolib-llm")
                // Where a graphics chip keeps the programs it's built for itself, so it doesn't build them each time.
                init(context.applicationInfo.nativeLibraryDir, java.io.File(context.cacheDir, "gpu").absolutePath)
                1
            } catch (e: Throwable) {
                AppLog.w("AI", "No on-device models in this build or on this device: ${e.message}")
                -1
            }
        }
        return state == 1
    }

    external fun init(dir: String, cache: String)
    /** The graphics chips models can run on here: a line each, its name and a tab and what it is. */
    external fun accelerators(): ByteArray
    /** How many bytes of the model in [path] copying its weights into a faster order would copy; -1 if it can't be read. */
    external fun copiedSize(path: String): Long
    /**
     * Opens the model in [path]: on the processor ([accelerator] -1), [nThreads] writing and [nThreadsBatch]
     * reading; or all of it on the graphics chip [accelerator] (its place among [accelerators]). [guess]: it guesses
     * ahead, from the words said so far and with its own guesser where it has one: in its file, or [guesser] (the
     * small file of its guessing layer, or the small model made to guess for it; null for none). See [guessing].
     */
    external fun load(path: String, nCtx: Int, nThreads: Int, nThreadsBatch: Int, copyWeights: Boolean, accelerator: Int, guess: Boolean, guesser: String?): Long
    /** Whether the model guesses ahead now. */
    external fun guessing(handle: Long): Boolean
    /** Why it doesn't guess with its own guesser (or stopped guessing), where that went wrong; empty otherwise. */
    external fun guessNote(handle: Long): ByteArray
    /**
     * How many of the guesses the model has checked so far, how many it agreed with, a token's time in microseconds
     * with guesses and without (0 until that way has been timed), 1 if it stopped guessing for good as that was slower
     * (0 if not), and what it guesses with: 0 nothing, 1 the words so far, 2 its own guesser as well.
     */
    external fun guesses(handle: Long): LongArray
    external fun loadError(): ByteArray
    /** Closes the model; on a chip, the chip's link to KoLib is let go of too, where nothing else uses it. */
    external fun unload(handle: Long)
    /**
     * Lets go of each chip's link to KoLib where nothing uses it (the AI chip's, so far), so the next model opened on it
     * makes a new one. How many were let go of.
     */
    external fun resetChips(): Int
    /**
     * What llama.cpp and the chips' parts said since this was last asked, a line each, its first letter E, W or I (an
     * error, a warning or a note): their warnings and errors, and the AI chip's word on its link.
     */
    external fun takeLog(): ByteArray
    external fun stop(handle: Long)
    /** How the next token is picked from now on, beside each answer's temperature (see [Sampling]). */
    external fun setSampling(handle: Long, topK: Int, topP: Float, minP: Float, penaltyRepeat: Float, penaltyPresent: Float)
    external fun countTokens(handle: Long, text: ByteArray): Int
    external fun describe(handle: Long): ByteArray
    external fun error(handle: Long): ByteArray
    external fun generate(handle: Long, roles: Array<String>, contents: Array<ByteArray>, maxTokens: Int, temperature: Float, sink: Sink): Int
    /** Reads [roles] and [contents] ahead, as a question after them will be read (see kl::prefill). */
    external fun prefill(handle: Long, roles: Array<String>, contents: Array<ByteArray>): Int
    /**
     * Work in the background done gently from now on ([restMs] over 0: fewer threads, small steps, and a rest of
     * that long after each), so the screen stays smooth; or at full speed (0), for a question being waited for.
     */
    external fun setGentle(handle: Long, restMs: Int)
    /**
     * How warm the device is (a [Warmth]'s place: 0 cool, 1 warm, 2 hot): warm, it reads with writing's threads
     * (fewer); hot, with half of them, and it rests a moment after each token so the device can cool.
     */
    external fun setWarmth(handle: Long, level: Int)
    /** Reading ahead gives way at its next step, keeping what it has read. */
    external fun yieldAhead(handle: Long)
    /** How many tokens the last answer or reading ahead read (what it already held, it didn't). */
    external fun lastRead(handle: Long): Int

    /**
     * Answers a conversation given as JSON ([messagesJson], OpenAI's shape), with [toolsJson] the tools it may call
     * (empty for none), thinking first if [think] and the model can. Its words go to the sink as it writes them;
     * the whole reply, with any tools it called, is then [lastReply].
     */
    external fun chat(handle: Long, messagesJson: ByteArray, toolsJson: ByteArray, maxTokens: Int, temperature: Float, think: Boolean, sink: Sink): Int
    /** Like [prefill], for a conversation [chat] will be given (JSON), with the tools it'll be offered. */
    external fun prefillChat(handle: Long, messagesJson: ByteArray, toolsJson: ByteArray): Int
    /** The last reply of [chat], as JSON: its content, and any tool calls. */
    external fun lastReply(handle: Long): ByteArray

    /** Keeps what the model has read in a file, to take up again with [loadState]. */
    external fun saveState(handle: Long, path: String): Boolean
    external fun loadState(handle: Long, path: String): Boolean
    /** How many tokens the model holds read. */
    external fun held(handle: Long): Int

    /** Gives the model eyes: the projector file of a model that can see pictures. */
    external fun attachVision(handle: Long, path: String): Boolean
    /** Like [generate], with a picture ([rgb], three bytes a pixel) where the conversation has the picture's mark. */
    external fun see(
        handle: Long, roles: Array<String>, contents: Array<ByteArray>, rgb: ByteArray, width: Int, height: Int,
        maxTokens: Int, temperature: Float, sink: Sink,
    ): Int

    /** A model that turns text into lists of numbers by its meaning (see Embedder). */
    external fun embedderLoad(path: String, nThreads: Int): Long
    external fun embedderUnload(handle: Long)
    external fun embedderSize(handle: Long): Int
    /** Each text's numbers, one list after another; null if it failed. */
    external fun embed(handle: Long, texts: Array<ByteArray>): FloatArray?
}
