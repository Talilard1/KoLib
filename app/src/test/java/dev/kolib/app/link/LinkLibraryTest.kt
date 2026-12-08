package dev.kolib.app.link

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.epub.TestEpubs
import dev.kolib.app.library.BookSource
import dev.kolib.app.library.ImportOutcome
import dev.kolib.app.library.Library
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.reader.ReaderStore
import dev.kolib.app.reader.ReadingHereIndex
import dev.kolib.app.reader.ReadingLog
import dev.kolib.app.kobo.KoboDeviceInfo
import dev.kolib.app.kobo.KoboSnapshot
import dev.kolib.app.kobo.KoboVersionInfo
import dev.kolib.app.kobo.LastSeenStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
import java.util.concurrent.atomic.AtomicInteger

/** Books going from one device's library to another's, with everything kept with them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LinkLibraryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "linklib-" + UUID.randomUUID()
    private val base = File(context.filesDir, name)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val links = ArrayList<LinkManager>()

    private class Side(
        val library: Library, val here: ReadingHereIndex, val link: LinkManager, val log: ReadingLog, val kobos: LastSeenStore, val koboTaken: AtomicInteger,
        val copied: dev.kolib.app.library.CopiedSections,
    ) {
        /** What it says (in the snackbar). */
        val messages: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
    }

    private fun side(who: String): Side {
        val library = Library(context, File(base, "$who-books"), "$name-$who.db")
        runBlocking { library.load() }
        val here = ReadingHereIndex()
        val log = ReadingLog(File(base, "$who-reading-log.json")) { it.run() }.also { it.load() }
        val kobos = LastSeenStore(File(base, "$who-kobo"))
        val taken = AtomicInteger()
        val copied = dev.kolib.app.library.CopiedSections(File(base, "$who-copied"))
        val host = AppLinkHost(context, library, here, log, kobos, onKoboTaken = { taken.incrementAndGet() }, copied = copied)
        val link = LinkManager(LinkStore(File(base, "$who-link")), host, { who }, scope, port = 0, discover = false)
        link.start()
        links += link
        return Side(library, here, link, log, kobos, taken, copied).also { side -> scope.launch { link.messages.collect { side.messages += it } } }
    }

    private fun kobo(at: Long) = LastSeenStore.LastSeen(
        KoboDeviceInfo("Clara 2E", null, KoboVersionInfo("N506B1111111", "4.38.23171", "00000000-0000-0000-0000-000000000386"), "UUID-1111", null, 8_000_000_000L, 4_000_000_000L, false),
        KoboSnapshot(170, emptyList(), emptyList(), emptyMap(), emptyList()),
        at, 1000L, false,
    )

    @After
    fun tearDown() {
        links.forEach { it.stop() }
        scope.cancel()
        base.deleteRecursively()
        File(context.cacheDir, name).deleteRecursively()
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!done()) {
            if (System.currentTimeMillis() > until) throw AssertionError("Waited too long for $what")
            Thread.sleep(20)
        }
    }

    private fun pair(a: Side, b: Side): PairedDevice {
        val near = runBlocking { a.link.reach("127.0.0.1:${b.link.listeningPort.value}") }!!
        a.link.pair(near)
        waitFor("codes") { a.link.pairing.value?.code != null && b.link.pairing.value?.code != null }
        a.link.answer(true)
        b.link.answer(true)
        waitFor("pairing") { a.link.paired.value.isNotEmpty() && b.link.paired.value.isNotEmpty() }
        return a.link.paired.value.single()
    }

    private fun jpeg(colour: Int = 0xFF2C4A6E.toInt()): ByteArray {
        val bmp = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(colour)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private fun add(side: Side): LibraryBook = runBlocking {
        val file = TestEpubs.calibreEpub2(File(context.cacheDir, "$name/The Histories.epub"), extra = mapOf("OEBPS/cover.jpeg" to jpeg()))
        (side.library.import("The Histories.epub", { file.inputStream() }, BookSource.FILE, collections = listOf("Classics")) as ImportOutcome.Added).book
    }

    @Test
    fun aBookGoesWithItsDetailsCoverCollectionsAndReading() {
        val tablet = side("tablet")
        val phone = side("phone")
        val toPhone = pair(tablet, phone)
        val book = add(tablet)
        // Read on the tablet, with a highlight and a bookmark.
        File(tablet.library.bookDir(book.id), "reader.json").writeText(
            JSONObject()
                .put("position", JSONObject().put("path", "OEBPS/text.xhtml").put("progress", 0.3).put("book", 0.42).put("at", 10_000L))
                .put("bookmarks", JSONArray().put(JSONObject().put("path", "OEBPS/text.xhtml").put("anchor", "p:2").put("progress", 0.1)))
                .put("annotations", JSONArray().put(JSONObject().put("id", "h1").put("path", "OEBPS/text.xhtml").put("start", "a").put("end", "b").put("text", "Herodotus").put("modified", 5L)))
                .toString()
        )

        runBlocking { tablet.link.sendBooks(toPhone, listOf(book.id)).join() }
        val there = phone.library.book(book.id)
        assertNotNull("The book didn't arrive", there)
        assertEquals("The Histories", there!!.title)
        assertEquals(listOf("Herodotus"), there.meta.authors)
        assertEquals(listOf("Classics"), there.collections)
        assertTrue(there.hasCover)
        assertArrayEquals(tablet.library.epubFile(book.id).readBytes(), phone.library.epubFile(book.id).readBytes())
        assertArrayEquals(tablet.library.coverFile(book.id).readBytes(), phone.library.coverFile(book.id).readBytes())
        val reading = JSONObject(File(phone.library.bookDir(book.id), "reader.json").readText())
        assertEquals(10_000L, reading.getJSONObject("position").getLong("at"))
        assertEquals("Herodotus", reading.getJSONArray("annotations").getJSONObject(0).getString("text"))
        assertEquals(1, reading.getJSONArray("bookmarks").length())
        assertEquals(0.42f, phone.here.books.value[book.id]!!.progress, 0.001f)

        // Edited on the tablet: sent again, the phone's copy is replaced, and where the phone had got to is kept.
        File(phone.library.bookDir(book.id), "reader.json").writeText(
            JSONObject(File(phone.library.bookDir(book.id), "reader.json").readText())
                .put("position", JSONObject().put("path", "OEBPS/text.xhtml").put("progress", 0.9).put("book", 0.8).put("at", 20_000L)).toString()
        )
        val edited = runBlocking { tablet.library.updateDetails(book.id, book.meta.copy(title = "The Histories (Penguin)"), listOf("Classics", "Greek")) }
        runBlocking { tablet.link.sendBooks(toPhone, listOf(book.id)).join() }
        // (Before 3.6.1, the answer was misread here, and it said it couldn't send.)
        waitFor("the message") { tablet.messages.any { it == "To phone: 1 book updated." } }
        assertTrue(tablet.messages.none { "Couldn't" in it })
        val updated = phone.library.book(book.id)!!
        assertEquals("The Histories (Penguin)", updated.title)
        assertEquals(edited.modifiedAt, updated.modifiedAt)
        assertEquals(listOf("Classics", "Greek"), updated.collections)
        assertTrue(updated.coverVersion > there.coverVersion)
        assertEquals(20_000L, JSONObject(File(phone.library.bookDir(book.id), "reader.json").readText()).getJSONObject("position").getLong("at"))
        assertEquals(1, phone.library.books.value.size)

        // Only its collections changed: they go, without the book.
        runBlocking { tablet.library.updateDetails(book.id, edited.meta, listOf("Greek")) }
        runBlocking { tablet.link.sendBooks(toPhone, listOf(book.id)).join() }
        assertEquals(listOf("Greek"), phone.library.book(book.id)!!.collections)

        // Places: the phone's later place goes back to the tablet.
        runBlocking { tablet.link.sync(toPhone).join() }
        assertEquals(0.8f, ReaderStore.readHereOf(tablet.library.bookDir(book.id))!!.progress, 0.001f)
        assertEquals(0.8f, tablet.here.books.value[book.id]!!.progress, 0.001f)
        // The highlight is still there.
        assertEquals(1, JSONObject(File(tablet.library.bookDir(book.id), "reader.json").readText()).getJSONArray("annotations").length())
    }

    /**
     * Syncing brings a book both have up to date both ways: a new cover (with the old one kept to go back to), new
     * details, and a scan's text (with the scan and what was recognised in it). Edited on both, each gets the other's
     * later change: the text from one, the collections from the other. Once both are the same, nothing goes.
     */
    @Test
    fun syncBringsEditsAcrossBothWays() {
        val tablet = side("tablet")
        val phone = side("phone")
        val toPhone = pair(tablet, phone)
        val toTablet = phone.link.paired.value.single()
        val book = add(tablet)
        runBlocking { tablet.link.sendBooks(toPhone, listOf(book.id)).join() }
        assertNotNull(phone.library.book(book.id))

        // A new cover on the tablet.
        runBlocking { tablet.library.updateCover(book.id, jpeg(0xFF8A2C2C.toInt()), "image/jpeg", 300, 450) }
        runBlocking { tablet.link.sync(toPhone).join() }
        assertArrayEquals(tablet.library.epubFile(book.id).readBytes(), phone.library.epubFile(book.id).readBytes())
        assertArrayEquals(tablet.library.coverFile(book.id).readBytes(), phone.library.coverFile(book.id).readBytes())
        assertNotNull("The old cover wasn't kept to go back to", runBlocking { phone.library.savedOriginalCover(book.id) })
        assertEquals(tablet.library.book(book.id)!!.modifiedAt, phone.library.book(book.id)!!.modifiedAt)

        // New details on the phone, synced from there.
        val renamed = runBlocking { phone.library.updateDetails(book.id, phone.library.book(book.id)!!.meta.copy(title = "The Histories (Penguin)"), listOf("Classics")) }
        runBlocking { phone.link.sync(toTablet).join() }
        assertEquals("The Histories (Penguin)", tablet.library.book(book.id)!!.title)
        assertEquals(renamed.modifiedAt, tablet.library.book(book.id)!!.modifiedAt)

        // Changed on both: the book on the tablet, then (later) its collections on the phone.
        runBlocking { tablet.library.updateDetails(book.id, tablet.library.book(book.id)!!.meta.copy(title = "Histories"), listOf("Classics")) }
        Thread.sleep(5)
        runBlocking { phone.library.updateDetails(book.id, phone.library.book(book.id)!!.meta, listOf("Classics", "Greek")) }
        val phoneFile = phone.library.epubFile(book.id).readBytes()
        runBlocking { tablet.link.sync(toPhone).join() }
        for (side in listOf(tablet, phone)) {
            val b = side.library.book(book.id)!!
            assertEquals("Histories", b.title)
            assertEquals(listOf("Classics", "Greek"), b.collections)
        }
        assertTrue("The tablet's edit didn't reach the phone", !phoneFile.contentEquals(phone.library.epubFile(book.id).readBytes()))
        assertEquals(tablet.library.book(book.id)!!.syncVersion, phone.library.book(book.id)!!.syncVersion)
        assertEquals(tablet.library.book(book.id)!!.modifiedAt, phone.library.book(book.id)!!.modifiedAt)

        // A scan's text, made on the tablet: what's kept to go back to the scan goes with it.
        val dir = tablet.library.bookDir(book.id)
        tablet.library.epubFile(book.id).copyTo(File(dir, "scan.epub"))
        val ocr = tablet.library.ocrStore(book.id)
        ocr.begin(dev.kolib.app.ocr.OcrStore.Settings(listOf("eng"), 300, 1))
        File(dir, "ocr/p00001.json").writeText("{\"text\":\"Herodotus\"}")
        ocr.applied = dev.kolib.app.ocr.OcrStore.Applied("SCAN", listOf("eng"), 7L)
        runBlocking { tablet.library.updateDetails(book.id, tablet.library.book(book.id)!!.meta.copy(title = "Histories (from the scan)"), listOf("Classics", "Greek")) }
        runBlocking { tablet.link.sync(toPhone).join() }
        assertEquals("Histories (from the scan)", phone.library.book(book.id)!!.title)
        assertTrue("The scan didn't come", phone.library.canGoBackToScan(book.id))
        assertEquals(listOf("eng"), phone.library.ocrStore(book.id).applied!!.languages)
        assertEquals("{\"text\":\"Herodotus\"}", File(phone.library.bookDir(book.id), "ocr/p00001.json").readText())

        assertTrue("A sync didn't finish: ${tablet.messages + phone.messages}", (tablet.messages + phone.messages).none { "Couldn't" in it })

        // Nothing changed since: nothing goes.
        val at = phone.library.epubFile(book.id).lastModified()
        val record = phone.library.book(book.id)
        Thread.sleep(20)
        runBlocking { tablet.link.sync(toPhone).join() }
        runBlocking { phone.link.sync(toTablet).join() }
        assertEquals(at, phone.library.epubFile(book.id).lastModified())
        assertEquals(record, phone.library.book(book.id))
        assertEquals(1, phone.library.books.value.size)
    }

    /**
     * Syncing brings over what each device knows of the Kobo, and the reading done on each: whether a book's on the Kobo
     * (sent from the tablet, then taken off it from the phone), the Kobo's copy where the other device saw it later
     * (what's on it, its reading by day, and the covers the other hasn't got), and each device's reading stats.
     */
    @Test
    fun syncBringsWhatsOnTheKoboAndTheReadingStats() {
        val tablet = side("tablet")
        val phone = side("phone")
        val toPhone = pair(tablet, phone)
        val toTablet = phone.link.paired.value.single()
        val book = add(tablet)
        runBlocking { tablet.link.sendBooks(toPhone, listOf(book.id)).join() }
        assertNull(phone.library.book(book.id)!!.koboPath)

        // Sent to the Kobo from the tablet, which keeps a copy of what's on the Kobo then; and read on both.
        Thread.sleep(5)
        runBlocking { tablet.library.markSent(book.id, "kobolib/The Histories.kepub.epub", afresh = true) }
        val clara = kobo(1_000L)
        tablet.kobos.save(clara)
        val key = LastSeenStore.keyOf(clara.info)
        val cover = jpeg()
        File(tablet.kobos.coverDir(key), "thumbnail").apply { mkdirs() }.resolve("abc.jpg").writeBytes(cover)
        tablet.log.record(book.id, "The Histories", 600, 12, 3000, session = true)
        phone.log.record(book.id, "The Histories", 300, 5, 1500, session = true)

        runBlocking { phone.link.sync(toTablet).join() }
        val there = phone.library.book(book.id)!!
        val sent = tablet.library.book(book.id)!!
        assertEquals("kobolib/The Histories.kepub.epub", there.koboPath)
        assertEquals(sent.sentAt, there.sentAt)
        assertEquals(sent.koboAt, there.koboAt)
        assertEquals(clara, phone.kobos.load(key))
        assertArrayEquals(cover, File(phone.kobos.coverDir(key), "thumbnail/abc.jpg").readBytes())
        assertEquals(1, phone.koboTaken.get())
        assertEquals(0, tablet.koboTaken.get())
        // Each has the other's reading, added to its own.
        assertEquals(900L, tablet.log.books.value[book.id]!!.seconds)
        assertEquals(900L, phone.log.books.value[book.id]!!.seconds)
        waitFor("the message") { phone.messages.any { it == "Synced with tablet. 1 book updated here." } }

        // The phone plugs the Kobo in later, and takes the book off it: the tablet learns of both at the next sync.
        Thread.sleep(5)
        val later = kobo(9_000L)
        phone.kobos.save(later)
        // (Its cover, which the tablet has, doesn't go again.)
        File(phone.kobos.coverDir(key), "thumbnail/abc.jpg").writeBytes(byteArrayOf(1, 2, 3))
        runBlocking { phone.library.forgetKoboPaths(listOf("kobolib/The Histories.kepub.epub")) }
        phone.log.record(book.id, "The Histories", 60, 1, 0, session = false)
        runBlocking { tablet.link.sync(toPhone).join() }
        assertNull(tablet.library.book(book.id)!!.koboPath)
        assertEquals(later, tablet.kobos.load(key))
        assertArrayEquals(cover, File(tablet.kobos.coverDir(key), "thumbnail/abc.jpg").readBytes())
        assertEquals(1, tablet.koboTaken.get())
        // The phone's later reading counts once, as its own reading is taken in place of what it was.
        assertEquals(960L, tablet.log.books.value[book.id]!!.seconds)
        assertEquals(960L, phone.log.books.value[book.id]!!.seconds)

        // Nothing new since: nothing goes either way.
        runBlocking { phone.link.sync(toTablet).join() }
        assertEquals(1, phone.koboTaken.get())
        assertEquals(1, tablet.koboTaken.get())
        assertEquals(960L, tablet.log.books.value[book.id]!!.seconds)
        assertTrue("A sync didn't finish: ${tablet.messages + phone.messages}", (tablet.messages + phone.messages).none { "Couldn't" in it })
    }

    /** The sections copied in the text editor go with a sync, both ways; one deleted on either goes from both. */
    @Test
    fun copiedSectionsGoWithASync() {
        val tablet = side("tablet")
        val phone = side("phone")
        val toPhone = pair(tablet, phone)
        val toTablet = phone.link.paired.value.single()
        fun page(title: String) = dev.kolib.app.epub.ChapterOps.CopiedPage(
            title, "OEBPS/$title.xhtml", "<html><body><h1>$title</h1><img src=\"pic.png\"/></body></html>",
            listOf(dev.kolib.app.epub.ChapterOps.CopiedFile("OEBPS/pic.png", "image/png", byteArrayOf(1, 2, 3))), emptyMap(), false,
        )
        val one = tablet.copied.add(page("One"), "The Histories")
        Thread.sleep(5)
        val two = phone.copied.add(page("Two"), "Moby-Dick")
        runBlocking { phone.link.sync(toTablet).join() }
        assertEquals(setOf(one.id, two.id), tablet.copied.items.value.map { it.id }.toSet())
        assertEquals(setOf(one.id, two.id), phone.copied.items.value.map { it.id }.toSet())
        val came = phone.copied.load(one.id)!!
        assertEquals("One", came.title)
        assertArrayEquals(byteArrayOf(1, 2, 3), came.files.single().bytes)
        assertEquals("Moby-Dick", tablet.copied.items.value.first { it.id == two.id }.fromBook)
        // Deleted on the tablet: at the next sync it goes from the phone too, and isn't sent back.
        tablet.copied.delete(one.id)
        runBlocking { tablet.link.sync(toPhone).join() }
        assertEquals(listOf(two.id), phone.copied.items.value.map { it.id })
        assertEquals(listOf(two.id), tablet.copied.items.value.map { it.id })
        runBlocking { phone.link.sync(toTablet).join() }
        assertEquals(listOf(two.id), tablet.copied.items.value.map { it.id })
        assertTrue("A sync didn't finish: ${tablet.messages + phone.messages}", (tablet.messages + phone.messages).none { "Couldn't" in it })
    }

    @Test
    fun aBookAddedSeparatelyOnBothIsntSentTwice() {
        val tablet = side("tablet")
        val phone = side("phone")
        val toPhone = pair(tablet, phone)
        val mine = add(tablet)
        val theirs = add(phone)
        File(tablet.library.bookDir(mine.id), "reader.json").writeText(
            JSONObject().put("finished", true).put("finishedAt", 30_000L).toString()
        )
        runBlocking { tablet.link.sendBooks(toPhone, listOf(mine.id)).join() }
        // Still one book on the phone, with the tablet's reading put with it.
        assertEquals(listOf(theirs.id), phone.library.books.value.map { it.id })
        assertTrue(ReaderStore.readHereOf(phone.library.bookDir(theirs.id))!!.finished)
    }
}
