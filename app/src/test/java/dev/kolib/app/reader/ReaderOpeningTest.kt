package dev.kolib.app.reader

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.epub.BookStructure
import dev.kolib.app.epub.EpubFile
import dev.kolib.app.epub.EpubFileFiles
import dev.kolib.app.epub.TestBooks
import dev.kolib.app.library.BookSource
import dev.kolib.app.library.Library
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.log.AppLog
import dev.kolib.app.ui.theme.AppSurface
import dev.kolib.app.ui.reader.BookReader
import dev.kolib.app.ui.theme.ThemeChoice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

/** Opening a library book in the reader, as the app does: with its saved place, bookmarks and highlights. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderOpeningTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @get:Rule
    val compose = createComposeRule()

    private fun garden(): Pair<Library, LibraryBook> {
        val lib = Library(context, File(context.filesDir, "open-" + UUID.randomUUID()), null)
        runBlocking { lib.load() }
        val f = TestBooks.garden(File(context.cacheDir, "g-${UUID.randomUUID()}.epub"))
        runBlocking { lib.import("garden.epub", { f.inputStream() }, BookSource.FILE) }
        return lib to lib.books.value.first()
    }

    private val place = ReaderPosition("OEBPS/text/ch2.xhtml", "1/0:0", 0.5f, 0.4f, "The rain fell", "Chapter 2", 1_794_300_000_000L)

    private fun readBefore(lib: Library, book: LibraryBook) {
        val note = Annotation(path = "OEBPS/text/ch1.xhtml", start = "1/0:0", end = "1/0:20", text = "Rose walked into the garden.",
            color = HighlightColor.YELLOW, note = "A name and a flower.", chapterTitle = "Chapter 1: Rose", bookProgress = 0.1f, created = 1_794_300_000_000L)
        ReaderStore(lib.bookDir(book.id)).save(ReaderState(place, listOf(place), listOf(note)))
    }

    @Test
    fun aBookReadBeforeOpensWhereItWasLeft() {
        val (lib, book) = garden()
        readBefore(lib, book)
        EpubFile.open(lib.epubFile(book.id)).use { epub ->
            val files = EpubFileFiles(epub)
            val c = ReaderController(files, BookStructure(files), book.title, "en", ReaderStore(lib.bookDir(book.id)), ReaderSettings(), context.assets)
            assertEquals(place, c.position)
            assertEquals(listOf(place), c.bookmarks)
            assertEquals(listOf("A name and a flower."), c.annotations.map { it.note })
        }
    }

    /**
     * A book with a cover page, whose guide and landmarks say its text starts at the first chapter: read for the
     * first time, it opens at its cover, not at the first chapter, unless another page was chosen in the editor.
     */
    @Test
    fun aNewBookOpensAtItsCover() {
        val png = android.util.Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==", 0)
        val words = (1..400).joinToString(" ") { "word$it" }
        fun page(title: String, body: String) = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>$title</title></head><body>$body</body></html>""".toByteArray()
        val opf = """<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid" version="3.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>The Lamp</dc:title><dc:identifier id="uid">urn:uuid:7</dc:identifier><dc:language>en</dc:language><meta name="cover" content="pic"/></metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="pic" href="images/cover.png" media-type="image/png" properties="cover-image"/>
    <item id="cover" href="text/cover.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine><itemref idref="cover"/><itemref idref="ch1"/><itemref idref="ch2"/></spine>
  <guide><reference type="cover" title="Cover" href="text/cover.xhtml"/><reference type="text" title="Start" href="text/ch1.xhtml"/></guide>
</package>"""
        val nav = """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body>
<nav epub:type="toc"><ol><li><a href="text/ch1.xhtml">One</a></li><li><a href="text/ch2.xhtml">Two</a></li></ol></nav>
<nav epub:type="landmarks" hidden=""><ol><li><a epub:type="cover" href="text/cover.xhtml">Cover</a></li><li><a epub:type="bodymatter" href="text/ch1.xhtml">Start</a></li></ol></nav></body></html>"""
        fun book(opf: String) = dev.kolib.app.epub.TestEpubs.build(
            File(context.cacheDir, "lamp-${UUID.randomUUID()}.epub"),
            linkedMapOf(
                "META-INF/container.xml" to dev.kolib.app.epub.TestEpubs.CONTAINER.toByteArray(),
                "OEBPS/content.opf" to opf.toByteArray(),
                "OEBPS/nav.xhtml" to nav.toByteArray(),
                "OEBPS/images/cover.png" to png,
                "OEBPS/text/cover.xhtml" to page("Cover", "<div><img src=\"../images/cover.png\" alt=\"Cover\"/></div>"),
                "OEBPS/text/ch1.xhtml" to page("One", "<h1>One</h1><p>$words</p>"),
                "OEBPS/text/ch2.xhtml" to page("Two", "<h1>Two</h1><p>$words</p>"),
            ),
        )
        EpubFile.open(book(opf)).use { epub ->
            val files = EpubFileFiles(epub)
            val structure = BookStructure(files)
            // The book says its text starts at the first chapter...
            assertEquals("OEBPS/text/ch1.xhtml", dev.kolib.app.epub.ChapterOps.startPath(structure))
            // ...but KoLib opens it at its cover, and its editor says so...
            assertEquals("OEBPS/text/cover.xhtml", dev.kolib.app.epub.ChapterOps.opensAt(structure))
            for (flow in dev.kolib.app.reader.ReaderFlow.entries) {
                val c = ReaderController(files, structure, "The Lamp", "en", null, ReaderSettings(flow = flow), context.assets)
                c.start()
                // ...whether its pages are turned or scrolled.
                assertEquals(flow.name, 0, c.chapterIndex)
            }
        }
        // A page chosen with Open the book here in the editor is where it opens.
        EpubFile.open(book(opf.replace("</metadata>", "<meta name=\"kolib:start\" content=\"text/ch2.xhtml\"/></metadata>"))).use { epub ->
            val files = EpubFileFiles(epub)
            val structure = BookStructure(files)
            assertEquals("OEBPS/text/ch2.xhtml", dev.kolib.app.epub.ChapterOps.opensAt(structure))
            for (flow in dev.kolib.app.reader.ReaderFlow.entries) {
                val c = ReaderController(files, structure, "The Lamp", "en", null, ReaderSettings(flow = flow), context.assets)
                c.start()
                assertEquals(flow.name, 2, c.chapterIndex)
            }
        }
    }

    @Test
    fun theLibrarysReaderOpensABook() {
        val (lib, book) = garden()
        readBefore(lib, book)
        val settings = ReaderSettingsStore(context)
        // The percent read in the margin, to see that the page is open (whichever way the screen is held).
        for (sideways in listOf(false, true)) settings.update(sideways) { it.copy(marginItems = it.marginItems + (MarginItem.PERCENT to MarginSpot.BOTTOM_RIGHT)) }
        AppLog.clear()
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { BookReader(book, lib, settings, onClose = {}, onEdit = null) } }
        // Either the page with its margins, or the "couldn't be opened" screen.
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("Back").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("%", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        val problems = AppLog.snapshot().filter { it.level == AppLog.Level.ERROR }.map { it.format() }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
        assertTrue(compose.onAllNodesWithText("Back").fetchSemanticsNodes().isEmpty())
    }

    /** Each chapter's number and ornament in a file of its own, as in some omnibus editions. */
    private fun openings(): File {
        val words = (1..400).joinToString(" ") { "word$it" }
        fun page(t: String, body: String) = dev.kolib.app.epub.BookAssembly.chapterPage(t, "en", body, styles = emptyList(), heading = "h2")
        val parts = listOf(
            dev.kolib.app.epub.BookAssembly.Part("OEBPS/text/o1.xhtml", "application/xhtml+xml", page("Chapter 1", "").toByteArray()),
            dev.kolib.app.epub.BookAssembly.Part("OEBPS/text/c1.xhtml", "application/xhtml+xml", page("The Hook", "<p>$words</p>").toByteArray()),
            dev.kolib.app.epub.BookAssembly.Part("OEBPS/text/o2.xhtml", "application/xhtml+xml", page("Chapter 2", "").toByteArray()),
            dev.kolib.app.epub.BookAssembly.Part("OEBPS/text/c2.xhtml", "application/xhtml+xml", page("Strangers", "<p>$words</p>").toByteArray()),
        )
        val spine = parts.map { dev.kolib.app.epub.BookAssembly.SpineEntry(it.path) }
        val toc = listOf(dev.kolib.app.epub.TocNode("1 The Hook", "OEBPS/text/o1.xhtml", null), dev.kolib.app.epub.TocNode("2 Strangers", "OEBPS/text/o2.xhtml", null))
        val f = File(context.cacheDir, "openings-${UUID.randomUUID()}.epub")
        dev.kolib.app.epub.BookAssembly.write(f, dev.kolib.app.epub.BookMetadata(title = "Openings"), parts, spine, toc)
        return f
    }

    @Test
    fun aChaptersOpeningIsShownWithItsChapter() {
        EpubFile.open(openings()).use { epub ->
            val files = EpubFileFiles(epub)
            val c = ReaderController(files, BookStructure(files), "Openings", "en", null, ReaderSettings(), context.assets)
            assertTrue(c.isOpening(0) && !c.isOpening(1) && c.isOpening(2))
            // Opening the first chapter's opening opens its text, which shows it; titled as the contents title it.
            c.open(0, org.json.JSONObject().put("type", "start"))
            assertEquals(1, c.chapterIndex)
            assertEquals("1 The Hook", c.chapterTitle)
            assertTrue("OEBPS/text/o1.xhtml" in c.contentsPaths)
            // Nothing before it: its opening is already on screen.
            assertTrue(!c.canMove(-1))
            // On to the next chapter (past its opening), and back.
            c.nextChapter()
            assertEquals(3, c.chapterIndex)
            assertEquals("2 Strangers", c.chapterTitle)
            c.previousChapter()
            assertEquals(1, c.chapterIndex)
            // Switched off, the openings are pages of their own again.
            c.applySettings(c.settings.copy(joinOpenings = false))
            assertTrue(!c.isOpening(0))
            c.open(0, org.json.JSONObject().put("type", "start"))
            assertEquals(0, c.chapterIndex)
        }
    }
}
