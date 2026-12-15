package dev.kolib.app.ai

import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A question and its answer in a chat, and where it was asked: a book's title, or nothing for the library; and the
 * pages online the answer came from (their titles and addresses), if it looked anything up.
 */
data class SavedTurn(val question: String, val answer: String, val where: String, val sources: List<Pair<String, String>> = emptyList())

/** A chat that's been kept: what it's called (its first question), when it was last added to, and how long it is. */
data class SavedChat(val id: String, val title: String, val changedAt: Long, val questions: Int)

/** The chats with the model, kept on the device a file each, until they're deleted. */
class ChatStore(private val dir: File) {
    private fun file(id: String) = File(dir, "$id.json")

    /** The chats kept, the latest first. */
    fun list(): List<SavedChat> = (dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: emptyArray()).mapNotNull { f ->
        try {
            val o = JSONObject(f.readText())
            SavedChat(f.name.removeSuffix(".json"), o.optString("title"), o.optLong("changedAt"), o.optJSONArray("turns")?.length() ?: 0)
        } catch (e: Exception) {
            null
        }
    }.filter { it.questions > 0 }.sortedByDescending { it.changedAt }

    fun load(id: String): List<SavedTurn>? = try {
        val turns = JSONObject(file(id).readText()).optJSONArray("turns") ?: JSONArray()
        (0 until turns.length()).mapNotNull { i ->
            turns.optJSONObject(i)?.let {
                val s = it.optJSONArray("s")
                val sources = (0 until (s?.length() ?: 0)).mapNotNull { j -> s?.optJSONObject(j)?.let { o -> o.optString("t") to o.optString("u") } }
                SavedTurn(it.optString("q"), it.optString("a"), it.optString("where"), sources)
            }
        }
    } catch (e: Exception) {
        null
    }

    /** Keeps a chat as it now is; one with nothing answered in it isn't kept. */
    fun save(id: String, turns: List<SavedTurn>, now: Long = System.currentTimeMillis()) {
        if (turns.isEmpty()) return
        try {
            dir.mkdirs()
            val o = JSONObject().put("title", title(turns)).put("changedAt", now)
                .put(
                    "turns",
                    JSONArray(
                        turns.map { t ->
                            JSONObject().put("q", t.question).put("a", t.answer).put("where", t.where).apply {
                                if (t.sources.isNotEmpty()) put("s", JSONArray(t.sources.map { (title, url) -> JSONObject().put("t", title).put("u", url) }))
                            }
                        },
                    ),
                )
            val part = File(dir, "$id.json.part")
            part.writeText(o.toString())
            if (!part.renameTo(file(id))) {
                file(id).delete()
                part.renameTo(file(id))
            }
        } catch (e: Exception) {
            AppLog.w("AI", "A chat couldn't be saved", e)
        }
    }

    fun delete(id: String) {
        file(id).delete()
    }

    companion object {
        /** What a chat is called: its first question, cut short. */
        fun title(turns: List<SavedTurn>): String = turns.firstOrNull()?.question.orEmpty().replace(Regex("\\s+"), " ").trim().let { if (it.length > 70) it.take(68).trimEnd() + "…" else it }
    }
}

/** Questions about the library itself, answered with the list of what's in it. */
object LibraryAi {
    /** A book as the model is told of it. */
    data class Shelved(
        val title: String, val authors: String, val series: String?, val tags: List<String>, val state: String?,
        /** The rest of what's known of it, line by line (its description, collections, rating...), for book_details: worked out only when asked for. */
        val about: (() -> String?)? = null,
        /** When it was last read on this device, and added to the library (0: not known). */
        val lastRead: Long = 0,
        val added: Long = 0,
        /** The next to read in a series they've begun. */
        val upNext: Boolean = false,
    ) {
        val finished: Boolean get() = state == "finished"
        val reading: Boolean get() = state?.endsWith("% read") == true
    }

    private const val ANSWER = 420
    private const val AHEAD_ROOM = 300

    private fun line(b: Shelved): String = buildString {
        append("- ").append(b.title)
        if (b.authors.isNotBlank()) append(" — ").append(b.authors)
        b.series?.takeIf { it.isNotBlank() }?.let { append(" (").append(it).append(")") }
        if (b.tags.isNotEmpty()) append(" [").append(b.tags.take(3).joinToString(", ")).append("]")
        b.state?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
    }

    /**
     * [books] as lines of a list no longer than [room] tokens, in the order they're given (the ones on the screen
     * first): all of them when they fit. Returns the list and how many books it left out.
     */
    fun shelf(books: List<Shelved>, room: Int, count: (String) -> Int): Pair<String, Int> {
        val out = StringBuilder()
        var used = 0
        var shown = 0
        for (b in books) {
            val l = line(b)
            val n = count(l) + 1
            if (used + n > room) break
            out.append(l).append('\n')
            used += n
            shown++
        }
        return out.toString() to books.size - shown
    }

    /** Of the books the list left out (all after the first [listed]), those whose title, author, series or tags share a word with [question]. */
    fun matching(books: List<Shelved>, listed: Int, question: String, room: Int, count: (String) -> Int): String {
        val asked = BookText.keywords(question).map { it.lowercase() }.toSet()
        if (asked.isEmpty()) return ""
        val out = StringBuilder()
        var used = 0
        for (b in books.drop(listed)) {
            val words = (b.title + " " + b.authors + " " + b.series.orEmpty() + " " + b.tags.joinToString(" ")).lowercase().split(Regex("[^\\p{L}\\p{N}]+")).toSet()
            if (asked.none { it in words }) continue
            val l = line(b)
            val n = count(l) + 1
            if (used + n > room) break
            out.append(l).append('\n')
            used += n
        }
        return out.toString()
    }

    private fun room(engine: AiEngine) = minOf(1800, engine.contextTokens / 3)

    /**
     * What the model is told before any question asked in the library: the instructions, what's on the [screen],
     * and the [books] (the ones on the screen first). The same for every question while the screen stays as it
     * is, so the model keeps it read from one question to the next. Returns it, and how many books it lists.
     */
    fun context(engine: AiEngine, books: List<Shelved>, screen: String, answerIn: String, instructions: String = "", online: Boolean = false): Pair<AiMessage, Int> {
        val (list, left) = shelf(books, room(engine), engine::countTokens)
        return Prompts.librarySystem(books.size, answerIn, instructions, screen, list, left, online = online) to books.size - left
    }

    /**
     * What a question in the library is asked with: the model's instructions (with the list of books, if [listAll]),
     * how many books they list, and the tools it's offered: a way to look through the books where it isn't told
     * them, and [web]'s where it may look things up online. Only a model that can use tools is offered any.
     */
    private fun setting(
        engine: AiEngine, books: List<Shelved>, screen: String, answerIn: String, instructions: String, listAll: Boolean, web: List<AiTool>,
    ): Triple<AiMessage, Int, List<AiTool>> {
        val look = !listAll && engine.canUseTools
        val online = web.isNotEmpty() && engine.canUseTools
        val (system, listed) = if (listAll) context(engine, books, screen, answerIn, instructions, online)
        else Prompts.librarySystem(books.size, answerIn, instructions, screen, listed = false, canLook = look, online = online) to 0
        val tools = (if (look) listOf(findBooks(books, engine), bookDetails(books)) else emptyList()) + (if (online) web else emptyList())
        return Triple(system, listed, tools)
    }

    /**
     * What's read ahead while a question is typed in the library: its context and the conversation so far, and the
     * tools it'll be offered (see [answer]: [web] are the online ones, only their shape matters here).
     */
    fun ahead(
        engine: AiEngine, history: MutableList<AiMessage>, books: List<Shelved>, screen: String, answerIn: String, instructions: String = "",
        listAll: Boolean = true, web: List<AiTool> = emptyList(),
    ): Pair<List<AiMessage>, List<AiTool>> {
        val (system, _, tools) = setting(engine, books, screen, answerIn, instructions, listAll, web)
        return (listOf(system) + BookAi.fitHistory(engine, system, history, AHEAD_ROOM)) to tools
    }

    /**
     * The model's way of looking through the library, for when it isn't shown the list: the books with words
     * asked for, or (with none) as much of the whole list as fits.
     */
    fun findBooks(books: List<Shelved>, engine: AiEngine): AiTool = AiTool(
        "find_books",
        "Looks through the reader's library (their own books). With words, finds the books whose title, author, series or tags have " +
            "them; without, gives the whole list, as much of it as fits. It can keep to books being read, finished, not started or next in " +
            "a series they've begun, and " +
            "put the most recently read or added first. Use it for any question about the reader's own books.",
        org.json.JSONObject().put("type", "object").put(
            "properties",
            org.json.JSONObject()
                .put("words", org.json.JSONObject().put("type", "string").put("description", "A title, author, series or tag to look for. Leave it out for the whole list."))
                .put("state", org.json.JSONObject().put("type", "string").put("enum", org.json.JSONArray(listOf(READING, FINISHED, NOT_STARTED, NEXT_IN_SERIES)))
                    .put("description", "Only books in this state, on this device. Leave it out for any."))
                .put("order", org.json.JSONObject().put("type", "string").put("enum", org.json.JSONArray(listOf(RECENTLY_READ, RECENTLY_ADDED)))
                    .put("description", "Put these first. Leave it out for the library's own order.")),
        ),
        doing = { tr("Looking through your books…") },
        run = { args ->
            val words = args.optString("words").trim()
            val state = args.optString("state").trim().lowercase()
            val order = args.optString("order").trim().lowercase()
            var picked = when (state) {
                READING -> books.filter { it.reading }
                FINISHED -> books.filter { it.finished }
                NOT_STARTED -> books.filter { !it.reading && !it.finished }
                NEXT_IN_SERIES -> books.filter { it.upNext }
                else -> books
            }
            picked = when (order) {
                RECENTLY_READ -> picked.filter { it.lastRead > 0 }.sortedByDescending { it.lastRead }
                RECENTLY_ADDED -> picked.sortedByDescending { it.added }
                else -> picked
            }
            val which = listOfNotNull(state.takeIf { it in setOf(READING, FINISHED, NOT_STARTED, NEXT_IN_SERIES) }, words.takeIf { it.isNotEmpty() }?.let { "“$it”" }).joinToString(", ")
            if (words.isEmpty()) {
                val (list, left) = shelf(picked, room(engine), engine::countTokens)
                if (list.isBlank()) (if (which.isEmpty()) "The library is empty." else "No books in the library are $which.")
                else list + (if (left > 0) "(and $left more not listed)" else "")
            } else {
                matching(picked, 0, words, room(engine), engine::countTokens).ifBlank { "No books in the library match $which." }
            }
        },
    )

    /** The model's way of reading all that's known of a book in the library: its description, collections and the rest. */
    fun bookDetails(books: List<Shelved>): AiTool = AiTool(
        "book_details",
        "Gives everything known about one of the reader's books: its description, series, tags, collections, rating, length, where " +
            "they are in it and when it was added. Use it when a question needs more than the book's title and author.",
        org.json.JSONObject().put("type", "object").put(
            "properties",
            org.json.JSONObject().put("title", org.json.JSONObject().put("type", "string").put("description", "The book's title, or as much of it as you know.")),
        ).put("required", org.json.JSONArray(listOf("title"))),
        doing = { args -> args.optString("title").trim().takeIf { it.isNotEmpty() }?.let { tr("Looking at “{0}”…", it) } ?: tr("Looking through your books…") },
        run = { args ->
            val asked = args.optString("title").trim()
            val found = findTitle(books, asked)
            if (found.isEmpty()) "No book in the library is called “$asked”. Use find_books to look for it."
            else found.joinToString("\n\n") { b ->
                buildString {
                    append(line(b).removePrefix("- "))
                    b.about?.invoke()?.takeIf { it.isNotBlank() }?.let { append('\n').append(it.trim()) }
                }
            }
        },
    )

    /** The books called [asked]: the one with just that title, else those whose titles have it, else those sharing most of its words (two at most). */
    internal fun findTitle(books: List<Shelved>, asked: String): List<Shelved> {
        fun fold(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val want = fold(asked)
        if (want.isEmpty()) return emptyList()
        val wanted = want.joinToString(" ")
        books.filter { fold(it.title).joinToString(" ") == wanted }.takeIf { it.isNotEmpty() }?.let { return it.take(2) }
        books.filter { fold(it.title).joinToString(" ").contains(wanted) }.takeIf { it.isNotEmpty() }?.let { return it.take(2) }
        val scored = books.map { b -> b to fold(b.title).toSet().let { t -> want.count { it in t } } }.filter { it.second * 2 > want.size }
        return scored.sortedByDescending { it.second }.take(2).map { it.first }
    }

    private const val READING = "reading"
    private const val FINISHED = "finished"
    private const val NOT_STARTED = "not started"
    private const val NEXT_IN_SERIES = "next in series"
    private const val RECENTLY_READ = "recently read"
    private const val RECENTLY_ADDED = "recently added"

    /**
     * Answers [question] about the reader's library, whose [books] are given with the ones on the [screen] first:
     * told them all ([listAll]), or told only of the ones the question names, with a way to look through the rest.
     * [web] are the tools for looking things up online, where the user lets it. [history] is the conversation so
     * far, and gets this question and its answer added.
     */
    fun answer(
        engine: AiEngine, history: MutableList<AiMessage>, question: String, books: List<Shelved>, answerIn: String,
        instructions: String = "", screen: String = "", listAll: Boolean = true, web: List<AiTool> = emptyList(),
        onProgress: (Float) -> Unit = {}, onDoing: (String) -> Unit = {}, onTake: () -> Unit = {}, onText: (String) -> Unit,
    ): AiEnd {
        val (system, listed, tools) = setting(engine, books, screen, answerIn, instructions, listAll, web)
        val asked = Prompts.libraryQuestion(question, matching(books, listed, question, minOf(600, engine.contextTokens / 8), engine::countTokens))
        return converse(engine, history, system, asked, question, tools, onProgress, onDoing, onTake, onText)
    }

    /**
     * Answers [question] from what the model knows, without being shown anything: for a question asked in a
     * book ([title] by [author]) with the reading of it turned off. [web]: as for [answer].
     */
    fun plain(
        engine: AiEngine, history: MutableList<AiMessage>, question: String, title: String, author: String?, answerIn: String,
        instructions: String = "", web: List<AiTool> = emptyList(), onProgress: (Float) -> Unit = {}, onDoing: (String) -> Unit = {},
        onTake: () -> Unit = {}, onText: (String) -> Unit,
    ): AiEnd {
        val tools = if (engine.canUseTools) web else emptyList()
        return converse(
            engine, history, Prompts.plainSystem(title, author, answerIn, instructions, tools.isNotEmpty()), AiMessage.user("Question: " + question.trim()),
            question, tools, onProgress, onDoing, onTake, onText,
        )
    }

    /** What's read ahead for a question in a book with the reading of it turned off, and the tools it'll be offered. */
    fun plainAhead(
        engine: AiEngine, history: MutableList<AiMessage>, title: String, author: String?, answerIn: String, instructions: String = "",
        web: List<AiTool> = emptyList(),
    ): Pair<List<AiMessage>, List<AiTool>> {
        val tools = if (engine.canUseTools) web else emptyList()
        val system = Prompts.plainSystem(title, author, answerIn, instructions, tools.isNotEmpty())
        return (listOf(system) + BookAi.fitHistory(engine, system, history, AHEAD_ROOM)) to tools
    }

    private fun converse(
        engine: AiEngine, history: MutableList<AiMessage>, system: AiMessage, asked: AiMessage, question: String, tools: List<AiTool>,
        onProgress: (Float) -> Unit, onDoing: (String) -> Unit, onTake: () -> Unit, onText: (String) -> Unit,
    ): AiEnd {
        BookAi.fitHistory(engine, system, history, engine.countTokens(asked.content))
        val said = StringBuilder()
        val end = if (tools.isEmpty()) engine.generate(listOf(system) + history + asked, ANSWER, 0.5f, onProgress) { said.append(it); onText(it) }
        else ToolChat.answer(engine, listOf(system) + history + asked, tools, ANSWER, 0.5f, onProgress, onDoing, { said.clear(); onTake() }) { said.append(it); onText(it) }
        if (end == AiEnd.DONE || end == AiEnd.LENGTH) {
            history += AiMessage.user("Question: " + question.trim())
            history += AiMessage.assistant(cleanAnswer(said.toString()))
        }
        return end
    }
}
