package dev.kolib.app.ui.library

import dev.kolib.app.epub.BookMetadata
import dev.kolib.app.library.BookSource
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.reader.ReadHere
import org.junit.Assert.assertEquals
import org.junit.Test

/** The library's filters for where books are up to, and for books added twice. */
class LibraryFiltersTest {
    private fun book(id: String, title: String, authors: List<String> = emptyList()) = LibraryBook(
        id = id,
        meta = BookMetadata(title = title, authors = authors),
        collections = emptyList(), fileSize = 1000, hasCover = false, coverVersion = 1, addedAt = 0, modifiedAt = 0,
        source = BookSource.FILE, originalName = null, koboPath = null,
    )

    private val books = listOf(
        book("1", "Dune", listOf("Frank Herbert")),
        book("2", "dune.", listOf("Herbert, Frank")),
        book("3", "The Hobbit", listOf("J. R. R. Tolkien")),
        book("4", "Hobbit", listOf("J.R.R. Tolkien")),
        book("5", "Dune", listOf("Someone Else")),
        book("6", "Emma", listOf("Jane Austen")),
    )

    private fun ids(filter: LibraryFilter, here: Map<String, ReadHere> = emptyMap()) =
        LibrarySorting.filter(books, "", filter, null, LibrarySort.TITLE, false, here = { here[it.id] }).map { it.id }.sorted()

    @Test
    fun theSameBookAddedTwiceIsFound() {
        // Spacing, punctuation, a leading "The" and the order of the author's names don't matter; a different author does.
        assertEquals(listOf("1", "2", "3", "4"), ids(LibraryFilter.DUPLICATES))
        assertEquals(Duplicates.keyOf("The Hobbit", listOf("Tolkien")), Duplicates.keyOf("Hobbit", listOf("tolkien")))
    }

    @Test
    fun whereBooksAreUpTo() {
        val here = mapOf("1" to ReadHere(0.4f, 1), "3" to ReadHere(1f, 2, finished = true), "6" to ReadHere(0f, 3))
        assertEquals(listOf("1"), ids(LibraryFilter.READING, here))
        assertEquals(listOf("3"), ids(LibraryFilter.FINISHED, here))
        assertEquals(listOf("2", "4", "5", "6"), ids(LibraryFilter.NOT_STARTED, here))
    }
}
