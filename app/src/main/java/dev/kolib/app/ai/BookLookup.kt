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
)

/**
 * Looks a book up on Google Books and Open Library, by its ISBN where it has one and by its title and author, for
 * the AI to fill in its details from. Nothing about the person is sent: only the book's title, author and ISBN.
 */
class BookLookup(private val fetch: Fetcher = HttpFetcher) {

    /** The records of [title] by [authors] (or with [isbn]) on both sites, the closest first; empty if there are none or the sites can't be reached. */
    fun find(title: String, authors: List<String>, isbn: String?): List<BookRecord> {
        val out = ArrayList<BookRecord>()
        val number = isbn?.let { Isbn.normalize(it) }?.takeIf { Isbn.isValid(it) }
        if (number != null) {
            out += runCatching { google("isbn:$number") }.getOrDefault(emptyList())
            out += runCatching { openLibrary("isbn=$number") }.getOrDefault(emptyList())
        }
        if (title.isNotBlank()) {
            val author = authors.firstOrNull()?.takeIf { it.isNotBlank() }
            out += runCatching { google("intitle:$title" + (author?.let { " inauthor:$it" } ?: "")) }.getOrDefault(emptyList())
            out += runCatching { openLibrary("title=${enc(title)}" + (author?.let { "&author=${enc(it)}" } ?: "")) }.getOrDefault(emptyList())
        }
        return matching(out, title, authors).take(MOST)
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
                    publisher = strings(d, "publisher").firstOrNull(),
                    published = d.optInt("first_publish_year", 0).takeIf { it > 0 }?.toString(),
                    language = strings(d, "language").firstOrNull()?.let { languageCode(it) },
                    isbn = isbns.firstOrNull { Isbn.normalize(it).length == 13 } ?: isbns.firstOrNull(),
                    // Open Library's subjects run to dozens, many of them shelving codes: the first few plain ones.
                    subjects = strings(d, "subject").filter { s -> s.length <= 48 && s.none { it.isDigit() } && !s.contains("--") }.take(8),
                )
            }
            return out
        }

        private fun strings(o: JSONObject, name: String): List<String> {
            val a = o.optJSONArray(name) ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optString(it).trim().ifEmpty { null } }
        }

        /** A two-letter language code for a three-letter one ("eng" as "en"), or as it is. */
        fun languageCode(code: String): String {
            val c = code.trim().lowercase()
            if (c.length != 3) return c
            return Locale.getISOLanguages().firstOrNull { runCatching { Locale.forLanguageTag(it).isO3Language }.getOrNull() == c } ?: c
        }

        /** Letters and digits only, in lower case: so "The Fall: A Novel" and "the fall" can be compared. */
        private fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

        /**
         * The [records] that are of the book: its title the same, or one of them starting with the other (a subtitle,
         * "A Novel"), and an author in common where both give authors. The closest first; each edition once.
         */
        fun matching(records: List<BookRecord>, title: String, authors: List<String>): List<BookRecord> {
            val want = plain(title)
            val surnames = authors.mapNotNull { a -> a.trim().split(Regex("[\\s,]+")).lastOrNull { it.length > 1 }?.lowercase() }
            fun fits(r: BookRecord): Int? {
                val have = plain(r.title)
                if (want.isNotEmpty() && have.isNotEmpty()) {
                    val same = have == want || plain(r.title + (r.subtitle ?: "")) == want
                    val near = have.startsWith(want) || want.startsWith(have)
                    if (!same && !(near && minOf(have.length, want.length) >= 4)) return null
                    if (surnames.isNotEmpty() && r.authors.isNotEmpty() && surnames.none { s -> r.authors.any { it.lowercase().contains(s) } }) return null
                    return (if (same) 0 else 1)
                }
                return 2
            }
            return records.mapNotNull { r -> fits(r)?.let { it to r } }
                .sortedBy { it.first }
                .map { it.second }
                .distinctBy { listOf(it.site, plain(it.title), it.isbn, it.published).joinToString("|") }
        }

        /** [records] as the AI is given them: one short block each. */
        fun describe(records: List<BookRecord>): String = records.joinToString("\n\n") { r ->
            listOfNotNull(
                "From ${r.site}:",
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
