package dev.kolib.app.bench

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.epub.BookMetadata
import dev.kolib.app.kobo.BookKind
import dev.kolib.app.kobo.KoboBook
import dev.kolib.app.kobo.KoboSender
import dev.kolib.app.kobo.KoboSnapshot
import dev.kolib.app.kobo.ReadStatus
import dev.kolib.app.library.BookSource
import dev.kolib.app.library.ComicSeries
import dev.kolib.app.library.Library
import dev.kolib.app.reader.BookServer
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.library.LibraryDb
import dev.kolib.app.ui.library.LibraryFilter
import dev.kolib.app.ui.library.LibrarySort
import dev.kolib.app.ui.library.LibrarySorting
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import kotlin.random.Random

/**
 * How long the library's everyday work takes with 5,000 books: searching, sorting, grouping comics into series, loading
 * the library and looking books up. Writes the times to build/reports/benchmarks/library.txt. It only uses what 3.6.2
 * has too, so the same file run on 3.6.2 gives the times to compare with.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryBench {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun searchAndSort() {
        val books = library(5000)
        val queries = listOf(
            "the",
            "bronte",
            "Brontë",
            "author:tolkien",
            "series:\"wheel of time\"",
            "pages:>300",
            "tag:history or tag:fantasy",
            "not kobo:yes rating:>=4",
            "zzzz nothing matches",
        )
        for (q in queries) {
            time("search “$q”") { LibrarySorting.filter(books, q, LibraryFilter.ALL, null, LibrarySort.TITLE) }
        }
        // Typing a search a letter at a time, each letter searching again.
        time("typing “sanderson” a letter at a time") {
            for (i in 1.."sanderson".length) LibrarySorting.filter(books, "sanderson".take(i), LibraryFilter.ALL, null, LibrarySort.ADDED)
        }
        for (sort in LibrarySort.entries) {
            time("sort by ${sort.name.lowercase()}") { LibrarySorting.filter(books, "", LibraryFilter.ALL, null, sort) }
        }
        assertTrue(LibrarySorting.filter(books, "author:tolkien", LibraryFilter.ALL, null, LibrarySort.TITLE).isNotEmpty())
    }

    @Test
    fun comicSeries() {
        val comics = comics(1500)
        time("comic series of 1,500 comics") { ComicSeries.entries(comics) }
        time("series found for 1,500 comics with none") { ComicSeries.assignAll(comics.map { it.copy(meta = it.meta.copy(series = null, seriesIndex = null)) }) }
    }

    @Test
    fun loadAndLookUp() {
        val name = "bench-" + UUID.randomUUID()
        val root = File(context.filesDir, name)
        val books = library(5000)
        val db = LibraryDb(context, "$name.db")
        val sql = db.writableDatabase
        sql.beginTransaction()
        try {
            for (b in books) {
                db.upsert(b)
                File(root, b.id).mkdirs()
                File(root, "${b.id}/book.epub").writeText("")
            }
            sql.setTransactionSuccessful()
        } finally {
            sql.endTransaction()
        }
        db.close()
        var library: Library? = null
        time("load 5,000 books", runs = 5) {
            library = Library(context, root, "$name.db").also { runBlocking { it.load() } }
        }
        val lib = library!!
        assertEquals(5000, lib.books.value.size)
        time("look up 5,000 books by id") { books.forEach { lib.book(it.id) } }
        val paths = books.mapNotNull { it.koboPath }
        time("look up ${paths.size} books by Kobo path") { paths.forEach { lib.byKoboPath(it.uppercase()) } }
        assertEquals(books.first { it.koboPath != null }.id, lib.byKoboPath(paths.first().uppercase())?.id)
        root.deleteRecursively()
    }

    @Test
    fun findOnKobo() {
        // Before sending, each book not yet linked to one on the Kobo is looked for there (the send window does it for
        // every book chosen).
        val books = library(5000).map { it.copy(koboPath = null) }
        val kobo = KoboSnapshot(
            dbVersion = 170,
            allBooks = books.take(3000).mapIndexed { i, b ->
                val path = "Books/${b.meta.authors.first()}/${b.meta.title} $i.kepub.epub"
                KoboBook(
                    contentId = "file:///mnt/onboard/$path", title = b.meta.title, author = b.meta.authors.joinToString(" & "),
                    subtitle = null, series = null, seriesNumber = null, description = null, publisher = null, language = "en",
                    isbn = null, mimeType = "application/x-kobo-epub+zip", format = "kepub", imageId = "img$i",
                    kind = BookKind.SIDELOADED, isDownloaded = true, isExpired = false, readStatus = ReadStatus.UNREAD,
                    percentRead = 0, lastReadMillis = null, addedMillis = null, fileSize = 1000L, relativePath = path,
                )
            },
            collections = emptyList(),
            collectionsByBook = emptyMap(),
            warnings = emptyList(),
        )
        val taken = HashSet<String>()
        var found = 0
        time("find 1,000 books among 3,000 on the Kobo", runs = 5) {
            found = books.take(1000).count { KoboSender.findOnKobo(kobo, it.meta) { p -> p in taken } != null }
        }
        assertTrue(found > 0)
    }

    @Test
    fun chapterForTheReader() {
        // A long chapter (about 300 KB), as the reader gets it ready each time it's opened.
        val paragraphs = (1..1500).joinToString("\n") { i ->
            "<p class=\"para\">Paragraph $i of the chapter,&nbsp;with <i>some words in italics</i> and a <a href=\"#n$i\">note</a> " +
                "that runs on for a while &mdash; as a novel&rsquo;s paragraphs do, more or less.</p>"
        }
        val chapter = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!DOCTYPE html>\n" +
            "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>Chapter</title><link rel=\"stylesheet\" href=\"style.css\"/></head>" +
            "<body><h1>Chapter One</h1>\n$paragraphs\n</body></html>"
        var type = ""
        time("get a 300 KB chapter ready for the reader") { type = BookServer.prepare(chapter, BookServer.READER_HEAD).first }
        assertEquals("application/xhtml+xml", type)
    }

    // ---- the library -----------------------------------------------------------------------------------------

    private val words = listOf(
        "the", "shadow", "of", "night", "river", "king", "stone", "garden", "winter", "light", "city", "storm", "glass",
        "silent", "empire", "dragon", "letters", "house", "war", "peace", "journey", "ancient", "secret", "fire", "sea",
        "mountain", "bronze", "crown", "song", "wolves", "Ærøskøbing", "café", "naïve", "Zürich", "señor", "fiancée",
    )
    private val authors = listOf(
        "J. R. R. Tolkien", "Brandon Sanderson", "Charlotte Brontë", "Emily Brontë", "Gabriel García Márquez",
        "Fyodor Dostoevsky", "Haruki Murakami", "Ursula K. Le Guin", "Terry Pratchett", "Robert Jordan",
        "Hilary Mantel", "Mary Beard", "Tom Holland", "Herodotus", "Thucydides", "Jane Austen", "Leo Tolstoy",
        "Agatha Christie", "Arthur Conan Doyle", "Émile Zola", "Victor Hugo", "Umberto Eco", "Italo Calvino",
    )
    private val series = listOf(
        "The Wheel of Time", "Discworld", "The Stormlight Archive", "Mistborn", "Earthsea", "Wolf Hall",
        "Sherlock Holmes", "Hercule Poirot", "Les Rougon-Macquart", null, null, null, null,
    )
    private val tags = listOf("fantasy", "history", "classics", "mystery", "science fiction", "philosophy", "war", "ancient")
    private val collections = listOf("To read", "Favourites", "Greek", "Rome", "Holiday", "Book club")

    private fun library(n: Int): List<LibraryBook> {
        val r = Random(42)
        return List(n) { i ->
            val title = List(2 + r.nextInt(4)) { words[r.nextInt(words.size)] }.joinToString(" ").replaceFirstChar { it.uppercase() }
            val s = series[r.nextInt(series.size)]
            LibraryBook(
                id = "book-$i",
                meta = BookMetadata(
                    title = if (r.nextInt(5) == 0) "The $title" else title,
                    authors = List(1 + if (r.nextInt(8) == 0) 1 else 0) { authors[r.nextInt(authors.size)] },
                    series = s,
                    seriesIndex = s?.let { (1 + r.nextInt(14)).toDouble() },
                    tags = tags.shuffled(r).take(r.nextInt(4)),
                    publisher = if (r.nextBoolean()) "Penguin" else null,
                    published = if (r.nextInt(6) == 0) null else (1800 + r.nextInt(225)).toString(),
                    language = "en",
                    rating = if (r.nextInt(3) == 0) null else 2 * (1 + r.nextInt(5)),
                ),
                collections = collections.shuffled(r).take(r.nextInt(3)),
                fileSize = 100_000L + r.nextInt(5_000_000),
                hasCover = true,
                coverVersion = 0L,
                addedAt = 1_600_000_000_000L + r.nextLong(100_000_000_000L),
                modifiedAt = 1_600_000_000_000L + r.nextLong(100_000_000_000L),
                source = BookSource.FILE,
                originalName = "$title.epub",
                koboPath = if (r.nextBoolean()) "Books/Author $i/$title.kepub.epub" else null,
                sentAt = null,
                words = if (r.nextInt(10) == 0) null else 20_000 + r.nextInt(300_000),
            )
        }
    }

    private fun comics(n: Int): List<LibraryBook> {
        val names = listOf("Saga", "Berserk", "One Piece", "Bone", "Sandman", "Monstress", "Hellboy", "Usagi Yojimbo", "Akira", "Blacksad")
        val r = Random(7)
        return List(n) { i ->
            val name = names[r.nextInt(names.size)]
            val file = when (r.nextInt(4)) {
                0 -> "$name %03d.cbz".format(1 + r.nextInt(200))
                1 -> "$name Vol. ${1 + r.nextInt(30)}.cbz"
                2 -> "$name - Chapter ${1 + r.nextInt(400)} (Digital).cbr"
                else -> "${name}_v${1 + r.nextInt(20)}_c${1 + r.nextInt(150)}.cbz"
            }
            val base = library(1).first()
            base.copy(
                id = "comic-$i",
                meta = base.meta.copy(title = file.substringBeforeLast('.'), series = if (r.nextBoolean()) name else null, seriesIndex = null),
                originalName = file,
                sourceFormat = "CBZ",
            )
        }
    }

    // ---- timing ----------------------------------------------------------------------------------------------

    /** Runs [work] a few times to warm up, then [runs] times, and keeps the middle time. */
    private fun time(case: String, runs: Int = 9, work: () -> Unit) {
        repeat(3) { work() }
        val times = List(runs) {
            val start = System.nanoTime()
            work()
            (System.nanoTime() - start) / 1_000_000.0
        }.sorted()
        results += "$case: ${"%.1f".format(java.util.Locale.ROOT, times[times.size / 2])} ms"
    }

    companion object {
        private val results = java.util.Collections.synchronizedList(mutableListOf<String>())

        @AfterClass
        @JvmStatic
        fun write() {
            val out = File("build/reports/benchmarks/library.txt")
            out.parentFile?.mkdirs()
            out.appendText(results.joinToString("\n", postfix = "\n"))
            println(results.joinToString("\n"))
        }
    }
}
