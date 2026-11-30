package dev.kolib.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lore: finding a name or word in what's been read, and reading what the model says of it. */
class LoreTest {
    private val read = listOf(
        Triple(0, "Contents", listOf("The Wall", "The Sundial")),
        Triple(1, "The Wall", listOf(
            "Rosa came back to the garden at the end of winter.",
            "“You'll want a hand with that,” said a boy from the top of the wall. His name was Tam, and he lived at the mill.",
            "Tam's father ground the village's flour.",
            "Will it rain? Rosa wondered.",
        )),
        Triple(2, "The Sundial", listOf(
            "Mithril glinted under the ivy. They cleared it first.",
            "Tam read the words out slowly: the hours pass, the garden stays.",
            "Will came by at noon with bread; the mithril caught the light.",
            "“Will you stay?” asked Tam.",
        )),
    )

    @Test
    fun theWordsSelectedAreTakenAsTheNameInThem() {
        assertEquals("Gandalf", Lore.term("“Gandalf's,”"))
        assertEquals("Gandalf", Lore.term("Gandalf’s"))
        assertEquals("the Shire", Lore.term("  the   Shire. "))
        assertEquals("Minas Tirith", Lore.term("(Minas\nTirith)"))
    }

    @Test
    fun whereANameComesUpWhatsBeenRead() {
        val s = Lore.seen(read, "Tam")
        // Tam's, said of his father, is Tam too.
        assertEquals(4, s.times)
        assertEquals(2, s.chapters)
        assertEquals("The Wall", s.first!!.name)
        assertEquals(1, s.first!!.paragraph)
        assertEquals(2, s.latest!!.chapter)
        assertEquals(3, s.latest!!.paragraph)
        // Not a part of a longer word.
        assertEquals(0, Lore.seen(listOf(Triple(0, "", listOf("Tamsin and Tamara"))), "Tam").times)
    }

    @Test
    fun aNameKeepsItsCapitalsAndAWordDoesnt() {
        // Will, the man: not "will" the word (though at the start of a sentence it has a capital too).
        assertTrue(Lore.patternIn(read, "Will").containsMatchIn("Will came by"))
        assertFalse(Lore.patternIn(read, "Will").containsMatchIn("it will rain"))
        // Mithril, the metal, has a capital only where it starts a sentence: it's looked for in any case.
        assertEquals(2, Lore.seen(read, "Mithril").times)
        assertEquals(2, Lore.seen(read, "mithril").times)
    }

    @Test
    fun thePassagesAreTheFirstTheLatestAndSomeBetween() {
        val count = { t: String -> t.split(' ').size }
        val all = Lore.passages(read, "Tam", 500, count)
        // The first place, with the paragraph after it; the latest; in the book's order.
        assertEquals(listOf(1 to 1, 1 to 2, 2 to 1, 2 to 3), all.map { it.chapter to it.paragraph })
        // With room for little, the first comes first.
        val few = Lore.passages(read, "Tam", 30, count)
        assertEquals(1 to 1, few.first().chapter to few.first().paragraph)
        assertTrue(few.sumOf { count(it.text) + 2 } <= 30)
        // Nothing beyond what's given: there's nothing about the letter.
        assertTrue(Lore.passages(read, "letter", 500, count).isEmpty())
    }

    @Test
    fun betweenTheFirstAndLastIsSpreadThroughTheBook() {
        assertEquals(listOf(4, 2, 6, 1, 3, 5, 7), Lore.spread(9))
        assertTrue(Lore.spread(2).isEmpty())
    }

    @Test
    fun onlyTheRelatedNamesInWhatsBeenReadAreKept() {
        assertEquals(listOf("Rosa", "the mill"), Lore.inRead(read, listOf("Rosa", "the mill", "Gandalf", "")))
    }

    @Test
    fun theAnswerIsReadInItsParts() {
        val l = Prompts.readLore(
            "What it is: a boy from the village, who lives at the mill.\n- He offers to help Rosa.\n- He reads the sundial\naloud.\n" +
                "Here: \"Tam\" here means the boy on the wall.\nRelated: Rosa, the mill, none"
        )
        assertEquals("a boy from the village, who lives at the mill.", l.what)
        // A line that isn't a point goes on from the one before.
        assertEquals(listOf("He offers to help Rosa.", "He reads the sundial aloud."), l.facts)
        assertEquals("\"Tam\" here means the boy on the wall.", l.here)
        assertEquals(listOf("Rosa", "the mill"), l.related)
        // No label: the first line is what it is. A label only part written at the end isn't shown yet.
        val partway = Prompts.readLore("**A boy from the mill.**\n- He helps Rosa.\nRel")
        assertEquals("A boy from the mill.", partway.what)
        assertEquals(listOf("He helps Rosa."), partway.facts)
        assertTrue(partway.related.isEmpty())
    }

    @Test
    fun itsAskedFromWhereItComesUpAndTheNotesNamingWhereItIs() {
        val engine = FakeEngine { "What it is: a boy from the mill.\n- He helps Rosa.\nRelated: Rosa" }
        val book = BookAi.Book("The Garden", "A. Gardener", "en", series = "The Garden Cycle")
        val notes = listOf("The Wall" to "Rosa meets Tam, a boy from the mill.", "The Well" to "Rosa finds the well.")
        val end = BookAi.lore(engine, "Tam", read, "The Sundial", 60, book, "English", null, notes) {}
        assertEquals(AiEnd.DONE, end)
        val (system, user) = engine.asked.single()
        assertTrue(system.content.contains("Plain words, no markdown headings."))
        assertTrue(user.content.contains("From “The Garden” by A. Gardener. The reader is in the chapter “The Sundial”, 60% of the way through the book."))
        // The places it comes up, by chapter; and only the notes that speak of it.
        assertTrue(user.content.contains("[The Wall]\n"))
        assertTrue(user.content.contains("His name was Tam"))
        assertTrue(user.content.contains("Notes on chapters read before:\n[The Wall] Rosa meets Tam"))
        assertFalse(user.content.contains("Rosa finds the well"))
        assertTrue(user.content.contains("What it is: <who or what it is, and where, in one sentence>"))
        // Who or what it is in the story: not what it means in a sentence (Look up's).
        assertFalse(user.content.contains("Where the reader found it"))
        assertFalse(user.content.contains("Here: \""))
        assertTrue(user.content.contains("Related: <up to 4 names"))
        assertTrue(user.content.contains("Never call where it is \"the story\""))
        assertTrue(user.content.contains("say it's in the world of the “The Garden Cycle” series"))
        // Nothing beyond what's been read: there's nothing about the letter.
        assertFalse(user.content.contains("potting shed"))
        // A name tapped in the card, with no chapter known: the same.
        val tapped = FakeEngine { "What it is: Rosa's garden." }
        BookAi.lore(tapped, "Rosa", read, "", 60, BookAi.Book("The Garden", null, "en"), "English", 40f) {}
        val asked = tapped.asked.single().last().content
        assertFalse(asked.contains("Here: \""))
        assertFalse(asked.contains("Where the reader found it"))
        assertTrue(asked.contains("the world of “The Garden”"))
    }

    private val town = listOf(
        Triple(0, "One", listOf(
            "Tam walked with Rosa to the mill, where Old Hob was waiting.",
            "Rosa laughed at Tam.",
            "The rain came down on Kingsbridge.",
            "Later, Tam and Rosa met Hob by the river Wend.",
            "Then I saw Tam. OK, he said.",
        )),
    )

    @Test
    fun theNamesItComesUpWithAreThereWithNoModel() {
        // Rosa most (even where she starts a sentence, as she's a name elsewhere); then the rest, as they came. Not "I",
        // a word shouted, or a place that never comes up with Tam.
        assertEquals(listOf("Rosa", "Old Hob", "Hob", "Wend"), Lore.alongside(town, "Tam"))
        assertEquals(listOf("Rosa"), Lore.alongside(town, "Tam", most = 1))
        // German gives every noun a capital: there's no telling names that way.
        assertTrue(Lore.alongside(town, "Tam", language = "de").isEmpty())
    }

    @Test
    fun theLastTimeItCameUpBeforeHere() {
        // Found in the last paragraph: the time before is the one before that.
        val last = Lore.lastBefore(read, "Tam", "“Will you stay?” asked Tam.")
        assertEquals(2 to 1, last!!.chapter to last.paragraph)
        // A name tapped in the card: the last time it came up at all.
        val tapped = Lore.lastBefore(read, "Tam", "")
        assertEquals(2 to 3, tapped!!.chapter to tapped.paragraph)
        // The first time it comes up: nothing before.
        assertEquals(null, Lore.lastBefore(read, "Tam", read[1].third[1]))
    }

    @Test
    fun aNameTappedNextCarriesOnFromWhatWasJustRead() {
        val engine = FakeEngine { "What it is: a boy from the mill.\nRelated: Rosa" }
        val book = BookAi.Book("The Garden", null, "en")
        val first = BookAi.loreAsk(engine, "Tam", read, "The Sundial", 60, book, "English", null)
        val talk = first.answered("What it is: a boy from the mill.\nRelated: Rosa")
        val next = BookAi.loreAsk(engine, "Rosa", read, "The Sundial", 60, book, "English", null, before = talk)
        // The same as before, so the model has it read already, and a question on Rosa after it.
        assertEquals(talk.messages, next.messages.take(3))
        assertEquals(4, next.messages.size)
        val asked = next.messages.last().content
        assertTrue(asked.contains("who or what is \"Rosa\" in the story so far"))
        // Only the places Rosa comes up that it wasn't given for Tam.
        assertTrue(asked.contains("More passages where \"Rosa\" comes up"))
        assertTrue(asked.contains("Rosa came back to the garden"))
        assertFalse(asked.contains("His name was Tam"))
        assertFalse(asked.contains("Here: \""))
        // No room left to carry on: asked afresh.
        val small = FakeEngine(contextTokens = 600)
        val afresh = BookAi.loreAsk(small, "Rosa", read, "The Sundial", 60, book, "English", null, before = talk)
        assertEquals(2, afresh.messages.size)
    }

    @Test
    fun aNameLoreHasToldOfIsLookedUpAsTheStoryHasIt() {
        val engine = FakeEngine { "Meaning: proper noun, a nation\nHere: \"Cairhien\" here means the nation." }
        BookAi.explain(engine, "Cairhien", "War had racked Cairhien.", BookAi.Book("The Wheel of Time", null, "en"), "English", {}, known = "a nation in the Westlands.") {}
        val (system, user) = engine.asked.single().let { it.first().content to it.last().content }
        assertTrue(user.contains("In the story so far, \"Cairhien\" is a nation in the Westlands."))
        assertTrue(system.contains("what it is in the story, in a few words"))
        // Without, it's looked up as a word.
        val plain = FakeEngine()
        BookAi.explain(plain, "Cairhien", "War had racked Cairhien.", BookAi.Book("The Wheel of Time", null, "en"), "English", {}) {}
        assertTrue(plain.asked.single().last().content.contains("Define \"Cairhien\""))
    }

    @Test
    fun aContentsPageOrAMapIsntWhereItCameUp() {
        val withContents = listOf(Triple(0, "Contents", listOf("Tam and the Mill"))) + read.drop(1)
        assertEquals(listOf("The Wall", "The Sundial"), Lore.story(withContents).map { it.second })
        assertEquals("The Wall", Lore.seen(Lore.story(withContents), "Tam").first!!.name)
    }

}
