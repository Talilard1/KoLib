package dev.kolib.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Titles with their number in their series, as a format typed by example has them, and numbers found in titles. */
class TitleFormatTest {
    private fun read(typed: String) = TitleFormat.read(typed)!!

    @Test
    fun formatsAreReadFromExamples() {
        assertEquals("03 The Fall", read("01 Title").apply("The Fall", "Dust", 3.0))
        assertEquals("003 The Fall", read("001 Title").apply("The Fall", "Dust", 3.0))
        assertEquals("The Fall Book 3", read("Title Book 1").apply("The Fall", "Dust", 3.0))
        assertEquals("The Fall Book 03", read("Title Book 01").apply("The Fall", "Dust", 3.0))
        assertEquals("Dust 03 - The Fall", read("Series 01 - Title").apply("The Fall", "Dust", 3.0))
        assertEquals("The Fall (Dust #12)", read("title (series #1)").apply("The Fall", "Dust", 12.0))
        assertEquals("02.5 The Fall", read("{nn} {title}").apply("The Fall", null, 2.5))
        assertEquals("The Fall Book03", read("Title Book01").apply("The Fall", null, 3.0))
        // A book with no number keeps its title; a series that isn't there leaves nothing hanging.
        assertEquals("The Fall", read("Title Book 01").apply("The Fall", "Dust", null))
        assertEquals("03 - The Fall", read("Series 01 - Title").apply("The Fall", null, 3.0))
        // In the app's own language too.
        assertEquals("03 La Chute", TitleFormat.read("01 Titre", titleWords = listOf("Titre"))!!.apply("La Chute", null, 3.0))
        assertEquals("Poussière 3 - La Chute", TitleFormat.read("Série 1 - Titre", listOf("Titre"), listOf("Série"))!!.apply("La Chute", "Poussière", 3.0))
        // Without the title in it, it isn't a format; words that only start like Title aren't it.
        assertNull(TitleFormat.read("Book 01"))
        assertNull(TitleFormat.read("Titles 01"))
        assertNull(TitleFormat.read(""))
        assertEquals("01 Title", read("01 Title").example("Title", "Series"))
        assertEquals("Title Book 001", read("Title Book 001").toString())
    }

    @Test
    fun numbersAreFoundInTitlesAndTakenOut() {
        fun check(title: String, clean: String, n: Double?, series: String? = null) {
            assertEquals(title, n, SeriesNumbers.inTitle(title, series))
            assertEquals(title, clean, SeriesNumbers.strip(title, series))
        }
        check("The Fall (Dust, #3)", "The Fall", 3.0)
        check("The Fall (Dust Book 3)", "The Fall", 3.0)
        check("The Fall [Dust 2.5]", "The Fall [Dust 2.5]", null)
        check("The Fall [Dust #2.5]", "The Fall", 2.5)
        check("The Fall, Book 3", "The Fall", 3.0)
        check("The Fall - Book III", "The Fall", 3.0)
        check("The Fall #3", "The Fall", 3.0)
        check("Book 3: The Fall", "The Fall", 3.0)
        check("Vol. 2 - The Fall", "The Fall", 2.0)
        check("03 - The Fall", "The Fall", 3.0)
        check("3. The Fall", "The Fall", 3.0)
        check("03 The Fall", "The Fall", 3.0)
        check("Dust Book 3: The Fall", "The Fall", 3.0, series = "Dust")
        check("Dust 03 - The Fall", "The Fall", 3.0, series = "Dust")
        // Titles that are numbers of their own, or start with one, stay as they are.
        check("1984", "1984", null)
        check("2001: A Space Odyssey", "2001: A Space Odyssey", null)
        check("11/22/63", "11/22/63", null)
        check("13 Reasons Why", "13 Reasons Why", null)
        check("Catch-22", "Catch-22", null)
        check("Book Lovers", "Book Lovers", null)
        check("No Country for Old Men", "No Country for Old Men", null)
        check("The Book of Dust", "The Book of Dust", null)
    }

    @Test
    fun theChipsAndTypingReadEveryWayAFormatCanBeWritten() {
        // The Edit many books window's chips, and every step of typing one in by hand (which stopped the app on
        // Android in the first 3.8.5 preview: a "}" its regex engine wouldn't take).
        for (chip in listOf("01 Title", "001 Title", "Title Book 1", "Title Book 01", "Series 01 - Title", "{nn} Title", "Title ({number})")) {
            assertEquals(chip, read(chip), read(read(chip).example("Title", "Series")))
        }
        var typed = ""
        for (c in "Series {nn} - Title (Book {number}) {###} {} { } }{ {n") {
            typed += c
            TitleFormat.read(typed)?.apply("The Fall", "Dust", 3.0)
        }
        assertEquals("The Fall (Book 3)", read("Title (Book {number})").apply("The Fall", null, 3.0))
        assertEquals("003 The Fall", read("{###} Title").apply("The Fall", null, 3.0))
    }

    @Test
    fun aTitleAlreadyInTheFormatIsReadBackNotNumberedTwice() {
        for (typed in listOf("01 Title", "001 Title", "Title Book 1", "Title Book 01", "Series 01 - Title", "{nn} Title", "Title ({number})", "1 Title", "Title 1")) {
            val f = read(typed)
            val written = f.apply("The Fall", "Dust", 3.0)
            assertEquals(typed, "The Fall", f.titleIn(written, "Dust", 3.0))
            assertEquals(typed, written, f.apply(f.titleIn(written, "Dust", 3.0)!!, "Dust", 3.0))
            // Another number, or another series, and it isn't this book's title in the format.
            assertNull(typed, f.titleIn(written, "Dust", 4.0))
        }
        assertNull(read("Series 01 - Title").titleIn("Dust 03 - The Fall", "Ice", 3.0))
        assertNull(read("01 Title").titleIn("1984", null, 1.0))
    }

    @Test
    fun numbersInsideWordsAndNamesAreLeftAlone() {
        for (title in listOf("Volcano 2", "Inferno II", "The Husband 3", "Script 2", "The Notebook 2", "Novi Sad", "No Ill Will", "Civic Duty", "Part II", "Title Book IIII")) {
            assertNull(title, SeriesNumbers.inTitle(title))
            assertEquals(title, title, SeriesNumbers.strip(title))
        }
        // A series whose name only starts a word of the title isn't it.
        assertNull(SeriesNumbers.inTitle("Dustbin 3 - Tales", "Dust"))
        assertEquals(2.0, SeriesNumbers.inTitle("The Fall, Part II"))
        assertEquals(2.0, SeriesNumbers.inTitle("The Fall Vol.2"))
        assertEquals(3.0, SeriesNumbers.inTitle("The Fall Book3"))
        assertEquals(4.0, SeriesNumbers.inTitle("The Fall Book IV"))
    }

    @Test
    fun numbersAreWrittenWithTheirDigits() {
        assertEquals("3", TitleFormat.numberText(3.0, 1))
        assertEquals("03", TitleFormat.numberText(3.0, 2))
        assertEquals("012", TitleFormat.numberText(12.0, 3))
        assertEquals("120", TitleFormat.numberText(120.0, 2))
        assertEquals("02.5", TitleFormat.numberText(2.5, 2))
    }
}
