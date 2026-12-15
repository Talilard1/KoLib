package dev.kolib.app.ui.library

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.epub.BookMetadata
import dev.kolib.app.library.BookSource
import dev.kolib.app.library.Library
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.library.LibraryCovers
import dev.kolib.app.reader.ReadHere
import dev.kolib.app.ui.theme.AppSurface
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/** The Continue reading row: a book that comes to the front shows there, without scrolling back to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-port-420dpi")
class ContinueReadingRowTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val covers = LibraryCovers(Library(context, File(context.filesDir, "continue-row-" + UUID.randomUUID()), null))

    private fun book(title: String) = LibraryBook(
        id = title, meta = BookMetadata(title = title, authors = listOf("Will Durant")),
        collections = emptyList(), fileSize = 1000, hasCover = false, coverVersion = 1, addedAt = 0, modifiedAt = 0,
        source = BookSource.FILE, originalName = "$title.epub", koboPath = null, sourceFormat = "EPUB",
    )

    @Test
    fun aBookThatComesToTheFrontIsShownThere() {
        val all = (1..12).map { book("Volume $it") }
        var books by mutableStateOf(all)
        compose.setContent {
            AppSurface { ContinueReadingRow(books, covers, here = { ReadHere(0.5f, 1) }, onTap = {}, onHold = {}) }
        }
        compose.onNodeWithText("Volume 1").assertIsDisplayed()
        // Scrolled along the row, as to a book further on, then that one is read: it comes to the front.
        compose.onNodeWithTag("continue-row").performScrollToIndex(10)
        compose.waitForIdle()
        compose.onNodeWithText("Volume 11").assertIsDisplayed()
        books = listOf(all[10]) + (all - all[10])
        compose.waitForIdle()
        compose.onNodeWithText("Volume 11").assertIsDisplayed()
        compose.onNodeWithText("Volume 1").assertIsDisplayed()
        // A new book (just opened) at the front shows too.
        compose.onNodeWithTag("continue-row").performScrollToIndex(11)
        books = listOf(book("Our Oriental Heritage")) + books
        compose.waitForIdle()
        compose.onNodeWithText("Our Oriental Heritage").assertIsDisplayed()
    }
}
