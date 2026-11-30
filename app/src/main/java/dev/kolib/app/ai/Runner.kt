package dev.kolib.app.ai

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import org.json.JSONObject
import java.io.File

/** What runs a model on the device: its processor, or (all of it) its graphics chip. */
enum class Runner { CPU, GPU }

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
    /** Opening the model on what's to run it from now on. */
    READY,
}

/** How the graphics chip did with a model. */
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

/**
 * How fast a model runs on the device's processor and on its graphics chip, in tokens a second: reading text in, and
 * writing. Zero where it wasn't measured.
 */
data class Speeds(
    val cpuRead: Float = 0f, val cpuWrite: Float = 0f, val gpuRead: Float = 0f, val gpuWrite: Float = 0f,
    val gpu: GpuResult = GpuResult.UNTESTED,
) {
    /** How long a typical question takes, in seconds: reading 1,500 tokens (a book's pages and the question) and writing 150. */
    private fun seconds(read: Float, write: Float) = if (read <= 0f || write <= 0f) Float.MAX_VALUE else 1500f / read + 150f / write

    /** What runs the model best: the graphics chip only where it worked and is clearly quicker. */
    val best: Runner get() = if (gpu == GpuResult.OK && seconds(gpuRead, gpuWrite) < seconds(cpuRead, cpuWrite) * 0.9f) Runner.GPU else Runner.CPU

    fun json(): String = JSONObject().put("cr", cpuRead.toDouble()).put("cw", cpuWrite.toDouble())
        .put("gr", gpuRead.toDouble()).put("gw", gpuWrite.toDouble()).put("g", gpu.name).toString()

    companion object {
        fun of(json: String?): Speeds? = runCatching {
            val o = JSONObject(json ?: return null)
            Speeds(
                o.optDouble("cr").toFloat(), o.optDouble("cw").toFloat(), o.optDouble("gr").toFloat(), o.optDouble("gw").toFloat(),
                runCatching { GpuResult.valueOf(o.optString("g")) }.getOrDefault(GpuResult.UNTESTED),
            )
        }.getOrNull()
    }
}

/**
 * The speed tests' results, by model file (its name and size): kept to through updates of KoLib (a model's tested
 * only when the user asks). Also marks the graphics chip at work, so that if it takes KoLib down, the next opening knows.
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

    /** Marks the graphics chip as at work on [file] (or done). Written at once: if it takes KoLib down, it's still there. */
    fun trying(file: File, on: Boolean) {
        val edit = prefs.edit()
        if (on) edit.putString("trying", key(file)) else edit.remove("trying")
        edit.commit()
    }

    fun wasTrying(file: File): Boolean = prefs.getString("trying", null) == key(file)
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

/** Opening a model on what the user chose to run it on: the processor, the graphics chip, or whichever is quicker. */
object Runners {
    /** Which to use: "auto" (the quicker for each model, once its speed's been tested; till then, the processor), "cpu" or "gpu". */
    const val AUTO = "auto"
    const val CPU = "cpu"
    const val GPU = "gpu"

    /**
     * Opens [file] to hold [tokens] where [choice] says. Automatic, it's the quicker, once the speed's been tested (see
     * [test]); till then, the processor, which runs every model. (It's never tested by itself: it takes a while, and the
     * graphics chip can make an older device lag.) On the graphics chip, a model it can't open, or one it took KoLib
     * down with before, is opened on the processor instead.
     */
    fun open(context: Context, file: File, tokens: Int, choice: String, store: SpeedStore): LocalEngine {
        val chips = LocalEngine.accelerators(context)
        if (store.wasTrying(file)) {
            store.trying(file, false)
            if (lastExitCrashed(context)) {
                AppLog.w("AI", "KoLib stopped last time while the graphics chip ran ${file.name}: it isn't used for it again")
                store.put(file, (store.get(file) ?: Speeds()).copy(gpu = GpuResult.STOPPED))
            }
        }
        val known = store.get(file)
        val guard: (Boolean) -> Unit = { on -> store.trying(file, on) }
        val gpu = when {
            chips.isEmpty() || choice == CPU -> false
            // Asked for, it's tried, unless it took KoLib down with this model.
            choice == GPU -> known?.gpu != GpuResult.STOPPED
            else -> known != null && known.best == Runner.GPU
        }
        if (!gpu) return LocalEngine.open(context, file, tokens, Runner.CPU)
        return try {
            LocalEngine.open(context, file, tokens, Runner.GPU, guard)
        } catch (e: GpuException) {
            AppLog.w("AI", "The graphics chip couldn't open ${file.name}; it's opened on the processor")
            store.put(file, (store.get(file) ?: Speeds()).copy(gpu = GpuResult.FAILED))
            LocalEngine.open(context, file, tokens, Runner.CPU)
        }
    }

    /**
     * Runs [file] on the processor and then on the graphics chip (whatever's chosen: it's what Automatic goes by), keeps
     * how each did, and returns it opened as [choice] has it now. On the processor first: if the graphics chip takes
     * KoLib down, what the processor did is kept. [onStep] hears how far it's got.
     */
    fun test(context: Context, file: File, tokens: Int, choice: String, store: SpeedStore, onStep: (TestStep) -> Unit = {}): LocalEngine {
        AppLog.i("AI", "Testing ${file.name} on the processor and the graphics chip")
        val guard: (Boolean) -> Unit = { on -> store.trying(file, on) }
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
            // Nothing to measure the graphics chip against: the processor it is, untested.
            AppLog.w("AI", "The speed test didn't run on the processor")
            throw AiException(tr("The test couldn't finish."))
        }
        var speeds = Speeds(onCpu.read, onCpu.write)
        store.put(file, speeds)
        // With no graphics chip to try, the processor's all there is.
        if (LocalEngine.accelerators(context).isEmpty()) return cpu
        cpu.close()
        onStep(TestStep.GPU_OPEN)
        val gpu = try {
            LocalEngine.open(context, file, tokens, Runner.GPU, guard)
        } catch (e: GpuException) {
            store.put(file, speeds.copy(gpu = GpuResult.FAILED))
            AppLog.w("AI", "The graphics chip couldn't open ${file.name}")
            onStep(TestStep.READY)
            return LocalEngine.open(context, file, tokens, Runner.CPU)
        }
        onStep(TestStep.GPU_RUN)
        val onGpu = try {
            measure(gpu)
        } catch (e: Throwable) {
            gpu.close()
            throw e
        }
        speeds = when {
            onGpu == null -> speeds.copy(gpu = GpuResult.FAILED)
            !sane(onCpu.said, onGpu.said) -> speeds.copy(gpuRead = onGpu.read, gpuWrite = onGpu.write, gpu = GpuResult.WRONG)
            else -> speeds.copy(gpuRead = onGpu.read, gpuWrite = onGpu.write, gpu = GpuResult.OK)
        }
        store.put(file, speeds)
        AppLog.i(
            "AI", "Speed test of ${file.name}: processor reads %.0f, writes %.1f tokens a second; graphics chip reads %.0f, writes %.1f (%s): %s"
                .format(speeds.cpuRead, speeds.cpuWrite, speeds.gpuRead, speeds.gpuWrite, speeds.gpu, speeds.best),
        )
        // Opened now as it's chosen: asked for, the graphics chip, if it opened the model at all.
        val onTheChip = when (choice) {
            CPU -> false
            GPU -> speeds.gpu != GpuResult.FAILED
            else -> speeds.best == Runner.GPU
        }
        if (onTheChip) return gpu
        gpu.close()
        onStep(TestStep.READY)
        return LocalEngine.open(context, file, tokens, Runner.CPU)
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
     * Whether what the graphics chip wrote is right: counting, as asked, or the same as the processor wrote. A chip
     * whose sums go wrong writes nonsense, or nothing.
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
