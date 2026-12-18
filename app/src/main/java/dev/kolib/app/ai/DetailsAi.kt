package dev.kolib.app.ai

import dev.kolib.app.dict.Dictionaries
import dev.kolib.app.epub.Isbn
import dev.kolib.app.epub.Names
import dev.kolib.app.library.SeriesNumbers
import dev.kolib.app.library.TitleFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

/** A book's details the AI can fill in. */
enum class DetailField { TITLE, AUTHORS, SERIES, TAGS, PUBLISHER, PUBLISHED, LANGUAGE, ISBN }

/**
 * The AI filling in a book's details: from what the book itself says (its title page, copyright page and
 * description), from what's known of it, and where it's looked up, from book sites and the web. Each detail it
 * gives is checked: a date must be a date, an ISBN must add up and be one it was given, a language a language.
 */
object DetailsAi {

    /** What's known of a book for the AI to go on: its details as they are now, and what's in it. */
    data class Known(
        val title: String,
        val authors: List<String> = emptyList(),
        val series: String? = null,
        val seriesNumber: String? = null,
        val tags: List<String> = emptyList(),
        val publisher: String? = null,
        val published: String? = null,
        val language: String? = null,
        val isbn: String? = null,
        /** Its description, as plain text. */
        val description: String? = null,
        /** The name of the file it came in, where that might say something ("Dust 03 - The Fall.epub"). */
        val fileName: String? = null,
        /** The start of the book's text: its title page, copyright page and the like. */
        val opening: String? = null,
        /** The tags already used in the library, to use where they fit. */
        val libraryTags: List<String> = emptyList(),
    )

    /** What's been found about a book beyond what it says itself: its records on book sites and what the web says. */
    data class Facts(val records: List<BookRecord> = emptyList(), val web: String? = null) {
        val isEmpty: Boolean get() = records.isEmpty() && web.isNullOrBlank()
    }

    /**
     * One detail, as the AI (or a book site) gives it. [text]: the title, publisher, date, language code or ISBN, or
     * the series' name ("" for not in a series); [list]: the authors or tags; [number]: the book's number in its
     * series. [from]: where it came from, a book site's name or [FROM_BOOK], or null for the AI.
     */
    data class Suggestion(
        val field: DetailField,
        val text: String = "",
        val list: List<String> = emptyList(),
        val number: Double? = null,
        val from: String? = null,
    )

    /** Where a detail came from when the book itself gives it (an ISBN on its copyright page). */
    const val FROM_BOOK = "book"

    /** Most tokens for the details' answer: a line each. */
    const val ANSWER = 260

    // ---- what the book says -----------------------------------------------------------------------------------

    /** The start of a book's text, for its title page and copyright page: at most [most] characters. */
    fun opening(chapters: List<ReadAhead.Chapter>, most: Int = 4000): String {
        val out = StringBuilder()
        for (c in chapters) {
            for (p in c.paragraphs) {
                if (out.length >= most) return out.toString().take(most)
                val line = p.trim()
                if (line.isNotEmpty()) out.append(line).append('\n')
            }
        }
        return out.toString().take(most).trim()
    }

    /** The ISBNs [text] gives that add up, in order: "ISBN 978-0-…", "ISBN-10: 0-…", "eISBN: …", "ISBN (ebook): …". */
    fun isbnsIn(text: String): List<String> =
        ISBN_IN_TEXT.findAll(text)
            .map { Isbn.normalize(it.groupValues[1]) }
            .filter { Isbn.isValid(it) }
            .distinct()
            .toList()

    // Written out rather than \b and \d: on Android those take in other scripts' letters and digits, so "书号ISBN" would
    // be no word boundary at all.
    private val ISBN_IN_TEXT = Regex(
        """(?i)(?<![A-Za-z0-9])(?:e-?)?ISBN(?:[- ]?1[03])?\s*(?:\([^)\n]{0,24}\))?\s*[:#：]?\s*((?:97[89][-\s]?)?(?:[0-9][-\s]?){9}[0-9X])(?![0-9A-Za-z])"""
    )

    /** Looks [known] up on book sites (with [lookup]) and the web (with [search]), for the AI. Never throws: what can't be reached is left out. */
    fun gather(known: Known, lookup: BookLookup, search: ((String) -> List<WebLookup.Found>)?): Facts {
        val isbn = known.isbn?.takeIf { Isbn.isValid(it) } ?: known.opening?.let { isbnsIn(it).firstOrNull() }
        val records = runCatching { lookup.find(known.title, known.authors, isbn) }.getOrDefault(emptyList())
        if (Thread.currentThread().isInterrupted) return Facts(records)
        val web = search?.let { s ->
            val query = listOf(known.title, BookLookup.realAuthors(known.authors).firstOrNull().orEmpty(), "book series publisher").filter { it.isNotBlank() }.joinToString(" ")
            runCatching { s(query) }.getOrDefault(emptyList())
                .mapNotNull { f -> f.text.replace(Regex("\\s+"), " ").trim().take(WEB_EACH).takeIf { it.isNotBlank() }?.let { "${f.title}: $it" } }
                .joinToString("\n\n").ifBlank { null }
        }
        return Facts(records, web)
    }

    private const val WEB_EACH = 500

    // ---- asking ---------------------------------------------------------------------------------------------------

    private fun line(field: DetailField, answerIn: String, libraryTags: List<String>): String = when (field) {
        DetailField.TITLE -> "Title: the book's own title as it's published, properly capitalised, without its series, its number in the series, " +
            "its author or anything from a file name"
        DetailField.AUTHORS -> "Authors: each author's full name, as the book gives it, separated by semicolons"
        DetailField.SERIES -> "Series: the name of the series it's in, then a vertical bar, then its number in the series, like: The Wheel of Time | 3. " +
            "If it isn't in a series, write: none"
        DetailField.TAGS -> "Tags: three to six genres or subjects a reader would shelve it under, separated by commas, in $answerIn" +
            (if (libraryTags.isEmpty()) "" else ". Use the library's own tags where they fit: " + libraryTags.take(40).joinToString(", "))
        DetailField.PUBLISHER -> "Publisher: the publisher of this edition"
        DetailField.PUBLISHED -> "Published: when the book was first published, as a year or as YYYY-MM-DD"
        DetailField.LANGUAGE -> "Language: the language it's written in, as a two-letter code like en or fr"
        DetailField.ISBN -> "ISBN: the ISBN of this edition, only if one is given above"
    }

    /** The label a field's line starts with in the answer. */
    private fun label(field: DetailField) = when (field) {
        DetailField.TITLE -> "Title"
        DetailField.AUTHORS -> "Authors"
        DetailField.SERIES -> "Series"
        DetailField.TAGS -> "Tags"
        DetailField.PUBLISHER -> "Publisher"
        DetailField.PUBLISHED -> "Published"
        DetailField.LANGUAGE -> "Language"
        DetailField.ISBN -> "ISBN"
    }

    /** What [known] and [facts] say of the book, cut to fit [engine]'s room ([fit] does the cutting). */
    fun sources(known: Known, facts: Facts, fit: (String, Int) -> String): String {
        val now = listOfNotNull(
            "Title: ${known.title}",
            known.authors.takeIf { it.isNotEmpty() }?.let { "Authors: ${it.joinToString("; ")}" },
            known.series?.takeIf { it.isNotBlank() }?.let { "Series: $it" + (known.seriesNumber?.takeIf { n -> n.isNotBlank() }?.let { n -> " | $n" } ?: "") },
            known.tags.takeIf { it.isNotEmpty() }?.let { "Tags: ${it.joinToString(", ")}" },
            known.publisher?.takeIf { it.isNotBlank() }?.let { "Publisher: $it" },
            known.published?.takeIf { it.isNotBlank() }?.let { "Published: $it" },
            known.language?.takeIf { it.isNotBlank() }?.let { "Language: $it" },
            known.isbn?.takeIf { it.isNotBlank() }?.let { "ISBN: $it" },
        ).joinToString("\n")
        val parts = ArrayList<String>()
        parts += "What the library has for it now (it may be wrong or missing):\n$now"
        known.fileName?.takeIf { it.isNotBlank() }?.let { parts += "The book's file is called: $it" }
        known.opening?.takeIf { it.isNotBlank() }?.let { parts += "The start of the book (its title page, copyright page and the like):\n" + fit(it, 700) }
        known.description?.takeIf { it.isNotBlank() }?.let { parts += "Its description:\n" + fit(it, 250) }
        if (facts.records.isNotEmpty()) parts += "What book sites say of it:\n" + fit(BookLookup.describe(facts.records), 600)
        facts.web?.takeIf { it.isNotBlank() }?.let { parts += "Found on the web:\n" + fit(it, 500) }
        return parts.joinToString("\n\n")
    }

    /** Asks for [fields] of the book [known] and [facts] tell of, a line each. Tags are asked for in [answerIn]. */
    fun prompt(known: Known, facts: Facts, fields: Collection<DetailField>, answerIn: String, fit: (String, Int) -> String = { s, _ -> s }): List<AiMessage> =
        listOf(
            AiMessage.system(
                "You fill in the details of books for a reader's library. Use what you're given, and what you know for certain about " +
                    "well-known books. Where you aren't sure of a detail, leave its line out rather than guess. Answer only with the lines asked for, no preamble."
            ),
            AiMessage.user(
                sources(known, facts, fit) + "\n\n" +
                    "Give these details of the book, one a line, each starting with its label and a colon as shown, and leave out any you can't be sure of:\n" +
                    DetailField.entries.filter { it in fields }.joinToString("\n") { line(it, answerIn, known.libraryTags) }
            ),
        )

    /**
     * The details [engine] gives for [fields] of the book, each checked; where it gives none, or one that doesn't
     * hold up, what a book site says, where it says it. [temperature]: higher to try again for something different.
     */
    fun ask(
        engine: AiEngine, known: Known, facts: Facts, fields: Collection<DetailField>, answerIn: String,
        temperature: Float, onProgress: (Float) -> Unit,
    ): Pair<AiEnd, Map<DetailField, Suggestion>> {
        val room = engine.contextTokens
        val asked = prompt(known, facts, fields, answerIn) { text, most -> WebLookup.fit(text, minOf(most, room / 5), engine::countTokens) }
        val out = StringBuilder()
        val end = engine.generate(asked, ANSWER, temperature, onProgress) { out.append(it) }
        if (end == AiEnd.CANCELLED || end == AiEnd.FAILED || end == AiEnd.TOO_LONG) return end to emptyMap()
        val found = parse(cleanAnswer(out.toString()), fields, known, facts)
        return end to (fallback(known, facts, fields) + found)
    }

    // ---- reading the answer -----------------------------------------------------------------------------------

    /** A line of the answer: its label after anything before it ("1.", "- **"), then a colon and the detail. */
    private val ANSWER_LINE = Regex("""^[^\p{L}]*(title|authors?|series|tags?|publisher|published|language|isbn)\s*\**\s*[:：]\s*(.+)$""", RegexOption.IGNORE_CASE)

    /** The details in [answer], for [fields], each checked; those that don't hold up are left out. */
    fun parse(answer: String, fields: Collection<DetailField>, known: Known, facts: Facts): Map<DetailField, Suggestion> {
        val out = LinkedHashMap<DetailField, Suggestion>()
        for (raw in answer.lines()) {
            val m = ANSWER_LINE.find(raw.trim()) ?: continue
            val field = when (m.groupValues[1].lowercase()) {
                "title" -> DetailField.TITLE
                "author", "authors" -> DetailField.AUTHORS
                "series" -> DetailField.SERIES
                "tag", "tags" -> DetailField.TAGS
                "publisher" -> DetailField.PUBLISHER
                "published" -> DetailField.PUBLISHED
                "language" -> DetailField.LANGUAGE
                else -> DetailField.ISBN
            }
            if (field !in fields || field in out) continue
            val value = m.groupValues[2].replace(Regex("[*`]"), "").trim().trim('"', '“', '”').trim()
            check(field, value, known, facts)?.let { out[field] = it }
        }
        return out
    }

    /** [value] for [field], as it's kept, or null where it isn't one ("unknown", a date that isn't a date…). */
    fun check(field: DetailField, value: String, known: Known, facts: Facts): Suggestion? {
        val v = Names.normalizeSpace(value)
        val lower = v.lowercase().trimEnd('.')
        // Not in a series: a series of its own ("").
        if (field == DetailField.SERIES && lower in NO_SERIES) return Suggestion(field)
        if (v.isEmpty() || lower in UNKNOWN) return null
        return when (field) {
            DetailField.TITLE -> v.takeIf { it.length <= 200 }?.let { Suggestion(field, it) }
            DetailField.AUTHORS -> {
                val names = v.split(Regex("""\s*[;；、]\s*|\s+&\s+|\s+and\s+""")).map { Names.normalizeSpace(it).trim(',', '.', ' ') }
                    .filter { it.length in 2..80 && it.lowercase() !in UNKNOWN }.distinctBy { it.lowercase() }.take(8)
                names.takeIf { it.isNotEmpty() }?.let { Suggestion(field, list = it) }
            }
            DetailField.SERIES -> series(v)
            DetailField.TAGS -> {
                val have = known.libraryTags.associateBy { it.lowercase() }
                val tags = v.split(Regex("""\s*[,;，、；]\s*""")).map { t -> t.trim().trim('.', '#').trim() }
                    .filter { it.length in 2..40 && it.lowercase() !in UNKNOWN }
                    .map { have[it.lowercase()] ?: it.replaceFirstChar { c -> c.titlecase() } }
                    .distinctBy { it.lowercase() }.take(8)
                tags.takeIf { it.isNotEmpty() }?.let { Suggestion(field, list = it) }
            }
            DetailField.PUBLISHER -> v.takeIf { it.length <= 100 }?.let { Suggestion(field, it) }
            DetailField.PUBLISHED -> date(v)?.let { Suggestion(field, it) }
            DetailField.LANGUAGE -> language(v)?.let { Suggestion(field, it) }
            DetailField.ISBN -> {
                // Only one it was given: a model left to itself makes up ISBNs that add up.
                val isbn = Isbn.normalize(v)
                val given = (known.opening?.let { isbnsIn(it) }.orEmpty() + facts.records.mapNotNull { it.isbn?.let { i -> Isbn.normalize(i) } } +
                    listOfNotNull(known.isbn?.let { Isbn.normalize(it) })).toSet()
                isbn.takeIf { Isbn.isValid(it) && it in given }?.let { Suggestion(field, it) }
            }
        }
    }

    private val UNKNOWN = setOf("unknown", "not known", "not given", "none given", "n/a", "na", "-", "?", "unsure", "not sure", "not available")
    private val NO_SERIES = setOf("none", "no series", "not in a series", "not part of a series", "standalone", "stand-alone", "no")

    /** "The Wheel of Time | 3", "The Wheel of Time #3", "The Wheel of Time, Book 3" or just the name. */
    private fun series(v: String): Suggestion? {
        val bar = v.split('|').map { it.trim() }
        val (name, number) = if (bar.size >= 2) {
            bar[0] to bar[1].replace(Regex("(?i)^(book|no\\.?|number|#)\\s*"), "").replace(',', '.').toDoubleOrNull()
        } else {
            SeriesNumbers.strip(v) to SeriesNumbers.inTitle(v)
        }
        val clean = Names.normalizeSpace(name).trim(',', ' ')
        // "none | 0", "N/A | -": no series named.
        val lower = clean.lowercase().trimEnd('.')
        if (lower in NO_SERIES) return Suggestion(DetailField.SERIES)
        if (clean.isEmpty() || clean.length > 120 || lower in UNKNOWN) return null
        return Suggestion(DetailField.SERIES, clean, number = number?.takeIf { it >= 0 && it < 10_000 })
    }

    /** A year, year-month or date in [v] ("2005", "2005-07-16", "July 16, 2005"), as it's kept; null if it has none. */
    fun date(v: String): String? {
        // A date written out that can't be (the 30th of February) is no date at all, rather than its year.
        Regex("""(?<![0-9])([0-9]{4})-([0-9]{1,2})(?:-([0-9]{1,2}))?(?![0-9])""").find(v)?.let { m ->
            val y = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            val d = m.groupValues[3].toIntOrNull()
            return runCatching { if (d == null) YearMonth.of(y, mo).toString() else LocalDate.of(y, mo, d).toString() }.getOrNull()
        }
        val year = Regex("""(?<![0-9])(1[0-9]{3}|20[0-9]{2})(?![0-9])""").find(v)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return year.takeIf { it in 1000..LocalDate.now().year + 1 }?.toString()
    }

    /** A language code for [v]: a code as it is ("en", "pt-BR"), or a language's English name ("French" as "fr"), or either with the other after it in brackets ("en (English)"). */
    fun language(v: String): String? {
        val t = v.trim().trimEnd('.')
        val inBrackets = t.substringAfter('(', "").substringBefore(')').trim()
        return listOf(t.substringBefore('(').trim(), inBrackets).filter { it.isNotEmpty() }.firstNotNullOfOrNull { languageCodeOrName(it) }
    }

    private fun languageCodeOrName(t: String): String? {
        if (Regex("""^[A-Za-z]{2,3}(?:[-_][A-Za-z]{2,4})?$""").matches(t)) {
            val code = t.replace('_', '-')
            val base = BookLookup.languageCode(code.substringBefore('-')).lowercase()
            val known = Locale.forLanguageTag(base).getDisplayLanguage(Locale.ENGLISH)
            if (known.isBlank() || known.equals(base, ignoreCase = true)) return null
            return if (code.contains('-')) base + "-" + code.substringAfter('-').uppercase() else base
        }
        return Locale.getISOLanguages().firstOrNull { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH).equals(t, ignoreCase = true) }
    }

    /**
     * What the book sites say for [fields], for those the AI leaves out: from the closest record that gives each.
     * Only details a site can know for this edition; the title and authors stay as the AI (or the reader) has them.
     */
    fun fallback(known: Known, facts: Facts, fields: Collection<DetailField>): Map<DetailField, Suggestion> {
        val out = LinkedHashMap<DetailField, Suggestion>()
        // Not from a book whose title only starts the same ("Dune" for "Dune Messiah"): it may be another book.
        val r = facts.records.filterNot { it.near }
        if (DetailField.ISBN in fields) {
            (known.opening?.let { isbnsIn(it).firstOrNull() }?.let { Suggestion(DetailField.ISBN, it, from = FROM_BOOK) }
                ?: r.firstNotNullOfOrNull { rec -> rec.isbn?.let { Suggestion(DetailField.ISBN, Isbn.normalize(it), from = rec.site) } })
                ?.let { out[DetailField.ISBN] = it }
        }
        if (DetailField.PUBLISHER in fields) r.firstOrNull { it.publisher != null }?.let { out[DetailField.PUBLISHER] = Suggestion(DetailField.PUBLISHER, it.publisher!!, from = it.site) }
        if (DetailField.PUBLISHED in fields) {
            r.mapNotNull { rec -> rec.published?.let { date(it) }?.let { it to rec.site } }.minByOrNull { it.first }
                ?.let { (d, site) -> out[DetailField.PUBLISHED] = Suggestion(DetailField.PUBLISHED, d, from = site) }
        }
        if (DetailField.LANGUAGE in fields) r.firstNotNullOfOrNull { rec -> rec.language?.let { language(it) }?.let { it to rec.site } }
            ?.let { (code, site) -> out[DetailField.LANGUAGE] = Suggestion(DetailField.LANGUAGE, code, from = site) }
        return out
    }

    // ---- numbers in a series, for many books --------------------------------------------------------------------

    /** Asks for the numbers of [books] (title and when published) in [series], by [author]. */
    fun numbersPrompt(series: String, author: String?, books: List<Pair<String, String?>>, web: String?): List<AiMessage> = listOf(
        AiMessage.system("You know the order of books in their series. Answer only in the form asked, no preamble. Where you don't know, leave the line out."),
        AiMessage.user(
            (web?.takeIf { it.isNotBlank() }?.let { "Found on the web:\n$it\n\n" } ?: "") +
                "These books are all in the series “$series”" + (author?.takeIf { it.isNotBlank() }?.let { " by $it" } ?: "") + ":\n" +
                books.withIndex().joinToString("\n") { (i, b) -> "${i + 1}. ${b.first}" + (b.second?.let { " (published $it)" } ?: "") } +
                "\n\nGive each its number in the series, as the series counts them, one a line, in this form: 1 = 3. " +
                "Use a decimal like 2.5 for a story between two others."
        ),
    )

    private val NUMBER_LINE = Regex(
        """^[^\p{L}\p{N}]*([0-9]{1,3})(?![0-9])[^=]*?(?:=|→|->)\s*(?:#|book|no\.?)?\s*([0-9]{1,4}(?:[.,][0-9]+)?)(?![0-9])""", RegexOption.IGNORE_CASE
    )

    /** The numbers in an answer to [numbersPrompt], by the place in the list asked about (from 0); [count] were asked about. */
    fun parseNumbers(answer: String, count: Int): Map<Int, Double> {
        val out = LinkedHashMap<Int, Double>()
        for (raw in cleanAnswer(answer).lines()) {
            val m = NUMBER_LINE.find(raw.trim()) ?: continue
            val i = (m.groupValues[1].toIntOrNull() ?: continue) - 1
            val n = m.groupValues[2].replace(',', '.').toDoubleOrNull() ?: continue
            if (i in 0 until count && i !in out && n >= 0) out[i] = n
        }
        return out
    }

    // ---- a title format described in words ------------------------------------------------------------------

    /** Asks for the example a format described in words ([typed]) stands for. */
    fun formatPrompt(typed: String): List<AiMessage> = listOf(
        AiMessage.system("You turn a description of how book titles should look into one example of it. Answer with the example alone."),
        AiMessage.user(
            "Someone wants the titles of their books to show each book's number in its series, and has described how:\n“$typed”\n\n" +
                "Write one title as they want it, for a book whose title is the word Title, in a series whose name is the word Series, " +
                "numbered 1. Write the number with as many digits as they ask for (01 for two, 001 for three). Use the English words Title and " +
                "Series as they are, and nothing made up. For example: 01 - Title, or Title (Series Book 1)."
        ),
    )

    /**
     * The format in an answer to [formatPrompt], or null where it isn't one: what's in quotes on a line, or the line
     * without what leads into it ("Here's an example of the format: 01 Title"); the first with a number in it. A
     * sentence about titles isn't one.
     */
    fun parseFormat(answer: String): TitleFormat? {
        val found = ArrayList<TitleFormat>()
        for (raw in cleanAnswer(answer).lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val quoted = QUOTED.findAll(line).mapNotNull { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }.toList()
            for (c in quoted + line.replace(LEAD_IN, "")) {
                val t = c.trim().trim('`', '"', '“', '”', '*', '\'').trim()
                if (t.isEmpty() || t.endsWith(":") || t.split(' ').size > 8) continue
                TitleFormat.read(t)?.let { found += it }
            }
        }
        return found.firstOrNull { it.hasNumber } ?: found.firstOrNull()
    }

    private val QUOTED = Regex("""`([^`]+)`|"([^"]+)"|“([^”]+)”""")
    private val LEAD_IN = Regex("""(?i)^.*?(?:example|format|like this|looks? like|would be)[^:：]{0,40}[:：]\s*""")

    // ---- running it -----------------------------------------------------------------------------------------------

    /** Where books are looked up on book sites. Changed in tests. */
    @Volatile
    var sites: BookLookup = BookLookup()

    /** What the work's doing, for a window to say. */
    sealed interface Step {
        /** Looking the book up on book sites and the web. */
        data object LookingUp : Step
        /** Getting the model ready. */
        data object Opening : Step
        /** The model reading what it's given ([fraction] of it) and answering. */
        data class Asking(val fraction: Float) : Step
    }

    /** How a fill came out. */
    sealed interface Outcome {
        /** The details found ([found]), and what was looked up for them ([facts]), to ask again with. */
        data class Filled(val found: Map<DetailField, Suggestion>, val facts: Facts) : Outcome
        data object Stopped : Outcome
        data object TooLong : Outcome
        data class Failed(val why: String?) : Outcome
    }

    /** The web search the AI uses, with the user's key and in the language answers are given in. */
    private fun searcher(hub: AiHub): (String) -> List<WebLookup.Found> {
        val s = hub.settings.value
        return { q -> ReadAhead.search(s.searchKey, Dictionaries.code(s.explainIn), q) }
    }

    /**
     * Fills in [fields] of the book [known] tells of: looked up first where [online] (unless [facts] were looked up
     * before), then asked of the model. [temperature]: higher to try again for something different.
     */
    suspend fun fill(
        hub: AiHub, known: Known, fields: Collection<DetailField>, online: Boolean, facts: Facts?, temperature: Float, onStep: (Step) -> Unit,
    ): Outcome {
        val found = facts ?: if (online) {
            onStep(Step.LookingUp)
            runInterruptible(Dispatchers.IO) { gather(known, sites, searcher(hub)) }
        } else Facts()
        onStep(Step.Opening)
        val answerIn = Prompts.languageName(hub.settings.value.explainIn)
        val (result, error) = hub.use { engine -> ask(engine, known, found, fields, answerIn, temperature) { onStep(Step.Asking(it)) } to engine.lastError }
        val (end, details) = result
        return when (end) {
            AiEnd.TOO_LONG -> Outcome.TooLong
            AiEnd.FAILED -> Outcome.Failed(error)
            AiEnd.CANCELLED -> Outcome.Stopped
            else -> Outcome.Filled(details, found)
        }
    }

    /**
     * The numbers of [books] (title and when published) in [series], by [author], as the model gives them, by
     * their place in the list; looked up on the web first where [online]. Null if the model couldn't answer.
     */
    suspend fun numbers(
        hub: AiHub, series: String, author: String?, books: List<Pair<String, String?>>, online: Boolean, onStep: (Step) -> Unit,
    ): Map<Int, Double>? {
        val web = if (online) {
            onStep(Step.LookingUp)
            withContext(Dispatchers.IO) {
                val q = listOfNotNull(series, author, "series reading order").joinToString(" ")
                runCatching { searcher(hub)(q) }.getOrDefault(emptyList())
                    .mapNotNull { f -> f.text.replace(Regex("\\s+"), " ").trim().take(WEB_EACH * 2).takeIf { it.isNotBlank() }?.let { "${f.title}: $it" } }
                    .joinToString("\n\n").ifBlank { null }
            }
        } else null
        onStep(Step.Opening)
        val (end, text) = hub.use { engine ->
            val asked = numbersPrompt(series, author, books, web?.let { WebLookup.fit(it, engine.contextTokens / 3, engine::countTokens) })
            val out = StringBuilder()
            engine.generate(asked, 12 * books.size + 40, 0.2f, { onStep(Step.Asking(it)) }) { out.append(it) } to out.toString()
        }
        if (end == AiEnd.FAILED || end == AiEnd.CANCELLED || end == AiEnd.TOO_LONG) return null
        return parseNumbers(text, books.size)
    }

    /** The format [typed] describes in words, as the model reads it; null if it couldn't. */
    suspend fun format(hub: AiHub, typed: String): TitleFormat? {
        val (end, text) = hub.use { engine ->
            val out = StringBuilder()
            engine.generate(formatPrompt(typed), 40, 0.1f, {}) { out.append(it) } to out.toString()
        }
        if (end == AiEnd.FAILED || end == AiEnd.CANCELLED) return null
        return parseFormat(text)
    }
}
