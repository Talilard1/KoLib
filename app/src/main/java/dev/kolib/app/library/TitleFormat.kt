package dev.kolib.app.library

import dev.kolib.app.epub.Names

/**
 * How books' titles are to look with their number in their series, read from an example typed in plain words: "01 Title",
 * "001 Title", "Title Book 1", "Title Book 01" or "Series 01 - Title". The word Title stands for the book's own title and
 * Series for its series' name, and the number shows where the book's number goes and how many digits it has.
 */
class TitleFormat private constructor(val parts: List<Part>) {

    sealed interface Part {
        data class Text(val text: String) : Part
        data object Title : Part
        data object Series : Part
        /** The book's number, at least [digits] long (01, 001). */
        data class Number(val digits: Int) : Part
    }

    val hasNumber: Boolean get() = parts.any { it is Part.Number }

    /**
     * [title] as this format has it, for the book numbered [number] in [series]. A format with a number leaves the
     * title of a book with none as it is, so a title never gets a number's words round nothing ("Title Book").
     */
    fun apply(title: String, series: String?, number: Double?): String {
        if (number == null && hasNumber) return title
        val out = StringBuilder()
        for (p in parts) when (p) {
            is Part.Text -> out.append(p.text)
            Part.Title -> out.append(title.trim())
            Part.Series -> out.append(series?.trim().orEmpty())
            is Part.Number -> out.append(numberText(number ?: 0.0, p.digits))
        }
        return tidy(out.toString()).ifEmpty { title }
    }

    /** As it would be typed: the example this format was read from, in [titleWord] and [seriesWord]. */
    fun example(titleWord: String, seriesWord: String): String = parts.joinToString("") { p ->
        when (p) {
            is Part.Text -> p.text
            Part.Title -> titleWord
            Part.Series -> seriesWord
            is Part.Number -> numberText(1.0, p.digits)
        }
    }

    /**
     * The book's own title in [text], where [text] is a title this format gave a book numbered [number] in [series]:
     * "3 The Fall" for "1 Title", "Dust - The Fall" for "Series - Title". Null where [text] isn't one, or shows another
     * series or number, so a title is never cut short on a guess.
     */
    fun titleIn(text: String, series: String?, number: Double?): String? {
        if (hasNumber && number == null) return null
        if (parts.any { it == Part.Series } && series.isNullOrBlank()) return null
        val m = readBack.find(Names.normalizeSpace(text)) ?: return null
        var title: String? = null
        for ((i, part) in readBackParts.withIndex()) {
            val got = m.groupValues[i + 1].trim()
            when (part) {
                Part.Title -> if (title == null) title = got else if (!title.equals(got, ignoreCase = true)) return null
                Part.Series -> if (!Names.normalizeSpace(series!!).equals(got, ignoreCase = true)) return null
                is Part.Number -> if (got.toDoubleOrNull() != number) return null
                is Part.Text -> Unit
            }
        }
        return title?.trim { it.isWhitespace() || it in "-–—:,;|/·" }?.takeIf { it.isNotEmpty() }
    }

    /** What [titleIn] reads, in the order [readBack] has their groups. */
    private val readBackParts: List<Part> get() = parts.filter { it !is Part.Text }

    /** A title as this format writes it, with a group for each of [readBackParts]. */
    internal val readBack: Regex by lazy {
        val p = StringBuilder("^\\s*")
        for (part in parts) when (part) {
            is Part.Text -> {
                val words = part.text.trim().split(SPACES).filter { it.isNotEmpty() }
                p.append(words.joinToString("\\s*", prefix = "\\s*", postfix = "\\s*") { Regex.escape(it) })
            }
            Part.Title, Part.Series -> p.append("(.+?)")
            is Part.Number -> p.append("([0-9]{1,4}(?:\\.[0-9]+)?)(?![0-9])")
        }
        Regex(p.append("\\s*$").toString(), RegexOption.IGNORE_CASE)
    }

    override fun equals(other: Any?) = other is TitleFormat && other.parts == parts
    override fun hashCode() = parts.hashCode()
    override fun toString() = example("Title", "Series")

    companion object {
        // Every brace and bracket that's meant as itself is escaped: Android's regex engine won't take a lone "}" as
        // one, and stops the app (tools/regex/check.py checks every pattern the way Android reads it).
        private val BRACE = Regex("""\{(n+|#+|number)\}""", RegexOption.IGNORE_CASE)
        private val SPACE_BEFORE_CLOSE = Regex("""\s+([,:;.)\]])""")
        private val SPACE_AFTER_OPEN = Regex("""([(\[])\s+""")
        private val EMPTY_BRACKETS = Regex("""\(\s*\)|\[\s*\]""")
        private val SPACES = Regex("""\s+""")

        /**
         * The format [typed] shows, or null where it has no title in it. [titleWords] and [seriesWords]: what the title
         * and the series may be called in it (English's own words are always understood, as are {title} and {series}).
         * Only its first number is the book's; any after it are kept as they're typed.
         */
        fun read(typed: String, titleWords: List<String> = emptyList(), seriesWords: List<String> = emptyList()): TitleFormat? {
            val text = typed.trim()
            if (text.isEmpty() || text.length > 120) return null
            val titles = (titleWords + "title" + "book title" + "{title}").map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
            val serieses = (seriesWords + "series" + "series name" + "{series}").map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
            val words = (titles.map { it to Part.Title } + serieses.map { it to Part.Series }).sortedByDescending { it.first.length }
            val parts = ArrayList<Part>()
            val literal = StringBuilder()
            var numbered = false
            fun flush() {
                if (literal.isNotEmpty()) parts += Part.Text(literal.toString())
                literal.setLength(0)
            }
            var i = 0
            val lower = text.lowercase()
            while (i < text.length) {
                val word = words.firstOrNull { (w, _) -> lower.startsWith(w, i) && edge(text, i - 1) && edge(text, i + w.length) }
                if (word != null) {
                    flush()
                    parts += word.second
                    i += word.first.length
                    continue
                }
                val brace = BRACE.matchAt(text, i)
                if (brace != null && !numbered) {
                    flush()
                    val inside = brace.groupValues[1]
                    parts += Part.Number(if (inside.equals("number", true)) 1 else inside.length)
                    numbered = true
                    i += brace.value.length
                    continue
                }
                if (text[i].isDigit() && !numbered && (i == 0 || !text[i - 1].isDigit())) {
                    var j = i
                    while (j < text.length && text[j].isDigit()) j++
                    if (j - i <= 4) {
                        flush()
                        parts += Part.Number(j - i)
                        numbered = true
                        i = j
                        continue
                    }
                }
                literal.append(text[i])
                i++
            }
            flush()
            if (parts.none { it == Part.Title }) return null
            return TitleFormat(parts)
        }

        /** A format of these [parts], as the AI or a test gives them. */
        fun of(vararg parts: Part): TitleFormat? = if (parts.none { it == Part.Title }) null else TitleFormat(parts.toList())

        /** [n] with at least [digits] digits before its point: 3 as "03", 2.5 as "02.5". */
        fun numberText(n: Double, digits: Int): String {
            val whole = Names.formatIndex(n)
            val point = whole.indexOf('.')
            val before = if (point < 0) whole else whole.substring(0, point)
            return before.padStart(digits.coerceIn(1, 4), '0') + (if (point < 0) "" else whole.substring(point))
        }

        /** Not a letter or a digit at [i] (or [i] is outside [s]): a word or a number may end there. */
        private fun edge(s: String, i: Int): Boolean = i < 0 || i >= s.length || !s[i].isLetterOrDigit()

        /** One space between words, and no separator or space left hanging at either end. */
        private fun tidy(s: String): String {
            var t = Names.normalizeSpace(s)
            t = t.replace(SPACE_BEFORE_CLOSE, "$1").replace(SPACE_AFTER_OPEN, "$1").replace(EMPTY_BRACKETS, "")
            return Names.normalizeSpace(t).trim { it.isWhitespace() || it in "-–—:,;|/·" }
        }
    }
}

/**
 * Numbers in books' titles: the number a title gives a book in its series ("Book 3", "#3", "03 - "), and the title
 * without it, so a number can be put back as a [TitleFormat] has it. A title that's a number of its own ("1984",
 * "2001: A Space Odyssey") is left alone.
 */
object SeriesNumbers {
    /** Words that come before a book's number, in KoLib's languages. */
    private const val MARK =
        "(?:book|bk\\.?|vol\\.?|volume|part|pt\\.?|no\\.?|nr\\.?|number|episode|tome|tomo|band|bd\\.?|livre|libro|livro|deel|boek|teil|" +
            "volumen|volume|carte|partea|том|книга|часть|巻|권)"
    // [0-9], not \d: on Android \d is any script's digits, which aren't read as numbers.
    private const val NUM = "([0-9]{1,3}(?:[.,][0-9]+)?(?![0-9])|[ivxlc]{1,7}(?![\\p{L}\\p{N}]))"
    private const val SEP = "[:.)\\]–—-]"
    // A mark word on its own, not the end of a longer word ("Volcano", "The Husband"), with a space or a point before
    // its number, or the number right after it only where it's in digits ("Book3", not "Novi").
    private const val MARKED = "(?:#\\s*|(?<![\\p{L}\\p{N}])$MARK(?:\\s+|\\.\\s*|(?=[0-9])))"

    private val bracketed = Regex("""\s*[(\[]\s*([^()\[\]]*?)[\s,]*$MARKED$NUM\s*[)\]]\s*$""", RegexOption.IGNORE_CASE)
    private val trailing = Regex("""[\s,:;–—-]*$MARKED$NUM\s*$""", RegexOption.IGNORE_CASE)
    private val leadingMarked = Regex("""^\s*$MARKED$NUM\s*$SEP?\s+""", RegexOption.IGNORE_CASE)
    private val leadingBare = Regex("""^\s*([0-9]{1,3}(?:[.,][0-9]+)?)(\s*$SEP\s*|\s+)""")
    private val afterSeries = Regex("""^[\s,]*$MARKED?$NUM\s*$SEP?\s+(.+)$""", RegexOption.IGNORE_CASE)

    /** The number [title] gives its book in its series ([series], where it's known), or null if it gives none. */
    fun inTitle(title: String, series: String? = null): Double? = find(title, series)?.second

    /** [title] without the number it gives its book in its series, or as it is where it gives none. */
    fun strip(title: String, series: String? = null): String = find(title, series)?.first ?: title

    /** The title without its number, and the number. */
    private fun find(title: String, series: String?): Pair<String, Double>? {
        val t = title.trim()
        // "Title (Series Name, #3)", "Title [Series 3]".
        bracketed.find(t)?.let { m ->
            val n = number(m.groupValues[2])
            val rest = t.substring(0, m.range.first).trim()
            if (n != null && rest.isNotEmpty()) return clean(rest) to n
        }
        // "Series Name Book 3: Title", "Series Name 03 - Title".
        val s = series?.trim().orEmpty()
        // The series' name as a word of its own: "Dust 3", not "Dustbin".
        if (s.length >= 2 && t.startsWith(s, ignoreCase = true) && t.getOrNull(s.length)?.isLetter() != true) {
            val after = t.substring(s.length)
            afterSeries.find(after)?.let { m ->
                val n = number(m.groupValues[1])
                if (n != null) return clean(m.groupValues[2]) to n
            }
        }
        // "Title, Book 3", "Title #3".
        trailing.find(t)?.let { m ->
            val n = number(m.groupValues[1])
            val rest = t.substring(0, m.range.first).trim()
            if (n != null && rest.isNotEmpty()) return clean(rest) to n
        }
        // "Book 3: Title", "#3 Title".
        leadingMarked.find(t)?.let { m ->
            val n = number(m.groupValues[1])
            val rest = t.substring(m.range.last + 1).trim()
            if (n != null && rest.isNotEmpty()) return clean(rest) to n
        }
        // "03 - Title", "3. Title", "03 Title": a number with a separator after it, or written with a nought in front.
        leadingBare.find(t)?.let { m ->
            val digits = m.groupValues[1]
            val separated = m.groupValues[2].trim().isNotEmpty()
            val n = number(digits)
            val rest = t.substring(m.range.last + 1).trim()
            if (n != null && rest.isNotEmpty() && rest.first().isLetter() && (separated || digits.startsWith("0"))) return clean(rest) to n
        }
        return null
    }

    private fun clean(s: String): String = s.trim().trim { it.isWhitespace() || it in "-–—:,;|" }.trim()

    /** "3", "2.5", "2,5" or a Roman numeral ("iv"). */
    private fun number(s: String): Double? {
        s.replace(',', '.').toDoubleOrNull()?.let { return it.takeIf { n -> n >= 0 } }
        return roman(s)?.toDouble()
    }

    /** A Roman numeral as it's properly written ("iv", "xii"), not letters that only look like one ("ill", "civic"). */
    private fun roman(s: String): Int? {
        val values = mapOf('i' to 1, 'v' to 5, 'x' to 10, 'l' to 50, 'c' to 100)
        val digits = s.lowercase().map { values[it] ?: return null }
        var total = 0
        for (i in digits.indices) total += if (i + 1 < digits.size && digits[i] < digits[i + 1]) -digits[i] else digits[i]
        return total.takeIf { it in 1..100 && romanText(it) == s.lowercase() }
    }

    private fun romanText(n: Int): String {
        val out = StringBuilder()
        var left = n
        for ((v, t) in listOf(100 to "c", 90 to "xc", 50 to "l", 40 to "xl", 10 to "x", 9 to "ix", 5 to "v", 4 to "iv", 1 to "i")) {
            while (left >= v) {
                out.append(t)
                left -= v
            }
        }
        return out.toString()
    }
}
