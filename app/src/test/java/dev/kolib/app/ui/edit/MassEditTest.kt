package dev.kolib.app.ui.edit

import dev.kolib.app.ai.DetailField
import dev.kolib.app.ai.DetailsAi
import dev.kolib.app.epub.BookMetadata
import dev.kolib.app.library.BookSource
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.library.TitleFormat
import dev.kolib.app.ui.edit.MassEdit.Numbering
import dev.kolib.app.ui.edit.MassEdit.Plan
import dev.kolib.app.ui.edit.MassEdit.Way
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MassEditTest {

    private fun book(id: String, title: String, series: String? = null, index: Double? = null, published: String? = null, tags: List<String> = emptyList(), collections: List<String> = emptyList()) =
        LibraryBook(
            id, BookMetadata(title = title, authors = listOf("Ann Leckie"), series = series, seriesIndex = index, published = published, tags = tags),
            collections, 1000, false, 0, 0, 0, BookSource.FILE, "$title.epub", null,
        )

    private val books = listOf(
        book("a", "The Fall (Dust #3)", "Dust", 3.0, "2019", listOf("Sci-fi")),
        book("b", "Dust Book 1: The Gate", "Dust", null, "2016"),
        book("c", "The Middle", null, null, null, listOf("sci-fi", "Space"), listOf("To read")),
    )

    @Test
    fun numbersComeFromWhereTheyAreAskedFor() {
        val plan = Plan(series = Way.SET, seriesName = "Dust")
        assertEquals(mapOf("a" to 3.0, "b" to null, "c" to null), MassEdit.numbers(books, plan))
        assertEquals(mapOf("a" to 3.0, "b" to 1.0, "c" to null), MassEdit.numbers(books, plan.copy(numbering = Numbering.FROM_TITLES)))
        assertEquals(mapOf("a" to 1.0, "b" to 2.0, "c" to 3.0), MassEdit.numbers(books, plan.copy(numbering = Numbering.IN_ORDER)))
        assertEquals(mapOf("a" to 5.0, "b" to 6.0, "c" to 7.0), MassEdit.numbers(books, plan.copy(numbering = Numbering.IN_ORDER, firstNumber = 5)))
        // By date: the first published first; with no date, last.
        assertEquals(mapOf("b" to 1.0, "a" to 2.0, "c" to 3.0), MassEdit.numbers(books, plan.copy(numbering = Numbering.BY_DATE)))
        // The AI's, where it gave one; a number typed counts over all of them.
        assertEquals(
            mapOf("a" to 3.0, "b" to 1.0, "c" to 2.5),
            MassEdit.numbers(books, plan.copy(numbering = Numbering.AI), asked = mapOf("b" to 1.0, "c" to 2.0), typed = mapOf("c" to 2.5)),
        )
    }

    @Test
    fun titlesTakeTheFormatAndLoseTheirOldNumbers() {
        val plan = Plan(series = Way.SET, seriesName = "Dust", numbering = Numbering.FROM_TITLES, format = TitleFormat.read("01 Title"))
        val numbers = MassEdit.numbers(books, plan)
        val out = books.map { MassEdit.apply(it, plan, numbers[it.id]) }
        assertEquals(listOf("03 The Fall", "01 The Gate", "The Middle"), out.map { it.meta.title })
        assertEquals(listOf(3.0, 1.0, null), out.map { it.meta.seriesIndex })
        assertEquals(listOf("Dust", "Dust", "Dust"), out.map { it.meta.series })
        assertTrue(out.all { it.changed })
        assertEquals(listOf(true, true, false), out.map { it.titleChanged })
        // Made again from titles already in the format, it comes out the same.
        val again = out.map { it.book.copy(meta = it.meta) }
        val againNumbers = MassEdit.numbers(again, plan)
        assertEquals(out.map { it.meta.title }, again.map { MassEdit.apply(it, plan, againNumbers[it.id]).meta.title })
        // Other formats; a number in a title only taken out.
        val bookOne = Plan(series = Way.SET, seriesName = "Dust", format = TitleFormat.read("Title Book 01"))
        assertEquals("The Fall Book 03", MassEdit.apply(books[0], bookOne, 3.0).meta.title)
        assertEquals("The Fall", MassEdit.apply(books[0], Plan(stripNumbers = true), 3.0).meta.title)
        assertEquals("Dust 003 - The Fall", MassEdit.apply(books[0], Plan(format = TitleFormat.read("Series 001 - Title")), 3.0).meta.title)
        // Left alone, nothing changes.
        assertFalse(MassEdit.apply(books[0], Plan(), 3.0).changed)
    }

    @Test
    fun listsAreSetAddedToAndTakenFrom() {
        assertEquals(listOf("Sci-fi", "Space"), MassEdit.change(listOf("Sci-fi"), Way.ADD, listOf("sci-fi", " Space ")))
        assertEquals(listOf("Space"), MassEdit.change(listOf("sci-fi", "Space"), Way.REMOVE, listOf("SCI-FI")))
        assertEquals(listOf("Horror"), MassEdit.change(listOf("Sci-fi"), Way.SET, listOf("Horror", "horror")))
        assertEquals(emptyList<String>(), MassEdit.change(listOf("Sci-fi"), Way.CLEAR, emptyList()))
        val plan = Plan(tags = Way.ADD, tagNames = listOf("Space opera"), collections = Way.REMOVE, collectionNames = listOf("to read"), authors = Way.SET, authorNames = listOf("A. Leckie"))
        val c = MassEdit.apply(books[2], plan, null)
        assertEquals(listOf("sci-fi", "Space", "Space opera"), c.meta.tags)
        assertEquals(listOf("Space opera"), c.tagsAdded)
        assertEquals(emptyList<String>(), c.collections)
        assertEquals(listOf("A. Leckie"), c.meta.authors)
        assertTrue(c.collectionsChanged && c.authorsChanged)
        // Not in a series: no number either.
        val out = MassEdit.apply(books[0], Plan(series = Way.CLEAR), 3.0)
        assertNull(out.meta.series)
        assertNull(out.meta.seriesIndex)
    }

    @Test
    fun whatTheAiFoundFillsOnlyWhatsEmpty() {
        val found = mapOf(
            DetailField.PUBLISHER to DetailsAi.Suggestion(DetailField.PUBLISHER, "Orbit"),
            DetailField.PUBLISHED to DetailsAi.Suggestion(DetailField.PUBLISHED, "2001"),
            DetailField.TAGS to DetailsAi.Suggestion(DetailField.TAGS, list = listOf("Space opera")),
            DetailField.SERIES to DetailsAi.Suggestion(DetailField.SERIES, "Dust", number = 2.0),
        )
        val a = MassEdit.apply(books[0], Plan(), MassEdit.numbers(books, Plan())["a"], found)
        assertEquals("Orbit", a.meta.publisher)
        assertEquals("2019", a.meta.published)
        assertEquals(listOf("Sci-fi", "Space opera"), a.meta.tags)
        assertEquals(3.0, a.meta.seriesIndex)
        // A book in no series takes the one the AI found, and its number.
        val c = MassEdit.apply(books[2], Plan(), MassEdit.numbers(books, Plan(), found = mapOf("c" to found))["c"], found)
        assertEquals("Dust", c.meta.series)
        assertEquals(2.0, c.meta.seriesIndex)
        assertEquals("2001", c.meta.published)
        assertEquals(mapOf("Dust" to listOf(books[0], books[1])), MassEdit.bySeries(books, Plan()))
        assertEquals("Dust", MassEdit.commonSeries(books))
    }

    @Test
    fun setWithNothingTypedYetLeavesEachDetailAsItIs() {
        val b = book("d", "The Fall", "Dust", 3.0).let { it.copy(meta = it.meta.copy(publisher = "Orbit", language = "en")) }
        val plan = Plan(authors = Way.SET, series = Way.SET, tags = Way.SET, publisher = Way.SET, language = Way.SET, collections = Way.SET)
        val out = MassEdit.apply(b, plan, MassEdit.numbers(listOf(b), plan)["d"])
        assertFalse(out.changed)
        assertEquals(listOf("Ann Leckie"), out.meta.authors)
        assertEquals("Dust", out.meta.series)
        assertEquals("Orbit", out.meta.publisher)
        assertEquals("en", out.meta.language)
        // Remove is how they're emptied, and what the AI found doesn't fill them back in.
        val found = mapOf(
            DetailField.AUTHORS to DetailsAi.Suggestion(DetailField.AUTHORS, list = listOf("Someone")),
            DetailField.PUBLISHER to DetailsAi.Suggestion(DetailField.PUBLISHER, "Other"),
            DetailField.LANGUAGE to DetailsAi.Suggestion(DetailField.LANGUAGE, "fr"),
            DetailField.TAGS to DetailsAi.Suggestion(DetailField.TAGS, list = listOf("Horror")),
        )
        val cleared = MassEdit.apply(b, Plan(authors = Way.CLEAR, publisher = Way.CLEAR, language = Way.CLEAR, tags = Way.CLEAR), 3.0, found)
        assertEquals(emptyList<String>(), cleared.meta.authors)
        assertNull(cleared.meta.publisher)
        assertNull(cleared.meta.language)
        assertEquals(emptyList<String>(), cleared.meta.tags)
        // Set to a list takes only the AI's tags it's told to.
        assertEquals(listOf("Space"), MassEdit.apply(b, Plan(tags = Way.SET, tagNames = listOf("Space")), 3.0, found).meta.tags)
    }

    @Test
    fun oneTwoThreeCountsEachSeriesOnItsOwn() {
        val mixed = listOf(
            book("a", "One", "Dust"), book("b", "Two", "Ice"), book("c", "Three", "Dust"), book("d", "Four", null, 7.0), book("e", "Five", "ice"),
        )
        assertEquals(
            mapOf("a" to 1.0, "b" to 1.0, "c" to 2.0, "d" to 7.0, "e" to 2.0),
            MassEdit.numbers(mixed, Plan(numbering = Numbering.IN_ORDER)),
        )
    }

    @Test
    fun aNumberInATitleStaysWhereTheFormatPutsNoneBack() {
        // In no series, so no number: "1984" and "(Dust #3)" aren't taken out for nothing.
        val plan = Plan(series = Way.CLEAR, format = TitleFormat.read("01 Title"))
        assertEquals("1984", MassEdit.apply(book("x", "1984"), plan, null).meta.title)
        assertEquals("The Fall (Dust #3)", MassEdit.apply(book("y", "The Fall (Dust #3)"), plan, null).meta.title)
        // Asked to take numbers out, it does.
        assertEquals("The Fall", MassEdit.apply(book("y", "The Fall (Dust #3)"), plan.copy(stripNumbers = true), null).meta.title)
    }
}
