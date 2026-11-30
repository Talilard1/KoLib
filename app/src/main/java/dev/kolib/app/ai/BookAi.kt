package dev.kolib.app.ai

import dev.kolib.app.log.AppLog

/** What KoLib asks a model about a book: a word's meaning where it's used, a chapter's summary, and questions. */
object BookAi {

    /** What the reader is reading, as far as it bears on an answer. */
    class Book(val title: String, val author: String?, val language: String?, val about: String? = null, val series: String? = null)

    /** The words selected are a word or a short phrase to define, not a passage to put in plain words. */
    fun isPhrase(text: String): Boolean = text.trim().split(Regex("\\s+")).size <= 4

    /**
     * What [word] means in [sentence]; or, for more than a few words, the passage in plain words. [known]: what it is in
     * the story so far, where Lore has said (a name, told as the story has it).
     */
    fun explain(engine: AiEngine, word: String, sentence: String, book: Book, answerIn: String, onProgress: (Float) -> Unit, known: String = "", onText: (String) -> Unit): AiEnd {
        val messages = explaining(word, sentence, book, answerIn, known)
        // Room for the meaning, and for what it means here with what the sentence is saying; a passage's own way of
        // being put has no form to end at.
        return if (isPhrase(word.trim().replace(Regex("\\s+"), " "))) {
            until(engine, messages, 240, 0.2f, onProgress, Prompts::lookUpWhole, { Prompts.readLookUp(it).let { l -> l.meaning + "\n" + l.here } }, "Look up", onText)
        } else engine.generate(messages, 240, 0.2f, onProgress, onText)
    }

    /**
     * Has [engine] answer [messages], ending it as soon as the answer is [whole] by the form it was asked for, or has
     * what it's to show ([shown]) and has gone on a while adding nothing to it. A model can go on past the form,
     * writing what's never shown (more lines, spaces, its own marks), and that time is only wasted: the answer is
     * there. Ended so, it's DONE. What was written past what's shown is noted in the log ([what]).
     */
    fun until(
        engine: AiEngine, messages: List<AiMessage>, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit,
        whole: (String) -> Boolean, shown: (String) -> String, what: String, onText: (String) -> Unit,
    ): AiEnd {
        val said = StringBuilder()
        var ended = false
        var last = ""
        var same = 0
        val from = System.nanoTime()
        var first = 0L
        var latest = from
        val end = engine.generate(messages, maxTokens, temperature, onProgress) { piece ->
            if (!ended) {
                latest = System.nanoTime()
                if (first == 0L && piece.isNotBlank()) first = latest
                said.append(piece)
                onText(piece)
                val text = said.toString()
                val now = shown(text)
                same = if (now == last) same + 1 else 0
                last = now
                if (whole(text) || (same >= STALE && whole(text + "\n"))) {
                    ended = true
                    engine.stop()
                }
            }
        }
        val over = System.nanoTime()
        val text = said.toString()
        val past = cleanAnswer(text).length - shown(text).trim().length
        fun s(nanos: Long) = "%.1f".format(java.util.Locale.ROOT, nanos / 1e9)
        val timing = "in ${s(over - from)} s (the first of it at ${if (first == 0L) "-" else s(first - from)} s, the last ${s(over - latest)} s before the end)"
        AppLog.i("AI", "$what: wrote ${text.length} characters, $past past what's shown, $timing; ${if (ended) "ended once whole" else end.name.lowercase()}")
        return if (ended && end == AiEnd.CANCELLED) AiEnd.DONE else end
    }

    /** How many pieces in a row a model may add nothing to be shown, once its answer's whole, before it's ended. */
    private const val STALE = 8

    /** What [explain] asks the model: kept, to carry on from. */
    fun explaining(word: String, sentence: String, book: Book, answerIn: String, known: String = ""): List<AiMessage> {
        val w = word.trim().replace(Regex("\\s+"), " ")
        return if (isPhrase(w)) Prompts.lookUp(w, sentence.ifBlank { w }, book.title, book.author, answerIn, known)
        else Prompts.passage(w.take(1500), book.title, book.author, answerIn)
    }

    /**
     * A Lore conversation: what the model's been asked about [term] (and, once it's answered, what it said), with the
     * places in the book and the chapters' notes it was given, so a question carrying on from it is only given new ones.
     */
    class LoreTalk(val term: String, val messages: List<AiMessage>, val places: Set<Long>, val notes: Set<String>) {
        /** This, with the model's [answer] to it: to carry on from. */
        fun answered(answer: String) = LoreTalk(term, messages + AiMessage.assistant(answer), places, notes)
    }

    /**
     * Who or what [term] is in the story so far (see Prompts.lore): asked, answered, and how the model ended.
     */
    fun lore(
        engine: AiEngine, term: String, read: List<Triple<Int, String, List<String>>>, chapter: String, percent: Int, book: Book,
        answerIn: String, readSpeed: Float?, notes: List<Pair<String, String>> = emptyList(), onText: (String) -> Unit,
    ): AiEnd = loreAnswer(engine, loreAsk(engine, term, read, chapter, percent, book, answerIn, readSpeed, notes).messages, onText)

    /** The model's lore answer to [messages] (see [loreAsk]): ended once it's whole. */
    fun loreAnswer(engine: AiEngine, messages: List<AiMessage>, onText: (String) -> Unit): AiEnd =
        until(engine, messages, LORE_ANSWER, 0.2f, {}, Prompts::loreWhole, { Prompts.readLore(it).toString() }, "Lore", onText)

    /**
     * What Lore asks the model about [term]. It's told from the places [term] comes up in [read] (what's been read: each
     * chapter's place in the book, its name and its paragraphs): as many as the model reads in about ten seconds
     * ([readSpeed], where that's known). Also from the [notes] on chapters read before that mention it. [chapter] and
     * [percent] say how far the reader is.
     *
     * With [before] (a conversation just had, about another name), it carries on from that: the model has read it
     * already, so it's given only the places and notes it wasn't given then, as many as there's room for. Where there's
     * no room left, it's asked afresh.
     */
    fun loreAsk(
        engine: AiEngine, term: String, read: List<Triple<Int, String, List<String>>>, chapter: String, percent: Int, book: Book,
        answerIn: String, readSpeed: Float?, notes: List<Pair<String, String>> = emptyList(), before: LoreTalk? = null,
    ): LoreTalk {
        val count = engine::countTokens
        val most = minOf(LORE_FOUND, engine.contextTokens / 3)
        val budget = (readSpeed?.let { (it * LORE_SECONDS).toInt() } ?: most).coerceIn(minOf(400, most), most)
        val story = Lore.story(read)
        val names = story.associate { it.first to it.second }
        // The notes on earlier chapters that speak of it.
        val about = Lore.pattern(term, anyCase = true)
        val speaking = notes.filter { about.containsMatchIn(it.second) }
        if (before != null) {
            val held = before.messages.sumOf { count(it.content) + 8 }
            val room = engine.contextTokens - held - LORE_ANSWER - LORE_ASKING
            if (room >= LORE_LEAST) {
                val found = if (term.isBlank()) emptyList() else Lore.passages(story, term, minOf(budget, room * 3 / 4), count).filter { at(it) !in before.places }
                val newNotes = speaking.filter { it.first !in before.notes }
                val noted = notesText(newNotes, minOf(LORE_NOTES, room / 4), count)
                val asked = Prompts.loreMore(term, passagesText(found, names), noted, worldOf(book))
                return LoreTalk(term, before.messages + asked, before.places + found.map { at(it) }, before.notes + newNotes.map { it.first })
            }
        }
        val found = if (term.isBlank()) emptyList() else Lore.passages(story, term, budget, count)
        val noted = notesText(speaking, minOf(LORE_NOTES, engine.contextTokens / 8), count)
        val where = (chapter.takeIf { it.isNotBlank() }?.let { "in the chapter “$it”, " } ?: "") + "$percent% of the way through the book"
        val messages = Prompts.lore(term, passagesText(found, names), noted, book.title, book.author, worldOf(book), where, answerIn)
        return LoreTalk(term, messages, found.map { at(it) }.toSet(), speaking.map { it.first }.toSet())
    }

    /** How long a lore answer can be. */
    const val LORE_ANSWER = 360

    /** [found], each chapter's passages under its name ([names]), in order. */
    private fun passagesText(found: List<BookText.Passage>, names: Map<Int, String>): String = buildString {
        var last = -1
        for (p in found) {
            if (p.chapter != last) {
                names[p.chapter]?.takeIf { it.isNotBlank() }?.let { append("[").append(it).append("]\n") }
                last = p.chapter
            }
            append(p.text).append('\n')
        }
    }.trim()

    /** A paragraph's place in the book as one number: its chapter's place and the paragraph in it. */
    private fun at(p: BookText.Passage): Long = p.chapter.toLong() * 1_000_000L + p.paragraph

    /** Where a book's story is set, as the model's told it when the book hasn't named a land yet: its series, or the book. */
    fun worldOf(book: Book): String = book.series?.takeIf { it.isNotBlank() }?.let { "the world of the “$it” series" } ?: "the world of “${book.title}”"

    /** How a summary is getting on: reading part [part] of [parts] of the chapter, or (part 0) writing it up. */
    class Stage(val part: Int, val parts: Int, val fraction: Float)

    /**
     * Summarises a chapter from its [paragraphs]. One long enough not to fit in the model is read in parts, notes
     * taken on each, and the summary written from the notes. [soFar]: the paragraphs are only what's been read.
     * Returns how it ended and the summary.
     */
    fun summarise(
        engine: AiEngine, paragraphs: List<String>, chapter: String, book: Book, soFar: Boolean, answerIn: String,
        onStage: (Stage) -> Unit, onText: (String) -> Unit,
    ): Pair<AiEnd, String> {
        val room = (engine.contextTokens - ANSWER - OVERHEAD).coerceIn(600, MOST_PART)
        val parts = BookText.chunks(paragraphs, room, engine::countTokens)
        if (parts.isEmpty()) return AiEnd.DONE to ""
        var source = parts[0]
        if (parts.size > 1) {
            val notes = StringBuilder()
            for ((i, part) in parts.withIndex()) {
                val said = StringBuilder()
                val end = engine.generate(
                    Prompts.chapterPart(part, chapter, book.title, i + 1, parts.size, answerIn), NOTES, 0.2f,
                    { onStage(Stage(i + 1, parts.size, it)) }, { said.append(it) },
                )
                if (end == AiEnd.CANCELLED || end == AiEnd.FAILED || end == AiEnd.TOO_LONG) return end to ""
                notes.append("Part ").append(i + 1).append(":\n").append(cleanAnswer(said.toString())).append("\n\n")
            }
            source = notes.toString().trim()
        }
        val out = StringBuilder()
        val end = engine.generate(
            Prompts.chapter(source, chapter, book.title, fromNotes = parts.size > 1, soFar = soFar, answerIn = answerIn), ANSWER, 0.3f,
            { if (parts.size == 1) onStage(Stage(1, 1, it)) else onStage(Stage(0, parts.size, it)) },
            { out.append(it); onText(it) },
        )
        return end to cleanAnswer(out.toString())
    }

    /** Where the reader is in the book, as a question asked there needs it. */
    class Place(
        /** What's been read: each chapter's place in the book, its name and its paragraphs (the last up to the end of the screen). */
        val chapters: List<Triple<Int, String, List<String>>>,
        /** The chapter the reader is in, by name, and how far through the book they are. */
        val chapter: String,
        val percent: Int,
        /** The text on the reader's screen now, when it's known. */
        val screen: String? = null,
        /** When the screen is known: what's been read up to the top of it, to tell what came just before it. */
        val beforeScreen: List<Triple<Int, String, List<String>>>? = null,
        /** Notes on chapters read before this one: their names, and the notes. */
        val notes: List<Pair<String, String>> = emptyList(),
        /** Words the reader picked out on the page to ask about. */
        val selected: String? = null,
    )

    /**
     * What the model is told about the book before any question: the instructions, where the reader is, notes on
     * the chapters before, the pages before the screen and the screen itself. It's the same for every question
     * asked on the same page, so the model keeps it read from one to the next (and can read it ahead).
     */
    fun context(engine: AiEngine, book: Book, place: Place, answerIn: String, instructions: String = "", online: Boolean = false): AiMessage {
        val count = engine::countTokens
        val ctx = engine.contextTokens
        val screen = place.screen?.takeIf { it.isNotBlank() }?.let { lastOf(it, minOf(SCREEN, ctx / 6), count) }
        val before = latest(place.beforeScreen ?: place.chapters, if (screen != null) BEFORE else LATEST, count)
        val notes = notesText(place.notes, minOf(NOTES_HELD, ctx / 5), count)
        return Prompts.chatSystem(book.title, book.author, place.chapter, place.percent, answerIn, book.about, instructions, notes, before, screen.orEmpty(), online)
    }

    /**
     * The conversation so far, as much of it as fits beside [system] with room left for a question of [question]
     * tokens and its answer: the oldest turns go first.
     */
    fun fitHistory(engine: AiEngine, system: AiMessage, history: MutableList<AiMessage>, question: Int): MutableList<AiMessage> {
        val count = engine::countTokens
        val room = engine.contextTokens - CHAT_ANSWER - 64
        fun size() = count(system.content) + history.sumOf { count(it.content) + 8 } + question + 16
        while (history.size >= 2 && size() > room) {
            history.removeAt(0)
            history.removeAt(0)
        }
        return history
    }

    /** What's read ahead while a question is typed: the book's context and the conversation so far, with room for a question. */
    fun ahead(
        engine: AiEngine, history: MutableList<AiMessage>, book: Book, place: Place, answerIn: String, instructions: String = "",
        searching: Boolean = false, web: List<AiTool> = emptyList(),
    ): Pair<List<AiMessage>, List<AiTool>> {
        val tools = tools(engine, place, searching, web)
        val system = context(engine, book, place, answerIn, instructions, web.isNotEmpty() && engine.canUseTools)
        return (listOf(system) + fitHistory(engine, system, history, AHEAD_ROOM)) to tools
    }

    /**
     * The tools a question about the book is asked with, where the model can use tools: looking through what's been
     * read of it ([searching]), and [web]'s for looking things up online. [onFound] hears the places it finds.
     */
    fun tools(
        engine: AiEngine, place: Place, searching: Boolean, web: List<AiTool>, onFound: (Found) -> Unit = {},
        nearest: ((String) -> List<BookText.Passage>)? = null,
    ): List<AiTool> =
        if (!engine.canUseTools) emptyList() else (if (searching) listOf(searchBook(place, engine, onFound, nearest)) else emptyList()) + web

    /**
     * Answers [question] in a conversation about the book, read where the reader is ([place]). [history] is the
     * conversation so far (after its first, system message), and gets this question and its answer added.
     */
    fun answer(
        engine: AiEngine, history: MutableList<AiMessage>, question: String, book: Book, place: Place, answerIn: String,
        readSpeed: Float?, onProgress: (Float) -> Unit, instructions: String = "", searching: Boolean = false,
        web: List<AiTool> = emptyList(), onFound: (Found) -> Unit = {}, onDoing: (String) -> Unit = {}, onTake: () -> Unit = {},
        nearest: ((String) -> List<BookText.Passage>)? = null, onText: (String) -> Unit,
    ): AiEnd {
        val count = engine::countTokens
        val tools = tools(engine, place, searching, web, onFound, nearest)
        val system = context(engine, book, place, answerIn, instructions, web.isNotEmpty() && engine.canUseTools)
        // As much more of the book as the model reads in a quarter of a minute, where that's known; a third of what it holds otherwise.
        val most = minOf(MOST_PASSAGES, engine.contextTokens / 3)
        val budget = (readSpeed?.let { (it * READ_SECONDS).toInt() } ?: most).coerceIn(minOf(500, most), most)
        val told = system.content
        val byWords = BookText.passages(place.chapters.map { it.first to it.third }, question, budget, count).filter { !told.contains(it.text.trim()) }
        // And by meaning, where that's on: the parts that answer it in other words.
        val byMeaning = nearest?.invoke(question).orEmpty().filter { !told.contains(it.text.trim()) }
        val found = if (byMeaning.isEmpty()) byWords else BookText.merge(byMeaning, byWords, budget, count)
        val names = place.chapters.associate { it.first to it.second }
        val passages = buildString {
            var last = -1
            for (p in found) {
                if (p.chapter != last) {
                    names[p.chapter]?.takeIf { it.isNotBlank() }?.let { append("[").append(it).append("]\n") }
                    last = p.chapter
                }
                append(p.text).append('\n')
            }
        }
        // Nothing in the book matches the question's words (it asks what just happened, say): more of what came before instead.
        val recent = if (found.isEmpty()) earlier(place.beforeScreen ?: place.chapters, budget, told, count) else ""
        val asked = Prompts.chatQuestion(question, passages.ifBlank { recent }, place.selected.orEmpty())
        fitHistory(engine, system, history, count(asked.content))
        val said = StringBuilder()
        val end = if (tools.isNotEmpty()) {
            ToolChat.answer(engine, listOf(system) + history + asked, tools, CHAT_ANSWER, 0.4f, onProgress, onDoing, { said.clear(); onTake() }) { said.append(it); onText(it) }
        } else {
            engine.generate(listOf(system) + history + asked, CHAT_ANSWER, 0.4f, onProgress) { said.append(it); onText(it) }
        }
        if (end == AiEnd.DONE || end == AiEnd.LENGTH) {
            history += asked
            history += AiMessage.assistant(cleanAnswer(said.toString()))
        }
        return end
    }

    /** A place in the book the model found: its chapter (by its place in the book, and its name) and paragraph, and its words. */
    data class Found(val chapter: Int, val name: String, val paragraph: Int, val text: String)

    /**
     * The model's way of looking through the book: passages about what it asks, from what's been read ([place]'s
     * chapters), never further on. [onFound] hears the places it found, for the reader to go to.
     */
    fun searchBook(place: Place, engine: AiEngine, onFound: (Found) -> Unit = {}, nearest: ((String) -> List<BookText.Passage>)? = null): AiTool = AiTool(
        "search_book",
        "Searches what the reader has read of this book so far (never further on) for passages about something: a name, a place, " +
            "an event, something said. Use it only when what you've been given doesn't answer the question. Returns the passages, with their chapters.",
        org.json.JSONObject().put("type", "object").put(
            "properties",
            org.json.JSONObject().put("words", org.json.JSONObject().put("type", "string").put("description", "Names and other words the passages would have")),
        ).put("required", org.json.JSONArray().put("words")),
        doing = { args -> dev.kolib.app.tr("Looking through the book for “{0}”…", args.optString("words").trim()) },
        run = { args ->
            val words = args.optString("words").trim()
            val count = engine::countTokens
            val room = minOf(1200, engine.contextTokens / 5)
            val byWords = BookText.passages(place.chapters.map { it.first to it.third }, words, room, count)
            val found = nearest?.invoke(words)?.takeIf { it.isNotEmpty() }?.let { BookText.merge(it, byWords, room, count) } ?: byWords
            if (found.isEmpty()) "Nothing about “$words” in what's been read so far." else {
                val names = place.chapters.associate { it.first to it.second }
                val keys = BookText.keywords(words)
                // The places the words are in (not the lines either side), for the reader to go to.
                found.filter { p -> keys.any { p.text.contains(it, ignoreCase = true) } }.take(3)
                    .forEach { onFound(Found(it.chapter, names[it.chapter].orEmpty(), it.paragraph, it.text)) }
                buildString {
                    var last = -1
                    for (p in found) {
                        if (p.chapter != last) {
                            names[p.chapter]?.takeIf { it.isNotBlank() }?.let { append("[").append(it).append("]\n") }
                            last = p.chapter
                        }
                        append(p.text).append('\n')
                    }
                }
            }
        },
    )

    /** Up to [mostTokens] of what was read before the part already [told], going back from it. */
    private fun earlier(chapters: List<Triple<Int, String, List<String>>>, mostTokens: Int, told: String, count: (String) -> Int): String {
        val paragraphs = story(chapters).flatMap { it.third }
        var end = paragraphs.size
        while (end > 0 && told.contains(paragraphs[end - 1].trim())) end--
        val out = ArrayList<String>()
        var held = 0
        for (i in end - 1 downTo 0) {
            val n = count(paragraphs[i]) + 1
            if (held + n > mostTokens) break
            out += paragraphs[i]
            held += n
        }
        return out.asReversed().joinToString("\n")
    }

    /** The end of [text], at most [mostTokens] of it, starting at a line. */
    private fun lastOf(text: String, mostTokens: Int, count: (String) -> Int): String {
        if (count(text) <= mostTokens) return text.trim()
        val lines = text.trim().lines()
        val out = ArrayList<String>()
        var held = 0
        for (l in lines.asReversed()) {
            val n = count(l) + 1
            if (held + n > mostTokens) break
            out += l
            held += n
        }
        return out.asReversed().joinToString("\n")
    }

    /** Notes on earlier chapters, the latest kept where they don't all fit in [mostTokens]: "[Chapter] note" a line. */
    fun notesText(notes: List<Pair<String, String>>, mostTokens: Int, count: (String) -> Int): String {
        val out = ArrayList<String>()
        var held = 0
        for ((name, note) in notes.asReversed()) {
            val line = (if (name.isBlank()) "" else "[$name] ") + note.replace(Regex("\\s+"), " ").trim()
            val n = count(line) + 1
            if (held + n > mostTokens) break
            out += line
            held += n
        }
        if (out.isEmpty()) return ""
        val left = notes.size - out.size
        return (if (left > 0) "(Notes on the first $left chapters are left out.)\n" else "") + out.asReversed().joinToString("\n")
    }

    /**
     * A note on a chapter the reader has finished, for the model to remember the book by. A chapter too long to
     * read in one go is read in parts, and the note written from what each part says. Returns how it ended, and
     * the note.
     */
    fun note(engine: AiEngine, paragraphs: List<String>, chapter: String, book: Book): Pair<AiEnd, String> {
        val room = (engine.contextTokens - NOTE - OVERHEAD).coerceIn(600, MOST_PART)
        val parts = BookText.chunks(paragraphs, room, engine::countTokens)
        if (parts.isEmpty()) return AiEnd.DONE to ""
        var source = parts[0]
        if (parts.size > 1) {
            val notes = StringBuilder()
            for ((i, part) in parts.withIndex()) {
                val said = StringBuilder()
                val end = engine.generate(Prompts.chapterPart(part, chapter, book.title, i + 1, parts.size, "English"), NOTES, 0.2f, {}) { said.append(it) }
                if (end == AiEnd.CANCELLED || end == AiEnd.FAILED || end == AiEnd.TOO_LONG) return end to ""
                notes.append("Part ").append(i + 1).append(":\n").append(cleanAnswer(said.toString())).append("\n\n")
            }
            source = notes.toString().trim()
        }
        val out = StringBuilder()
        val end = engine.generate(Prompts.chapterNote(source, chapter, book.title, fromNotes = parts.size > 1), NOTE, 0.2f, {}) { out.append(it) }
        return end to cleanAnswer(out.toString())
    }

    /**
     * The pages the reader is on, and the story before them: not what's in front of it (an introduction, the
     * copyright page), which would be told of as if it were the book.
     */
    private fun story(chapters: List<Triple<Int, String, List<String>>>) =
        chapters.filterIndexed { i, c -> i == chapters.lastIndex || !BookText.frontMatter(c.second) }

    /** The last lines read: up to [mostTokens] tokens' worth of the paragraphs just before where the reader is. */
    fun latest(chapters: List<Triple<Int, String, List<String>>>, mostTokens: Int, count: (String) -> Int): String {
        val out = ArrayList<String>()
        var held = 0
        loop@ for ((_, _, paragraphs) in story(chapters).asReversed()) {
            for (p in paragraphs.asReversed()) {
                val n = count(p) + 1
                if (held + n > mostTokens) break@loop
                out += p
                held += n
            }
        }
        return out.asReversed().joinToString("\n")
    }

    private const val ANSWER = 420
    private const val NOTES = 220
    private const val NOTE = 170
    private const val NOTES_HELD = 1500
    private const val SCREEN = 1200
    private const val BEFORE = 260
    private const val AHEAD_ROOM = 300
    private const val OVERHEAD = 260
    private const val MOST_PART = 3000
    private const val CHAT_ANSWER = 320
    private const val LATEST = 220
    private const val MOST_PASSAGES = 1800
    private const val READ_SECONDS = 15f
    private const val LORE_FOUND = 1600
    private const val LORE_ASKING = 200
    private const val LORE_LEAST = 300
    private const val LORE_NOTES = 400
    private const val LORE_SECONDS = 10f
}
