package dev.kolib.app.ai

import dev.kolib.app.covers.Fetcher
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The AI filling in a book's details: what it's asked, what it gives, and what's kept of it once it's checked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DetailsAiTest {

    private val google = """{"items":[
        {"volumeInfo":{"title":"The Fall","subtitle":"A Novel","authors":["Ann Leckie"],"publisher":"Orbit","publishedDate":"2016-10-04",
         "language":"en","categories":["Fiction / Science Fiction"],"seriesInfo":{"bookDisplayNumber":"3"},
         "industryIdentifiers":[{"type":"ISBN_10","identifier":"0316246654"},{"type":"ISBN_13","identifier":"9780316246651"}]}},
        {"volumeInfo":{"title":"Cooking for One","authors":["Someone Else"]}}]}"""

    private val openLibrary = """{"docs":[{"title":"The Fall","author_name":["Ann Leckie"],"publisher":["Orbit Books"],"first_publish_year":2015,
        "language":["eng"],"isbn":["9780316246651","123"],"subject":["Science fiction","Fiction, science fiction, general","PZ7.L4"]}]}"""

    private val fetcher = Fetcher { url, _ ->
        when {
            url.contains("googleapis.com") -> google.toByteArray()
            url.contains("openlibrary.org") -> openLibrary.toByteArray()
            else -> null
        }
    }

    private val known = DetailsAi.Known(
        title = "dust_03_the_fall",
        authors = listOf("Ann Leckie"),
        fileName = "Dust 03 - The Fall.epub",
        opening = "THE FALL\nAnn Leckie\nCopyright © 2016\nPublished by Orbit\nISBN: 978-0-316-24665-1\nISBN 978-0-316-00000-1\n",
        libraryTags = listOf("Science Fiction", "Space Opera"),
    )

    @Test
    fun bookSitesAreReadAndOnlyTheBookItselfIsKept() {
        val records = BookLookup.parseGoogleBooks(JSONObject(google)) + BookLookup.parseOpenLibrary(JSONObject(openLibrary))
        assertEquals(3, records.size)
        val g = records[0]
        assertEquals("9780316246651", g.isbn)
        assertEquals("3", g.seriesNumber)
        assertEquals("en", records[2].language)
        assertEquals(listOf("Science fiction", "Fiction, science fiction, general"), records[2].subjects)
        // Cooking for One isn't the book; the two records of it are.
        val found = BookLookup(fetcher).find("The Fall", listOf("Ann Leckie"), null)
        assertTrue(found.isNotEmpty() && found.all { it.title == "The Fall" })
        assertTrue(BookLookup.describe(found).contains("Number in its series: 3"))
        // A site that can't be reached is no record, not an error.
        assertTrue(BookLookup { _, _ -> null }.find("The Fall", emptyList(), "9780316246651").isEmpty())
    }

    @Test
    fun isbnsAreFoundInTheBookAndOnlyThoseThatAddUp() {
        assertEquals(listOf("9780316246651"), DetailsAi.isbnsIn(known.opening!!))
        assertEquals(listOf("0316246654"), DetailsAi.isbnsIn("ISBN-10: 0-316-24665-4"))
        assertTrue(DetailsAi.isbnsIn("Call 978 0316 2466 51 today").isEmpty())
    }

    @Test
    fun eachDetailIsCheckedBeforeItsKept() {
        val facts = DetailsAi.Facts(BookLookup.parseGoogleBooks(JSONObject(google)))
        val answer = """
            Here are the details:
            **Title:** The Fall
            Authors: Ann Leckie and Jo Bloggs
            Series: Dust | 3
            Tags: science fiction, space opera, Unknown
            Publisher: unknown
            Published: October 4, 2016
            Language: English
            ISBN: 978-0-00-000000-2
        """.trimIndent()
        val got = DetailsAi.parse(answer, DetailField.entries, known, facts)
        assertEquals("The Fall", got[DetailField.TITLE]?.text)
        assertEquals(listOf("Ann Leckie", "Jo Bloggs"), got[DetailField.AUTHORS]?.list)
        assertEquals("Dust", got[DetailField.SERIES]?.text)
        assertEquals(3.0, got[DetailField.SERIES]?.number)
        // The library's own spelling of a tag is used.
        assertEquals(listOf("Science Fiction", "Space Opera"), got[DetailField.TAGS]?.list)
        assertNull(got[DetailField.PUBLISHER])
        assertEquals("2016", got[DetailField.PUBLISHED]?.text)
        assertEquals("en", got[DetailField.LANGUAGE]?.text)
        // An ISBN it wasn't given isn't kept, even if it's made up well.
        assertNull(got[DetailField.ISBN])
        assertEquals("9780316246651", DetailsAi.parse("ISBN: 9780316246651", DetailField.entries, known, facts)[DetailField.ISBN]?.text)
        // Only what was asked for.
        assertEquals(setOf(DetailField.TITLE), DetailsAi.parse(answer, listOf(DetailField.TITLE), known, facts).keys)
        // Not in a series, and other ways of writing a series.
        assertEquals("", DetailsAi.parse("Series: none", DetailField.entries, known, facts)[DetailField.SERIES]?.text)
        assertEquals(2.5, DetailsAi.parse("Series: Dust, Book 2.5", DetailField.entries, known, facts)[DetailField.SERIES]?.number)
        assertEquals("Dust", DetailsAi.parse("Series: Dust #3", DetailField.entries, known, facts)[DetailField.SERIES]?.text)
        // Dates and languages, however they're written.
        assertEquals("2005-07-16", DetailsAi.date("2005-07-16"))
        assertEquals("2005-07", DetailsAi.date("2005-7"))
        assertNull(DetailsAi.date("2005-02-30x"))
        assertNull(DetailsAi.date("soon"))
        assertEquals("fr", DetailsAi.language("French"))
        assertEquals("pt-BR", DetailsAi.language("pt_br"))
        assertEquals("de", DetailsAi.language("de"))
        assertNull(DetailsAi.language("Klingonese"))
    }

    @Test
    fun whatTheAiLeavesOutComesFromTheBookOrTheSites() {
        val facts = DetailsAi.Facts(BookLookup.parseGoogleBooks(JSONObject(google)) + BookLookup.parseOpenLibrary(JSONObject(openLibrary)))
        val engine = FakeEngine { "Title: The Fall\nTags: Space Opera" }
        val (end, got) = DetailsAi.ask(engine, known, facts, DetailField.entries, "English", 0.3f) {}
        assertEquals(AiEnd.DONE, end)
        assertEquals("The Fall", got[DetailField.TITLE]?.text)
        assertNull(got[DetailField.TITLE]?.from)
        // The ISBN on the copyright page; the earliest date the sites give; the publisher of the closest record.
        assertEquals("9780316246651", got[DetailField.ISBN]?.text)
        assertEquals(DetailsAi.FROM_BOOK, got[DetailField.ISBN]?.from)
        assertEquals("2015", got[DetailField.PUBLISHED]?.text)
        assertEquals("Orbit", got[DetailField.PUBLISHER]?.text)
        assertEquals("Google Books", got[DetailField.PUBLISHER]?.from)
        assertEquals("en", got[DetailField.LANGUAGE]?.text)
        // What it was given: the book's own words, the sites' records, and the fields asked for, each once.
        val asked = engine.asked.single().last().content
        assertTrue(asked.contains("Dust 03 - The Fall.epub") && asked.contains("Published by Orbit") && asked.contains("From Google Books:"))
        assertTrue(asked.contains("Use the library's own tags where they fit: Science Fiction, Space Opera"))
        val one = DetailsAi.prompt(known, facts, listOf(DetailField.SERIES), "English").last().content
        assertTrue(one.contains("Series: the name of the series") && !one.contains("Tags:") && !one.contains("Publisher: the publisher"))
    }

    @Test
    fun numbersInASeriesAndFormatsInWords() {
        val asked = DetailsAi.numbersPrompt("Dust", "Ann Leckie", listOf("The Fall" to "2016", "The Rise" to null), null).last().content
        assertTrue(asked.contains("1. The Fall (published 2016)") && asked.contains("2. The Rise\n"))
        assertEquals(mapOf(0 to 3.0, 1 to 1.5), DetailsAi.parseNumbers("1. The Fall = 3\n2 = 1,5\n3 = 9\nnot a line", 2))
        assertEquals("01 - The Fall", DetailsAi.parseFormat("`01 - Title`")!!.apply("The Fall", null, 1.0))
        assertEquals("The Fall (Dust Book 003)", DetailsAi.parseFormat("Example: Title (Series Book 001)")!!.apply("The Fall", "Dust", 3.0))
        assertNull(DetailsAi.parseFormat("I can't do that."))
        assertTrue(DetailsAi.formatPrompt("two digits then the title").last().content.contains("“two digits then the title”"))
        assertFalse(DetailsAi.formatPrompt("x").last().content.contains("{"))
    }

    @Test
    fun lookupsGoByTheBookNotByWhatStandsInForMissingDetails() {
        val urls = ArrayList<String>()
        val logged = Fetcher { url, _ -> urls += url; fetcher.get(url, 0) }
        // "Unknown" is no author: not searched for, and no reason to turn the book's records away.
        val found = BookLookup(logged).find("The Fall", listOf("Unknown"), null)
        assertTrue(found.isNotEmpty())
        assertTrue(urls.none { it.contains("Unknown", ignoreCase = true) })
        assertEquals(listOf("Ann Leckie"), BookLookup.realAuthors(listOf("Unknown", " ", "Ann Leckie", "unknown author")))
        // Found by its ISBN: kept whatever the library calls it, and Open Library's record has the ISBN asked for.
        val byIsbn = BookLookup(fetcher).find("Dust Book 3", emptyList(), "0316246654")
        assertTrue(byIsbn.isNotEmpty() && byIsbn.filter { it.site == "Open Library" }.all { it.isbn == "0316246654" })
        // Open Library lists every edition's details together: only one there is is this edition's.
        val many = BookLookup.parseOpenLibrary(JSONObject("""{"docs":[{"title":"Dune","publisher":["Ace","Chilton"],"language":["eng","fre"],
            "isbn":["9780441013593","9780340960196"]}]}""")).single()
        assertNull(many.publisher)
        assertNull(many.language)
        assertNull(many.isbn)
        val one = BookLookup.parseOpenLibrary(JSONObject("""{"docs":[{"title":"Dune","language":["fre"],"isbn":["0316246654","9780316246651"]}]}""")).single()
        assertEquals("fr", one.language)
        assertEquals("9780316246651", one.isbn)
        assertEquals("de", BookLookup.languageCode("ger"))
        assertEquals("en", BookLookup.languageCode("eng"))
    }

    @Test
    fun aBookWhoseTitleOnlyStartsTheSameIsntTakenForThisOne() {
        val sites = """{"items":[
            {"volumeInfo":{"title":"Dune","authors":["Frank Herbert"],"publisher":"Chilton","publishedDate":"1965","language":"en"}},
            {"volumeInfo":{"title":"Dune Messiah","authors":["Frank Herbert"],"publisher":"Putnam","publishedDate":"1969","language":"en"}}]}"""
        val records = BookLookup.matching(BookLookup.parseGoogleBooks(JSONObject(sites)), "Dune Messiah", listOf("Frank Herbert"))
        assertEquals(listOf(false, true), records.map { it.near })
        val got = DetailsAi.fallback(DetailsAi.Known("Dune Messiah"), DetailsAi.Facts(records), DetailField.entries)
        assertEquals("1969", got[DetailField.PUBLISHED]?.text)
        assertEquals("Putnam", got[DetailField.PUBLISHER]?.text)
        assertTrue(BookLookup.describe(records).contains("title only starts the same"))
    }

    @Test
    fun answersAreReadHoweverTheyreWrittenAndInAnyScript() {
        val facts = DetailsAi.Facts()
        val numbered = DetailsAi.parse("1. Title: The Fall\n2) **Language:** en (English)\n3. Series: none | 0", DetailField.entries, known, facts)
        assertEquals("The Fall", numbered[DetailField.TITLE]?.text)
        assertEquals("en", numbered[DetailField.LANGUAGE]?.text)
        assertEquals("", numbered[DetailField.SERIES]?.text)
        assertNull(DetailsAi.parse("Series: N/A | -", DetailField.entries, known, facts)[DetailField.SERIES])
        assertEquals("", DetailsAi.parse("Series: None | none", DetailField.entries, known, facts)[DetailField.SERIES]?.text)
        // Chinese and Japanese commas between tags and authors.
        assertEquals(listOf("Science Fiction", "Space"), DetailsAi.parse("Tags: science fiction，space、", DetailField.entries, known, facts)[DetailField.TAGS]?.list)
        assertEquals(listOf("刘慈欣", "Ken Liu"), DetailsAi.parse("Authors: 刘慈欣、Ken Liu", DetailField.entries, known, facts)[DetailField.AUTHORS]?.list)
        // ISBNs written every way books write them, next to any script.
        assertEquals(listOf("9780316246651"), DetailsAi.isbnsIn("书号ISBN 978-0-316-24665-1，定价"))
        assertEquals(listOf("9780316246651"), DetailsAi.isbnsIn("eISBN: 9780316246651"))
        assertEquals(listOf("9780316246651"), DetailsAi.isbnsIn("ISBN (ebook): 978-0-316-24665-1"))
        assertEquals(listOf("9780316246651"), DetailsAi.isbnsIn("E-ISBN 978 0 316 24665 1"))
        assertTrue(DetailsAi.isbnsIn("ISBN 9780316246651234").isEmpty())
        // Years and dates beside any script; numbers only in plain digits.
        assertEquals("2016", DetailsAi.date("2016年10月"))
        assertEquals("2016", DetailsAi.date("©2016"))
        assertNull(DetailsAi.date("١٩٨٤"))
        assertEquals(mapOf(0 to 3.0, 1 to 2.0), DetailsAi.parseNumbers("- 1 = 3\n2) The Rise -> book 2\n٣ = ٤", 3))
    }

    @Test
    fun aFormatIsFoundInAnAnswerWithWordsRoundIt() {
        assertEquals("03 The Fall", DetailsAi.parseFormat("Sure! Here's an example of the format: `01 Title`")!!.apply("The Fall", null, 3.0))
        assertEquals("The Fall Book 3", DetailsAi.parseFormat("Here is how the title would look:\n\"Title Book 1\"")!!.apply("The Fall", null, 3.0))
        assertEquals("The Fall Book 3", DetailsAi.parseFormat("EXAMPLE: Title Book 1")!!.apply("The Fall", null, 3.0))
        // A sentence about titles isn't a format.
        assertNull(DetailsAi.parseFormat("This puts the number of each book in the series before its title, like you asked."))
    }
}
