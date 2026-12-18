package dev.kolib.app.ai

import dev.kolib.app.covers.Fetcher
import dev.kolib.app.covers.HttpFetcher
import dev.kolib.app.epub.Isbn
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/** A book's details as a book site has them, for the AI to go on (or to fall back on where it says nothing). */
data class BookRecord(
    /** The site's name, as it's shown: "Google Books", "Open Library". */
    val site: String,
    val title: String,
    val subtitle: String? = null,
    val authors: List<String> = emptyList(),
    val publisher: String? = null,
    /** As the site gives it: "2005", "2005-07", "2005-07-16". */
    val published: String? = null,
    /** A language code ("en"). */
    val language: String? = null,
    /** An ISBN-13 where the site has one, or else an ISBN-10. */
    val isbn: String? = null,
    val subjects: List<String> = emptyList(),
    /** Where the site puts the book in its series ("3"), without the series' name. */
    val seriesNumber: String? = null,
    /**
     * Its title only starts the same as the book's ("Dune" for "Dune Messiah"): it may be another book, so its
     * details are for the AI to weigh, never taken as they are.
     */
    val near: Boolean = false,
)

/**
 * Looks a book up on Google Books and Open Library, by its ISBN where it has one and by its title and author, for
 * the AI to fill in its details from. Nothing about the person is sent: only the book's title, author and ISBN.
 */
class BookLookup(private val fetch: Fetcher = HttpFetcher) {

    /**
     * The records of [title] by [authors] (or with [isbn]) on both sites, the closest first; empty if there are none or
     * the sites can't be reached. Stops between sites once the thread is interrupted (the window was closed).
     */
    fun find(title: String, authors: List<String>, isbn: String?): List<BookRecord> {
        val names = realAuthors(authors)
        val number = isbn?.let { Isbn.normalize(it) }?.takeIf { Isbn.isValid(it) }
        fun stopped() = Thread.currentThread().isInterrupted
        // Found by its ISBN: this very edition, whatever its title is in the library ("Book 1: The Fall").
        val byIsbn = ArrayList<BookRecord>()
        if (number != null) {
            byIsbn += runCatching { google("isbn:$number") }.getOrDefault(emptyList())
            // Open Library gives every edition's ISBNs for the book; this one is the one asked for.
            if (!stopped()) byIsbn += runCatching { openLibrary("isbn=$number") }.getOrDefault(emptyList()).map { it.copy(isbn = number) }
        }
        val byTitle = ArrayList<BookRecord>()
        if (title.isNotBlank() && !stopped()) {
            val author = names.firstOrNull()
            byTitle += runCatching { google("intitle:$title" + (author?.let { " inauthor:$it" } ?: "")) }.getOrDefault(emptyList())
            if (!stopped()) byTitle += runCatching { openLibrary("title=${enc(title)}" + (author?.let { "&author=${enc(it)}" } ?: "")) }.getOrDefault(emptyList())
        }
        return (byIsbn.filter { sameAuthor(it, names) } + matching(byTitle, title, names))
            .distinctBy { listOf(it.site, plain(it.title), it.isbn, it.published).joinToString("|") }
            .take(MOST)
    }

    private fun google(q: String): List<BookRecord> {
        val url = "https://www.googleapis.com/books/v1/volumes?q=${enc(q)}&maxResults=5&printType=books"
        return fetch.get(url, MAX_JSON)?.let { parseGoogleBooks(JSONObject(String(it, Charsets.UTF_8))) }.orEmpty()
    }

    private fun openLibrary(q: String): List<BookRecord> {
        val url = "https://openlibrary.org/search.json?$q&limit=5&fields=title,subtitle,author_name,publisher,first_publish_year,isbn,language,subject"
        return fetch.get(url, MAX_JSON)?.let { parseOpenLibrary(JSONObject(String(it, Charsets.UTF_8))) }.orEmpty()
    }

    companion object {
        private const val MAX_JSON = 2 * 1024 * 1024
        private const val MOST = 6

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        internal fun parseGoogleBooks(json: JSONObject): List<BookRecord> {
            val items = json.optJSONArray("items") ?: return emptyList()
            val out = ArrayList<BookRecord>()
            for (i in 0 until items.length()) {
                val info = items.optJSONObject(i)?.optJSONObject("volumeInfo") ?: continue
                val title = info.optString("title").trim().ifEmpty { continue }
                val ids = info.optJSONArray("industryIdentifiers")
                val isbns = (0 until (ids?.length() ?: 0)).mapNotNull { k -> ids?.optJSONObject(k) }
                    .filter { it.optString("type").startsWith("ISBN") }.map { it.optString("identifier") }.filter { Isbn.isValid(it) }
                out += BookRecord(
                    site = "Google Books",
                    title = title,
                    subtitle = info.optString("subtitle").trim().ifEmpty { null },
                    authors = strings(info, "authors"),
                    publisher = info.optString("publisher").trim().ifEmpty { null },
                    published = info.optString("publishedDate").trim().ifEmpty { null },
                    language = info.optString("language").trim().lowercase().ifEmpty { null },
                    isbn = isbns.firstOrNull { Isbn.normalize(it).length == 13 } ?: isbns.firstOrNull(),
                    subjects = strings(info, "categories"),
                    seriesNumber = info.optJSONObject("seriesInfo")?.optString("bookDisplayNumber")?.trim()?.ifEmpty { null },
                )
            }
            return out
        }

        internal fun parseOpenLibrary(json: JSONObject): List<BookRecord> {
            val docs = json.optJSONArray("docs") ?: return emptyList()
            val out = ArrayList<BookRecord>()
            for (i in 0 until docs.length()) {
                val d = docs.optJSONObject(i) ?: continue
                val title = d.optString("title").trim().ifEmpty { continue }
                val isbns = strings(d, "isbn").filter { Isbn.isValid(it) }
                out += BookRecord(
                    site = "Open Library",
                    title = title,
                    subtitle = d.optString("subtitle").trim().ifEmpty { null },
                    authors = strings(d, "author_name"),
                    // Open Library lists these for every edition of the book together, in no order: one is only this
                    // edition's where it's the only one there is (an ISBN searched for is set by find()).
                    publisher = strings(d, "publisher").distinct().singleOrNull(),
                    published = d.optInt("first_publish_year", 0).takeIf { it > 0 }?.toString(),
                    language = strings(d, "language").distinct().singleOrNull()?.let { languageCode(it) },
                    isbn = oneEdition(isbns.map { Isbn.normalize(it) }),
                    // Open Library's subjects run to dozens, many of them shelving codes: the first few plain ones.
                    subjects = strings(d, "subject").filter { s -> s.length <= 48 && s.none { it.isDigit() } && !s.contains("--") }.take(8),
                )
            }
            return out
        }

        /** The ISBN of [isbns] where they're all of one edition (its ISBN-13 and ISBN-10), the ISBN-13 first; else null. */
        private fun oneEdition(isbns: List<String>): String? {
            val all = isbns.distinct().ifEmpty { return null }
            // An ISBN-10 and the ISBN-13 made from it share nine digits: "0316246654" and "9780316246651".
            fun core(i: String) = if (i.length == 13 && i.startsWith("978")) i.substring(3, 12) else if (i.length == 10) i.substring(0, 9) else i
            if (all.map { core(it) }.distinct().size != 1) return null
            return all.firstOrNull { it.length == 13 } ?: all.first()
        }

        private fun strings(o: JSONObject, name: String): List<String> {
            val a = o.optJSONArray(name) ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optString(it).trim().ifEmpty { null } }
        }

        /** A two-letter language code for a three-letter one ("eng" or "fre" as "en" or "fr"), or as it is. */
        fun languageCode(code: String): String {
            val c = code.trim().lowercase()
            if (c.length != 3) return c
            LIBRARY_CODES[c]?.let { return it }
            return Locale.getISOLanguages().firstOrNull { runCatching { Locale.forLanguageTag(it).isO3Language }.getOrNull() == c } ?: c
        }

        /** The codes libraries use for some languages (Open Library's "fre", "ger"), which aren't Java's ("fra", "deu"). */
        private val LIBRARY_CODES = mapOf(
            "fre" to "fr", "ger" to "de", "chi" to "zh", "dut" to "nl", "rum" to "ro", "cze" to "cs", "gre" to "el", "per" to "fa",
            "arm" to "hy", "geo" to "ka", "ice" to "is", "mac" to "mk", "may" to "ms", "bur" to "my", "alb" to "sq", "baq" to "eu",
            "wel" to "cy", "tib" to "bo", "slo" to "sk", "mao" to "mi",
        )

        /** What stands in for an author where there's none ("Unknown"): no name to look a book up by. */
        private val NO_AUTHOR = setOf("unknown", "unknown author", "author unknown", "anonymous", "anon", "various", "various authors", "n/a", "none", "-", "?")

        /** [authors] without the stand-ins for none ("Unknown", or the app's own word for it). */
        fun realAuthors(authors: List<String>): List<String> {
            val unknown = runCatching { dev.kolib.app.tr("Unknown").lowercase() }.getOrDefault("unknown")
            return authors.map { it.trim() }.filter { a -> a.isNotEmpty() && a.lowercase().let { it !in NO_AUTHOR && it != unknown } }
        }

        private fun surnames(authors: List<String>) = authors.mapNotNull { a -> a.trim().split(Regex("[\\s,]+")).lastOrNull { it.length > 1 }?.lowercase() }

        /** Whether [r] has an author in common with [authors], where both give authors. */
        private fun sameAuthor(r: BookRecord, authors: List<String>): Boolean {
            val want = surnames(authors)
            return want.isEmpty() || r.authors.isEmpty() || want.any { s -> r.authors.any { it.lowercase().contains(s) } }
        }

        /** Letters and digits only, in lower case: so "The Fall: A Novel" and "the fall" can be compared. */
        private fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

        /**
         * The [records] that are of the book: its title the same, or one of them starting with the other (a subtitle,
         * "A Novel"; marked [BookRecord.near]), and an author in common where both give authors. The closest first;
         * each edition once.
         */
        fun matching(records: List<BookRecord>, title: String, authors: List<String>): List<BookRecord> {
            val want = plain(title)
            val names = realAuthors(authors)
            fun fits(r: BookRecord): Int? {
                val have = plain(r.title)
                if (want.isNotEmpty() && have.isNotEmpty()) {
                    val same = have == want || plain(r.title + (r.subtitle ?: "")) == want
                    val near = have.startsWith(want) || want.startsWith(have)
                    if (!same && !(near && minOf(have.length, want.length) >= 4)) return null
                    if (!sameAuthor(r, names)) return null
                    return (if (same) 0 else 1)
                }
                return 2
            }
            return records.mapNotNull { r -> fits(r)?.let { it to (if (it == 0) r else r.copy(near = true)) } }
                .sortedBy { it.first }
                .map { it.second }
                .distinctBy { listOf(it.site, plain(it.title), it.isbn, it.published).joinToString("|") }
        }

        /** [records] as the AI is given them: one short block each. */
        fun describe(records: List<BookRecord>): String = records.joinToString("\n\n") { r ->
            listOfNotNull(
                if (r.near) "From ${r.site} (a book whose title only starts the same, so maybe another book):" else "From ${r.site}:",
                "Title: ${r.title}" + (r.subtitle?.let { ": $it" } ?: ""),
                r.authors.takeIf { it.isNotEmpty() }?.let { "Authors: ${it.joinToString("; ")}" },
                r.seriesNumber?.let { "Number in its series: $it" },
                r.publisher?.let { "Publisher: $it" },
                r.published?.let { "Published: $it" },
                r.language?.let { "Language: $it" },
                r.isbn?.let { "ISBN: ${Isbn.normalize(it)}" },
                r.subjects.takeIf { it.isNotEmpty() }?.let { "Subjects: ${it.take(8).joinToString(", ")}" },
            ).joinToString("\n")
        }
    }
}
