package dev.kolib.app.ui.edit

import android.content.Context
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val TABLET = "w1280dp-h800dp-land-mdpi"
private const val PHONE = "w411dp-h891dp-port-xxhdpi"

/** Editing several books at once: what's changed for all of them, and each book as it will look. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditManyScreenshotTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app get() = context as KoLibApp

    @get:Rule
    val compose = createComposeRule()

    @Before
    fun setUp() {
        TestLanguage.apply()
        context.getSharedPreferences("mass_edit", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun shoot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/$name.png")
    }

    private fun book(id: String, title: String, index: Double? = null, published: String? = null, tags: List<String> = emptyList()) =
        LibraryBook(
            id, BookMetadata(title = title, authors = listOf("Ann Leckie"), series = "Dust", seriesIndex = index, published = published, tags = tags),
            listOf("To read"), 1000, false, 0, 0, 0, BookSource.FILE, "$title.epub", null,
        )

    private val books = listOf(
        book("a", "The Fall (Dust #3)", 3.0, "2019", listOf("Sci-fi")),
        book("b", "Dust Book 1: The Gate", null, "2016"),
        book("c", "The Middle", null, "2017", listOf("Space")),
        book("d", "Dust 4 - The Last", null, "2021"),
    )

    @Test
    @Config(qualifiers = TABLET)
    fun manyBooksEditedAtOnce() = editing("93_many", phone = false)

    @Test
    @Config(qualifiers = PHONE)
    fun manyBooksEditedAtOnceOnAPhone() = editing("93_many_phone", phone = true)

    private fun shows(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun editing(name: String, phone: Boolean) {
        var saved: List<MassEdit.Result>? = null
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                EditManyScreen(
                    books, app.libraryCovers, EditSuggestions(series = listOf("Dust"), tags = listOf("Sci-fi", "Space")),
                    onSave = { saved = it; true }, onClose = {},
                )
            }
        }
        compose.onNodeWithText("Edit 4 books").assertExists()
        shoot("${name}_start")
        // Numbers from the titles, and titles typed by example: the old numbers go, the new ones go in front.
        compose.onNodeWithTag("many-numbers-from_titles").performScrollTo().performClick()
        compose.onNodeWithTag("many-format").performScrollTo().performTextReplacement("01 Title")
        compose.waitForIdle()
        if (phone) {
            shoot("${name}_changes")
            compose.onNodeWithTag("many-tab-preview").performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("many-row-a")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("many-tab-preview").assertIsSelected()
        }
        // The preview is worked out away from the screen's thread, so it's waited for.
        shows("03 The Fall")
        shows("01 The Gate")
        shows("04 The Last")
        // The one with no number anywhere is asked for: typed in, it takes the format too.
        // On a phone the preview is a page of its own, all of it showing; scrolling to the number would move the pages too.
        if (phone) shoot("${name}_preview") else compose.onNodeWithTag("many-number-c").performScrollTo()
        compose.onNodeWithTag("many-number-c").performClick()
        compose.onNodeWithTag("many-number-field").performTextReplacement("2")
        compose.onNodeWithTag("many-number-use").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("many-number-field")).fetchSemanticsNodes().isEmpty() }
        shows("02 The Middle")
        shoot(name)
        compose.onNodeWithTag("many-save").performClick()
        compose.waitForIdle()
        assertNotNull(saved)
        val out = saved!!
        assertEquals(listOf("03 The Fall", "01 The Gate", "02 The Middle", "04 The Last"), out.map { it.meta.title })
        assertEquals(listOf(3.0, 1.0, 2.0, 4.0), out.map { it.meta.seriesIndex })
        // The format is kept for next time.
        assertEquals("01 Title", context.getSharedPreferences("mass_edit", Context.MODE_PRIVATE).getString("title_format", null))
    }
}
