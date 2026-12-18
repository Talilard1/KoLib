package dev.kolib.app.ui.edit

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.KoLibApp
import dev.kolib.app.TestLanguage
import dev.kolib.app.epub.BookMetadata
import dev.kolib.app.library.BookSource
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.ui.theme.AppSurface
import dev.kolib.app.ui.theme.ThemeChoice
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Temporary: what keeps changing once the number window opens over the phone layout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditManyDiagTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app get() = context as KoLibApp

    @get:Rule
    val compose = createComposeRule()

    @Before
    fun setUp() {
        TestLanguage.apply()
        context.getSharedPreferences("mass_edit", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun book(id: String, title: String, index: Double? = null) =
        LibraryBook(
            id, BookMetadata(title = title, authors = listOf("Ann Leckie"), series = "Dust", seriesIndex = index),
            listOf("To read"), 1000, false, 0, 0, 0, BookSource.FILE, "$title.epub", null,
        )

    private val books = listOf(book("a", "The Fall (Dust #3)", 3.0), book("b", "Dust Book 1: The Gate"), book("c", "The Middle"), book("d", "Dust 4 - The Last"))

    private fun windows(): List<View> = runCatching {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        val field = global.getDeclaredField("mViews").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(instance) as List<View>).toList()
    }.getOrElse { println("DIAG no windows: $it"); emptyList() }

    private fun composeViews(v: View, out: MutableList<View>) {
        if (v.javaClass.name.endsWith("AndroidComposeView")) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) composeViews(v.getChildAt(i), out)
    }

    private fun describe(): String = windows().joinToString(" | ") { w ->
        val lp = w.layoutParams
        val cv = mutableListOf<View>().also { composeViews(w, it) }
        "${w.javaClass.simpleName} ${w.width}x${w.height} lp=${lp?.width}x${lp?.height} req=${w.isLayoutRequested} focus=${w.hasWindowFocus()} " +
            cv.joinToString { "cv ${it.width}x${it.height} req=${it.isLayoutRequested}" }
    }

    @Test
    fun whatChanges() {
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                EditManyScreen(books, app.libraryCovers, EditSuggestions(series = listOf("Dust")), onSave = { true }, onClose = {})
            }
        }
        compose.onNodeWithTag("many-numbers-from_titles").performScrollTo().performClick()
        compose.onNodeWithTag("many-format").performScrollTo().performTextReplacement("01 Title")
        compose.waitForIdle()
        compose.onNodeWithTag("many-tab-preview").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("many-row-a")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        println("DIAG before ${describe()}")

        val writes = mutableListOf<String>()
        val traces = LinkedHashMap<String, Int>()
        val write = Snapshot.registerGlobalWriteObserver { state ->
            writes += state.toString().take(140)
            if (traces.size < 12) {
                val trace = Throwable().stackTrace.drop(1)
                    .filter { f -> f.className.startsWith("dev.kolib") || f.className.startsWith("androidx.compose") || f.className.startsWith("android.") }
                    .take(18).joinToString("\n    ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
                traces[trace] = (traces[trace] ?: 0) + 1
            } else traces.keys.firstOrNull()?.let { } 
        }
        val applied = mutableListOf<String>()
        val apply = Snapshot.registerApplyObserver { changed, _ -> changed.forEach { applied += it.toString().take(140) } }

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("many-number-c").performClick()
        for (step in 0 until 25) {
            writes.clear(); applied.clear()
            if (step % 2 == 0) compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idle()
            Snapshot.sendApplyNotifications()
            println("DIAG step$step t=${compose.mainClock.currentTime} ${describe()}")
            println("DIAG   writes(${writes.size}): ${writes.groupingBy { it }.eachCount().entries.take(8).joinToString("; ") { "${it.value}x ${it.key}" }}")
            println("DIAG   applied(${applied.size}): ${applied.groupingBy { it }.eachCount().entries.take(8).joinToString("; ") { "${it.value}x ${it.key}" }}")
        }
        write.dispose(); apply.dispose()
        traces.entries.forEachIndexed { i, (t, n) -> println("DIAG trace$i x$n\n    $t") }
    }
}
