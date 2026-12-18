package dev.kolib.app

import dev.kolib.app.library.TitleFormat
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Every regex the app uses, compiled the way Android compiles it. Android's regex engine is ICU's, not the JVM's
 * these tests run on, and it refuses some patterns the JVM takes (a lone "}"), so a pattern can pass every other test
 * and still stop the app on a phone. tools/regex/check.py compiles them with ICU; this runs it on the patterns
 * written in the app, then on those the app builds as it runs (a title format read back). Where the machine has no
 * Python or no ICU, it's skipped (CI has both).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RegexOnAndroidTest {

    private val script = listOf("../tools/regex/check.py", "tools/regex/check.py").map { File(it) }.firstOrNull { it.isFile }

    /** The check's exit code and what it printed, given [input]; null where it can't run here. */
    private fun check(vararg args: String, input: String? = null): Pair<Int, String>? {
        val path = script ?: return null
        val process = runCatching { ProcessBuilder(listOf("python3", path.path) + args).redirectErrorStream(true).start() }.getOrNull() ?: return null
        process.outputStream.use { out -> input?.let { out.write(it.toByteArray()) } }
        val text = process.inputStream.bufferedReader().readText()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroy()
            return null
        }
        if (text.contains("ICU (libicui18n) not found")) return null
        return process.exitValue() to text
    }

    @Test
    fun everyPatternWrittenInTheAppCompilesOnAndroid() {
        val result = check()
        assumeTrue("Python 3 or ICU isn't on this machine", result != null)
        val (code, text) = result!!
        assertEquals(text, 0, code)
    }

    @Test
    fun titleFormatsReadBackOnAndroid() {
        val typed = listOf(
            "01 Title", "001 Title", "Title Book 1", "Title Book 01", "Series 01 - Title", "{nn} Title", "Title ({number})",
            "Series - Title", "Title [Series {nn}]", "Title {Series #3}", "Title (Book {###})", "Title \\E 1 \\Q", "Title } 2 {",
            "Title * + ? 4 ^ $ |", "Title: Series, Book {number}.", "Title « Series 2 »", "タイトル 1 Title", "Title (01) ()",
        )
        val lines = typed.mapNotNull { t -> TitleFormat.read(t)?.let { t to it } }.joinToString("\n") { (t, f) ->
            JSONObject().put("at", "TitleFormat.read(\"$t\")").put("pattern", f.readBack.pattern).put("flags", 2).toString()
        }
        assertEquals(typed.size, lines.lines().size)
        val result = check("--stdin", input = lines)
        assumeTrue("Python 3 or ICU isn't on this machine", result != null)
        val (code, text) = result!!
        assertEquals(text, 0, code)
    }
}
