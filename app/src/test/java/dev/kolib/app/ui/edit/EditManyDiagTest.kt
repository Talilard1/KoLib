package dev.kolib.app.ui.edit

import android.content.Context
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureScreenRoboImage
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Temporary: why the phone layout never settles once the number window opens. */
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

    private fun SemanticsNode.label() =
        (config.getOrNull(SemanticsProperties.TestTag) ?: config.getOrNull(SemanticsProperties.Text)?.joinToString() ?: "#$id") +
            "@" + boundsInRoot.left.toInt() + "," + boundsInRoot.top.toInt()

    private fun dump(step: String) {
        val focused = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().map { it.label() }
        val rowA = compose.onAllNodes(hasTestTag("many-row-a"), useUnmergedTree = true).fetchSemanticsNodes().map { it.label() }
        val format = compose.onAllNodes(hasTestTag("many-format"), useUnmergedTree = true).fetchSemanticsNodes().map { it.label() }
        val field = compose.onAllNodes(hasTestTag("many-number-field"), useUnmergedTree = true).fetchSemanticsNodes().size
        println("DIAG $step t=${compose.mainClock.currentTime} focused=$focused rowA=$rowA format=$format field=$field")
    }

    private fun run(name: String, typed: Boolean) {
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                EditManyScreen(books, app.libraryCovers, EditSuggestions(series = listOf("Dust")), onSave = { true }, onClose = {})
            }
        }
        compose.onNodeWithTag("many-numbers-from_titles").performScrollTo().performClick()
        if (typed) compose.onNodeWithTag("many-format").performScrollTo().performTextReplacement("01 Title")
        compose.waitForIdle()
        dump("$name before-tab")
        compose.onNodeWithTag("many-tab-preview").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("many-row-a")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("04 The Last")).fetchSemanticsNodes().isNotEmpty() || !typed }
        dump("$name after-tab")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("many-number-c").performClick()
        for (i in 0 until 40) {
            compose.mainClock.advanceTimeByFrame()
            dump("$name frame$i")
        }
        compose.mainClock.advanceTimeBy(3_000)
        dump("$name +3s")
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/diag_$name.png")
        compose.mainClock.advanceTimeBy(3_000)
        dump("$name +6s")
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("many-number-field").performTextReplacement("2")
        dump("$name typed")
    }

    @Test
    fun typedFormat() = run("typed", typed = true)

    @Test
    fun untouchedFormat() = run("untouched", typed = false)
}
