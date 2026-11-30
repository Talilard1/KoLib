package dev.kolib.app.ai

/**
 * Finding a name or word in what's been read of a book, for telling what it is in the story so far (see
 * [BookAi.lore]): where it first came up, how often it has since, and the passages it's in. Only ever what's been
 * read, so nothing here gives away what comes later.
 */
object Lore {

    /** The words selected, as a name to look for: without the quotes and stops round them, or a possessive ’s. */
    fun term(text: String): String {
        var t = text.replace(Regex("\\s+"), " ").trim()
        t = t.trim { !it.isLetterOrDigit() }
        t = t.replace(Regex("(?i)['’]s$"), "").trim { !it.isLetterOrDigit() }
        return t.take(MOST_TERM).trim()
    }

    /** [term] as a whole word (or words): with the capitals it has, where it has any, as a name has them; any case otherwise. */
    fun pattern(term: String, anyCase: Boolean = term.none { it.isUpperCase() }): Regex =
        Regex(
            "(?<![\\p{L}\\p{N}])" + term.split(' ').filter { it.isNotEmpty() }.joinToString("\\s+") { Regex.escape(it) } + "(?![\\p{L}\\p{N}])",
            if (anyCase) setOf(RegexOption.IGNORE_CASE) else emptySet(),
        )

    /**
     * How [term] is looked for in [read]: as it's written, if it has capitals and comes up as that more than once
     * (a name); in any case otherwise (a word that only had a capital because it started a sentence).
     */
    fun patternIn(read: List<Triple<Int, String, List<String>>>, term: String): Regex {
        val exact = pattern(term)
        if (term.none { it.isUpperCase() }) return exact
        var n = 0
        for ((_, _, paragraphs) in read) for (p in paragraphs) if (exact.containsMatchIn(p) && ++n > 1) return exact
        return pattern(term, anyCase = true)
    }

    /**
     * What's been read of the story itself: not what's put round it (a contents page, the maps, the title page), where a
     * name's listed rather than told of. The chapter the reader's in always counts.
     */
    fun story(read: List<Triple<Int, String, List<String>>>): List<Triple<Int, String, List<String>>> =
        read.filterIndexed { i, c -> i == read.lastIndex || !BookText.frontMatter(c.second) }

    /** A place a term comes up in what's been read: its chapter (its place in the book, and name), the paragraph, and its words. */
    data class Mention(val chapter: Int, val name: String, val paragraph: Int, val text: String)

    /** Where a term comes up in what's been read: how many times, in how many chapters, and the first and latest places. */
    data class Seen(val times: Int, val chapters: Int, val first: Mention?, val latest: Mention?)

    /** Where [term] comes up in [read] (the chapters read, each with its place in the book, its name and its paragraphs). */
    fun seen(read: List<Triple<Int, String, List<String>>>, term: String): Seen {
        if (term.isBlank()) return Seen(0, 0, null, null)
        val re = patternIn(read, term)
        var times = 0
        var chapters = 0
        var first: Mention? = null
        var latest: Mention? = null
        for ((index, name, paragraphs) in read) {
            var here = false
            paragraphs.forEachIndexed { i, p ->
                val n = re.findAll(p).count()
                if (n > 0) {
                    times += n
                    here = true
                    val m = Mention(index, name, i, p)
                    if (first == null) first = m
                    latest = m
                }
            }
            if (here) chapters++
        }
        return Seen(times, chapters, first, latest)
    }

    /**
     * The passages [term] comes up in, to tell what it is from, at most [mostTokens] of them: where it first comes up
     * (where the book says who or what it is) with the paragraph after; the latest two (where things stand now); and
     * as many between as fit, spread through the book. In the book's order. Where it doesn't come up as a whole, the
     * passages its words are in.
     */
    fun passages(read: List<Triple<Int, String, List<String>>>, term: String, mostTokens: Int, count: (String) -> Int): List<BookText.Passage> {
        if (term.isBlank()) return emptyList()
        val re = patternIn(read, term)
        val hits = ArrayList<BookText.Passage>()
        for ((index, _, paragraphs) in read) paragraphs.forEachIndexed { i, p -> if (re.containsMatchIn(p)) hits += BookText.Passage(index, i, p) }
        if (hits.isEmpty()) return BookText.passages(read.map { it.first to it.third }, term, mostTokens, count)
        val byChapter = read.associate { it.first to it.third }
        val chosen = LinkedHashMap<Pair<Int, Int>, BookText.Passage>()
        var held = 0
        fun take(p: BookText.Passage): Boolean {
            if ((p.chapter to p.paragraph) in chosen) return true
            val n = count(p.text) + 2
            if (held + n > mostTokens) return false
            chosen[p.chapter to p.paragraph] = p
            held += n
            return true
        }
        val first = hits.first()
        take(first)
        byChapter[first.chapter]?.getOrNull(first.paragraph + 1)?.let { take(BookText.Passage(first.chapter, first.paragraph + 1, it)) }
        hits.takeLast(2).forEach { take(it) }
        // Between: halfway, then the quarters, and so on, until there's no more room.
        var missed = 0
        for (i in spread(hits.size)) {
            if (take(hits[i])) missed = 0 else if (++missed > 12) break
        }
        return chosen.values.sortedWith(compareBy({ it.chapter }, { it.paragraph }))
    }

    /**
     * The last time [term] came up in [read] before [paragraph] (the one the words were selected in): where it was last
     * seen before now. Null where it hadn't come up before. With no [paragraph] (a name tapped in the card), the last
     * time it came up at all; where the paragraph isn't found as it's written here, the last time but one.
     */
    fun lastBefore(read: List<Triple<Int, String, List<String>>>, term: String, paragraph: String): Mention? {
        if (term.isBlank()) return null
        val re = patternIn(read, term)
        val want = bare(paragraph)
        var last: Mention? = null
        var before: Mention? = null
        for ((index, name, paragraphs) in read) {
            for ((i, p) in paragraphs.withIndex()) {
                if (want.isNotEmpty() && bare(p) == want) return last
                if (re.containsMatchIn(p)) {
                    before = last
                    last = Mention(index, name, i, p)
                }
            }
        }
        return if (want.isNotEmpty()) before else last
    }

    /** [text]'s words only, in small letters: for telling the same paragraph apart however it's marked. */
    private fun bare(text: String): String =
        text.lowercase().replace(Regex("[\\u00AD\\u200B-\\u200D\\uFEFF]"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /**
     * The names that come up most often in the same paragraphs as [term] in [read], most first, at most [most]: there at
     * once, with no model. A name here is a word (or two or three together) with a capital where a sentence doesn't start,
     * somewhere in what's been read. A language that gives every noun a capital (German) has none here.
     */
    fun alongside(read: List<Triple<Int, String, List<String>>>, term: String, most: Int = 5, language: String? = null): List<String> {
        if (term.isBlank()) return emptyList()
        if (language?.substringBefore('-')?.lowercase() in setOf("de", "lb")) return emptyList()
        val re = patternIn(read, term)
        // The names in what's been read: written with a capital where a sentence doesn't start.
        val named = HashSet<String>()
        for ((_, _, paragraphs) in read) for (p in paragraphs) for ((name, start) in runsIn(p)) if (!start) named += name
        val own = term.lowercase().split(' ').toSet()
        val counts = LinkedHashMap<String, Int>()
        var times = 0
        for ((_, _, paragraphs) in read) for (p in paragraphs) {
            if (!re.containsMatchIn(p)) continue
            times++
            for (name in runsIn(p).map { it.first }.filter { it in named }.distinct()) {
                if (name.lowercase().split(' ').any { it in own }) continue
                counts[name] = (counts[name] ?: 0) + 1
            }
        }
        // Where it's come up often, a name it was only with once is chance.
        val least = if (times >= 5) 2 else 1
        return counts.entries.filter { it.value >= least }.sortedByDescending { it.value }.map { it.key }.take(most)
    }

    /**
     * The runs of words with capitals in [paragraph] (up to three together, as "Minas Tirith"), each with whether it starts
     * a sentence (where any word has a capital, so it may not be a name).
     */
    private fun runsIn(paragraph: String): List<Pair<String, Boolean>> {
        val words = WORD.findAll(paragraph).toList()
        val out = ArrayList<Pair<String, Boolean>>()
        var i = 0
        while (i < words.size) {
            if (!capitalised(words[i].value)) {
                i++
                continue
            }
            var j = i
            while (j + 1 < words.size && j - i < 2 && capitalised(words[j + 1].value) &&
                paragraph.substring(words[j].range.last + 1, words[j + 1].range.first) == " "
            ) j++
            val name = (i..j).joinToString(" ") { words[it].value.removeSuffix("’s").removeSuffix("'s") }
            val before = paragraph.substring(0, words[i].range.first).trimEnd { it.isWhitespace() || it in "\"“‘'(«—–-" }
            val start = before.isEmpty() || before.last() in ".!?…:;"
            if (name.lowercase() !in NOT_NAMES && name.length > 1) out += name to start
            i = j + 1
        }
        return out
    }

    /** A word with a capital, and the rest of it not (so a word shouted in capitals isn't a name). */
    private fun capitalised(word: String): Boolean = word.first().isUpperCase() && (word.length == 1 || !word.drop(1).all { !it.isLetter() || it.isUpperCase() })

    private val WORD = Regex("\\p{L}[\\p{L}\\p{M}’'-]*")

    /** Words with capitals that aren't names. */
    private val NOT_NAMES = setOf(
        "i", "i'm", "i’m", "i'll", "i’ll", "i've", "i’ve", "i'd", "i’d", "mr", "mrs", "ms", "miss", "dr", "sir", "madam", "ma'am", "ma’am",
        "oh", "ah", "ok", "okay", "chapter", "part", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december",
    )

    /** Which of [names] come up in [read]: the rest weren't in what's been read (or weren't names in it at all). */
    fun inRead(read: List<Triple<Int, String, List<String>>>, names: List<String>): List<String> =
        names.filter { name -> name.isNotBlank() && patternIn(read, name).let { re -> read.any { (_, _, ps) -> ps.any { re.containsMatchIn(it) } } } }

    /** The places between the first and the last of [size]: halfway first, then the quarters, the eighths… */
    internal fun spread(size: Int): List<Int> {
        val out = ArrayList<Int>()
        val spans = ArrayDeque<Pair<Int, Int>>()
        spans.add(0 to size - 1)
        while (spans.isNotEmpty()) {
            val (a, b) = spans.removeFirst()
            if (b - a < 2) continue
            val m = (a + b) / 2
            out += m
            spans.add(a to m)
            spans.add(m to b)
        }
        return out
    }

    private const val MOST_TERM = 60
}
