package dev.kolib.app.library

import dev.kolib.app.tr
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.kolib.app.convert.AndroidPdfPages
import dev.kolib.app.convert.BookFormats
import dev.kolib.app.convert.ConversionException
import dev.kolib.app.convert.SourceFormat
import dev.kolib.app.epub.BookMetadata
import dev.kolib.app.epub.BookAssembly
import dev.kolib.app.epub.EpubEditor
import dev.kolib.app.epub.EpubException
import dev.kolib.app.epub.EpubFile
import dev.kolib.app.epub.EpubText
import dev.kolib.app.epub.Names
import dev.kolib.app.kobo.KoboBook
import dev.kolib.app.kobo.KoboSession
import dev.kolib.app.log.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * The books kept on the tablet: one folder per book (`book.epub` and a `cover.jpg` picture),
 * listed in a small database. Every change to a book is written into its EPUB as well.
 */
class Library(context: Context, val root: File = File(context.filesDir, "library"), dbName: String? = "library.db") {

    private val db = LibraryDb(context, dbName)

    /** A copy of the library's database as it stands, for a full backup (see [LibraryDb.copyTo]). */
    fun copyDatabase(to: File) = db.copyTo(to)
    private val incoming = File(root, ".incoming")
    /** Files being added that the library already has, kept until it's decided what to do with them. */
    private val held = File(root, ".held")
    private val lock = Mutex()

    private val _books = MutableStateFlow<List<LibraryBook>>(emptyList())
    val books: StateFlow<List<LibraryBook>> = _books.asStateFlow()

    /**
     * The books by id and by where they are on the Kobo, so [book] and [byKoboPath] look a book up rather than go
     * through them all. Made when it's first needed after a change, and only used while it's of the list [books] has.
     */
    @Volatile
    private var index: Index? = null

    private class Index(val list: List<LibraryBook>) {
        val byId = HashMap<String, LibraryBook>(list.size * 2)
        /** The first book at each place on the Kobo, by [pathKey]. */
        val byKoboPath = HashMap<String, LibraryBook>()

        init {
            for (b in list) {
                byId.putIfAbsent(b.id, b)
                b.koboPath?.let { byKoboPath.putIfAbsent(pathKey(it), b) }
            }
        }

        /** The books with each title, as [findDuplicate] compares them; made the first time it's needed. */
        val byTitle: Map<String, List<LibraryBook>> by lazy { list.groupBy { titleKey(it.meta.title) } }
    }

    /** Changes the list of books. */
    private inline fun changeBooks(change: (List<LibraryBook>) -> List<LibraryBook>) {
        _books.update(change)
    }

    /** The [index] of [list], made now if it's out of date. */
    private fun indexOf(list: List<LibraryBook>): Index =
        index?.takeIf { it.list === list } ?: Index(list).also { index = it }

    private val _koboCollections = MutableStateFlow<List<String>>(emptyList())
    /** Collection names last seen on the Kobo, so they can be offered even when it isn't plugged in. */
    val koboCollections: StateFlow<List<String>> = _koboCollections.asStateFlow()

    @Volatile
    var loaded = false
        private set

    suspend fun load() = withContext(Dispatchers.IO) {
        lock.withLock {
            root.mkdirs()
            incoming.deleteRecursively() // leftovers from an interrupted import
            held.deleteRecursively() // and duplicates nobody decided about
            val all = db.all()
            // A book whose file has gone missing can't be used; leave it out (and say so).
            val (present, missing) = all.partition { epubFile(it.id).exists() }
            if (missing.isNotEmpty()) AppLog.w("Library", "${missing.size} library entries had no file and were hidden.")
            _books.value = present
            _koboCollections.value = db.koboCollections()
            loaded = true
            AppLog.i("Library", "Loaded ${present.size} books.")
        }
    }

    fun bookDir(id: String) = File(root, id)
    fun epubFile(id: String) = File(bookDir(id), "book.epub")
    fun coverFile(id: String) = File(bookDir(id), "cover.jpg")

    /** The file a book was added as, when that wasn't an EPUB (a PDF, a MOBI...): kept with it, as it was. */
    fun sourceFile(id: String): File? = bookDir(id).listFiles()?.firstOrNull { it.name.startsWith("$SOURCE.") }
    fun book(id: String): LibraryBook? = indexOf(_books.value).byId[id]

    fun byKoboPath(path: String): LibraryBook? = onKoboAt(_books.value, path)

    /** The first book of [list] at [path] on the Kobo, whatever its capitals. */
    private fun onKoboAt(list: List<LibraryBook>, path: String): LibraryBook? {
        val first = indexOf(list).byKoboPath[pathKey(path)] ?: return null
        // (Two paths that aren't the same, capitals aside, could in theory share a key: then the list is gone through.)
        return if (first.koboPath.equals(path, ignoreCase = true)) first else list.firstOrNull { it.koboPath.equals(path, ignoreCase = true) }
    }

    /** Every collection name the app knows: from the Kobo and from books in the library. */
    fun allCollections(): List<String> =
        (_koboCollections.value + _books.value.flatMap { it.collections }).distinctBy { it.lowercase() }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)

    suspend fun rememberKoboCollections(names: List<String>) = withContext(Dispatchers.IO) {
        db.replaceKoboCollections(names)
        _koboCollections.value = names.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    /**
     * Adds one book. The file is copied in, checked, turned back into a plain EPUB if it's a kepub,
     * and skipped if the library already has it (or, with [hold], kept aside so it can replace that
     * book or be added as well: see [ImportOutcome.AlreadyThere.held]).
     */
    suspend fun import(
        name: String,
        open: () -> InputStream,
        source: BookSource,
        koboPath: String? = null,
        collections: List<String> = emptyList(),
        fallback: KoboFallback? = null,
        /** A book made here on purpose (new, merged, split, a copy): never mistaken for one already there. */
        made: Boolean = false,
        hold: Boolean = false,
        /** The file this EPUB was made from (see [sourceFile]) and what kind it is, to keep with it. */
        attach: Pair<File, String>? = null,
        /**
         * Only a cover the book names counts, not a picture that happens to be on its first page (a book split from
         * another can open on that one's title page).
         */
        namedCoverOnly: Boolean = false,
    ): ImportOutcome = withContext(Dispatchers.IO) {
        if (koboPath != null) byKoboPath(koboPath)?.let { return@withContext ImportOutcome.AlreadyThere(name, it) }
        incoming.mkdirs()
        val temp = File(incoming, UUID.randomUUID().toString() + ".epub")
        val raw = File(incoming, UUID.randomUUID().toString() + ".in")
        // Added as another kind of file: the file itself, kept with the book, and what kind it is.
        var origin: Pair<File, String>? = attach
        try {
            try {
                open().use { input -> raw.outputStream().use { input.copyTo(it, 256 * 1024) } }
            } catch (e: IOException) {
                // A big comic can fill the device.
                if (incoming.usableSpace < 64L * 1024 * 1024) return@withContext ImportOutcome.Failed(name, tr("There isn't enough space on this device for it."))
                return@withContext ImportOutcome.Failed(name, tr("Couldn't read the file: {0}", e.message))
            }
            if (raw.length() == 0L) return@withContext ImportOutcome.Failed(name, tr("The file is empty."))
            val format = if (attach != null) SourceFormat.EPUB else runCatching { BookFormats.detect(raw, name) }.getOrNull()
                ?: return@withContext ImportOutcome.Failed(name, tr("KoLib can't open this kind of file."))
            if (format == SourceFormat.EPUB) {
                if (!raw.renameTo(temp)) raw.copyTo(temp, overwrite = true)
            } else {
                // Made into an EPUB, so it reads, edits and goes to the Kobo like any other book.
                val made0 = System.currentTimeMillis()
                val result = try {
                    val pages = if (format == SourceFormat.PDF) runCatching { AndroidPdfPages(raw) }.getOrNull() else null
                    try {
                        BookFormats.toEpub(format, raw, name, temp, pages)
                    } finally {
                        pages?.close()
                    }
                } catch (e: ConversionException) {
                    return@withContext ImportOutcome.Failed(name, e.message ?: tr("Couldn't convert it to a book."))
                } catch (e: OutOfMemoryError) {
                    return@withContext ImportOutcome.Failed(name, tr("It's too big to convert on this device."))
                } catch (e: Exception) {
                    AppLog.e("Library", "Converting '$name' failed", e)
                    return@withContext ImportOutcome.Failed(name, tr("Couldn't convert it to a book ({0}).", e.message ?: e.javaClass.simpleName))
                }
                origin = raw to (result.kind ?: format.name)
                AppLog.i("Library", "Made '$name' (${format.label}) into an EPUB in ${System.currentTimeMillis() - made0} ms.")
            }

            try {
                EpubFile.open(temp).close()
            } catch (e: EpubException) {
                return@withContext ImportOutcome.Failed(name, e.message ?: tr("This isn't an EPUB file."))
            }
            val stripped = try {
                EpubEditor.stripKepub(temp)
            } catch (e: Exception) {
                AppLog.w("Library", "Couldn't turn '$name' back into a plain EPUB; keeping it as it is", e)
                false
            }

            var coverBytes: ByteArray? = null
            var words: Int? = null
            val fromFile = try {
                EpubFile.open(temp).use { epub ->
                    coverBytes = epub.findCover()?.takeIf { it.declared || !namedCoverOnly }?.let { epub.readBytes(it.path) }
                    words = runCatching { EpubText.countWords(epub) }.getOrNull()
                    epub.opf.readMetadata()
                }
            } catch (e: Exception) {
                return@withContext ImportOutcome.Failed(name, tr("The book's details couldn't be read: {0}", e.message))
            }
            val meta = withFallbacks(fromFile, fallback, name)

            lock.withLock {
                if (!made) findDuplicate(meta, koboPath)?.let { existing ->
                    val kept = if (hold) keepAside(temp) else null
                    // The file it was made from goes aside with it.
                    if (kept != null) origin?.let { (file, kind) -> runCatching { file.copyTo(File(held, "${kept.name}.$SOURCE.$kind.${extensionOf(name, kind)}"), overwrite = true) } }
                    return@withContext ImportOutcome.AlreadyThere(name, existing, kept, meta)
                }
                val id = UUID.randomUUID().toString()
                val dir = bookDir(id).apply { mkdirs() }
                val target = File(dir, "book.epub")
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                val hasCover = coverBytes?.let { writeThumbnail(it, coverFile(id)) } ?: false
                origin?.let { (file, kind) ->
                    // The file brought in for this is moved into place, not copied again (a comic can be gigabytes).
                    val kept = File(dir, "$SOURCE.${extensionOf(name, kind)}")
                    if (file != raw || !file.renameTo(kept)) file.copyTo(kept, overwrite = true)
                }
                val now = System.currentTimeMillis()
                val book = LibraryBook(
                    id = id,
                    meta = meta,
                    collections = collections.distinctBy { it.lowercase() },
                    fileSize = target.length(),
                    hasCover = hasCover,
                    coverVersion = 1,
                    addedAt = now,
                    modifiedAt = now,
                    source = source,
                    originalName = name,
                    koboPath = koboPath,
                    words = words,
                    // Taken from the Kobo, so both sides agree on them to start with.
                    koboCollections = if (koboPath != null) collections.distinctBy { it.lowercase() } else null,
                    koboAt = if (koboPath != null) now else null,
                    sourceFormat = origin?.second,
                )
                db.upsert(book)
                changeBooks { it + book }
                AppLog.i("Library", "Added '${meta.title}'${if (stripped) " (converted from kepub)" else ""}${if (!hasCover) " (no cover)" else ""}.")
                ImportOutcome.Added(name, book)
            }
        } finally {
            temp.delete()
            raw.delete()
        }
    }

    /** A file's own ending ("azw3", "pdf"), or the usual one for [kind]. */
    private fun extensionOf(name: String, kind: String): String {
        val ext = name.lowercase().substringAfterLast('.', "").filter { it.isLetterOrDigit() }.take(8)
        return ext.ifEmpty { if (kind == BookFormats.PDF_SCAN || kind == BookFormats.PDF_ONLY) "pdf" else SourceFormat.entries.firstOrNull { it.name == kind }?.extension ?: "bin" }
    }

    /** The file a held book was made from, kept aside with it, and what kind it is. */
    fun heldSource(file: File): Pair<File, String>? =
        file.parentFile?.listFiles()?.firstOrNull { it.name.startsWith("${file.name}.$SOURCE.") }?.let { f ->
            f to f.name.removePrefix("${file.name}.$SOURCE.").substringBefore('.')
        }

    /** Lets go of a book that was held, and the file it was made from. */
    fun discardHeld(file: File) {
        heldSource(file)?.first?.delete()
        file.delete()
    }

    /**
     * Copies one book from the connected Kobo, with the collections it's in there. What the Kobo knows
     * about the book (title, author, series) only fills gaps in the file's own details.
     */
    // ---- books made here ----------------------------------------------------------------------------

    /** Takes in a book the app has just written to [file], and returns it. */
    private suspend fun takeMade(file: File, collections: List<String>, namedCoverOnly: Boolean = false): LibraryBook {
        try {
            val name = withContext(Dispatchers.IO) { runCatching { EpubFile.open(file).use { it.opf.readMetadata().title } }.getOrNull() }
                ?.ifBlank { null }?.let { "$it.epub" } ?: "book.epub"
            return when (val r = import(name, { file.inputStream() }, BookSource.FILE, collections = collections, made = true, namedCoverOnly = namedCoverOnly)) {
                is ImportOutcome.Added -> r.book
                is ImportOutcome.AlreadyThere -> r.existing
                is ImportOutcome.Failed -> throw IOException(r.reason)
            }
        } finally {
            file.delete()
        }
    }

    private fun scratch(name: String): File {
        incoming.mkdirs()
        return File(incoming, "${UUID.randomUUID()}-$name.epub")
    }

    /** A new, empty book with these details and a first chapter, to write in the editor. */
    suspend fun createBook(meta: BookMetadata, collections: List<String> = emptyList()): LibraryBook {
        val file = scratch("new")
        withContext(Dispatchers.IO) { BookAssembly.create(file, meta) }
        return takeMade(file, collections).also { AppLog.i("Library", "Made a new book, '${it.title}'.") }
    }

    /** One book made of [ids], in that order, with the cover of the book at [coverFrom]. The books themselves stay as they are. */
    suspend fun mergeBooks(ids: List<String>, meta: BookMetadata, coverFrom: Int?, titles: List<String>? = null): LibraryBook {
        val books = ids.map { book(it) ?: throw IOException(tr("One of the selected books is no longer in the library.")) }
        val file = scratch("merged")
        withContext(Dispatchers.IO) { BookAssembly.merge(file, books.map { epubFile(it.id) }, meta, coverFrom, titles) }
        val collections = books.flatMap { it.collections }.distinctBy { it.lowercase() }
        return takeMade(file, collections).also { AppLog.i("Library", "Put ${books.size} books together as '${it.title}'.") }
    }

    /** The pages of a book, for choosing where to split it. */
    suspend fun pagesOf(id: String): List<BookAssembly.Page> = withContext(Dispatchers.IO) { BookAssembly.pages(epubFile(id)) }

    /**
     * Books cut from [id] at [cuts] (page indexes where each new one starts), one for each of [metas]. The book itself
     * stays as it is. [shared]: pages before the first book and after the last that go into every one.
     */
    suspend fun splitBook(id: String, cuts: List<Int>, metas: List<BookMetadata>, shared: BookAssembly.Shared? = null): List<LibraryBook> {
        val source = book(id) ?: throw IOException(tr("That book is no longer in the library."))
        val files = metas.indices.map { scratch("part-${it + 1}") }
        try {
            withContext(Dispatchers.IO) { BookAssembly.split(epubFile(id), cuts, metas, files, shared) }
            // Each book's cover is the one the split gave it (the first book's, or a part's own cover page); one that
            // opens on a page shared from the first book doesn't take that page's picture for its cover.
            return files.map { takeMade(it, source.collections, namedCoverOnly = true) }.also { AppLog.i("Library", "Split '${source.title}' into ${it.size} books.") }
        } finally {
            files.forEach { it.delete() }
        }
    }

    /** A copy of [id] in the library, called "Title (copy)", in the same collections. The book itself stays as it is. */
    suspend fun duplicate(id: String): LibraryBook {
        val source = book(id) ?: throw IOException(tr("That book is no longer in the library."))
        val file = scratch("copy")
        val title = copyTitle(source.meta.title)
        withContext(Dispatchers.IO) {
            epubFile(id).copyTo(file, overwrite = true)
            EpubEditor.writeMetadata(file, source.meta.copy(title = title, titleSort = source.meta.titleSort?.let { "$it (copy)" }))
        }
        var copy = takeMade(file, source.collections)
        sourceFile(id)?.let { f ->
            withContext(Dispatchers.IO) { f.copyTo(File(bookDir(copy.id), f.name), overwrite = true) }
            copy = updateBook(copy.copy(sourceFormat = source.sourceFormat))
        }
        AppLog.i("Library", "Made a copy of '${source.title}', '${copy.title}'.")
        // The copy's cover is the same picture, to be treated the same way.
        return if (source.coverAsIs) setCoverAsIs(copy.id, true) ?: copy else copy
    }

    /** Saves [b] as it now is. */
    private suspend fun updateBook(b: LibraryBook): LibraryBook = withContext(Dispatchers.IO) {
        db.upsert(b)
        changeBooks { list -> list.map { if (it.id == b.id) b else it } }
        b
    }

    /** "Title (copy)", or "Title (copy 2)" and so on when the library has that already. */
    internal fun copyTitle(title: String): String {
        val base = title.replace(copyEnding, "").ifBlank { title }
        val taken = _books.value.map { Names.normalizeSpace(it.meta.title).lowercase() }.toSet()
        var n = 1
        while (true) {
            val candidate = if (n == 1) tr("{0} (copy)", base) else tr("{0} (copy {1})", base, n)
            if (Names.normalizeSpace(candidate).lowercase() !in taken) return candidate
            n++
        }
    }

    /** Moves a file being added out of the way, until it's decided whether it replaces a book or is added as well. */
    private fun keepAside(temp: File): File? = runCatching {
        held.mkdirs()
        val target = File(held, UUID.randomUUID().toString() + ".epub")
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        target
    }.onFailure { AppLog.w("Library", "Couldn't keep a file being added aside", it) }.getOrNull()

    /**
     * Puts [file] (a book being added: [ImportOutcome.AlreadyThere.held]) in place of [id]'s file. The
     * new file's details, cover and text are taken; the book keeps its collections, its place on the
     * Kobo (so it shows as changed since it was sent) and where it was left in the reader. What was kept
     * of the old file, to put back its first cover or text, goes.
     */
    suspend fun replaceWith(id: String, file: File, name: String): LibraryBook = withContext(Dispatchers.IO) {
        lock.withLock {
            book(id) ?: throw IOException(tr("That book is no longer in the library."))
            try {
                EpubFile.open(file).close()
            } catch (e: EpubException) {
                throw IOException(e.message ?: tr("The new file isn't an EPUB."))
            }
            val target = epubFile(id)
            val tmp = File(target.path + ".replacing")
            try {
                file.copyTo(tmp, overwrite = true)
                if (!tmp.renameTo(target)) {
                    target.delete()
                    if (!tmp.renameTo(target)) throw IOException(tr("Couldn't replace the file."))
                }
            } finally {
                tmp.delete()
            }
            originalTextFile(id).delete()
            bookDir(id).listFiles()?.filter { it.name.startsWith(ORIGINAL_COVER) }?.forEach { it.delete() }
            // Text recognised in the old file's pages is no use for the new one.
            scanStandIn(id).delete()
            ocrStore(id).deleteAll()
            // The file it was made from now: the new one's, if it had one.
            sourceFile(id)?.delete()
            val newSource = heldSource(file)
            newSource?.let { (f, kind) -> f.copyTo(File(bookDir(id), "$SOURCE.${extensionOf(name, kind)}"), overwrite = true) }
            refreshFromFile(id, "Replaced the file of") { it.copy(originalName = name, source = BookSource.FILE, coverAsIs = false, sourceFormat = newSource?.second) }
        }
    }

    /**
     * Puts [cbz] (the comic's pages, edited) in place of comic [id]'s file. Its details stay as they are, and its cover
     * is its first page again; it keeps its collections, its place on the Kobo (so it shows as changed since it was
     * sent) and where it was left in the reader.
     */
    suspend fun replaceComic(id: String, cbz: File): LibraryBook = withContext(Dispatchers.IO) {
        lock.withLock {
            val book = book(id) ?: throw IOException(tr("That comic is no longer in the library."))
            val dir = bookDir(id)
            val target = File(dir, "$SOURCE.cbz")
            // (Not named "source.…" while it's written, so it's never taken for the comic's file.)
            val writing = File(dir, "edited.cbz")
            try {
                cbz.copyTo(writing, overwrite = true)
                sourceFile(id)?.delete()
                target.delete()
                if (!writing.renameTo(target)) throw IOException(tr("Couldn't replace the file."))
            } finally {
                writing.delete()
            }
            dev.kolib.app.comic.ComicArchives.open(target).use {
                dev.kolib.app.convert.ComicConverter.standIn(it, book.originalName ?: "${book.title}.cbz", epubFile(id))
            }
            EpubEditor.writeMetadata(epubFile(id), book.meta)
            refreshFromFile(id, "Edited the pages of") { it.copy(meta = book.meta, sourceFormat = "CBZ", coverAsIs = false) }
        }
    }

    /** Adds [file] (a book being added: [ImportOutcome.AlreadyThere.held]) as a book of its own, beside the one it matched. */
    suspend fun addAnyway(file: File, name: String): LibraryBook =
        when (val r = import(name, { file.inputStream() }, BookSource.FILE, made = true, attach = heldSource(file))) {
            is ImportOutcome.Added -> r.book.also { AppLog.i("Library", "Added '${it.title}' again, as a book of its own.") }
            is ImportOutcome.AlreadyThere -> r.existing
            is ImportOutcome.Failed -> throw IOException(r.reason)
        }

    suspend fun importFromKobo(session: KoboSession, book: KoboBook): ImportOutcome {
        val path = book.relativePath ?: return ImportOutcome.Failed(book.title, tr("The Kobo's database doesn't list where this book's file is."))
        if (!book.isSideloaded) return ImportOutcome.Failed(book.title, tr("Kobo Store books can't be copied from the Kobo."))
        byKoboPath(path)?.let { return ImportOutcome.AlreadyThere(book.title, it) }
        val entry = withContext(Dispatchers.IO) { session.tree.resolve(path) }
            ?: return ImportOutcome.Failed(book.title, tr("The file isn't on the Kobo any more ({0}).", path))
        return import(
            name = path.substringAfterLast('/'),
            open = { session.tree.openInput(entry.docId) },
            source = BookSource.KOBO,
            koboPath = path,
            collections = session.snapshot.collectionsByBook[book.contentId].orEmpty(),
            fallback = KoboFallback(
                title = book.title,
                authors = book.author?.split(koboAuthorSplit)?.filter { it.isNotBlank() }.orEmpty(),
                series = book.series,
                seriesIndex = book.seriesNumber?.toDoubleOrNull(),
            ),
        )
    }

    private fun withFallbacks(meta: BookMetadata, fallback: KoboFallback?, fileName: String): BookMetadata {
        var m = meta
        if (m.title.isBlank()) {
            m = m.copy(title = fallback?.title?.takeIf { it.isNotBlank() } ?: stripExtension(fileName))
        }
        if (m.authors.isEmpty() && fallback != null && fallback.authors.isNotEmpty()) m = m.copy(authors = fallback.authors)
        if (m.series.isNullOrBlank() && fallback != null && !fallback.series.isNullOrBlank()) {
            m = m.copy(series = fallback.series, seriesIndex = fallback.seriesIndex)
        }
        return m
    }

    // ---- books from another device ------------------------------------------------------------------------

    /**
     * The book here that's [incoming] (a book sent from another device): the same book (sent between them before, so
     * with the same id), or one added here separately that has the same details; null if the library hasn't got it.
     */
    fun sameBookAs(incoming: LibraryBook): LibraryBook? = book(incoming.id) ?: findDuplicate(incoming.meta, incoming.koboPath)

    /**
     * Takes in a book sent from another device, its files in [files] (see [dev.kolib.app.link.LinkBooks.sendable]):
     * added with the same id, so the two devices know it for the same book from then on, or put in place of this
     * device's copy when it's a newer version of it, with what's kept to go back to (the original text and cover, a
     * scan's pages and what was recognised of them, sent as "ocr-" files). Where it was left reading isn't changed here.
     * Returns the book, and whether it was added (not updated).
     */
    suspend fun takeFromDevice(incoming: LibraryBook, files: File, saysWhenOnKobo: Boolean = false): Pair<LibraryBook, Boolean> = withContext(Dispatchers.IO) {
        val epub = File(files, "book.epub")
        if (!epub.isFile || epub.length() == 0L) throw IOException(tr("The book's file didn't arrive."))
        try {
            EpubFile.open(epub).close()
        } catch (e: EpubException) {
            throw IOException(e.message ?: tr("This isn't an EPUB file."))
        }
        lock.withLock {
            val here = book(incoming.id)
            val dir = bookDir(incoming.id).apply { mkdirs() }
            if (here != null) {
                // The files that make up the book go; where it was left reading stays (and what was recognised of a
                // scan's pages, unless the other device's comes with it).
                dir.listFiles()?.filter { f ->
                    f.isFile && (dev.kolib.app.link.LinkBooks.sendable(f.name) || f.name == "pages.json" || f.name == SCAN_STAND_IN)
                }?.forEach { it.delete() }
            }
            files.listFiles()?.filter { it.isFile && dev.kolib.app.link.LinkBooks.sendable(it.name) }?.forEach { f ->
                val target = File(dir, f.name)
                if (!f.renameTo(target)) f.copyTo(target, overwrite = true)
            }
            // What was recognised of a scanned book's pages, if it came: it takes the place of what this device had.
            val ocrIn = files.listFiles()?.filter { f ->
                f.isFile && f.name.startsWith(dev.kolib.app.link.LinkBooks.OCR_PREFIX) &&
                    dev.kolib.app.link.LinkBooks.ocrSendable(f.name.removePrefix(dev.kolib.app.link.LinkBooks.OCR_PREFIX))
            }.orEmpty()
            if (ocrIn.isNotEmpty()) {
                val ocrDir = File(dir, dev.kolib.app.link.LinkBooks.OCR_DIR)
                ocrDir.deleteRecursively()
                ocrDir.mkdirs()
                ocrIn.forEach { f ->
                    val target = File(ocrDir, f.name.removePrefix(dev.kolib.app.link.LinkBooks.OCR_PREFIX))
                    if (!f.renameTo(target)) f.copyTo(target, overwrite = true)
                }
            }
            // Without its scanned pages to go back to, the book isn't recognised text made from them here any more.
            if (!scanStandIn(incoming.id).exists()) ocrStore(incoming.id).applied = null
            // Collections changed here later than anything in the book that came are kept (it gets them in turn).
            val keepCollections = here != null && (here.editedAt ?: 0L) > incoming.syncVersion
            // Where it is on the Kobo: whichever device learnt of it last (before 3.6.1, what either knew).
            val theirKobo = here == null || (saysWhenOnKobo && (incoming.koboAt ?: 0L) > (here.koboAt ?: 0L))
            val book = incoming.copy(
                fileSize = epubFile(incoming.id).length(),
                hasCover = coverFile(incoming.id).exists(),
                // Pictures kept of the old cover are let go.
                coverVersion = if (here != null) maxOf(here.coverVersion, incoming.coverVersion) + 1 else incoming.coverVersion,
                collections = if (keepCollections) here!!.collections else incoming.collections.distinctBy { it.lowercase() },
                editedAt = if (keepCollections) here!!.editedAt else incoming.editedAt,
                addedAt = here?.addedAt ?: incoming.addedAt,
                koboPath = when {
                    theirKobo -> incoming.koboPath
                    saysWhenOnKobo -> here!!.koboPath
                    else -> here!!.koboPath ?: incoming.koboPath
                },
                sentAt = when {
                    theirKobo -> incoming.sentAt
                    saysWhenOnKobo -> here!!.sentAt
                    else -> listOfNotNull(here!!.sentAt, incoming.sentAt).maxOrNull()
                },
                koboCollections = when {
                    theirKobo -> incoming.koboCollections
                    saysWhenOnKobo -> here!!.koboCollections
                    else -> here!!.koboCollections ?: incoming.koboCollections
                },
                koboAt = if (theirKobo) incoming.koboAt else here!!.koboAt,
            )
            db.upsert(book)
            changeBooks { list -> if (here != null) list.map { if (it.id == book.id) book else it } else list + book }
            AppLog.i("Library", "${if (here != null) "Updated" else "Added"} '${book.title}' from another device.")
            book to (here == null)
        }
    }

    /**
     * Takes what's newer in the record of a book sent from another device whose file is the same version as this one's
     * (or older): details changed there later than anything here, and where it is on the Kobo, if that device learnt of
     * it later. [saysWhen]: the other device says when its details changed (KoLib 3.6.1 on); before that, the same
     * version's collections are taken. The file is only written to for details kept in it that changed without the
     * file changing (a comic's series). True if anything changed.
     */
    suspend fun takeRecordFromDevice(incoming: LibraryBook, saysWhen: Boolean): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val here = book(incoming.id) ?: return@withLock false
            val collections = incoming.collections.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
            val sameCollections = collections.map { it.lowercase() }.toSet() == here.collections.map { it.lowercase() }.toSet()
            var updated = here
            var changed = false
            if (!saysWhen) {
                // (Not over collections changed here since the file last changed: those are later.)
                if (incoming.modifiedAt == here.modifiedAt && !sameCollections && (here.editedAt ?: 0L) <= here.modifiedAt) {
                    updated = updated.copy(collections = collections)
                    changed = true
                }
            } else if (incoming.syncVersion > here.syncVersion && incoming.modifiedAt <= here.modifiedAt) {
                // The details kept in the file go with the later file: only taken when the files are the same version.
                val newMeta = incoming.modifiedAt == here.modifiedAt && incoming.meta != here.meta
                updated = updated.copy(collections = if (sameCollections) here.collections else collections, editedAt = incoming.syncVersion)
                if (newMeta) {
                    val file = epubFile(here.id)
                    EpubEditor.writeMetadata(file, incoming.meta)
                    val saved = EpubFile.open(file).use { it.opf.readMetadata() }
                    updated = updated.copy(meta = saved, fileSize = file.length())
                }
                changed = newMeta || !sameCollections
            }
            // Where it is on the Kobo: whichever device learnt of it last.
            if ((incoming.koboAt ?: 0L) > (here.koboAt ?: 0L)) {
                val kobo = updated.copy(koboPath = incoming.koboPath, sentAt = incoming.sentAt, koboCollections = incoming.koboCollections, koboAt = incoming.koboAt)
                changed = changed || kobo.koboPath != here.koboPath || kobo.sentAt != here.sentAt || kobo.koboCollections != here.koboCollections
                updated = kobo
            }
            if (updated == here) return@withLock false
            db.upsert(updated)
            changeBooks { list -> list.map { if (it.id == here.id) updated else it } }
            if (changed) AppLog.i("Library", "Took the details of '${updated.title}' from another device.")
            changed
        }
    }

    private fun findDuplicate(meta: BookMetadata, koboPath: String?): LibraryBook? {
        val books = _books.value
        if (koboPath != null) onKoboAt(books, koboPath)?.let { return it }
        val title = titleKey(meta.title)
        val author = meta.authors.firstOrNull()?.lowercase()
        // It's one of the books with the same title, if any.
        return indexOf(books).byTitle[title].orEmpty().firstOrNull { b ->
            val sameId = meta.identifier != null && meta.identifier.length >= 8 && b.meta.identifier == meta.identifier
            sameId || (b.meta.authors.firstOrNull()?.lowercase() == author && b.meta.seriesIndex == meta.seriesIndex && b.meta.series.equals(meta.series, true))
        }
    }

    /**
     * Saves new details into the EPUB and the library. [unchanged]: it doesn't count as a change to the book, for
     * whether a copy on the Kobo is out of date (a comic's series: the comic goes to the Kobo as its own file).
     */
    suspend fun updateDetails(id: String, meta: BookMetadata, collections: List<String>, unchanged: Boolean = false): LibraryBook = withContext(Dispatchers.IO) {
        lock.withLock {
            val book = book(id) ?: throw IOException(tr("That book is no longer in the library."))
            val cleanCollections = collections.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
            if (meta == book.meta) {
                // Only the collections changed. They aren't kept in the book file, so the file (and
                // the copy on the Kobo) stays as it is; the Kobo's collections are updated separately.
                if (cleanCollections == book.collections) return@withContext book
                val updated = book.copy(collections = cleanCollections, editedAt = System.currentTimeMillis())
                db.upsert(updated)
                changeBooks { list -> list.map { if (it.id == id) updated else it } }
                AppLog.i("Library", "Saved the collections of '${updated.title}'.")
                return@withContext updated
            }
            val file = epubFile(id)
            EpubEditor.writeMetadata(file, meta)
            // Read back what's now in the file, so the library always matches it.
            val saved = EpubFile.open(file).use { it.opf.readMetadata() }
            val updated = book.copy(
                meta = saved,
                collections = cleanCollections,
                fileSize = file.length(),
                modifiedAt = if (unchanged) book.modifiedAt else System.currentTimeMillis(),
                editedAt = if (unchanged) System.currentTimeMillis() else book.editedAt,
            )
            db.upsert(updated)
            changeBooks { list -> list.map { if (it.id == id) updated else it } }
            AppLog.i("Library", "Saved details of '${updated.title}'.")
            updated
        }
    }

    /**
     * Makes [image] the book's cover, in the EPUB and the library. [asIs]: the picture is to be left
     * unchanged, never fitted to the Kobo's screen. A picture that is the book's cover already
     * isn't written again; only how it's to be treated changes.
     */
    /**
     * Gives the book a new cover. A [first] cover, for a book that has none, is added as one; a picture on its first page
     * isn't taken for an old cover and replaced.
     */
    suspend fun updateCover(id: String, image: ByteArray, mediaType: String, width: Int, height: Int, asIs: Boolean = false, first: Boolean = false): LibraryBook {
        if (!first) {
            val current = withContext(Dispatchers.IO) { runCatching { originalCover(id) }.getOrNull() }
            if (current != null && current.contentEquals(image)) {
                return setCoverAsIs(id, asIs, edit = true) ?: throw IOException(tr("That book is no longer in the library."))
            }
        }
        return replaceCoverWith(id, image, mediaType, width, height, if (asIs) "Saved an unchanged cover for" else "Saved a new cover for", asIs, first)
    }

    /**
     * Marks [id]'s cover to be left unchanged, or not. With [edit], it counts as a change to the book: a
     * copy on the Kobo was sent with its cover treated the other way, so it shows as changed since.
     */
    suspend fun setCoverAsIs(id: String, asIs: Boolean, edit: Boolean = false): LibraryBook? = withContext(Dispatchers.IO) {
        lock.withLock {
            val book = book(id) ?: return@withLock null
            if (book.coverAsIs == asIs) return@withLock book
            val updated = book.copy(coverAsIs = asIs, modifiedAt = if (edit) System.currentTimeMillis() else book.modifiedAt)
            db.upsert(updated)
            changeBooks { list -> list.map { if (it.id == id) updated else it } }
            AppLog.i("Library", if (asIs) "The cover of '${book.title}' will be sent unchanged." else "The cover of '${book.title}' will be fitted to the Kobo's screen.")
            updated
        }
    }

    /** Puts the book's first cover back, exactly as it was. */
    suspend fun restoreOriginalCover(id: String): LibraryBook {
        val (bytes, type) = withContext(Dispatchers.IO) { readSavedOriginal(id) } ?: throw IOException(tr("This book has no original cover to restore."))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        // "Restore it unchanged": it stays unchanged on the Kobo too.
        return replaceCoverWith(id, bytes, type, bounds.outWidth.coerceAtLeast(1), bounds.outHeight.coerceAtLeast(1), "Restored the original cover of", asIs = true)
    }

    /** The cover the book came with, if it has been changed since (kept the first time it was). */
    suspend fun savedOriginalCover(id: String): ByteArray? = withContext(Dispatchers.IO) { readSavedOriginal(id)?.first }

    private fun originalCoverFile(id: String): File? =
        bookDir(id).listFiles()?.firstOrNull { it.name.startsWith(ORIGINAL_COVER) && it.length() > 0 }

    private fun readSavedOriginal(id: String): Pair<ByteArray, String>? {
        val f = originalCoverFile(id) ?: return null
        return f.readBytes() to EpubFile.mediaTypeFor(f.name)
    }

    /** Keeps the book's current cover, the first time it's about to be replaced. */
    private fun keepOriginalCover(id: String) {
        if (originalCoverFile(id) != null) return
        runCatching {
            EpubFile.open(epubFile(id)).use { epub ->
                val cover = epub.findCover() ?: return
                val bytes = epub.readBytes(cover.path) ?: return
                val ext = cover.path.substringAfterLast('.', "jpg").lowercase().takeIf { it.length in 2..4 } ?: "jpg"
                File(bookDir(id), "$ORIGINAL_COVER.$ext").writeBytes(bytes)
            }
        }.onFailure { AppLog.w("Library", "Couldn't keep the original cover of $id", it) }
    }

    private suspend fun replaceCoverWith(
        id: String, image: ByteArray, mediaType: String, width: Int, height: Int, what: String, asIs: Boolean, first: Boolean = false,
    ): LibraryBook = withContext(Dispatchers.IO) {
        lock.withLock {
            val book = book(id) ?: throw IOException(tr("That book is no longer in the library."))
            val file = epubFile(id)
            if (!first) keepOriginalCover(id)
            EpubEditor.replaceCover(file, image, mediaType, width, height, namedOnly = first)
            val hasCover = writeThumbnail(image, coverFile(id))
            val updated = book.copy(
                hasCover = hasCover,
                coverVersion = book.coverVersion + 1,
                fileSize = file.length(),
                modifiedAt = System.currentTimeMillis(),
                coverAsIs = asIs,
            )
            db.upsert(updated)
            changeBooks { list -> list.map { if (it.id == id) updated else it } }
            AppLog.i("Library", "$what '${updated.title}'.")
            updated
        }
    }

    /** The book as it was before its text was first edited (kept for "Revert to original"). */
    fun originalTextFile(id: String) = File(bookDir(id), ORIGINAL_TEXT)

    fun hasOriginalText(id: String): Boolean = originalTextFile(id).exists()

    /** After the book's text was edited and saved: its details, cover picture, length and size are read again. */
    suspend fun afterTextEdit(id: String): LibraryBook = withContext(Dispatchers.IO) {
        lock.withLock { refreshFromFile(id, "Saved the text of") }
    }

    private fun refreshFromFile(id: String, what: String, also: (LibraryBook) -> LibraryBook = { it }): LibraryBook {
        val book = book(id) ?: throw IOException(tr("That book is no longer in the library."))
        val file = epubFile(id)
        var cover: ByteArray? = null
        var words: Int? = null
        val meta = EpubFile.open(file).use { epub ->
            cover = runCatching { epub.findCover()?.let { epub.readBytes(it.path) } }.getOrNull()
            words = runCatching { EpubText.countWords(epub) }.getOrNull()
            epub.opf.readMetadata()
        }
        val hasCover = cover?.let { writeThumbnail(it, coverFile(id)) } ?: false
        val updated = also(
            book.copy(
                meta = meta,
                fileSize = file.length(),
                words = words ?: book.words,
                hasCover = hasCover,
                coverVersion = book.coverVersion + 1,
                modifiedAt = System.currentTimeMillis(),
            )
        )
        db.upsert(updated)
        changeBooks { list -> list.map { if (it.id == id) updated else it } }
        AppLog.i("Library", "$what '${updated.title}'.")
        return updated
    }

    /**
     * Puts the book's text and chapters back as they were before they were first edited. Its details and
     * cover stay as they are now.
     */
    suspend fun revertText(id: String): LibraryBook = withContext(Dispatchers.IO) {
        lock.withLock {
            val book = book(id) ?: throw IOException(tr("That book is no longer in the library."))
            val original = originalTextFile(id)
            if (!original.exists()) throw IOException(tr("This book's text hasn't been changed."))
            val file = epubFile(id)
            val coverNow = runCatching {
                EpubFile.open(file).use { e -> e.findCover()?.let { c -> e.readBytes(c.path)?.let { it to c.mediaType } } }
            }.getOrNull()
            val tmp = File(file.path + ".reverting")
            try {
                original.copyTo(tmp, overwrite = true)
                EpubEditor.writeMetadata(tmp, book.meta)
                val coverThen = runCatching { EpubFile.open(tmp).use { e -> e.findCover()?.let { c -> e.readBytes(c.path) } } }.getOrNull()
                if (coverNow != null && (coverThen == null || !coverThen.contentEquals(coverNow.first))) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(coverNow.first, 0, coverNow.first.size, bounds)
                    EpubEditor.replaceCover(tmp, coverNow.first, coverNow.second, bounds.outWidth.coerceAtLeast(1), bounds.outHeight.coerceAtLeast(1))
                }
                EpubFile.open(tmp).close()
                if (!tmp.renameTo(file)) {
                    file.delete()
                    if (!tmp.renameTo(file)) throw IOException(tr("Couldn't restore the original"))
                }
            } finally {
                tmp.delete()
            }
            original.delete()
            refreshFromFile(id, "Restored the original text of")
        }
    }

    /** What's been recognised of a scanned book's pages, page by page. */
    fun ocrStore(id: String) = dev.kolib.app.ocr.OcrStore(File(bookDir(id), "ocr"))

    /** A scanned book's stand-in, kept while its text is what was recognised in its pages, to go back to. */
    private fun scanStandIn(id: String) = File(bookDir(id), SCAN_STAND_IN)

    /** Puts the book's cover as it is now (it may have been changed) into [epub], which is to replace its file. */
    private fun keepCoverIn(id: String, epub: File) {
        val coverNow = runCatching {
            EpubFile.open(epubFile(id)).use { e -> e.findCover()?.let { c -> e.readBytes(c.path)?.let { it to c.mediaType } } }
        }.getOrNull() ?: return
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(coverNow.first, 0, coverNow.first.size, bounds)
        EpubEditor.replaceCover(epub, coverNow.first, coverNow.second, bounds.outWidth.coerceAtLeast(1), bounds.outHeight.coerceAtLeast(1))
    }

    /**
     * Makes [epub], the text recognised in a scanned book's pages (in [languages]), the book's text. The
     * book keeps its details and cover, and its PDF; its stand-in is kept, to go back to the scan.
     */
    suspend fun applyRecognisedText(id: String, epub: File, languages: List<String>): LibraryBook = withContext(Dispatchers.IO) {
        lock.withLock {
            val book = book(id) ?: throw IOException(tr("That book is no longer in the library."))
            val store = ocrStore(id)
            val was = store.applied?.was ?: book.sourceFormat
            val file = epubFile(id)
            val tmp = File(file.path + ".recognised")
            try {
                epub.copyTo(tmp, overwrite = true)
                EpubEditor.writeMetadata(tmp, book.meta)
                keepCoverIn(id, tmp)
                EpubFile.open(tmp).close()
                // The first time, the stand-in is kept (later, the book's file is already recognised text).
                if (!scanStandIn(id).exists()) file.copyTo(scanStandIn(id), overwrite = true)
                if (!tmp.renameTo(file)) {
                    file.delete()
                    if (!tmp.renameTo(file)) throw IOException(tr("Couldn't replace the file."))
                }
            } finally {
                tmp.delete()
            }
            // Edits were to the stand-in's text: what's kept to undo them doesn't apply now.
            originalTextFile(id).delete()
            store.applied = dev.kolib.app.ocr.OcrStore.Applied(was, languages, System.currentTimeMillis())
            // It opens as the text now (it can still be read as the PDF).
            val dir = bookDir(id)
            val place = dev.kolib.app.reader.ReaderStore.pdfPlace(dir) ?: dev.kolib.app.reader.PdfPlace(0, 0)
            dev.kolib.app.reader.ReaderStore.savePdfPlace(dir, place.copy(asText = true))
            refreshFromFile(id, "Made text from the scanned pages of") { it.copy(sourceFormat = BookFormats.PDF_OCR) }
        }
    }

    /** Whether the book's text was recognised in its pages, and so can go back to being the scan. */
    fun canGoBackToScan(id: String): Boolean = scanStandIn(id).exists() && ocrStore(id).applied != null

    /** Puts a recognised book back as it was: its scanned pages, read and sent as the PDF. What was recognised is kept. */
    suspend fun goBackToScan(id: String): LibraryBook = withContext(Dispatchers.IO) {
        lock.withLock {
            val book = book(id) ?: throw IOException(tr("That book is no longer in the library."))
            val store = ocrStore(id)
            val applied = store.applied
            val standIn = scanStandIn(id)
            if (applied == null || !standIn.exists()) throw IOException(tr("This book wasn't converted from a scan."))
            val file = epubFile(id)
            val tmp = File(file.path + ".reverting")
            try {
                standIn.copyTo(tmp, overwrite = true)
                EpubEditor.writeMetadata(tmp, book.meta)
                keepCoverIn(id, tmp)
                EpubFile.open(tmp).close()
                if (!tmp.renameTo(file)) {
                    file.delete()
                    if (!tmp.renameTo(file)) throw IOException(tr("Couldn't restore the original"))
                }
            } finally {
                tmp.delete()
            }
            standIn.delete()
            originalTextFile(id).delete()
            store.applied = null
            val dir = bookDir(id)
            dev.kolib.app.reader.ReaderStore.pdfPlace(dir)?.let { dev.kolib.app.reader.ReaderStore.savePdfPlace(dir, it.copy(asText = false)) }
            refreshFromFile(id, "Went back to the scanned pages of") { it.copy(sourceFormat = applied.was ?: BookFormats.PDF_SCAN) }
        }
    }

    /** The cover picture inside the book itself, full size, for re-cropping. */
    suspend fun originalCover(id: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching { EpubFile.open(epubFile(id)).use { epub -> epub.findCover()?.let { epub.readBytes(it.path) } } }.getOrNull()
    }

    /**
     * Changes the collections of many books at once (putting books in one, renaming one, deleting one): [change] gives
     * a book's new collections, or null to leave it. Collections aren't kept in the book files, so the files and their
     * copies on the Kobo stay as they are; the Kobo's collections follow the next time it's connected. Returns the
     * books that changed.
     */
    suspend fun changeCollections(change: (LibraryBook) -> List<String>?): List<LibraryBook> = withContext(Dispatchers.IO) {
        lock.withLock {
            val now = System.currentTimeMillis()
            val changed = _books.value.mapNotNull { b ->
                val wanted = change(b) ?: return@mapNotNull null
                val clean = wanted.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
                if (clean == b.collections) null else b.copy(collections = clean, editedAt = now)
            }
            if (changed.isNotEmpty()) {
                // (One transaction for them all: written one at a time, each takes a moment of its own.)
                db.inTransaction { changed.forEach { db.upsert(it) } }
                val byId = changed.associateBy { it.id }
                changeBooks { list -> list.map { byId[it.id] ?: it } }
                AppLog.i("Library", "Changed the collections of ${changed.size} book(s).")
            }
            changed
        }
    }

    suspend fun delete(ids: Collection<String>) = withContext(Dispatchers.IO) {
        lock.withLock {
            db.delete(ids)
            ids.forEach { bookDir(it).deleteRecursively() }
            val gone = ids.toHashSet()
            changeBooks { list -> list.filter { it.id !in gone } }
            AppLog.i("Library", "Removed ${ids.size} book(s) from the library.")
        }
    }

    /**
     * Records that [id] is now on the Kobo at [path]. [afresh]: the Kobo will take the file in as a new
     * book, forgetting the collections it had it in.
     */
    suspend fun markSent(id: String, path: String, afresh: Boolean = false) = withContext(Dispatchers.IO) {
        lock.withLock {
            val book = book(id) ?: return@withLock
            // In a new place (another format, or new chapters) it's a new book to the Kobo, in no collections there yet.
            val moved = !path.equals(book.koboPath, ignoreCase = true)
            val now = System.currentTimeMillis()
            val updated = book.copy(
                koboPath = path,
                sentAt = now,
                koboCollections = if (moved || afresh) null else book.koboCollections,
                koboAt = now,
            )
            db.upsert(updated)
            changeBooks { list -> list.map { if (it.id == id) updated else it } }
        }
    }

    /**
     * The Kobo took these books in as new ones, so what it and the library last agreed about their
     * collections no longer holds: next time they're compared afresh, and nothing is taken out of either.
     */
    suspend fun forgetKoboAgreement(ids: Collection<String>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        lock.withLock {
            val now = System.currentTimeMillis()
            val wanted = ids.toHashSet()
            val changed = _books.value.filter { it.id in wanted && it.koboCollections != null }.map { it.copy(koboCollections = null, koboAt = now) }
            // (One transaction for them all: written one at a time, each takes a moment of its own.)
            db.inTransaction { changed.forEach { db.upsert(it) } }
            val byId = changed.associateBy { it.id }
            changeBooks { list -> list.map { byId[it.id] ?: it } }
        }
    }

    /**
     * Books on the Kobo under a path spelt otherwise than the library had it (other capitals: the drive ignores case,
     * the Kobo doesn't): [paths], by book, as the Kobo has them. Their collections are compared afresh.
     */
    suspend fun respellKoboPaths(paths: Map<String, String>) = withContext(Dispatchers.IO) {
        if (paths.isEmpty()) return@withContext
        lock.withLock {
            val now = System.currentTimeMillis()
            // What was agreed of their collections was under the other spelling, which the Kobo didn't know: compared afresh.
            val changed = _books.value.mapNotNull { b -> paths[b.id]?.takeIf { it != b.koboPath }?.let { b.copy(koboPath = it, koboCollections = null, koboAt = now) } }
            db.inTransaction { changed.forEach { db.upsert(it) } }
            val byId = changed.associateBy { it.id }
            changeBooks { list -> list.map { byId[it.id] ?: it } }
        }
    }

    /** Books deleted from the Kobo: forget where they were. */
    suspend fun forgetKoboPaths(paths: Collection<String>) = withContext(Dispatchers.IO) {
        if (paths.isEmpty()) return@withContext
        val lower = paths.map { it.lowercase() }.toSet()
        lock.withLock {
            val now = System.currentTimeMillis()
            val changed = _books.value.filter { it.koboPath?.lowercase() in lower }.map { it.copy(koboPath = null, sentAt = null, koboCollections = null, koboAt = now) }
            db.inTransaction { changed.forEach { db.upsert(it) } }
            val byId = changed.associateBy { it.id }
            changeBooks { list -> list.map { byId[it.id] ?: it } }
        }
    }

    /**
     * Records the result of comparing collections with the Kobo: each book's new collections (null to
     * keep them) and what both sides now agree on. Not an edit of the book, so it isn't marked changed.
     */
    suspend fun applyKoboAgreement(changes: List<Triple<String, List<String>?, List<String>>>) = withContext(Dispatchers.IO) {
        if (changes.isEmpty()) return@withContext
        lock.withLock {
            val byId = HashMap<String, LibraryBook>()
            db.inTransaction {
                for ((id, collections, agreed) in changes) {
                    val book = byId[id] ?: book(id) ?: continue
                    // Collections changed on the Kobo are a change for the user's other devices to have, and so is what's
                    // now agreed with it.
                    val now = System.currentTimeMillis()
                    val changed = collections != null && collections != book.collections
                    val updated = book.copy(
                        collections = collections ?: book.collections,
                        koboCollections = agreed,
                        editedAt = if (changed) now else book.editedAt,
                        koboAt = if (agreed != book.koboCollections) now else book.koboAt,
                    )
                    db.upsert(updated)
                    byId[id] = updated
                }
            }
            changeBooks { list -> list.map { byId[it.id] ?: it } }
        }
    }

    /** Counts the words of books added before page counts existed. Runs in the background. */
    suspend fun fillMissingWordCounts(stillWanted: () -> Boolean = { true }) = withContext(Dispatchers.IO) {
        for (b in _books.value.filter { it.words == null }) {
            if (!stillWanted()) break
            val words = runCatching { EpubFile.open(epubFile(b.id)).use { EpubText.countWords(it) } }.getOrNull() ?: continue
            lock.withLock {
                val current = book(b.id) ?: return@withLock
                val updated = current.copy(words = words)
                db.upsert(updated)
                changeBooks { list -> list.map { if (it.id == b.id) updated else it } }
            }
        }
    }

    fun freeSpaceBytes(): Long = root.usableSpace

    /** Runs [block] with the library held still: nothing is added, changed or removed meanwhile (its files being moved). */
    suspend fun <T> heldStill(block: suspend () -> T): T = lock.withLock { block() }

    companion object {
        private const val ORIGINAL_COVER = "original-cover"
        private const val ORIGINAL_TEXT = "original.epub"
        /** A scanned book's stand-in EPUB, while its text is what was recognised in its pages. */
        private const val SCAN_STAND_IN = "scan.epub"
        /** The start of the name of the file a book was made from: "source.pdf". */
        private const val SOURCE = "source"
        private const val THUMB_WIDTH = 600
        private val copyEnding = Regex("""\s*\(copy(?: \d+)?\)\s*$""")
        private val koboAuthorSplit = Regex("\\s*(?:,|&)\\s*")

        /**
         * A path on the Kobo as String.equals(ignoreCase = true) sees it, to look it up by: each letter upper-cased and
         * then lower-cased, as that compares them. Paths it calls the same have the same key.
         */
        private fun pathKey(path: String): String {
            // Plain ASCII, as most paths are: that comes to just lower case.
            if (path.all { it < '\u0080' }) return path.lowercase()
            val out = StringBuilder(path.length)
            var i = 0
            while (i < path.length) {
                val c = path.codePointAt(i)
                out.appendCodePoint(Character.toLowerCase(Character.toUpperCase(c)))
                i += Character.charCount(c)
            }
            return out.toString()
        }

        /** A title as books' titles are compared, to find one the library has already. */
        private fun titleKey(title: String): String = Names.normalizeSpace(title).lowercase()

        fun stripExtension(name: String): String {
            val lower = name.lowercase()
            return when {
                lower.endsWith(".kepub.epub") -> name.dropLast(".kepub.epub".length)
                lower.contains('.') -> name.substringBeforeLast('.')
                else -> name
            }
        }

        /** Saves a smaller copy of the cover for the library screens. Returns false if it can't be decoded. */
        fun writeThumbnail(image: ByteArray, target: File): Boolean {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                target.delete()
                return false
            }
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= THUMB_WIDTH) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(image, 0, image.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return false.also { target.delete() }
            val scaled = if (decoded.width > THUMB_WIDTH) {
                Bitmap.createScaledBitmap(decoded, THUMB_WIDTH, (decoded.height * THUMB_WIDTH.toFloat() / decoded.width).toInt().coerceAtLeast(1), true)
            } else decoded
            target.parentFile?.mkdirs()
            target.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            return true
        }
    }
}
