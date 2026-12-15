package dev.kolib.app.ai

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The library chat's tools: looking through the books by where they're up to, and reading all about one. With Robolectric, for its JSON. */
@RunWith(RobolectricTestRunner::class)
class LibraryToolsTest {
    private val books = listOf(
        LibraryAi.Shelved("Dune", "Frank Herbert", "Dune #1", listOf("sci-fi"), "42% read", about = { "Collections: Favourites\nAbout 600 pages." }, lastRead = 300, added = 1),
        LibraryAi.Shelved("Emma", "Jane Austen", null, emptyList(), "finished", lastRead = 200, added = 3),
        LibraryAi.Shelved("Persuasion", "Jane Austen", null, emptyList(), null, added = 2),
        LibraryAi.Shelved("Dune Messiah", "Frank Herbert", "Dune #2", listOf("sci-fi"), "10% read", lastRead = 400, added = 4),
        LibraryAi.Shelved("Children of Dune", "Frank Herbert", "Dune #3", listOf("sci-fi"), null, upNext = true),
    )

    private val engine = object : AiEngine {
        override val contextTokens = 4096
        override val lastError: String? = null
        override fun countTokens(text: String) = text.length / 4 + 1
        override fun generate(
            messages: List<AiMessage>, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit, onText: (String) -> Unit,
        ) = AiEnd.DONE
        override fun stop() {}
        override fun close() {}
    }

    private fun find(args: String) = LibraryAi.findBooks(books, engine).run(JSONObject(args))
    private fun details(title: String) = LibraryAi.bookDetails(books).run(JSONObject().put("title", title))

    @Test
    fun booksBeingReadComeMostRecentFirst() {
        val found = find("""{"state":"reading","order":"recently read"}""").lines().filter { it.isNotBlank() }
        assertEquals(listOf("- Dune Messiah", "- Dune"), found.map { it.substringBefore(" — ") })
    }

    @Test
    fun finishedAndNotStartedAndRecentlyAdded() {
        assertTrue(find("""{"state":"finished"}""").contains("Emma") )
        assertFalse(find("""{"state":"finished"}""").contains("Dune"))
        val notStarted = find("""{"state":"not started"}""")
        assertTrue(notStarted.contains("Persuasion") && !notStarted.contains("Emma"))
        assertTrue(find("""{"order":"recently added"}""").trim().startsWith("- Dune Messiah"))
        assertTrue(find("""{"state":"finished","words":"Herbert"}""").startsWith("No books in the library match"))
    }

    @Test
    fun theNextInASeriesBegun() {
        val next = find("""{"state":"next in series"}""")
        assertTrue(next, next.contains("Children of Dune"))
        assertFalse(next.contains("Messiah") || next.contains("Emma"))
    }

    @Test
    fun aBooksDetailsAreFoundByItsTitle() {
        val dune = details("dune")
        assertTrue(dune, dune.startsWith("Dune — Frank Herbert (Dune #1)"))
        assertTrue(dune.contains("Collections: Favourites") && dune.contains("About 600 pages."))
        assertFalse(dune.contains("Messiah"))
        assertTrue(details("Messiah").startsWith("Dune Messiah"))
        assertTrue(details("The Hobbit").startsWith("No book in the library is called"))
    }
}
