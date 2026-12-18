package dev.kolib.app.ai

import dev.kolib.app.dict.Dictionaries
import dev.kolib.app.epub.BookStructure
import dev.kolib.app.epub.EpubFile
import dev.kolib.app.epub.EpubFileFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What a book is really about, worked out ahead of the reader: its gist, with no spoilers or with only minor ones,
 * and a description of it for its details. The model never reads the end of the story, so it can't give the end
 * away: it reads the start, dips into the rest up to well before the end, and its notes on what it reads further in
 * are kept to what may be told.
 */
object ReadAhead {

    /** How much the gist may give away. Major spoilers are never one of them. */
    enum class Spoilers { NONE, MINOR }

    /** The ways a description can be written, and what the model is told for each. */
    enum class Style(val asked: String) {
        BACK_COVER("like the blurb on the back of a book: draw the reader in, and end on a hook that makes them want to read on. About 100 to 150 words."),
        PLAIN("in plain, clear, everyday words: say simply what the book is about and what kind of book it is. About 80 to 120 words."),
        SHORT("in two or three sentences, at most 60 words."),
        LITERARY("in rich, graceful literary prose, as a literary publisher would: vivid, but never overdone. About 100 to 150 words."),
        GRIPPING("in tense, punchy, dramatic prose that builds suspense: short sentences and strong verbs. About 80 to 130 words."),
        LIGHT("in a light, warm, playful voice with a touch of humour. About 80 to 120 words."),
        ;

        companion object {
            fun of(name: String?): Style = entries.firstOrNull { it.name == name } ?: BACK_COVER
        }
    }

    /** A part of a book (a chapter, or what's round the story): its name and its paragraphs. */
    class Chapter(val name: String, val paragraphs: List<String>)

    /** A piece of the story to read: its text, how far through the story it starts (0 to 1), and whether it's from the start. */
    class Piece(val text: String, val at: Float, val opening: Boolean)

    /** How far into the story the no-spoilers gist and the description read. */
    const val NONE_LIMIT = 0.6f

    /** How far into the story the gist with minor spoilers reads: its last quarter, where it ends, never. */
    const val MINOR_LIMIT = 0.75f

    /** How many pieces are read from the very start of the story, one after another. */
    const val OPENING = 2

    /** How many pieces are read at most, the opening ones with them: on a phone each takes a while. */
    const val MOST = 6

    /** A piece counts as the story's opening only this far in. */
    private const val OPENING_UNTIL = 0.2f

    /** How long a gist can be, a description, and the notes on a piece. */
    const val GIST = 420
    const val DESCRIPTION = 320
    const val NOTES = 220
    private const val OVERHEAD = 260
    private const val MOST_PIECE = 3000

    /** How far into the story may be read for [spoilers]. */
    fun limit(spoilers: Spoilers): Float = if (spoilers == Spoilers.MINOR) MINOR_LIMIT else NONE_LIMIT

    /** The story in [chapters]: without what's round it (the title page, contents, acknowledgements...), and none empty. */
    fun story(chapters: List<Chapter>): List<Chapter> {
        val withText = chapters.filter { c -> c.paragraphs.any { it.isNotBlank() } }
        return withText.filterNot { BookText.frontMatter(it.name) }.ifEmpty { withText }
    }

    /** How long the story in [chapters] is, in characters: a book's text changing (edited) is read afresh. */
    fun length(chapters: List<Chapter>): Int = story(chapters).sumOf { c -> c.paragraphs.sumOf { it.length + 1 } }

    /**
     * The pieces of [chapters]' story to read, each of at most [mostTokens] tokens as [count] counts them: [opening]
     * pieces from its start, then pieces spread evenly after them up to [limit] of the way through, never past it.
     * [most] in all.
     */
    fun pieces(
        chapters: List<Chapter>, limit: Float, mostTokens: Int, count: (String) -> Int, most: Int = MOST, opening: Int = OPENING,
    ): List<Piece> {
        val paragraphs = story(chapters).flatMap { c -> c.paragraphs.filter { it.isNotBlank() } }
        if (paragraphs.isEmpty()) return emptyList()
        val starts = LongArray(paragraphs.size)
        var at = 0L
        paragraphs.forEachIndexed { i, p ->
            starts[i] = at
            at += p.length + 1
        }
        val total = at.toFloat()
        val end = (at * limit).toLong()
        // Only paragraphs that end before the limit (and the first, whatever its length).
        val allowed = paragraphs.indices.filter { i -> i == 0 || starts[i] + paragraphs[i].length + 1 <= end }
        val allowedChars = allowed.sumOf { paragraphs[it].length + 1L }
        // How many characters fill a piece, from how the start of the book counts.
        val sample = paragraphs.take(40).joinToString("\n")
        val perToken = sample.length.toFloat() / count(sample).coerceAtLeast(1)
        val window = (mostTokens * perToken).toLong().coerceAtLeast(200)

        fun piecesFrom(indices: List<Int>): List<Pair<String, Int>> {
            // Each chunk with the paragraph it starts at.
            val out = ArrayList<Pair<String, Int>>()
            var from = 0
            for (chunk in BookText.chunks(indices.map { paragraphs[it] }, mostTokens, count)) {
                out += chunk to indices[from.coerceAtMost(indices.lastIndex)]
                // The next chunk starts after the paragraphs this one took (near enough: a long one cut in sentences counts once).
                var taken = 0
                while (from < indices.size && taken < chunk.length) {
                    taken += paragraphs[indices[from]].length + 1
                    from++
                }
            }
            return out
        }

        fun piece(chunk: Pair<String, Int>, first: Boolean): Piece {
            val where = starts[chunk.second] / total
            return Piece(chunk.first, where, first || where < OPENING_UNTIL)
        }

        // A short story: all of what may be read, or as much as there's time for, spread out.
        if (allowedChars <= window * most) {
            val all = piecesFrom(allowed)
            if (all.size <= most) return all.mapIndexed { i, c -> piece(c, i == 0) }
            val first = all.take(opening)
            val rest = all.drop(opening)
            val left = most - first.size
            val spread = (0 until left).map { k -> rest[((k + 0.5f) * rest.size / left).toInt().coerceAtMost(rest.lastIndex)] }.distinct()
            return (first + spread).mapIndexed { i, c -> piece(c, i == 0) }
        }

        // The start, read through.
        val start = allowed.takeWhile { starts[it] < window * opening }.ifEmpty { listOf(allowed.first()) }
        val first = piecesFrom(start).take(opening)
        val openEnd = starts[start.last()] + paragraphs[start.last()].length + 1
        // Then pieces from evenly through the rest of what may be read.
        val left = most - first.size
        val out = first.mapIndexed { i, c -> piece(c, i == 0) }.toMutableList()
        val span = end - openEnd
        if (left <= 0 || span <= 0) return out
        var lastUsed = start.last()
        for (k in 0 until left) {
            val centre = openEnd + (span * (k + 0.5f) / left).toLong()
            val from = (centre - window / 2).coerceIn(openEnd, (end - window).coerceAtLeast(openEnd))
            val indices = allowed.filter { it > lastUsed && starts[it] >= from }.let { after ->
                var chars = 0L
                after.takeWhile { i -> (chars < window).also { chars += paragraphs[i].length + 1 } }
            }
            if (indices.isEmpty()) continue
            val chunk = piecesFrom(indices).firstOrNull() ?: continue
            out += piece(chunk, false)
            lastUsed = indices.last()
        }
        return out
    }

    /** A book's chapters, read from its EPUB [file] (the reader isn't open). */
    fun chaptersOf(file: File): List<Chapter> = EpubFile.open(file).use { epub ->
        val files = EpubFileFiles(epub)
        BookStructure(files).chapters.filter { it.linear }.map { c ->
            Chapter(c.title, files.text(c.path)?.let { BookText.paragraphs(it) } ?: emptyList())
        }
    }

    /** How the reading is getting on: piece [part] of [parts], or (part 0) writing it up. */
    class Stage(val part: Int, val parts: Int, val fraction: Float)

    /**
     * Notes on [chapters]' story for [spoilers]: on its start, and on pieces further in, kept to what [spoilers] lets
     * them say. In English, for the model to read. Returns how it ended and the notes (blank if there's no story).
     */
    fun notes(engine: AiEngine, chapters: List<Chapter>, book: BookAi.Book, spoilers: Spoilers, onStage: (Stage) -> Unit): Pair<AiEnd, String> {
        val room = (engine.contextTokens - NOTES - OVERHEAD).coerceIn(600, MOST_PIECE)
        val pieces = pieces(chapters, limit(spoilers), room, engine::countTokens)
        if (pieces.isEmpty()) return AiEnd.DONE to ""
        val notes = StringBuilder()
        for ((i, p) in pieces.withIndex()) {
            val percent = (p.at * 100).toInt()
            val said = StringBuilder()
            val asked = if (p.opening) Prompts.aheadOpening(p.text, book.title, book.author, percent)
            else Prompts.aheadFurther(p.text, book.title, book.author, percent, spoilers)
            val end = engine.generate(asked, NOTES, 0.2f, { onStage(Stage(i + 1, pieces.size, it)) }, { said.append(it) })
            if (end == AiEnd.CANCELLED || end == AiEnd.FAILED || end == AiEnd.TOO_LONG) return end to ""
            val text = cleanAnswer(said.toString())
            if (text.isNotBlank()) notes.append(if (p.opening) "From the start" else "From about $percent% of the way in").append(":\n").append(text).append("\n\n")
        }
        return AiEnd.DONE to notes.toString().trim()
    }

    /** What's said about [book] online, for a gist or a description: the start of each page found, kept short. */
    fun online(book: BookAi.Book, search: (String) -> List<WebLookup.Found>): String? {
        val query = listOf(book.title, book.author.orEmpty(), "book").filter { it.isNotBlank() }.joinToString(" ")
        val found = runCatching { search(query) }.getOrDefault(emptyList())
        return found.mapNotNull { f -> f.text.replace(Regex("\\s+"), " ").trim().take(ONLINE_EACH).takeIf { it.isNotBlank() }?.let { "${f.title}: $it" } }
            .joinToString("\n\n").ifBlank { null }
    }

    private const val ONLINE_EACH = 600

    /** [about] and [online] cut to fit beside the notes in the model's room. */
    private fun fitted(engine: AiEngine, text: String?, share: Int, most: Int): String? =
        text?.takeIf { it.isNotBlank() }?.let { WebLookup.fit(it, minOf(most, engine.contextTokens / share), engine::countTokens) }

    /**
     * The gist of [book]'s story, from [notes] (see [notes]), its own description ([BookAi.Book.about]) and what's
     * said online ([online]), told as [spoilers] allows, in [answerIn] (a language's English name).
     */
    fun gist(
        engine: AiEngine, notes: String, book: BookAi.Book, spoilers: Spoilers, answerIn: String, online: String?,
        onStage: (Stage) -> Unit, onText: (String) -> Unit, temperature: Float = 0.3f,
    ): Pair<AiEnd, String> {
        val asked = Prompts.aheadGist(
            WebLookup.fit(notes, engine.contextTokens / 2, engine::countTokens), book.title, book.author,
            fitted(engine, book.about, 8, 300), fitted(engine, online, 6, 500), spoilers, answerIn,
        )
        val out = StringBuilder()
        val end = engine.generate(asked, GIST, temperature, { onStage(Stage(0, 0, it)) }, { out.append(it); onText(it) })
        return end to cleanAnswer(out.toString())
    }

    /**
     * A description of [book] for its details, written [style], giving nothing away: from [notes] (read with no
     * spoilers), the description it has now ([BookAi.Book.about]) and what's said online ([online]). With [firstPerson],
     * told by the book's main character in their own voice, or by [voice], one of its characters, where it's given.
     */
    fun describe(
        engine: AiEngine, notes: String, book: BookAi.Book, style: Style, answerIn: String, online: String?,
        onStage: (Stage) -> Unit, onText: (String) -> Unit, temperature: Float = 0.7f, firstPerson: Boolean = false, voice: String? = null,
    ): Pair<AiEnd, String> {
        val asked = Prompts.describe(
            WebLookup.fit(notes, engine.contextTokens / 2, engine::countTokens), book.title, book.author,
            fitted(engine, book.about, 8, 300), fitted(engine, online, 6, 500), style, answerIn, firstPerson, voice,
        )
        val out = StringBuilder()
        val end = engine.generate(asked, DESCRIPTION, temperature, { onStage(Stage(0, 0, it)) }, { out.append(it); onText(it) })
        return end to tidy(out.toString(), book.title)
    }

    /**
     * The main characters of [book]'s story, from [notes] on its start (read with no spoilers): one name a line, the
     * most important first, or [NO_CHARACTERS] where the book has none (a book of fact).
     */
    fun characters(engine: AiEngine, notes: String, book: BookAi.Book, onStage: (Stage) -> Unit): Pair<AiEnd, String> {
        val asked = Prompts.characters(WebLookup.fit(notes, engine.contextTokens / 2, engine::countTokens), book.title, book.author)
        val out = StringBuilder()
        val end = engine.generate(asked, CHARACTERS, 0.2f, { onStage(Stage(0, 0, it)) }, { out.append(it) })
        val names = characterNames(cleanAnswer(out.toString()))
        return end to (names.joinToString("\n").ifEmpty { NO_CHARACTERS })
    }

    /** What [characters] keeps for a book with no characters to tell its description. */
    const val NO_CHARACTERS = "-"

    private const val CHARACTERS = 120

    /** A line that leads into the list rather than naming anyone: "Here are the main characters", "The characters in the book". */
    private val LEAD_IN = Regex("""(?i)^(?:here(?:'s|’s| is| are)|these are|sure|okay|ok|certainly|the (?:main |key )?characters)(?:[\s,.!]|$)|(?<!\p{L})characters?(?:[\s.!]|$)""")

    /**
     * The names in a list of characters as a model wrote it: without numbers, bullets, what it says about each
     * ("Harry, a boy who…") and anything that isn't a name. At most eight, each once.
     */
    fun characterNames(text: String): List<String> = text.lines().asSequence()
        // A line ending in a colon heads the list ("Here are the main characters:"); it isn't one.
        .filterNot { it.trim().endsWith(":") }
        .map { line ->
            var n = line.trim().replace(Regex("""^(?:[-*•·]+|\d+[.)]|\(\d+\))\s*"""), "")
            n = n.replace(Regex("[*_\"“”]"), "")
            n = n.split(Regex("""\s[-–—:]\s|:\s|\s\(|,\s""")).first()
            n.trim().trimEnd('.', ',', ';', ':').trim()
        }
        .filter { n ->
            n.length in 1..40 && n.any { it.isLetter() } && n.split(' ').size <= 5 &&
                !n.equals("none", ignoreCase = true) && n != NO_CHARACTERS && !n.lowercase().startsWith("main characters") &&
                !LEAD_IN.containsMatchIn(n)
        }
        .distinctBy { it.lowercase() }
        .take(8)
        .toList()

    /** A description as the model wrote it, without what's round it: a heading of the book's name, a "Description:" label. */
    fun tidy(text: String, title: String): String {
        val lines = cleanAnswer(text).lines().toMutableList()
        fun plain(s: String) = s.replace(Regex("[*#_\"“”]"), "").trim().trimEnd(':').trim()
        while (lines.isNotEmpty()) {
            val first = plain(lines.first())
            if (first.isEmpty() || first.equals(title.trim(), ignoreCase = true) ||
                first.matches(Regex("(?i)(book )?description|blurb|here'?s?’?s? (a|the) .*description.*|here is (a|the) .*description.*"))
            ) lines.removeAt(0) else break
        }
        val first = lines.firstOrNull()
        if (first != null) lines[0] = first.replace(Regex("(?i)^\\s*\\**description\\**\\s*:\\s*"), "")
        return lines.joinToString("\n").trim()
    }
    /**
     * What [write] would give at once for [book] and [kind], kept from before, or null if it would have to be written.
     * Reads the book's chapters ([load]) for their length, so it's best called off the main thread's way.
     */
    suspend fun kept(hub: AiHub, store: SummaryStore, load: () -> List<Chapter>, book: BookAi.Book, spoilers: Spoilers, online: Boolean, kind: String): String? {
        val chapters = withContext(Dispatchers.Default) { load() }
        val length = length(chapters)
        if (length < LEAST) return null
        val key = store.key(book.title, book.author, "$kind:${spoilers.name}" + (if (online) ":online" else ""), length, hub.name(), hub.settings.value.explainIn)
        return store.get(key)
    }

    /** Looks a book up online: with the user's search key, in a language (its code), for a query. Changed in tests. */
    @Volatile
    var search: (String, String, String) -> List<WebLookup.Found> = { key, language, query -> WebLookup(key, language).search(query, 3) }

    /** Too little of a story to read ahead or describe, in characters. */
    const val LEAST = 1500

    /** What the reading's doing, for the window to say. */
    sealed interface Step {
        data object Online : Step
        data object Opening : Step
        data class Reading(val part: Int, val parts: Int, val fraction: Float) : Step
        data class Writing(val fraction: Float) : Step
    }

    /** How a gist or a description came out. */
    sealed interface Outcome {
        data class Written(val text: String) : Outcome
        data object TooLittle : Outcome
        data object TooLong : Outcome
        data object Stopped : Outcome
        /** [why]: the model's own error, if it gave one. */
        data class Failed(val why: String?) : Outcome
    }

    /**
     * A gist or a description of [book] ([kind] says which, and how it's written): the one written before, unless
     * [fresh], or one written now by [write] from notes on the story in the chapters [load] gives. The notes are kept,
     * so writing it again (or the other) needs only the writing. [online]: what's said about the book online is
     * looked up first and given to [write]. [onStep] hears how it's getting on.
     */
    suspend fun write(
        hub: AiHub, store: SummaryStore, load: () -> List<Chapter>, book: BookAi.Book, spoilers: Spoilers, online: Boolean,
        kind: String, fresh: Boolean, onStep: (Step) -> Unit,
        write: (AiEngine, String, String?, (Stage) -> Unit) -> Pair<AiEnd, String>,
    ): Outcome {
        val chapters = withContext(Dispatchers.Default) { load() }
        val length = length(chapters)
        if (length < LEAST) return Outcome.TooLittle
        val settings = hub.settings.value
        val answerIn = settings.explainIn
        val model = hub.name()
        val key = store.key(book.title, book.author, "$kind:${spoilers.name}" + (if (online) ":online" else ""), length, model, answerIn)
        if (!fresh) store.get(key)?.let { return Outcome.Written(it) }
        val notesKey = store.key(book.title, book.author, "read ahead notes:${spoilers.name}", length, model, "en")
        val found = if (online) {
            onStep(Step.Online)
            withContext(Dispatchers.IO) { online(book) { q -> search(settings.searchKey, Dictionaries.code(answerIn), q) } }
        } else null
        onStep(Step.Opening)
        val (result, error) = hub.use { engine ->
            val notes = store.get(notesKey) ?: run {
                val (end, n) = notes(engine, chapters, book, spoilers) { onStep(Step.Reading(it.part, it.parts, it.fraction)) }
                if (end != AiEnd.DONE || n.isBlank()) return@use (end to "") to engine.lastError
                store.put(notesKey, n)
                n
            }
            write(engine, notes, found) { onStep(Step.Writing(it.fraction)) } to engine.lastError
        }
        val (end, text) = result
        return when {
            end == AiEnd.TOO_LONG -> Outcome.TooLong
            end == AiEnd.FAILED -> Outcome.Failed(error)
            end == AiEnd.CANCELLED -> Outcome.Stopped
            text.isBlank() -> Outcome.Failed(null)
            else -> Outcome.Written(text).also { store.put(key, text) }
        }
    }
}
