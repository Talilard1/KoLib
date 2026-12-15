package dev.kolib.app.log

import android.content.Context
import android.os.Build
import android.util.Log
import dev.kolib.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's own log. Kept in memory for the Log screen and appended to a file so that
 * entries (including crashes) survive a restart and can be shared for debugging.
 */
object AppLog {
    enum class Level(val letter: Char) { DEBUG('D'), INFO('I'), WARN('W'), ERROR('E') }

    data class Entry(val id: Long, val time: Long, val level: Level, val tag: String, val message: String) {
        fun format(): String = "${stamp(time)} ${level.letter}/$tag: $message"
    }

    private const val MAX_ENTRIES = 3000
    private const val MAX_FILE_BYTES = 1_000_000L
    private val lock = Any()
    private val entries = ArrayDeque<Entry>()
    private var nextId = 0L
    private var logFile: File? = null
    private var previousLogFile: File? = null

    private val _changes = MutableStateFlow(0L)
    /** Bumps whenever an entry is added or the log is cleared, so the Log screen can refresh. */
    val changes: StateFlow<Long> = _changes.asStateFlow()

    private val formatter = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    private fun stamp(time: Long): String = formatter.get()!!.format(Date(time))

    /**
     * What's been logged and not yet written: cleaned (see LogPrivacy) and written in the order it came, away from the
     * caller, so logging never holds it up. Guarded by itself.
     */
    private val pending = ArrayDeque<Pending>()
    /** The writer has been asked to write what's pending (guarded by [pending]). */
    private var writerAsked = false
    /** Held while what's pending is taken and written, so it's written in order whichever thread writes it. */
    private val writing = Any()
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "KoLib log").apply { isDaemon = true } }

    private sealed class Pending
    private class Line(val time: Long, val level: Level, val tag: String, val message: String, val names: LogPrivacy.Names) : Pending()
    /** The log's file is opened (the one from last time kept, if it's grown big), from here on. */
    private class Open(val context: Context) : Pending()

    fun init(context: Context) {
        // The file's looked at and opened in turn with what's written, so what came before goes where it always did.
        add(Open(context))
        i(
            "App",
            "Session start: KoLib ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), " +
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}"
        )
    }

    /**
     * The screen as KoLib sees it: its size, which way round it is, the text and display sizes set in Android, the
     * language, and the layout KoLib uses for it. For when something looks wrong on someone's device.
     */
    fun screen(context: Context, why: String) {
        val c = context.resources.configuration
        val m = context.resources.displayMetrics
        val sideways = c.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        // Android's display size: how far the screen's density is from the one it came with.
        val stable = if (Build.VERSION.SDK_INT >= 24) android.util.DisplayMetrics.DENSITY_DEVICE_STABLE else m.densityDpi
        val layout = buildList {
            add(if (c.screenWidthDp < dev.kolib.app.ui.components.PHONE_WIDTH_DP) "phone" else "tablet")
            if (c.screenHeightDp < dev.kolib.app.ui.components.SHORT_SCREEN_DP) add("short")
        }.joinToString(", ")
        i(
            "Screen",
            "$why: ${c.screenWidthDp}×${c.screenHeightDp} dp, ${if (sideways) "landscape" else "portrait"}, " +
                "smallest width ${c.smallestScreenWidthDp} dp, font size ${"%.2f".format(Locale.US, c.fontScale)}×, " +
                "display size ${"%.2f".format(Locale.US, m.densityDpi.toFloat() / stable)}× (${m.densityDpi} dpi), " +
                "language ${c.locales[0].toLanguageTag()}, layout: $layout"
        )
    }

    fun d(tag: String, message: String) = log(Level.DEBUG, tag, message, null)
    fun i(tag: String, message: String) = log(Level.INFO, tag, message, null)
    fun w(tag: String, message: String, t: Throwable? = null) = log(Level.WARN, tag, message, t)
    fun e(tag: String, message: String, t: Throwable? = null) = log(Level.ERROR, tag, message, t)

    fun log(level: Level, tag: String, message: String, t: Throwable?) {
        val text = if (t != null) "$message\n${stackTrace(t)}" else message
        // Timed as it's logged (in the order it's written), and cleaned with the names known now.
        addMade { Line(System.currentTimeMillis(), level, tag, text, LogPrivacy.current()) }
    }

    private fun add(item: Pending) = addMade { item }

    private inline fun addMade(make: () -> Pending) {
        synchronized(pending) {
            pending.addLast(make())
            if (!writerAsked) {
                writerAsked = true
                try {
                    writer.execute { writePending() }
                } catch (_: Exception) {
                    // Never refused; if it were, the next look at the log writes it.
                    writerAsked = false
                }
            }
        }
    }

    /** Cleans and writes everything pending, in order, on this thread; it waits for a write under way elsewhere. */
    private fun writePending() {
        synchronized(writing) {
            try {
                while (true) {
                    val batch = synchronized(pending) {
                        if (pending.isEmpty()) {
                            writerAsked = false
                            return
                        }
                        ArrayList(pending).also { pending.clear() }
                    }
                    for (item in batch) {
                        try {
                            write(item)
                        } catch (_: Exception) {
                            // Logging must never crash the app.
                        }
                    }
                }
            } catch (e: Throwable) {
                // Out of memory, say: what's logged next is still written.
                synchronized(pending) { writerAsked = false }
                throw e
            }
        }
    }

    private fun write(item: Pending) {
        when (item) {
            is Open -> {
                val dir = File(item.context.filesDir, "logs").apply { mkdirs() }
                val file = File(dir, "app.log")
                val old = File(dir, "app.log.1")
                if (file.length() > MAX_FILE_BYTES) {
                    old.delete()
                    file.renameTo(old)
                }
                synchronized(lock) {
                    logFile = file
                    previousLogFile = old
                }
            }
            is Line -> {
                // The names of people's books are kept out of it (see LogPrivacy), so it can be shared.
                val full = LogPrivacy.clean(item.message, item.names)
                when (item.level) {
                    Level.DEBUG -> Log.d("KoLib/${item.tag}", full)
                    Level.INFO -> Log.i("KoLib/${item.tag}", full)
                    Level.WARN -> Log.w("KoLib/${item.tag}", full)
                    Level.ERROR -> Log.e("KoLib/${item.tag}", full)
                }
                synchronized(lock) {
                    val entry = Entry(nextId++, item.time, item.level, item.tag, full)
                    entries.addLast(entry)
                    while (entries.size > MAX_ENTRIES) entries.removeFirst()
                    try {
                        logFile?.appendText(entry.format() + "\n")
                    } catch (_: Exception) {
                        // Logging must never crash the app.
                    }
                    _changes.value = entry.id + 1
                }
            }
        }
    }

    /** Everything logged so far is written (here, if the writer hasn't got to it yet). */
    fun flush() = writePending()

    /** Called from the uncaught-exception handler, so it must work without anything else. */
    fun crash(thread: Thread, t: Throwable) {
        log(Level.ERROR, "Crash", "Uncaught exception on thread '${thread.name}'", t)
        // Written before the app goes.
        flush()
    }

    fun snapshot(): List<Entry> {
        flush()
        return synchronized(lock) { entries.toList() }
    }

    fun clear() {
        // What was logged before is cleared with the rest.
        synchronized(writing) {
            flush()
            synchronized(lock) {
                entries.clear()
                try {
                    logFile?.writeText("")
                    previousLogFile?.delete()
                } catch (_: Exception) {
                }
                _changes.value = _changes.value + 1
            }
        }
    }

    /** Writes a shareable copy of the log (previous and current sessions) and returns it. */
    fun exportFile(context: Context): File {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val out = File(dir, "kolib-log.txt")
        val header = buildString {
            appendLine("KoLib ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Exported ${stamp(System.currentTimeMillis())}")
            appendLine("────────────────────────────────────────")
        }
        flush()
        synchronized(lock) {
            out.writeText(header)
            previousLogFile?.takeIf { it.exists() }?.let { out.appendText(it.readText()) }
            logFile?.takeIf { it.exists() }?.let { out.appendText(it.readText()) }
        }
        return out
    }

    private fun stackTrace(t: Throwable): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return sw.toString().trimEnd()
    }
}
