package dev.kolib.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files

/** Lore's answers, kept with the book: shown again at once, and never where they'd give away what's ahead. */
@RunWith(RobolectricTestRunner::class)
class LoreMemoryTest {
    private val dir = Files.createTempDirectory("lore").toFile()

    @Test
    fun anAnswerIsKeptWithTheBook() {
        val file = java.io.File(dir, "ai-lore.json")
        LoreMemory(file).put("Tam", LoreMemory.Kept("What it is: a boy from the mill.", 4, 0.3f, "Tam read the words out slowly."))
        // Read again, as when the book's opened again; the name as it's selected ("Tam's") is the same name.
        val again = LoreMemory(file)
        val kept = again.get("Tam’s")
        assertNotNull(kept)
        assertEquals("What it is: a boy from the mill.", kept!!.answer)
        assertEquals(4, kept.times)
        assertEquals("Tam read the words out slowly.", kept.sentence)
        // With no file, it's kept while the book's open.
        val open = LoreMemory(null)
        open.put("Rosa", LoreMemory.Kept("What it is: the gardener's daughter.", 2, 0.1f))
        assertNotNull(open.get("rosa"))
    }

    @Test
    fun anAnswerWrittenFurtherOnIsntShownEarlier() {
        val memory = LoreMemory(java.io.File(dir, "ai-lore.json"))
        memory.put("Tam", LoreMemory.Kept("What it is: Rosa's husband.", 9, 0.8f))
        // Read back to where it had come up fewer times, or earlier in the book: not shown.
        assertNull(memory.usable("Tam", 0.4f))
        assertNull(memory.usable("Tam", 0.8f, times = 5))
        // There, or further on: shown.
        assertNotNull(memory.usable("Tam", 0.8f, times = 9))
        assertNotNull(memory.usable("Tam", 0.9f, times = 12))
    }

    @Test
    fun anAnswerIsShownOnlyInTheLanguageItWasWrittenIn() {
        val file = java.io.File(dir, "ai-lore-languages.json")
        // Kept before answers had a language: taken to be in the one KoLib was in.
        file.writeText("""{"names":{"tam":{"answer":"What it is: a boy.","times":2,"progress":0.1}}}""")
        val memory = LoreMemory(file, "pt-BR")
        assertNotNull(memory.usable("Tam", 0.2f, language = "pt-BR"))
        assertNull(memory.usable("Tam", 0.2f, language = "fr"))
        memory.put("Tam", LoreMemory.Kept("Ce que c'est : un garçon.", 3, 0.2f, language = "fr"))
        // Both kept: each shown in its own language, and read back so.
        val again = LoreMemory(file, "en")
        assertEquals("Ce que c'est : un garçon.", again.usable("Tam", 0.3f, language = "fr")!!.answer)
        assertEquals("What it is: a boy.", again.usable("Tam", 0.3f, language = "pt")!!.answer)
        assertNull(again.usable("Tam", 0.3f, language = "en"))
        assertNull(again.usable("Tam", 0.3f))
    }
}
