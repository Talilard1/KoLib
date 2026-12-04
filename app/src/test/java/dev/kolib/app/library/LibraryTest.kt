package dev.kolib.app.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.epub.EpubFile
import dev.kolib.app.epub.TestEpubs
import dev.kolib.app.fake.FakeDocumentsProvider
import dev.kolib.app.fake.FakeKobo
import dev.kolib.app.kobo.KoboRepository
import dev.kolib.app.ui.cover.CoverCrop
import dev.kolib.app.ui.cover.CoverFit
import dev.kolib.app.ui.cover.CoverRendering
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** The library end to end: adding files and Kobo books, editing details, and replacing covers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "test-" + UUID.randomUUID()
    private val root = File(context.filesDir, name)

    private fun library() = Library(context, root, "$name.db")

    private fun realJpeg(w: Int, h: Int, color: Int = 0xFF2C4A6E.toInt()): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawColor(color)
            drawCircle(w / 2f, h / 2f, w / 4f, Paint().apply { this.color = Color.WHITE })
        }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private fun histories(): File = TestEpubs.calibreEpub2(
        File(context.cacheDir, "$name/The Histories.epub"),
        extra = mapOf("OEBPS/cover.jpeg" to realJpeg(600, 900)),
    )

    @Test
    fun addsAFileAndKeepsEditsInsideIt() = runBlocking {
        val lib = library().apply { load() }
        val file = histories()
        val added = lib.import("The Histories.epub", { file.inputStream() }, BookSource.FILE)
        assertTrue(added.toString(), added is ImportOutcome.Added)
        val book = (added as ImportOutcome.Added).book
        assertEquals("The Histories", book.title)
        assertEquals(listOf("Herodotus"), book.meta.authors)
        assertEquals("Penguin Classics #3", book.meta.seriesLabel)
        assertEquals(listOf("History", "Classics"), book.meta.tags)
        assertTrue(book.hasCover)
        assertEquals(600, BitmapFactory.decodeFile(lib.coverFile(book.id).path).width)

        // The same book again is recognised.
        assertTrue(lib.import("copy.epub", { file.inputStream() }, BookSource.FILE) is ImportOutcome.AlreadyThere)
        // Something that isn't an EPUB is turned away with a reason.
        val junk = lib.import("notes.epub", { "hello".byteInputStream() }, BookSource.FILE)
        assertTrue(junk is ImportOutcome.Failed)

        val edited = lib.updateDetails(
            book.id,
            book.meta.copy(title = "Histories", authors = listOf("Herodotus", "Tom Holland"), tags = listOf("History"), series = null, seriesIndex = null),
            listOf("Classics", "To Read", "classics"),
        )
        assertEquals("Histories", edited.title)
        assertEquals(listOf("Classics", "To Read"), edited.collections)
        assertTrue(edited.modifiedAt >= book.modifiedAt)

        // The changes are in the file itself, not just the app's list.
        val inFile = EpubFile.open(lib.epubFile(book.id)).use { it.opf.readMetadata() }
        assertEquals("Histories", inFile.title)
        assertEquals(listOf("Herodotus", "Tom Holland"), inFile.authors)
        assertEquals(listOf("History"), inFile.tags)
        assertNull(inFile.series)

        // And they survive the app restarting.
        val again = library().apply { load() }
        val reloaded = again.book(book.id)!!
        assertEquals("Histories", reloaded.title)
        assertEquals(listOf("Classics", "To Read"), reloaded.collections)
        assertEquals(BookSource.FILE, reloaded.source)

        again.delete(listOf(book.id))
        assertFalse(again.bookDir(book.id).exists())
        assertTrue(again.books.value.isEmpty())
    }

    @Test
    fun booksCanBeMadePutTogetherAndSplit() = runBlocking {
        val lib = library().apply { load() }
        // A new book to write, in the collections asked for.
        val fresh = lib.createBook(dev.kolib.app.epub.BookMetadata(title = "My Story", authors = listOf("Sam Writer"), language = "en"), listOf("Writing"))
        assertEquals("My Story", fresh.title)
        assertEquals(listOf("Writing"), fresh.collections)
        // Another with the same title is a book of its own, not "already there".
        val second = lib.createBook(dev.kolib.app.epub.BookMetadata(title = "My Story"))
        assertTrue(second.id != fresh.id)

        val hist = (lib.import("The Histories.epub", { histories().inputStream() }, BookSource.FILE) as ImportOutcome.Added).book
        lib.updateDetails(hist.id, hist.meta, listOf("Classics"))
        val gardenFile = dev.kolib.app.epub.TestBooks.garden(File(context.cacheDir, "$name/garden.epub"))
        val garden = (lib.import("garden.epub", { gardenFile.inputStream() }, BookSource.FILE) as ImportOutcome.Added).book
        lib.updateDetails(garden.id, garden.meta, listOf("Gothic"))

        // Put together: one book in both books' collections, with the first one's cover. Both stay.
        val merged = lib.mergeBooks(listOf(hist.id, garden.id), dev.kolib.app.epub.BookMetadata(title = "Two in One"), coverFrom = 0)
        assertEquals("Two in One", merged.title)
        assertEquals(listOf("Classics", "Gothic"), merged.collections)
        assertTrue(merged.hasCover)
        assertEquals(5, lib.books.value.size)

        // And split back into two, where the second book starts.
        val pages = lib.pagesOf(merged.id)
        val cut = pages.indexOfFirst { it.path.startsWith("OEBPS/book-2/") }
        assertTrue(cut > 0)
        val parts = lib.splitBook(merged.id, listOf(cut), listOf(dev.kolib.app.epub.BookMetadata(title = "First"), dev.kolib.app.epub.BookMetadata(title = "Second")))
        assertEquals(listOf("First", "Second"), parts.map { it.title })
        assertTrue(parts.all { it.collections == listOf("Classics", "Gothic") })
        assertTrue(parts[0].hasCover)
        assertEquals(7, lib.books.value.size)
        // Nothing is left lying about in the folder books are made in.
        assertTrue(File(root, ".incoming").listFiles().orEmpty().isEmpty())
        // A cut past the end makes nothing, and says why.
        try {
            lib.splitBook(hist.id, listOf(99), listOf(dev.kolib.app.epub.BookMetadata(title = "x"), dev.kolib.app.epub.BookMetadata(title = "y")))
            throw AssertionError("A cut past the end shouldn't make anything")
        } catch (e: dev.kolib.app.epub.AssemblyException) {
            assertEquals(7, lib.books.value.size)
        }
    }

    /** Two books in one, whose title page (given to both when it's split) has a picture on it. */
    private fun omnibusWithAPictureOnItsTitlePage(): File {
        val names = listOf("cover", "title", "a", "a1", "b", "b1")
        val opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">urn:uuid:omni-pic</dc:identifier><dc:title>Both Books</dc:title><dc:language>en</dc:language></metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="cimg" href="images/cover.jpg" media-type="image/jpeg" properties="cover-image"/>
    <item id="logo" href="images/logo.jpg" media-type="image/jpeg"/>
${names.joinToString("\n") { "    <item id=\"$it\" href=\"text/$it.xhtml\" media-type=\"application/xhtml+xml\"/>" }}
  </manifest>
  <spine>
${names.joinToString("\n") { "    <itemref idref=\"$it\"/>" }}
  </spine>
</package>"""
        val nav = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body>
<nav epub:type="toc"><ol><li><a href="text/title.xhtml">Title Page</a></li><li><a href="text/a.xhtml">Book A</a><ol><li><a href="text/a1.xhtml">A One</a></li></ol></li><li><a href="text/b.xhtml">Book B</a><ol><li><a href="text/b1.xhtml">B One</a></li></ol></li></ol></nav>
</body></html>"""
        fun page(title: String, body: String) = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>$title</title></head><body>$body</body></html>"""
        val files = linkedMapOf(
            "META-INF/container.xml" to TestEpubs.CONTAINER.toByteArray(),
            "OEBPS/content.opf" to opf.toByteArray(),
            "OEBPS/nav.xhtml" to nav.toByteArray(),
            "OEBPS/images/cover.jpg" to realJpeg(600, 900, Color.RED),
            "OEBPS/images/logo.jpg" to realJpeg(300, 200, Color.BLUE),
            "OEBPS/text/cover.xhtml" to page("Cover", "<div><img src=\"../images/cover.jpg\" alt=\"Cover\"/></div>").toByteArray(),
            "OEBPS/text/title.xhtml" to page("Title Page", "<div><img src=\"../images/logo.jpg\" alt=\"\"/></div><h1>Both Books</h1><p>A. Writer</p>").toByteArray(),
        )
        for ((n, t) in listOf("a" to "Book A", "a1" to "A One", "b" to "Book B", "b1" to "B One")) {
            files["OEBPS/text/$n.xhtml"] = page(t, "<h1>$t</h1>" + "<p>Words of $t.</p>".repeat(20)).toByteArray()
        }
        return TestEpubs.build(File(context.cacheDir, "$name/omnibus-pic.epub").apply { parentFile?.mkdirs() }, files)
    }

    @Test
    fun aSplitBookOpeningOnASharedTitlePageGetsACoverOfItsOwn() = runBlocking {
        val lib = library().apply { load() }
        val f = omnibusWithAPictureOnItsTitlePage()
        val omni = (lib.import("omnibus.epub", { f.inputStream() }, BookSource.FILE) as ImportOutcome.Added).book
        val pages = lib.pagesOf(omni.id)
        val cut = pages.indexOfFirst { it.path.endsWith("b.xhtml") }
        val title = pages.indexOfFirst { it.path.endsWith("title.xhtml") }
        val parts = lib.splitBook(
            omni.id, listOf(cut), listOf(dev.kolib.app.epub.BookMetadata(title = "Book A"), dev.kolib.app.epub.BookMetadata(title = "Book B")),
            dev.kolib.app.epub.BookAssembly.Shared(listOf(title), emptyList()),
        )
        // The first keeps the omnibus's cover; the second opens on the title page, whose picture isn't its cover.
        assertTrue(parts[0].hasCover)
        assertFalse(parts[1].hasCover)
        // One drawn for it is added as its cover, and the title page keeps its picture.
        val drawn = realJpeg(536, 724, Color.GREEN)
        val covered = lib.updateCover(parts[1].id, drawn, "image/jpeg", 536, 724, first = true)
        assertTrue(covered.hasCover)
        dev.kolib.app.epub.EpubFile.open(lib.epubFile(parts[1].id)).use { epub ->
            val cover = epub.findCover()!!
            assertTrue(cover.declared)
            assertFalse(cover.path.endsWith("logo.jpg"))
            assertArrayEquals(drawn, epub.readBytes(cover.path))
            val logo = epub.opf.items.first { it.href.endsWith("logo.jpg") }
            assertArrayEquals(realJpeg(300, 200, Color.BLUE), epub.readBytes(epub.resolve(logo.href)))
            assertTrue(epub.readText(epub.resolve(epub.opf.spineHrefs().first()))!!.contains("logo.jpg"))
        }
    }

    /**
     * With one cover design for every book a split makes, the first book's cover (the omnibus's) is replaced too, and
     * kept: Restore original puts it back. The second's title page keeps its picture all the while.
     */
    @Test
    fun aSplitBooksOwnCoverCanBeReplacedByTheSetsDesignAndPutBack() = runBlocking {
        val lib = library().apply { load() }
        val f = omnibusWithAPictureOnItsTitlePage()
        val omni = (lib.import("omnibus.epub", { f.inputStream() }, BookSource.FILE) as ImportOutcome.Added).book
        val pages = lib.pagesOf(omni.id)
        val cut = pages.indexOfFirst { it.path.endsWith("b.xhtml") }
        val title = pages.indexOfFirst { it.path.endsWith("title.xhtml") }
        val parts = lib.splitBook(
            omni.id, listOf(cut), listOf(dev.kolib.app.epub.BookMetadata(title = "Book A"), dev.kolib.app.epub.BookMetadata(title = "Book B")),
            dev.kolib.app.epub.BookAssembly.Shared(listOf(title), emptyList()),
        )
        val first = lib.epubFile(parts[0].id).let { file -> dev.kolib.app.epub.EpubFile.open(file).use { it.readBytes(it.findCover()!!.path)!! } }
        // As the split does it: a book with a cover has it replaced; one without gets one added.
        val drawnA = realJpeg(536, 724, Color.GREEN)
        val drawnB = realJpeg(536, 724, Color.YELLOW)
        lib.updateCover(parts[0].id, drawnA, "image/jpeg", 536, 724, first = !parts[0].hasCover)
        lib.updateCover(parts[1].id, drawnB, "image/jpeg", 536, 724, first = !parts[1].hasCover)
        for ((id, drawn) in listOf(parts[0].id to drawnA, parts[1].id to drawnB)) {
            dev.kolib.app.epub.EpubFile.open(lib.epubFile(id)).use { epub -> assertArrayEquals(drawn, epub.readBytes(epub.findCover()!!.path)) }
        }
        dev.kolib.app.epub.EpubFile.open(lib.epubFile(parts[1].id)).use { epub ->
            val logo = epub.opf.items.first { it.href.endsWith("logo.jpg") }
            assertArrayEquals(realJpeg(300, 200, Color.BLUE), epub.readBytes(epub.resolve(logo.href)))
        }
        // The first's own cover was kept, and goes back.
        lib.restoreOriginalCover(parts[0].id)
        dev.kolib.app.epub.EpubFile.open(lib.epubFile(parts[0].id)).use { epub -> assertArrayEquals(first, epub.readBytes(epub.findCover()!!.path)) }
    }

    @Test
    fun aBookAlreadyThereCanBeReplacedOrAddedAsWell() = runBlocking {
        val lib = library().apply { load() }
        val book = (lib.import("The Histories.epub", { histories().inputStream() }, BookSource.FILE) as ImportOutcome.Added).book
        lib.updateDetails(book.id, book.meta, listOf("Classics"))
        lib.markSent(book.id, "Herodotus/The Histories - Herodotus.kepub.epub")
        lib.updateCover(book.id, realJpeg(1072, 1448, Color.RED), "image/jpeg", 1072, 1448)
        lib.originalTextFile(book.id).writeText("the text as it was before it was edited")
        val before = lib.book(book.id)!!

        // A newer file of the same book: more text and another cover.
        val newer = TestEpubs.calibreEpub2(
            File(context.cacheDir, "$name/newer.epub"),
            extra = mapOf(
                "OEBPS/cover.jpeg" to realJpeg(600, 900, Color.BLUE),
                "OEBPS/text/part0000.html" to ("<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>" +
                    "Herodotus of Halicarnassus here presents his research. ".repeat(40) + "</p></body></html>").toByteArray(),
            ),
        )
        // Not asked to keep it aside: turned away as before, with nothing kept.
        val plain = lib.import("newer.epub", { newer.inputStream() }, BookSource.FILE)
        assertTrue(plain is ImportOutcome.AlreadyThere && plain.held == null)
        // Asked to: kept aside, with what's in it, to replace the book or be added as well.
        val held = lib.import("newer.epub", { newer.inputStream() }, BookSource.FILE, hold = true) as ImportOutcome.AlreadyThere
        assertEquals(book.id, held.existing.id)
        assertTrue(held.held!!.exists())
        assertEquals("The Histories", held.meta!!.title)
        assertEquals(1, lib.books.value.size)

        // Replace: the new file goes in the book's place...
        val replaced = lib.replaceWith(book.id, held.held!!, "newer.epub")
        assertEquals(book.id, replaced.id)
        assertEquals(1, lib.books.value.size)
        EpubFile.open(lib.epubFile(book.id)).use { e ->
            assertTrue(e.readText(e.contentDocuments().first { it.endsWith("part0000.html") })!!.contains("presents his research"))
        }
        assertTrue(replaced.words!! > before.words!!)
        assertTrue(replaced.coverVersion > before.coverVersion)
        val thumb = BitmapFactory.decodeFile(lib.coverFile(book.id).path)
        assertTrue("the new file's cover", Color.blue(thumb.getPixel(4, 4)) > 180 && Color.red(thumb.getPixel(4, 4)) < 80)
        assertEquals("newer.epub", replaced.originalName)
        // ...keeping its collections and its place on the Kobo, so it can be updated there.
        assertEquals(listOf("Classics"), replaced.collections)
        assertEquals("Herodotus/The Histories - Herodotus.kepub.epub", replaced.koboPath)
        assertTrue(replaced.modifiedAt >= before.modifiedAt)
        // What was kept of the old file, to put back, belonged to it and has gone.
        assertFalse(lib.hasOriginalText(book.id))
        assertNull(lib.savedOriginalCover(book.id))

        // Keep both: the same file added as a book of its own, as it is.
        val again = lib.import("newer.epub", { newer.inputStream() }, BookSource.FILE, hold = true) as ImportOutcome.AlreadyThere
        val second = lib.addAnyway(again.held!!, "newer.epub")
        assertTrue(second.id != book.id)
        assertEquals("The Histories", second.title)
        assertTrue(second.collections.isEmpty())
        assertNull(second.koboPath)
        assertEquals(2, lib.books.value.size)

        // Files nobody decided about are cleared away the next time the library opens.
        val third = lib.import("newer.epub", { newer.inputStream() }, BookSource.FILE, hold = true) as ImportOutcome.AlreadyThere
        assertTrue(third.held!!.exists())
        library().load()
        assertFalse(third.held!!.exists())
    }

    @Test
    fun aBookCanBeDuplicated() = runBlocking {
        val lib = library().apply { load() }
        val book = (lib.import("The Histories.epub", { histories().inputStream() }, BookSource.FILE) as ImportOutcome.Added).book
        lib.updateDetails(book.id, book.meta, listOf("Classics"))
        lib.markSent(book.id, "Herodotus/The Histories - Herodotus.kepub.epub")

        val copy = lib.duplicate(book.id)
        assertTrue(copy.id != book.id)
        assertEquals("The Histories (copy)", copy.title)
        assertEquals(listOf("Herodotus"), copy.meta.authors)
        assertEquals("Penguin Classics #3", copy.meta.seriesLabel)
        assertEquals(listOf("Classics"), copy.collections)
        assertNull("not on the Kobo", copy.koboPath)
        assertTrue(copy.hasCover)
        EpubFile.open(lib.epubFile(copy.id)).use { assertEquals("The Histories (copy)", it.opf.readMetadata().title) }
        // The book itself is as it was.
        assertEquals("The Histories", lib.book(book.id)!!.title)
        EpubFile.open(lib.epubFile(book.id)).use { assertEquals("The Histories", it.opf.readMetadata().title) }

        // Another copy, or a copy of the copy, is numbered.
        assertEquals("The Histories (copy 2)", lib.duplicate(book.id).title)
        assertEquals("The Histories (copy 3)", lib.duplicate(copy.id).title)
        assertEquals(4, lib.books.value.size)
        assertTrue(File(root, ".incoming").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aCopyIsSavedAsEpubOrKepub() {
        val app = ApplicationProvider.getApplicationContext<dev.kolib.app.KoLibApp>()
        val vm = dev.kolib.app.LibraryViewModel(app)
        // The view model's own start (loading the library) first, so it can't overtake what follows.
        val started = System.currentTimeMillis() + 10_000
        while ((!vm.library.loaded || vm.library.books.value.isNotEmpty()) && System.currentTimeMillis() < started) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        repeat(10) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        val file = histories()
        val book = runBlocking { (vm.library.import("The Histories.epub", { file.inputStream() }, BookSource.FILE) as ImportOutcome.Added).book }
        assertEquals("The Histories - Herodotus.kepub.epub", vm.exportName(book.id, dev.kolib.app.kobo.SendFormat.KEPUB))
        val epub = File(context.cacheDir, "$name-copy.epub")
        val kepub = File(context.cacheDir, "$name-copy.kepub.epub")
        fun finish() {
            val deadline = System.currentTimeMillis() + 15_000
            while (vm.making.value != null && System.currentTimeMillis() < deadline) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                Thread.sleep(20)
            }
        }
        vm.exportBook(book.id, dev.kolib.app.kobo.SendFormat.EPUB, android.net.Uri.fromFile(epub))
        finish()
        vm.exportBook(book.id, dev.kolib.app.kobo.SendFormat.KEPUB, android.net.Uri.fromFile(kepub))
        finish()
        assertEquals("Saved “The Histories” as a kepub.", vm.message.value)
        // The EPUB is the library's file as it is; the kepub has Kobo's sentence marks.
        assertArrayEquals(vm.library.epubFile(book.id).readBytes(), epub.readBytes())
        EpubFile.open(kepub).use { k -> assertTrue(k.contentDocuments().any { k.readText(it)!!.contains("koboSpan") }) }
    }

    @Test
    fun filesAddedThatAreThereAlreadyWaitToBeToldWhatToDo() {
        val app = ApplicationProvider.getApplicationContext<dev.kolib.app.KoLibApp>()
        val vm = dev.kolib.app.LibraryViewModel(app)
        fun idleUntil(what: String, done: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 15_000
            while (!done() && System.currentTimeMillis() < deadline) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                Thread.sleep(10)
            }
            assertTrue(what, done())
        }
        idleUntil("the library loads") { vm.library.loaded }
        repeat(10) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        val file = histories()
        val uri = android.net.Uri.fromFile(file)

        vm.importUris(listOf(uri))
        idleUntil("added") { vm.job.value?.finished == true }
        assertEquals(1, vm.job.value!!.succeeded)
        assertTrue(vm.duplicates.value.isEmpty())
        vm.dismissJob()
        val first = vm.library.books.value.single()

        // The same file twice more: both are kept aside, and the job says they were already there.
        vm.importUris(listOf(uri, uri))
        idleUntil("added again") { vm.job.value?.finished == true }
        assertEquals(2, vm.job.value!!.alreadyThere)
        val held = vm.duplicates.value
        assertEquals(2, held.size)
        assertTrue(held.all { it.existingId == first.id && it.file.exists() && it.title == "The Histories" })

        // One replaces the book, the other is added as a book of its own.
        vm.resolveDuplicates(mapOf(held[0].key to dev.kolib.app.DuplicateChoice.REPLACE, held[1].key to dev.kolib.app.DuplicateChoice.KEEP_BOTH))
        assertTrue("the question goes straight away", vm.duplicates.value.isEmpty())
        assertNull("and so does the finished job it came from", vm.job.value)
        idleUntil("done") { vm.making.value == null && vm.library.books.value.size == 2 }
        assertEquals("Replaced 1 book with the new file. Added 1 book as a separate book.", vm.message.value)
        assertTrue(held.none { it.file.exists() })
        assertTrue(vm.library.book(first.id)!!.modifiedAt >= first.modifiedAt)

        // Skipped: nothing changes, and the files kept aside go.
        vm.consumeMessage()
        vm.importUris(listOf(uri))
        idleUntil("added once more") { vm.job.value?.finished == true }
        val skipped = vm.duplicates.value.single()
        vm.resolveDuplicates(emptyMap())
        assertEquals("Skipped “The Histories”.", vm.message.value)
        assertFalse(skipped.file.exists())
        assertEquals(2, vm.library.books.value.size)
    }

    @Test
    fun addsKoboBooksAsPlainEpubsWithTheirCollections() = runBlocking {
        val drive = File(context.cacheDir, "$name-kobo").also { FakeKobo.create(it) }
        val repo = KoboRepository(context)
        val session = repo.connect(FakeDocumentsProvider.install(drive)) {}
        val lib = library().apply { load() }

        val outcomes = session.snapshot.books.filter { it.isSideloaded }.map { lib.importFromKobo(session, it) }
        assertTrue(outcomes.filterNot { it is ImportOutcome.Added }.toString(), outcomes.all { it is ImportOutcome.Added })
        assertEquals(16, lib.books.value.size)

        val histories = lib.books.value.first { it.title == "The Histories" }
        assertEquals(BookSource.KOBO, histories.source)
        assertEquals("Books/Herodotus/The Histories.kepub.epub", histories.koboPath)
        assertEquals(listOf("Classics", "History", "To Read"), histories.collections)
        assertTrue(histories.hasCover)
        EpubFile.open(lib.epubFile(histories.id)).use { epub ->
            val chapter = epub.readText(epub.contentDocuments().first())!!
            assertFalse("Kobo spans removed", chapter.contains("koboSpan"))
            assertFalse("Kobo wrappers removed", chapter.contains("book-columns"))
            assertTrue(chapter.contains("It begins here. And so it goes."))
        }

        // The file had no author; the Kobo's record fills the gap.
        assertEquals(listOf("Herman Melville"), lib.books.value.first { it.title == "Moby-Dick" }.meta.authors)
        assertFalse(lib.books.value.first { it.title == "Leviathan" }.hasCover)
        assertEquals("Sherlock Holmes #2", lib.books.value.first { it.title == "The Sign of the Four" }.meta.seriesLabel)

        // Adding again changes nothing; store books can't be copied.
        val again = lib.importFromKobo(session, session.snapshot.books.first { it.title == "The Histories" })
        assertTrue(again is ImportOutcome.AlreadyThere)
        val store = lib.importFromKobo(session, session.snapshot.books.first { it.title == "War and Peace" })
        assertTrue(store is ImportOutcome.Failed)
        assertEquals(16, lib.books.value.size)
    }

    @Test
    fun theFirstCoverIsKeptAndCanBePutBack() = runBlocking {
        val lib = library().apply { load() }
        val file = histories()
        val book = (lib.import("h.epub", { file.inputStream() }, BookSource.FILE) as ImportOutcome.Added).book
        assertNull("nothing kept until the cover changes", lib.savedOriginalCover(book.id))
        val first = lib.originalCover(book.id)!!
        lib.updateCover(book.id, realJpeg(1072, 1448, Color.RED), "image/jpeg", 1072, 1448)
        assertArrayEquals(first, lib.savedOriginalCover(book.id))
        lib.updateCover(book.id, realJpeg(1072, 1448, Color.GREEN), "image/jpeg", 1072, 1448)
        assertArrayEquals("still the very first one", first, lib.savedOriginalCover(book.id))

        val restored = lib.restoreOriginalCover(book.id)
        assertArrayEquals("back exactly as it was", first, lib.originalCover(book.id))
        assertEquals(4L, restored.coverVersion)
        EpubFile.open(lib.epubFile(book.id)).use { epub ->
            val titlePage = epub.readText(epub.resolve("titlepage.xhtml"))!!
            assertTrue(titlePage, titlePage.contains("viewBox=\"0 0 600 900\""))
        }
        assertEquals(600, BitmapFactory.decodeFile(lib.coverFile(book.id).path).width)
    }

    @Test
    fun changingOnlyCollectionsLeavesTheBookAlone() = runBlocking {
        val lib = library().apply { load() }
        val file = histories()
        val book = (lib.import("h.epub", { file.inputStream() }, BookSource.FILE) as ImportOutcome.Added).book
        val bytes = lib.epubFile(book.id).readBytes()
        Thread.sleep(5)
        val saved = lib.updateDetails(book.id, book.meta, listOf("History", "To Read"))
        assertEquals(listOf("History", "To Read"), saved.collections)
        assertEquals("not an edit of the book", book.modifiedAt, saved.modifiedAt)
        assertArrayEquals(bytes, lib.epubFile(book.id).readBytes())

        // Sent somewhere new, it's a new book to the Kobo: what was agreed about its collections no longer holds.
        lib.applyKoboAgreement(listOf(Triple(book.id, null, listOf("History"))))
        assertEquals(listOf("History"), lib.book(book.id)!!.koboCollections)
        lib.markSent(book.id, "Herodotus/The Histories - Herodotus.kepub.epub")
        assertNull(lib.book(book.id)!!.koboCollections)
        lib.applyKoboAgreement(listOf(Triple(book.id, listOf("History", "To Read", "Greek"), listOf("History", "To Read", "Greek"))))
        lib.markSent(book.id, "Herodotus/The Histories - Herodotus.kepub.epub")
        assertEquals("the same place keeps it", listOf("History", "To Read", "Greek"), lib.book(book.id)!!.koboCollections)
        assertEquals(listOf("History", "To Read", "Greek"), library().apply { load() }.book(book.id)!!.collections)
    }

    @Test
    fun aNewCoverGoesIntoTheBook() = runBlocking {
        val lib = library().apply { load() }
        val file = histories()
        val book = (lib.import("h.epub", { file.inputStream() }, BookSource.FILE) as ImportOutcome.Added).book

        // Decode the book's own cover the way the cover editor does, and make a fitted cover from it.
        val original = lib.originalCover(book.id)!!
        val decoded = CoverRendering.decode(original)
        assertNotNull(decoded)
        assertEquals(600, decoded!!.width)
        val picture = CoverRendering.prepare(decoded, "The book's cover")
        val rendered = CoverRendering.render(picture, CoverCrop(fit = CoverFit.FIT_BLUR))
        assertEquals(CoverCrop.OUT_WIDTH, rendered.width)
        assertEquals(CoverCrop.OUT_HEIGHT, rendered.height)
        // Blurred edges, not white, above and below the picture.
        val edge = rendered.getPixel(CoverCrop.OUT_WIDTH / 2, 3)
        assertTrue("edge is tinted by the blur", Color.red(edge) < 240 || Color.blue(edge) < 240)
        val jpeg = CoverRendering.toJpeg(rendered)

        val updated = lib.updateCover(book.id, jpeg, "image/jpeg", CoverCrop.OUT_WIDTH, CoverCrop.OUT_HEIGHT)
        assertEquals(2L, updated.coverVersion)
        assertArrayEquals(jpeg, lib.originalCover(book.id))
        EpubFile.open(lib.epubFile(book.id)).use { epub ->
            val cover = epub.findCover()!!
            assertTrue(cover.declared)
            assertArrayEquals(jpeg, epub.readBytes(cover.path))
            val titlePage = epub.readText(epub.resolve("titlepage.xhtml"))!!
            assertTrue(titlePage, titlePage.contains("viewBox=\"0 0 ${CoverCrop.OUT_WIDTH} ${CoverCrop.OUT_HEIGHT}\""))
        }
        assertEquals(600, BitmapFactory.decodeFile(lib.coverFile(book.id).path).width)
    }

    @Test
    fun aCoverKeptAsItIsIsRememberedAndGoesWithCopies() = runBlocking {
        val lib = library().apply { load() }
        val file = histories()
        val book = (lib.import("h.epub", { file.inputStream() }, BookSource.FILE) as ImportOutcome.Added).book
        assertFalse(book.coverAsIs)
        val bytes = lib.epubFile(book.id).readBytes()
        val own = lib.originalCover(book.id)!!

        // "As it is" with the book's own cover: nothing in the book changes, only how its cover is treated.
        Thread.sleep(5)
        val kept = lib.updateCover(book.id, own, "image/jpeg", 600, 900, asIs = true)
        assertTrue(kept.coverAsIs)
        assertArrayEquals(bytes, lib.epubFile(book.id).readBytes())
        assertNull("nothing was replaced, so there's nothing to put back", lib.savedOriginalCover(book.id))
        assertTrue("a copy on the Kobo had its cover fitted, so it shows as changed", kept.modifiedAt > book.modifiedAt)
        assertTrue("remembered", library().apply { load() }.book(book.id)!!.coverAsIs)

        assertTrue("a copy of the book has the same cover, treated the same way", lib.duplicate(book.id).coverAsIs)

        // A picture fitted to the screen ends it.
        assertFalse(lib.updateCover(book.id, realJpeg(1072, 1448, Color.RED), "image/jpeg", 1072, 1448).coverAsIs)

        // A PNG kept as it is goes into the book as that very PNG.
        val png = ByteArrayOutputStream().also {
            Bitmap.createBitmap(500, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        assertTrue(lib.updateCover(book.id, png, "image/png", 500, 800, asIs = true).coverAsIs)
        EpubFile.open(lib.epubFile(book.id)).use { epub ->
            val cover = epub.findCover()!!
            assertEquals("image/png", cover.mediaType)
            assertArrayEquals(png, epub.readBytes(cover.path))
        }
        // "Restore original" keeps the first cover unchanged on the Kobo too.
        lib.updateCover(book.id, realJpeg(1072, 1448, Color.GREEN), "image/jpeg", 1072, 1448)
        assertTrue(lib.restoreOriginalCover(book.id).coverAsIs)
        assertArrayEquals(own, lib.originalCover(book.id))
    }

    @Test
    fun aLibraryFromTheLastVersionOpensWithItsBooks() {
        // The books table as 0.8.3 left it.
        val dbName = "$name-v3.db"
        val path = context.getDatabasePath(dbName).apply { parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            db.execSQL(
                """CREATE TABLE books (id TEXT PRIMARY KEY, title TEXT NOT NULL, title_sort TEXT, authors TEXT NOT NULL, author_sorts TEXT,
                   series TEXT, series_index REAL, tags TEXT NOT NULL, collections TEXT NOT NULL, publisher TEXT, published TEXT, language TEXT,
                   isbn TEXT, description TEXT, rating INTEGER, identifier TEXT, file_size INTEGER NOT NULL, has_cover INTEGER NOT NULL,
                   cover_version INTEGER NOT NULL, added_at INTEGER NOT NULL, modified_at INTEGER NOT NULL, source TEXT NOT NULL,
                   original_name TEXT, kobo_path TEXT, sent_at INTEGER, words INTEGER, kobo_collections TEXT)"""
            )
            db.execSQL("CREATE INDEX books_kobo_path ON books(kobo_path)")
            db.execSQL("CREATE TABLE kobo_collections (name TEXT PRIMARY KEY COLLATE NOCASE)")
            db.execSQL(
                """INSERT INTO books (id, title, authors, tags, collections, file_size, has_cover, cover_version, added_at, modified_at, source, kobo_collections)
                   VALUES ('b1', 'Old Book', '["A. Author"]', '[]', '["Classics"]', 10, 0, 1, 1, 1, 'FILE', '["Classics"]')"""
            )
            // On the Kobo: one sent, one found there.
            db.execSQL(
                """INSERT INTO books (id, title, authors, tags, collections, file_size, has_cover, cover_version, added_at, modified_at, source, kobo_path, sent_at)
                   VALUES ('b2', 'Sent Book', '[]', '[]', '[]', 10, 0, 1, 2, 2, 'FILE', 'kobolib/Sent Book.kepub.epub', 7)"""
            )
            db.execSQL(
                """INSERT INTO books (id, title, authors, tags, collections, file_size, has_cover, cover_version, added_at, modified_at, source, kobo_path)
                   VALUES ('b3', 'Found Book', '[]', '[]', '[]', 10, 0, 1, 3, 3, 'KOBO', 'Found Book.epub')"""
            )
            db.version = 3
        }
        val db = LibraryDb(context, dbName)
        // When each book's place on the Kobo was learnt: when it was sent, or else when it came into the library.
        val all = db.all().associateBy { it.id }
        assertEquals(7L, all["b2"]!!.koboAt)
        assertEquals(3L, all["b3"]!!.koboAt)
        assertNull(all["b1"]!!.koboAt)
        db.delete(all.keys - "b1")
        val old = db.all().single()
        assertEquals("Old Book", old.title)
        assertEquals(listOf("Classics"), old.collections)
        assertEquals(listOf("Classics"), old.koboCollections)
        assertFalse(old.coverAsIs)
        // Never edited without its file changing: it syncs by its file's version.
        assertNull(old.editedAt)
        assertEquals(1L, old.syncVersion)
        db.upsert(old.copy(coverAsIs = true, editedAt = 5L))
        assertTrue(db.all().single().coverAsIs)
        assertEquals(5L, db.all().single().editedAt)
        assertEquals(5L, db.all().single().syncVersion)
        db.close()
    }

    private fun editor(lib: Library, b: LibraryBook) =
        dev.kolib.app.ui.textedit.TextEditState(b.id, b.title, lib, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), context.assets, null)

    /**
     * Books split from an omnibus, in the editor's "Make a cover page". The second book has no cover of its own, so
     * the split draws it one; it opens on the omnibus's title page, whose picture isn't its cover. It gets a cover
     * page in front of that, showing its cover (and following the cover when another is made for it). The first
     * book opens on the omnibus's cover page, which is named as its cover page rather than a second one being made.
     */
    @Test
    fun booksSplitFromAnOmnibusGetACoverPageShowingTheCoverMadeForThem() = runBlocking {
        val lib = library().apply { load() }
        val f = omnibusWithAPictureOnItsTitlePage()
        val omni = (lib.import("omnibus.epub", { f.inputStream() }, BookSource.FILE) as ImportOutcome.Added).book
        val pages = lib.pagesOf(omni.id)
        val parts = lib.splitBook(
            omni.id, listOf(pages.indexOfFirst { it.path.endsWith("b.xhtml") }),
            listOf(dev.kolib.app.epub.BookMetadata(title = "Book A"), dev.kolib.app.epub.BookMetadata(title = "Book B")),
            dev.kolib.app.epub.BookAssembly.Shared(listOf(pages.indexOfFirst { it.path.endsWith("title.xhtml") }), emptyList()),
        )

        // The second book: a cover drawn for it, as the split does.
        var b = lib.updateCover(parts[1].id, realJpeg(536, 724, Color.GREEN), "image/jpeg", 536, 724, first = true)
        var ed = editor(lib, b)
        assertEquals(listOf("Title Page", "Book B", "B One"), ed.structure.chapters.map { it.title })
        ed.makeCoverPage(context)
        ed.awaitWork()
        assertEquals(dev.kolib.app.tr("Cover page added at the front."), ed.message)
        assertEquals(listOf("Cover", "Title Page", "Book B", "B One"), ed.structure.chapters.map { it.title })
        val coverPage = ed.coverPath!!
        assertEquals(ed.structure.chapters.first().path, coverPage)
        val cover = dev.kolib.app.epub.ChapterOps.coverImagePath(ed.edit, ed.structure)!!
        assertTrue(ed.edit.text(coverPage)!!, ed.edit.text(coverPage)!!.contains(cover.substringAfterLast('/')) && ed.edit.text(coverPage)!!.contains("viewBox=\"0 0 536 724\""))
        assertFalse("its cover isn't the title page's picture", cover.endsWith("logo.jpg"))
        // The title page is as it was, second now.
        assertTrue(ed.edit.text(ed.structure.chapters[1].path)!!.contains("logo.jpg"))
        ed.message = null
        ed.save()
        ed.awaitWork()
        assertNull(ed.refused)
        assertTrue(ed.message, ed.message!!.startsWith(dev.kolib.app.tr("Saved. No new problems found.")))

        // Another cover made for it in the cover generator: the cover page shows that one, at its size.
        b = lib.updateCover(b.id, realJpeg(540, 730, Color.YELLOW), "image/jpeg", 540, 730)
        ed = editor(lib, b)
        assertEquals(coverPage, ed.coverPath)
        val now = dev.kolib.app.epub.ChapterOps.coverImagePath(ed.edit, ed.structure)!!
        assertArrayEquals(realJpeg(540, 730, Color.YELLOW), ed.edit.bytes(now))
        assertTrue(ed.edit.text(coverPage)!!, ed.edit.text(coverPage)!!.contains(now.substringAfterLast('/')) && ed.edit.text(coverPage)!!.contains("viewBox=\"0 0 540 730\""))
        // There's one now: another isn't made.
        ed.makeCoverPage(context)
        ed.awaitWork()
        assertEquals(4, ed.structure.chapters.size)

        // The first book opens on the omnibus's cover page already: it's named as the cover page, and nothing is added.
        val first = editor(lib, parts[0])
        assertNull(first.coverPath)
        first.makeCoverPage(context)
        first.awaitWork()
        assertEquals(dev.kolib.app.tr("“{0}” is now the cover page.", "Cover"), first.message)
        assertEquals(listOf("Cover", "Title Page", "Book A", "A One"), first.structure.chapters.map { it.title })
        assertEquals(first.structure.chapters.first().path, first.coverPath)
    }

    /** A split book with no cover at all, not even one drawn for it, has one made with its cover page. */
    @Test
    fun aSplitBookWithoutAnyCoverHasOneMadeWithItsCoverPage() = runBlocking {
        val lib = library().apply { load() }
        val f = omnibusWithAPictureOnItsTitlePage()
        val omni = (lib.import("omnibus.epub", { f.inputStream() }, BookSource.FILE) as ImportOutcome.Added).book
        val pages = lib.pagesOf(omni.id)
        val parts = lib.splitBook(
            omni.id, listOf(pages.indexOfFirst { it.path.endsWith("b.xhtml") }),
            listOf(dev.kolib.app.epub.BookMetadata(title = "Book A"), dev.kolib.app.epub.BookMetadata(title = "Book B")), null,
        )
        assertFalse(parts[1].hasCover)
        val ed = editor(lib, parts[1])
        ed.makeCoverPage(context)
        ed.awaitWork()
        assertEquals(listOf("Cover", "Book B", "B One"), ed.structure.chapters.map { it.title })
        assertNotNull(dev.kolib.app.epub.ChapterOps.coverImagePath(ed.edit, ed.structure))
        ed.save()
        ed.awaitWork()
        assertNull(ed.refused)
        assertTrue(lib.book(parts[1].id)!!.hasCover)
    }
}
