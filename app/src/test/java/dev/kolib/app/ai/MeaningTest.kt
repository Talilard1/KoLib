package dev.kolib.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.abs

class MeaningTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun words(n: Int, w: String = "word") = List(n) { w }.joinToString(" ")

    @Test
    fun aChaptersParagraphsAreGatheredIntoPassagesOfAboutAHundredWords() {
        val paragraphs = listOf(words(40), words(40), words(40), words(10), words(200), words(5))
        // 40 + 40 fit; the third would go over; then 40 + 10; the long one alone; the last on its own.
        assertEquals(listOf(0..1, 2..3, 4..4, 5..5), Meaning.passages(paragraphs, words = 110))
        assertEquals(emptyList<IntRange>(), Meaning.passages(emptyList()))
        assertEquals(emptyList<IntRange>(), Meaning.passages(listOf("", " ")))
    }

    @Test
    fun theModelIsGivenPassagesAndQuestionsAsItWasTaught() {
        assertEquals("title: One | text: Rosa came.", Meaning.document("One", "Rosa came."))
        assertEquals("title: none | text: Rosa came.", Meaning.document("", "Rosa came."))
        assertEquals("task: question answering | query: Who came?", Meaning.query("Who came?"))
    }

    @Test
    fun listsAreCutShortAndMadeAUnitLongAgain() {
        val v = FloatArray(768) { if (it < 2) 3f else 1f }
        val cut = Meaning.cut(v)
        assertEquals(Meaning.DIMS, cut.size)
        assertTrue(abs(Meaning.dot(cut, cut) - 1f) < 1e-4f)
    }

    private fun unit(vararg x: Float) = Meaning.cut(FloatArray(Meaning.DIMS) { x.getOrElse(it) { 0f } })

    @Test
    fun theIndexIsKeptAndOnlyWhatsBeenReadIsLookedThrough() {
        val file = folder.newFile("ai-meaning.bin")
        file.delete()
        val store = MeaningStore(file)
        store.add(0, listOf(Meaning.Chunk(0, 0, 1, unit(1f, 0f)), Meaning.Chunk(0, 2, 3, unit(0f, 1f))))
        store.add(1, listOf(Meaning.Chunk(1, 0, 0, unit(1f, 0.1f))))
        // Read back from the file, as when the book's opened again.
        val again = MeaningStore(file)
        assertEquals(setOf(0, 1), again.indexed())
        // Read: all of chapter 0, and only its first paragraph of chapter 1. The question's nearest the first passage
        // of each: chapter 1's first paragraph has been read, so it counts; chapter 0's second passage is far off.
        val read = listOf(Triple(0, "One", List(4) { "p" }), Triple(1, "Two", listOf("p")))
        val near = again.nearest(unit(1f, 0f), read, most = 5)
        assertEquals(listOf(0 to 0, 1 to 0), near.map { it.first.chapter to it.first.from })
        // Further on than the reader is: never.
        val less = again.nearest(unit(1f, 0f), listOf(Triple(0, "One", List(4) { "p" })), most = 5)
        assertEquals(listOf(0), less.map { it.first.chapter })
        // A chapter worked through again takes the place of what it had.
        again.add(0, listOf(Meaning.Chunk(0, 0, 3, unit(0f, 1f))))
        assertEquals(1, MeaningStore(file).nearest(unit(0f, 1f), read, most = 5).size)
    }

    @Test
    fun aDamagedIndexIsMadeAgain() {
        val file = folder.newFile("ai-meaning.bin")
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(emptySet<Int>(), MeaningStore(file).indexed())
    }

    @Test
    fun passagesFoundByMeaningAndByWordsGoTogetherInTheBooksOrder() {
        val count = { s: String -> s.split(" ").size }
        val byMeaning = listOf(BookText.Passage(2, 0, words(10, "m")), BookText.Passage(2, 1, words(10, "m")), BookText.Passage(3, 0, words(10, "m")))
        val byWords = listOf(BookText.Passage(1, 0, words(10, "w")), BookText.Passage(2, 1, words(10, "m")))
        // Room for three: half for meaning first (one fits in 18), then the words', then more meaning.
        val merged = BookText.merge(byMeaning, byWords, 36, count)
        assertEquals(listOf(1 to 0, 2 to 0, 2 to 1), merged.map { it.chapter to it.paragraph })
    }
}
