package dev.kolib.app.ui.edit

import android.content.Context
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Temporary: why the phone layout never settles once a window opens over it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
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

    private fun open(typed: Boolean) {
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                EditManyScreen(books, app.libraryCovers, EditSuggestions(series = listOf("Dust")), onSave = { true }, onClose = {})
            }
        }
        compose.onNodeWithTag("many-numbers-from_titles").performScrollTo().performClick()
        if (typed) compose.onNodeWithTag("many-format").performScrollTo().performTextReplacement("01 Title")
        compose.waitForIdle()
    }

    private fun toPreview() {
        compose.onNodeWithTag("many-tab-preview").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("many-row-a")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun number(scroll: Boolean) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("many-number-c")).fetchSemanticsNodes().isNotEmpty() }
        if (scroll) compose.onNodeWithTag("many-number-c").performScrollTo()
        compose.onNodeWithTag("many-number-c").performClick()
        compose.onNodeWithTag("many-number-field").performTextReplacement("2")
        println("DIAG number typed")
    }

    private fun discard() {
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard your changes?").assertExists()
        println("DIAG discard shows")
    }

    @Test @Config(qualifiers = "w900dp-h411dp-land-xxhdpi")
    fun a_wideAtPhoneDensity() { open(true); number(scroll = true) }

    @Test @Config(qualifiers = "w411dp-h891dp-port-mdpi")
    fun b_phoneAtTabletDensity() { open(true); toPreview(); number(scroll = false) }

    @Test @Config(qualifiers = "w411dp-h891dp-port-xxhdpi")
    fun c_phoneDiscardOnPreview() { open(true); toPreview(); discard() }

    @Test @Config(qualifiers = "w411dp-h891dp-port-xxhdpi")
    fun d_phoneDiscardOnChanges() { open(true); discard() }

    @Test @Config(qualifiers = "w700dp-h900dp-port-xxhdpi")
    fun e_middleWidth() { open(true); toPreview(); number(scroll = false) }
}
