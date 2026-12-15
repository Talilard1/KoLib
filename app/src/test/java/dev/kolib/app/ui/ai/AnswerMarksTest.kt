package dev.kolib.app.ui.ai

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.kolib.app.ui.ai.AnswerMarks.Code
import dev.kolib.app.ui.ai.AnswerMarks.Heading
import dev.kolib.app.ui.ai.AnswerMarks.Item
import dev.kolib.app.ui.ai.AnswerMarks.Words
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The marks models write in their answers show as what they mean. */
class AnswerMarksTest {
    private fun bold(s: androidx.compose.ui.text.AnnotatedString) =
        s.spanStyles.filter { it.item.fontWeight == FontWeight.Bold }.map { s.text.substring(it.start, it.end) }

    private fun italic(s: androidx.compose.ui.text.AnnotatedString) =
        s.spanStyles.filter { it.item.fontStyle == FontStyle.Italic }.map { s.text.substring(it.start, it.end) }

    @Test
    fun plainWordsStayAsTheyAre() {
        val text = "You have The Garden, by A. Gardener. It's the only one, so start there."
        val blocks = AnswerMarks.blocks(text)
        assertEquals(1, blocks.size)
        val w = blocks[0] as Words
        assertEquals(text, w.text.text)
        assertTrue(w.text.spanStyles.isEmpty())
    }

    @Test
    fun boldAndItalicsLoseTheirAsterisks() {
        val s = AnswerMarks.inline("Read **Dune** first, then *Emma*, or _Persuasion_.")
        assertEquals("Read Dune first, then Emma, or Persuasion.", s.text)
        assertEquals(listOf("Dune"), bold(s))
        assertEquals(listOf("Emma", "Persuasion"), italic(s))
    }

    @Test
    fun underscoresInWordsAndLoneAsterisksStay() {
        assertEquals("a file_name_here and 3 * 4", AnswerMarks.inline("a file_name_here and 3 * 4").text)
    }

    @Test
    fun aMarkStillBeingWrittenHidesItsAsterisks() {
        val s = AnswerMarks.inline("Start with **The Hob")
        assertEquals("Start with The Hob", s.text)
        assertEquals(listOf("The Hob"), bold(s))
    }

    @Test
    fun listsHeadingsAndCode() {
        val blocks = AnswerMarks.blocks(
            "Three to try:\n\n## Fantasy\n- **Dune**, by Frank Herbert\n- Emma\n  - nested\n1. First\n2) Second\n\n---\n```\nval x = 1\n```\nThat's all.",
        )
        assertEquals("Three to try:", (blocks[0] as Words).text.text)
        assertEquals("Fantasy", (blocks[1] as Heading).text.text)
        val first = blocks[2] as Item
        assertEquals("•", first.mark)
        assertEquals("Dune, by Frank Herbert", first.text.text)
        assertEquals(listOf("Dune"), bold(first.text))
        assertEquals("Emma", (blocks[3] as Item).text.text)
        assertEquals(1, (blocks[4] as Item).depth)
        assertEquals("1.", (blocks[5] as Item).mark)
        assertEquals("2.", (blocks[6] as Item).mark)
        assertEquals("val x = 1", (blocks[7] as Code).text)
        assertEquals("That's all.", (blocks[8] as Words).text.text)
        assertEquals(9, blocks.size)
    }

    @Test
    fun linesOfAParagraphStayTogether() {
        val blocks = AnswerMarks.blocks("One line\nand the next\n\nA new one")
        assertEquals(listOf("One line\nand the next", "A new one"), blocks.map { (it as Words).text.text })
    }
}
