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

    @Test
    fun theNextBookInEachSeriesBegun() {
        fun inSeries(id: String, series: String, n: Double?) = book(id, "$series $n").let { it.copy(meta = it.meta.copy(series = series, seriesIndex = n)) }
        val shelf = listOf(
            inSeries("a1", "Dune", 1.0), inSeries("a2", "Dune", 2.0), inSeries("a3", "Dune", 3.0),
            // Begun but not finished: nothing's next yet.
            inSeries("b1", "Earthsea", 1.0), inSeries("b2", "Earthsea", 2.0),
            // The first finished, the second being read: it's the one to go on with.
            inSeries("c1", "Foundation", 1.0), inSeries("c2", "foundation ", 2.0), inSeries("c3", "Foundation", 3.0),
            // A gap and no number: the next numbered one after the last finished.
            inSeries("d1", "Discworld", 1.0), inSeries("d4", "Discworld", 4.0), inSeries("dx", "Discworld", null),
        )
        val here = mapOf(
            "a1" to ReadHere(1f, 1, finished = true), "a2" to ReadHere(1f, 2, finished = true),
            "b1" to ReadHere(0.5f, 3),
            "c1" to ReadHere(1f, 4, finished = true), "c2" to ReadHere(0.3f, 5),
            "d1" to ReadHere(1f, 6, finished = true),
        )
        val next = LibrarySorting.filter(shelf, "", LibraryFilter.NEXT_IN_SERIES, null, LibrarySort.TITLE, false, here = { here[it.id] })
            .map { it.id }.sorted()
        assertEquals(listOf("a3", "c2", "d4"), next)
    }
}
