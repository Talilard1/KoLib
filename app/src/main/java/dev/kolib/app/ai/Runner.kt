package dev.kolib.app.ai

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import org.json.JSONObject
import java.io.File

/** What runs a model on the device: its processor, or (all of it) its graphics chip, or a Snapdragon's AI chip. */
enum class Runner { CPU, GPU, NPU }

/** How far a speed test has got (see [Runners.test]). */
enum class TestStep {
    /** Opening the model on the processor. */
    CPU_OPEN,
    /** Timing the processor. */
    CPU_RUN,
    /** Opening the model on the graphics chip. */
    GPU_OPEN,
    /** Timing the graphics chip. */
    GPU_RUN,
    /** Opening the model on the AI chip. */
    NPU_OPEN,
    /** Timing the AI chip. */
    NPU_RUN,
    /** Opening the model on what's to run it from now on. */
    READY,
}

/** How a chip (the graphics chip, or the AI chip) did with a model. */
enum class GpuResult {
    /** Not tried yet. */
    UNTESTED,
    /** It ran the model, and its answer was right. */
    OK,
    /** It ran the model, but its answer came out wrong: its sums go wrong somewhere for this model. */
    WRONG,
    /** It couldn't open the model. */
    FAILED,
    /** KoLib stopped while it ran the model: it took the app down. */
    STOPPED,
}

/** A chip a model can run on besides the processor: its [index] among them all, its [name] and what it [about] is. */
data class Chip(val index: Int, val name: String, val about: String) {
    /** A Snapdragon's AI chip (llama.cpp calls its Hexagon NPU "HTP"), or else a graphics chip. */
    val runner: Runner get() = if (name.startsWith("HTP")) Runner.NPU else Runner.GPU

    companion object {
        /** The chips in llama.cpp's list: a line each, its name and a tab and what it is. */
        fun list(lines: String): List<Chip> =
            lines.lines().filter { it.isNotBlank() }.mapIndexed { i, line ->
                Chip(i, line.substringBefore('\t').trim(), line.substringAfter('\t', "").trim().ifEmpty { line.substringBefore('\t').trim() })
            }
    }
}

/**
 * How fast a model runs on the device's processor, its graphics chip and its AI chip, in tokens a second: reading
 * text in, and writing. Zero where it wasn't measured.
 */
data class Speeds(
    val cpuRead: Float = 0f, val cpuWrite: Float = 0f, val gpuRead: Float = 0f, val gpuWrite: Float = 0f,
    val gpu: GpuResult = GpuResult.UNTESTED,
    val npuRead: Float = 0f, val npuWrite: Float = 0f, val npu: GpuResult = GpuResult.UNTESTED,
) {
    /** How long a typical question takes, in seconds: reading 1,500 tokens (a book's pages and the question) and writing 150. */
    private fun seconds(read: Float, write: Float) = if (read <= 0f || write <= 0f) Float.MAX_VALUE else 1500f / read + 150f / write

    /** What runs the model best: a chip only where it worked and is clearly quicker than the processor; the quicker chip of two. */
    val best: Runner get() {
        var pick = Runner.CPU
        var time = seconds(cpuRead, cpuWrite) * 0.9f
        if (gpu == GpuResult.OK) seconds(gpuRead, gpuWrite).let { if (it < time) { pick = Runner.GPU; time = it } }
        if (npu == GpuResult.OK) seconds(npuRead, npuWrite).let { if (it < time) { pick = Runner.NPU; time = it } }
        return pick
    }

    /** How [chip] did (the processor always runs a model). */
    fun result(chip: Runner): GpuResult = when (chip) {
        Runner.CPU -> GpuResult.OK
        Runner.GPU -> gpu
        Runner.NPU -> npu
    }

    /** Whether any chip's been tested. */
    val chipsTested: Boolean get() = gpu != GpuResult.UNTESTED || npu != GpuResult.UNTESTED

    /** These, with how [chip] did: [result], reading at [read] and writing at [write] tokens a second. */
    fun with(chip: Runner, result: GpuResult, read: Float = 0f, write: Float = 0f): Speeds = when (chip) {
        Runner.CPU -> copy(cpuRead = read, cpuWrite = write)
        Runner.GPU -> copy(gpu = result, gpuRead = read, gpuWrite = write)
        Runner.NPU -> copy(npu = result, npuRead = read, npuWrite = write)
    }

    /** These, with [chip] marked as [result], its speeds as they were. */
    fun marked(chip: Runner, result: GpuResult): Speeds = when (chip) {
        Runner.CPU -> this
        Runner.GPU -> copy(gpu = result)
        Runner.NPU -> copy(npu = result)
    }

    fun json(): String = JSONObject().put("cr", cpuRead.toDouble()).put("cw", cpuWrite.toDouble())
        .put("gr", gpuRead.toDouble()).put("gw", gpuWrite.toDouble()).put("g", gpu.name)
        .put("nr", npuRead.toDouble()).put("nw", npuWrite.toDouble()).put("n", npu.name).toString()

    companion object {
        fun of(json: String?): Speeds? = runCatching {
            val o = JSONObject(json ?: return null)
            fun result(key: String) = runCatching { GpuResult.valueOf(o.optString(key)) }.getOrDefault(GpuResult.UNTESTED)
            Speeds(
                o.optDouble("cr").toFloat(), o.optDouble("cw").toFloat(), o.optDouble("gr").toFloat(), o.optDouble("gw").toFloat(),
                result("g"), o.optDouble("nr", 0.0).toFloat(), o.optDouble("nw", 0.0).toFloat(), result("n"),
            )
        }.getOrNull()
    }
}

/**
 * The speed tests' results, by model file (its name and size): kept to through updates of KoLib (a model's tested
 * only when the user asks). Also marks a chip at work, so that if it takes KoLib down, the next opening knows.
 */
class SpeedStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ai_speeds", Context.MODE_PRIVATE)

    private fun key(file: File) = "${file.name}|${file.length()}"

    fun get(file: File): Speeds? = Speeds.of(prefs.getString(key(file), null))

    fun put(file: File, speeds: Speeds) {
        prefs.edit().putString(key(file), speeds.json()).apply()
    }

    fun forget(file: File) {
        prefs.edit().remove(key(file)).remove("trying").apply()
    }

    /**
     * Marks [chip] as at work on [file] (or, null, none). Written at once: if it takes KoLib down, it's still there.
     */
    fun trying(file: File, chip: Runner?) {
        val edit = prefs.edit()
        if (chip != null) edit.putString("trying", key(file) + "|" + chip.name) else edit.remove("trying")
        edit.commit()
    }

    /**
     * Whether guessing ahead made [file] slower on [runner] here, so it doesn't guess (see LocalEngine.guessingSlower).
     * Kept until the user turns guessing ahead on again ([retryGuessing]).
     */
    fun guessingSlower(file: File, runner: Runner): Boolean = prefs.getBoolean(slowerKey(file, runner), false)

    fun markGuessingSlower(file: File, runner: Runner) {
        prefs.edit().putBoolean(slowerKey(file, runner), true).apply()
    }

    /** Lets every model guess ahead again that it was slower for. */
    fun retryGuessing() {
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith("slower|") }.forEach { edit.remove(it) }
        edit.apply()
    }

    private fun slowerKey(file: File, runner: Runner) = "slower|" + key(file) + "|" + runner.name

    /** The chip that was at work on [file] when KoLib last stopped, if one was. (Before the AI chip, it was the graphics chip.) */
    fun wasTrying(file: File): Runner? {
        val marked = prefs.getString("trying", null) ?: return null
        if (marked == key(file)) return Runner.GPU
        if (!marked.startsWith(key(file) + "|")) return null
        return runCatching { Runner.valueOf(marked.substringAfterLast('|')) }.getOrNull()
    }
}

/**
 * Whether KoLib last closed by crashing (or stopped responding), rather than being closed by the user or by Android for
 * memory. Where Android doesn't say (before Android 11), it's taken that it did.
 */
fun lastExitCrashed(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
    val last = runCatching {
        context.getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(context.packageName, 0, 1)?.firstOrNull()
    }.getOrNull() ?: return true
    return when (last.reason) {
        ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_ANR -> true
        ApplicationExitInfo.REASON_SIGNALED -> last.status != 9
        else -> false
    }
}

/** Opening a model on what the user chose to run it on: the processor, a chip, or whichever is quickest. */
object Runners {
    /** Which to use: "auto" (the quickest for each model, once its speed's been tested; till then, the processor), "cpu", "gpu" or "npu". */
    const val AUTO = "auto"
    const val CPU = "cpu"
    const val GPU = "gpu"
    const val NPU = "npu"

    /** What [choice] asks for, with [known] speeds: the chip chosen, or the quickest, or the processor. */
    fun wanted(choice: String, known: Speeds?): Runner = when (choice) {
        CPU -> Runner.CPU
        GPU -> Runner.GPU
        NPU -> Runner.NPU
        else -> known?.best ?: Runner.CPU
    }

    /**
     * Opens [file] to hold [tokens] where [choice] says. Automatic, it's the quickest, once the speed's been tested (see
     * [test]); till then, the processor, which runs every model. (It's never tested by itself: it takes a while, and a
     * chip can make an older device lag.) On a chip, a model it can't open, or one it took KoLib down with before, is
     * opened on the processor instead. [guess]: it guesses ahead (with [guesser], its own guesser's file, if it has
     * one: see LocalEngine.open), unless guessing was slower for it before on what runs it.
     */
    fun open(context: Context, file: File, tokens: Int, choice: String, store: SpeedStore, guess: Boolean = false, guesser: File? = null): LocalEngine {
        val chips = LocalEngine.chips(context)
        fun guessOn(runner: Runner): Boolean {
            if (!guess || !store.guessingSlower(file, runner)) return guess
            AppLog.i("AI", "It doesn't guess ahead: that was slower for ${file.name} on the ${name(runner)}")
            return false
        }
        store.wasTrying(file)?.let { chip ->
            store.trying(file, null)
            if (lastExitCrashed(context)) {
                AppLog.w("AI", "KoLib stopped last time while the ${name(chip)} ran ${file.name}: it isn't used for it again")
                store.put(file, (store.get(file) ?: Speeds()).marked(chip, GpuResult.STOPPED))
            }
        }
        val known = store.get(file)
        val wanted = wanted(choice, known)
        // Asked for, a chip's tried, unless it took KoLib down with this model.
        val chip = wanted.takeIf { it != Runner.CPU && chips.any { c -> c.runner == it } && known?.result(it) != GpuResult.STOPPED }
            ?: return LocalEngine.open(context, file, tokens, Runner.CPU, guessOn(Runner.CPU), guesser)
        return try {
            LocalEngine.open(context, file, tokens, chip, guessOn(chip), guesser) { on -> store.trying(file, if (on) chip else null) }
        } catch (e: GpuException) {
            AppLog.w("AI", "The ${name(chip)} couldn't open ${file.name}; it's opened on the processor")
            store.put(file, (store.get(file) ?: Speeds()).marked(chip, GpuResult.FAILED))
            LocalEngine.open(context, file, tokens, Runner.CPU, guessOn(Runner.CPU), guesser)
        }
    }

    /** What the log calls [chip]. */
    private fun name(chip: Runner) = when (chip) {
        Runner.CPU -> "processor"
        Runner.GPU -> "graphics chip"
        Runner.NPU -> "AI chip"
    }

    /**
     * Runs [file] on the processor and then on each chip there is (whatever's chosen: it's what Automatic goes by),
     * keeps how each did, and returns it opened as [choice] has it now. On the processor first: if a chip takes KoLib
     * down, what the processor did is kept. [onStep] hears how far it's got. One model's open at a time.
     */
    fun test(context: Context, file: File, tokens: Int, choice: String, store: SpeedStore, onStep: (TestStep) -> Unit = {}): LocalEngine {
        AppLog.i("AI", "Testing ${file.name} on the processor and its chips")
        store.forget(file)
        onStep(TestStep.CPU_OPEN)
        val cpu = LocalEngine.open(context, file, tokens, Runner.CPU)
        onStep(TestStep.CPU_RUN)
        val onCpu = try {
            measure(cpu)
        } catch (e: Throwable) {
            cpu.close()
            throw e
        }
        if (onCpu == null) {
            // Nothing to measure the chips against: the processor it is, untested.
            AppLog.w("AI", "The speed test didn't run on the processor")
            cpu.close()
            throw AiException(tr("The test couldn't finish."))
        }
        var speeds = Speeds(onCpu.read, onCpu.write)
        store.put(file, speeds)
        val chips = LocalEngine.chips(context)
        val toTry = listOf(Runner.GPU, Runner.NPU).filter { r -> chips.any { it.runner == r } }
        // With no chip to try, the processor's all there is.
        if (toTry.isEmpty()) return cpu
        cpu.close()
        // The last chip measured, kept open in case it's the one to use.
        var last: LocalEngine? = null
        for (chip in toTry) {
            onStep(if (chip == Runner.GPU) TestStep.GPU_OPEN else TestStep.NPU_OPEN)
            last?.close()
            last = null
            val engine = try {
                LocalEngine.open(context, file, tokens, chip) { on -> store.trying(file, if (on) chip else null) }
            } catch (e: GpuException) {
                AppLog.w("AI", "The ${name(chip)} couldn't open ${file.name}")
                speeds = speeds.marked(chip, GpuResult.FAILED)
                store.put(file, speeds)
                continue
            }
            onStep(if (chip == Runner.GPU) TestStep.GPU_RUN else TestStep.NPU_RUN)
            val measured = try {
                measure(engine)
            } catch (e: Throwable) {
                engine.close()
                throw e
            }
            speeds = when {
                measured == null -> speeds.marked(chip, GpuResult.FAILED)
                !sane(onCpu.said, measured.said) -> speeds.with(chip, GpuResult.WRONG, measured.read, measured.write)
                else -> speeds.with(chip, GpuResult.OK, measured.read, measured.write)
            }
            store.put(file, speeds)
            last = engine
        }
        AppLog.i(
            "AI", "Speed test of ${file.name}: processor reads %.0f, writes %.1f tokens a second; graphics chip reads %.0f, writes %.1f (%s); AI chip reads %.0f, writes %.1f (%s): %s"
                .format(speeds.cpuRead, speeds.cpuWrite, speeds.gpuRead, speeds.gpuWrite, speeds.gpu, speeds.npuRead, speeds.npuWrite, speeds.npu, speeds.best),
        )
        // Opened now as it's chosen: asked for, a chip, if it opened the model at all.
        val wanted = wanted(choice, speeds)
        val use = wanted.takeIf { it != Runner.CPU && speeds.result(it) != GpuResult.FAILED && speeds.result(it) != GpuResult.UNTESTED } ?: Runner.CPU
        val open = last
        if (open != null && open.runner == use) return open
        open?.close()
        onStep(TestStep.READY)
        if (use == Runner.CPU) return LocalEngine.open(context, file, tokens, Runner.CPU)
        return try {
            LocalEngine.open(context, file, tokens, use) { on -> store.trying(file, if (on) use else null) }
        } catch (e: GpuException) {
            LocalEngine.open(context, file, tokens, Runner.CPU)
        }
    }

    /** What a speed test found: tokens a second, reading and writing, and what the model said. */
    class Measured(val read: Float, val write: Float, val said: String)

    /** Reads a page of text into [engine] and has it write a little: how fast each went. Null if it didn't run. */
    fun measure(engine: LocalEngine): Measured? {
        // A first, small step, so what's set up once on the way in isn't counted.
        engine.generate(listOf(AiMessage.user("Hello")), 2, 0f, {}) {}
        val start = System.nanoTime()
        var readAt = 0L
        var pieces = 0
        val said = StringBuilder()
        val end = engine.generate(TEST, 24, 0f, { p -> if (p >= 1f && readAt == 0L) readAt = System.nanoTime() }) {
            pieces++
            said.append(it)
        }
        val done = System.nanoTime()
        if (end != AiEnd.DONE && end != AiEnd.LENGTH) return null
        if (readAt == 0L) readAt = done
        val read = engine.lastReadTokens
        val reading = (readAt - start) / 1e9f
        val writing = (done - readAt) / 1e9f
        if (read <= 0 || reading <= 0f) return null
        return Measured(read / reading, if (pieces > 1 && writing > 0f) (pieces - 1) / writing else 0f, said.toString())
    }

    /**
     * Whether what a chip wrote is right: counting, as asked, or the same as the processor wrote. A chip whose sums go
     * wrong writes nonsense, or nothing.
     */
    fun sane(cpu: String, gpu: String): Boolean {
        val g = cleanAnswer(gpu)
        if (g.isBlank()) return false
        if (Regex("1\\D{1,4}2\\D{1,4}3").containsMatchIn(g)) return true
        val c = cleanAnswer(cpu)
        var same = 0
        while (same < minOf(c.length, g.length) && c[same] == g[same]) same++
        return same >= 8
    }

    /** A page of plain text and a simple request: what a speed test has the model read and answer. */
    private val TEST = listOf(
        AiMessage.system("You are a helpful assistant. Answer briefly."),
        AiMessage.user(
            "The library at the end of the high street had been there longer than anyone in the town could remember. Its " +
                "doors were heavy and green, its windows tall, and in the afternoons the light came in long and yellow " +
                "across the reading tables. People came for all sorts of reasons. Students came to work where it was " +
                "quiet, and old men came to read the newspapers and fall asleep over them. Children came on Saturday " +
                "mornings, when one of the librarians read stories aloud in the corner under the clock. Some came to keep " +
                "warm in winter, and nobody minded. The librarians knew most of the regulars by name, and what they liked " +
                "to read, and they would put a book aside for someone when it came in, without being asked. There were " +
                "maps of the county going back three hundred years, and a shelf of local history that nobody had read all " +
                "the way through, and a room upstairs full of boxes that had never been opened. Once a year, in the " +
                "spring, the library held a sale of the books it no longer needed, and the whole town came, and went home " +
                "with more than they could carry. The money went on new books, and the new books went on the shelves, " +
                "and the shelves were always full. When the council said the library would have to close, the town " +
                "argued about it for a year. In the end it stayed open, with shorter hours and fewer staff, and the " +
                "children still came on Saturdays to hear the stories under the clock.\n\n" +
                "Count from 1 to 10, with commas between the numbers.",
        ),
    )
}
