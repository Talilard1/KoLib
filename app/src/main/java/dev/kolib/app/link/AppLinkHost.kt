package dev.kolib.app.link

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import dev.kolib.app.library.Library
import dev.kolib.app.reader.ReaderStore
import dev.kolib.app.reader.ReadingHereIndex
import dev.kolib.app.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * What KoLib does with what's sent from another device, and finds to send: the library, the clipboard, Downloads, the
 * reading stats and what's kept of the Kobo.
 */
class AppLinkHost(
    private val context: Context,
    private val library: Library,
    private val readingHere: ReadingHereIndex,
    /** The reading stats, shared with the user's other devices. */
    private val readingLog: dev.kolib.app.reader.ReadingLog? = null,
    /** What's kept of each Kobo, shared likewise. */
    private val koboStore: dev.kolib.app.kobo.LastSeenStore? = null,
    /** Told when another device's later copy of a Kobo has been taken. */
    private val onKoboTaken: () -> Unit = {},
    /** The sections copied in the text editor, shared likewise. */
    private val copied: dev.kolib.app.library.CopiedSections? = null,
) : LinkHost {

    override fun receiveText(text: String, from: String) {
        Handler(Looper.getMainLooper()).post {
            runCatching {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(tr("From {0}", from), text))
            }
        }
    }

    override suspend fun receiveFile(name: String, type: String?, size: Long, from: String, write: suspend (OutputStream) -> Unit): String {
        val resolver = context.contentResolver
        val mime = type?.takeIf { it.contains('/') }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = withContext(Dispatchers.IO) { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) }
            ?: throw IOException(tr("Android couldn't create {0} in Downloads", name))
        try {
            val out = withContext(Dispatchers.IO) { resolver.openOutputStream(uri) } ?: throw IOException(tr("Could not write {0} to Downloads", name))
            out.use { write(it) }
            withContext(Dispatchers.IO) {
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return tr("Downloads, in the {0} folder", FOLDER)
    }

    /** KoLib can be started by another device's link (Share, or staying reachable) before its library is read. */
    private suspend fun ready() {
        if (!library.loaded) library.load()
    }

    override suspend fun outgoingBook(id: String): OutgoingBook? = withContext(Dispatchers.IO) {
        ready()
        val book = library.book(id) ?: return@withContext null
        val dir = library.bookDir(id)
        val files = dir.listFiles()?.filter { it.isFile && LinkBooks.sendable(it.name) }?.sortedBy { if (it.name == "book.epub") 0 else 1 }.orEmpty()
        if (files.none { it.name == "book.epub" }) return@withContext null
        // What's been recognised of a scanned book's pages goes too, so it can be compared and gone back from there.
        val ocr = File(dir, LinkBooks.OCR_DIR).listFiles()?.filter { it.isFile && LinkBooks.ocrSendable(it.name) }?.sortedBy { it.name }.orEmpty()
        OutgoingBook(book.title, LinkBooks.toJson(book), ReadingData.readingOf(dir), files + ocr, files.map { it.name } + ocr.map { LinkBooks.OCR_PREFIX + it.name })
    }

    override suspend fun versions(): Map<String, BookVersion> = withContext(Dispatchers.IO) {
        ready()
        library.books.value.associate { it.id to BookVersion(it.modifiedAt, it.syncVersion, it.koboAt ?: 0L) }
    }

    override suspend fun wantBook(record: JSONObject, reading: JSONObject): BookWanted = withContext(Dispatchers.IO) {
        ready()
        val incoming = LinkBooks.from(record) ?: throw IOException(tr("The book's details couldn't be read."))
        val here = library.sameBookAs(incoming) ?: return@withContext BookWanted.FILES
        if (here.id == incoming.id && incoming.modifiedAt > here.modifiedAt) return@withContext BookWanted.FILES
        // Its file is the same version as this one's (or older): the files stay, but details changed there later (its
        // collections, say, which change without the file) are taken, and where it is on the Kobo if that's later news.
        val took = here.id == incoming.id && library.takeRecordFromDevice(incoming, LinkBooks.saysWhenEdited(record))
        mergeReading(here.id, reading)
        if (took) BookWanted.DETAILS else BookWanted.NOTHING
    }

    override suspend fun receiveBook(record: JSONObject, reading: JSONObject, files: File): BookReceived {
        val incoming = LinkBooks.from(record) ?: throw IOException(tr("The book's details couldn't be read."))
        ready()
        val (book, added) = library.takeFromDevice(incoming, files, LinkBooks.saysWhenOnKobo(record))
        withContext(Dispatchers.IO) { mergeReading(book.id, reading) }
        return if (added) BookReceived.ADDED else BookReceived.UPDATED
    }

    private fun mergeReading(id: String, reading: JSONObject) {
        val dir = library.bookDir(id)
        ReadingData.mergeInto(dir, reading)
        refresh(id, dir)
    }

    private fun refresh(id: String, dir: File) {
        val here = ReaderStore.readHereOf(dir)
        if (here != null) readingHere.set(id, here) else readingHere.forget(listOf(id))
    }

    override suspend fun places(): List<BookPlace> = withContext(Dispatchers.IO) {
        ready()
        library.books.value.map { b -> BookPlace(b.id, b.title, b.meta.authors.firstOrNull(), ReadingData.placeOf(library.bookDir(b.id))) }
    }

    override suspend fun applyPlaces(places: List<BookPlace>) = withContext(Dispatchers.IO) {
        ready()
        for (p in places) {
            if (library.book(p.id) == null) continue
            val dir = library.bookDir(p.id)
            ReadingData.applyPlace(dir, p.state)
            refresh(p.id, dir)
        }
    }

    override suspend fun sharedReading(me: String, name: String): JSONObject = withContext(Dispatchers.IO) { readingLog?.shared(me, name) ?: JSONObject() }

    override suspend fun takeReading(shared: JSONObject, me: String): Boolean = withContext(Dispatchers.IO) { readingLog?.takeShared(shared, me) ?: false }

    override suspend fun koboCopies(): org.json.JSONArray = withContext(Dispatchers.IO) {
        org.json.JSONArray().apply {
            koboStore?.summaries()?.forEach { c -> put(JSONObject().put("key", c.key).put("at", c.savedAt).put("covers", org.json.JSONArray(c.covers.toList()))) }
        }
    }

    override suspend fun koboCopy(key: String, theirCovers: Set<String>): OutgoingRecord? = withContext(Dispatchers.IO) {
        koboStore?.filesOf(key, theirCovers)?.takeIf { it.isNotEmpty() }?.let { OutgoingRecord(JSONObject().put("key", key), it) }
    }

    override suspend fun takeKoboCopy(head: JSONObject, files: File) {
        val store = koboStore ?: return
        withContext(Dispatchers.IO) { store.take(head.getString("key"), files) }
        onKoboTaken()
    }

    override suspend fun copiedSections(): JSONObject? = withContext(Dispatchers.IO) { copied?.summary() }

    override suspend fun forgetCopied(gone: Map<String, Long>) {
        withContext(Dispatchers.IO) { copied?.forget(gone) }
    }

    override suspend fun copiedSection(id: String): OutgoingRecord? = withContext(Dispatchers.IO) {
        copied?.filesOf(id)?.let { OutgoingRecord(JSONObject().put("id", id), it) }
    }

    override suspend fun takeCopied(head: JSONObject, files: File) {
        withContext(Dispatchers.IO) { copied?.take(head.getString("id"), files) }
    }

    override fun scratch(): File = File(context.cacheDir, "link").apply { mkdirs() }

    override fun freeSpace(): Long = library.freeSpaceBytes()

    companion object {
        const val FOLDER = "KoLib"
    }
}
