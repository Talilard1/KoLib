package dev.kolib.app.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** With Robolectric, for its JSON (the plain unit tests' is an empty stand-in). */
@RunWith(RobolectricTestRunner::class)
class ToolChatTest {
    /** A model that calls the tools it's told to, in turn, then answers with what the last of them found. */
    private class Caller(private val calls: List<Pair<String, String>>, private val before: String = "") : AiEngine {
        val conversations = ArrayList<JSONArray>()
        val offered = ArrayList<Int>()
        override val contextTokens = 8192
        override var lastError: String? = null
        override fun countTokens(text: String) = text.split(Regex("\\s+")).count { it.isNotEmpty() }
        override fun generate(messages: List<AiMessage>, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit, onText: (String) -> Unit) = AiEnd.FAILED
        override fun stop() {}
        override fun close() {}
        override val canUseTools = true

        override fun chat(messages: JSONArray, tools: JSONArray, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit, onText: (String) -> Unit): Pair<AiEnd, JSONObject?> {
            conversations += JSONArray(messages.toString())
            offered += tools.length()
            val round = conversations.size - 1
            if (round < calls.size && tools.length() > 0) {
                if (before.isNotEmpty()) onText(before)
                val (name, args) = calls[round]
                val call = JSONObject().put("type", "function").put("function", JSONObject().put("name", name).put("arguments", args))
                return AiEnd.DONE to JSONObject().put("role", "assistant").put("content", before).put("tool_calls", JSONArray().put(call))
            }
            val last = (0 until messages.length()).map { messages.getJSONObject(it) }.lastOrNull { it.optString("role") == "tool" }
            val answer = "From what I found: " + (last?.optString("content") ?: "nothing")
            onText(answer)
            return AiEnd.DONE to JSONObject().put("role", "assistant").put("content", answer)
        }
    }

    private fun tool(name: String, found: (JSONObject) -> String) = AiTool(name, "For testing", JSONObject().put("type", "object"), { "Doing $name…" }, found)

    @Test
    fun aToolIsUsedAndTheAnswerComesFromWhatItFound() {
        val engine = Caller(listOf("find_books" to """{"words":"Dune"}"""), before = "Let me look. ")
        val doing = ArrayList<String>()
        var taken = 0
        val said = StringBuilder()
        val end = ToolChat.answer(
            engine, listOf(AiMessage.system("Be helpful."), AiMessage.user("Do I have Dune?")),
            listOf(tool("find_books") { args -> "- Dune — Frank Herbert (looked for ${args.optString("words")})" }),
            200, 0.5f, {}, { doing += it }, { taken++; said.clear() },
        ) { said.append(it) }
        assertEquals(AiEnd.DONE, end)
        assertEquals(listOf("Doing find_books…"), doing)
        // What it said on the way to the tool isn't the answer.
        assertEquals(1, taken)
        assertEquals("From what I found: - Dune — Frank Herbert (looked for Dune)", said.toString())
        // The second time, the conversation has its call (given a name to answer to) and the tool's result.
        val second = engine.conversations[1]
        val call = second.getJSONObject(2)
        assertEquals("assistant", call.getString("role"))
        val id = call.getJSONArray("tool_calls").getJSONObject(0).getString("id")
        assertTrue(id.isNotBlank())
        val result = second.getJSONObject(3)
        assertEquals("tool", result.getString("role"))
        assertEquals(id, result.getString("tool_call_id"))
        assertEquals("find_books", result.getString("name"))
    }

    @Test
    fun aModelThatKeepsCallingToolsMustAnswerInTheEnd() {
        val engine = Caller(List(10) { "find_books" to "{}" })
        var runs = 0
        val said = StringBuilder()
        val end = ToolChat.answer(engine, listOf(AiMessage.user("?")), listOf(tool("find_books") { runs++; "a book" }), 200, 0.5f, {}, {}, {}) { said.append(it) }
        assertEquals(AiEnd.DONE, end)
        assertEquals(ToolChat.ROUNDS, runs)
        // After its last look it's told to answer, with the tools still offered (so the conversation reads the same);
        // asking for one even so, it's told again, and the time after it's offered none.
        assertEquals(List(ToolChat.ROUNDS + 1) { 1 } + 0, engine.offered)
        val toldLast = engine.conversations[ToolChat.ROUNDS].let { c -> c.getJSONObject(c.length() - 1) }
        assertTrue(toldLast.getString("content").endsWith(ToolChat.ENOUGH))
        assertTrue(said.startsWith("From what I found"))
    }

    @Test
    fun aModelToldToAnswerAnswersWithItsToolsStillOffered() {
        // A model that does as it's told: it answers once it's been told to.
        val engine = object : AiEngine by Caller(emptyList()) {
            val offered = ArrayList<Int>()
            override fun chat(messages: JSONArray, tools: JSONArray, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit, onText: (String) -> Unit): Pair<AiEnd, JSONObject?> {
                offered += tools.length()
                val told = messages.getJSONObject(messages.length() - 1).optString("content").endsWith(ToolChat.ENOUGH)
                if (!told) {
                    val call = JSONObject().put("type", "function").put("function", JSONObject().put("name", "find_books").put("arguments", "{}"))
                    return AiEnd.DONE to JSONObject().put("role", "assistant").put("content", "").put("tool_calls", JSONArray().put(call))
                }
                onText("Here's what I found.")
                return AiEnd.DONE to JSONObject().put("role", "assistant").put("content", "Here's what I found.")
            }
        }
        val said = StringBuilder()
        val end = ToolChat.answer(engine, listOf(AiMessage.user("?")), listOf(tool("find_books") { "a book" }), 200, 0.5f, {}, {}, {}) { said.append(it) }
        assertEquals(AiEnd.DONE, end)
        assertEquals("Here's what I found.", said.toString())
        assertEquals(List(ToolChat.ROUNDS + 1) { 1 }, engine.offered)
    }

    @Test
    fun aToolThatIsntThereOrFailsIsReportedToTheModel() {
        val engine = Caller(listOf("no_such_tool" to "{}", "breaks" to "not json"))
        val said = StringBuilder()
        ToolChat.answer(engine, listOf(AiMessage.user("?")), listOf(tool("breaks") { throw IllegalStateException("the disk is full") }), 200, 0.5f, {}, {}, {}) { said.append(it) }
        val third = engine.conversations[2]
        val results = (0 until third.length()).map { third.getJSONObject(it) }.filter { it.optString("role") == "tool" }
        assertTrue(results[0].getString("content").contains("no tool called"))
        assertTrue(results[1].getString("content").contains("the disk is full"))
    }

    @Test
    fun withoutTheListTheLibraryChatLooksThroughTheBooksWithItsTool() {
        val books = listOf(
            LibraryAi.Shelved("Dune", "Frank Herbert", "Dune 1", listOf("sci-fi"), null),
            LibraryAi.Shelved("Emma", "Jane Austen", null, emptyList(), "read"),
        )
        val engine = Caller(listOf("find_books" to "{}"))
        val history = ArrayList<AiMessage>()
        val said = StringBuilder()
        val end = LibraryAi.answer(engine, history, "What should I read next?", books, "English", listAll = false) { said.append(it) }
        assertEquals(AiEnd.DONE, end)
        // Not told the list: told to look.
        val system = engine.conversations[0].getJSONObject(0).getString("content")
        assertFalse(system.contains("Jane Austen"))
        assertTrue(system.contains("find_books"))
        // What the tool found is the whole list.
        assertTrue(said.contains("Dune — Frank Herbert") && said.contains("Emma — Jane Austen"))
        assertEquals(2, history.size)
    }

    @Test
    fun theBookIsSearchedOnlyAsFarAsItsBeenReadAndThePlacesFoundAreToldOf() {
        val place = BookAi.Place(
            chapters = listOf(
                Triple(0, "One", listOf("Rosa came to the garden.", "The gate was locked.")),
                Triple(1, "Two", listOf("Tom Hale kept the key by the gate.", "Felix laughed.")),
            ),
            chapter = "Two", percent = 40,
        )
        val engine = Caller(listOf("search_book" to """{"words":"key"}"""))
        val found = ArrayList<BookAi.Found>()
        val said = StringBuilder()
        val end = BookAi.answer(
            engine, ArrayList(), "Who had the key?", BookAi.Book("The Garden", null, "en"), place, "English", null, {},
            searching = true, onFound = { found += it },
        ) { said.append(it) }
        assertEquals(AiEnd.DONE, end)
        assertEquals(listOf(BookAi.Found(1, "Two", 0, "Tom Hale kept the key by the gate.")), found)
        assertTrue(said.contains("[Two]") && said.contains("Tom Hale kept the key"))
        // Offered only the book's own tool: nothing online unless that's allowed.
        assertEquals(1, engine.offered.first())
        assertFalse(engine.conversations[0].getJSONObject(0).getString("content").contains("look things up online"))
    }

    @Test
    fun aPassageIsFoundAgainInTheBookByARunOfItsPlainWords() {
        assertEquals("Hale kept the brass key by the", dev.kolib.app.ui.ai.phraseOf("“Tom Hale kept the brass key by the gate,” she said."))
        assertEquals("one two three", dev.kolib.app.ui.ai.phraseOf("“Hi!” one two three “Yes.”"))
        assertEquals(null, dev.kolib.app.ui.ai.phraseOf("“Hi!” “Yes.”"))
    }

    @Test
    fun withoutTheListABookTheQuestionNamesIsStillGivenWithIt() {
        val books = listOf(LibraryAi.Shelved("Dune", "Frank Herbert", null, emptyList(), null), LibraryAi.Shelved("Emma", "Jane Austen", null, emptyList(), null))
        val engine = Caller(emptyList())
        LibraryAi.answer(engine, ArrayList(), "Who wrote Emma?", books, "English", listAll = false) {}
        val question = engine.conversations[0].let { it.getJSONObject(it.length() - 1).getString("content") }
        assertTrue(question.contains("Emma — Jane Austen"))
        assertFalse(question.contains("Dune"))
    }
}
