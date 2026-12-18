package dev.kolib.app.ui.library

import dev.kolib.app.ui.components.invertPicks
import dev.kolib.app.ui.PickRange

import dev.kolib.app.tr
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.kolib.app.kobo.KoboBook
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.reader.ReadHere
import dev.kolib.app.ui.BookSorting

enum class LibraryFilter(val label: String) {
    ALL(tr("All")),
    ON_KOBO(tr("On Kobo")),
    NOT_ON_KOBO(tr("Not on Kobo")),
    CHANGED(tr("Changed since sent")),
    READING(tr("Reading")),
    NOT_STARTED(tr("Not started")),
    FINISHED(tr("Finished")),
    NEXT_IN_SERIES(tr("Next in series")),
    DUPLICATES(tr("Possible duplicates")),
}

/** Where a library book is up to, here or on the Kobo, whichever is further on. */
internal object ReadingState {
    fun finished(reading: KoboBook?, here: ReadHere?): Boolean =
        here?.finished == true || reading?.readStatus == dev.kolib.app.kobo.ReadStatus.FINISHED

    fun reading(reading: KoboBook?, here: ReadHere?): Boolean =
        !finished(reading, here) && (here?.started == true || reading?.readStatus == dev.kolib.app.kobo.ReadStatus.READING)

    fun notStarted(reading: KoboBook?, here: ReadHere?): Boolean = !finished(reading, here) && !reading(reading, here)
}

/**
 * The book to read next in each series that's been started: the first not finished after the last one that is.
 * Books with no number in their series are left out, as there's no telling which comes next.
 */
object UpNext {
    fun ids(books: List<LibraryBook>, finished: (LibraryBook) -> Boolean): Set<String> {
        val out = HashSet<String>()
        books.asSequence()
            .filter { !it.meta.series.isNullOrBlank() && it.meta.seriesIndex != null }
            .groupBy { it.meta.series!!.trim().lowercase() }
            .values.forEach { group ->
                val inOrder = group.sortedBy { it.meta.seriesIndex }
                val last = inOrder.indexOfLast(finished)
                if (last < 0) return@forEach
                val next = inOrder.drop(last + 1).firstOrNull { !finished(it) } ?: return@forEach
                // The same number twice (two copies, say): both.
                inOrder.filterTo(ArrayList()) { it.meta.seriesIndex == next.meta.seriesIndex && !finished(it) }.mapTo(out) { it.id }
            }
        return out
    }
}

/**
 * Books that look like the same book added more than once: the same title (ignoring case, spacing, punctuation
 * and a leading "The"), by the same author however their name's written ("Herbert, Frank" is Frank Herbert).
 */
object Duplicates {
    private val notWord = Regex("[^\\p{L}\\p{N}]+")

    private fun words(s: String): List<String> = s.lowercase().split(notWord).filter { it.isNotEmpty() }

    fun keyOf(title: String, authors: List<String>): String {
        val t = words(BookSorting.titleKey(title)).joinToString(" ")
        val a = authors.firstOrNull { it.isNotBlank() }?.let { words(it).sorted().joinToString(" ") }.orEmpty()
        return "$t|$a"
    }

    /** The ids of [books] that share their title and author with another of them. */
    fun ids(books: List<LibraryBook>): Set<String> =
        books.filter { it.title.isNotBlank() }
            .groupBy { keyOf(it.title, it.meta.authors) }
            .values.filter { it.size > 1 }
            .flatMapTo(HashSet()) { group -> group.map { it.id } }
}

/** Sort orders, each with the direction it starts in and how its two directions read. */
enum class LibrarySort(val label: String, val startsDescending: Boolean, val ascending: String, val descending: String) {
    TITLE(tr("Title"), false, tr("A to Z"), tr("Z to A")),
    AUTHOR(tr("Author"), false, tr("A to Z"), tr("Z to A")),
    SERIES(tr("Series"), false, tr("A to Z"), tr("Z to A")),
    PUBLISHED(tr("Published"), true, tr("oldest first"), tr("newest first")),
    ADDED(tr("Date added"), true, tr("oldest first"), tr("newest first")),
    EDITED(tr("Last edited"), true, tr("oldest first"), tr("newest first")),
    SIZE(tr("File size"), true, tr("smallest first"), tr("largest first")),
    PAGES(tr("Pages"), true, tr("shortest first"), tr("longest first")),
    RATING(tr("Rating"), true, tr("lowest first"), tr("highest first")),
    LAST_READ(tr("Last read on Kobo"), true, tr("least recent first"), tr("most recent first")),
    READ_HERE(tr("Last read on this device"), true, tr("least recent first"), tr("most recent first")),
}

/** How the Comics tab is sorted. */
enum class ComicSort(val label: String) {
    TITLE(tr("Title")),
    READ(tr("Last read on this device")),
    ADDED(tr("Date added")),
}

/** Which series the Comics tab shows: all of them, or by how far they've been read. */
enum class ComicShow(val label: String) {
    // In the words the Kobo's books are filtered by: a series being read is one started with comics still unread.
    ALL(tr("All")), UNREAD(tr("Unread")), STARTED(tr("Reading")), READ(tr("Finished"))
}

/** What's being chosen in the Comics tab: series, or comics of the series open. */
enum class ComicSelecting { SERIES, ISSUES }

/** Library list settings and scroll positions, kept while moving around the app. */
class LibraryBrowseState {
    /** Puts every book with a tag in a collection of the tag's name, from the tag picker (null: not offered there). */
    var makeCollection: ((String) -> Unit)? = null
    /** What can be done with the library's collections (null: not offered, as in previews and tests). */
    var collectionActions: CollectionActions? = null
    /** Opens the details of these books to edit, all at once (null: not offered, as in previews and tests). */
    var editMany: ((List<String>) -> Unit)? = null

    // ---- managing collections ----
    /** Collections are being chosen in the Collections tab, to rename or delete them. */
    var choosingCollections by mutableStateOf(false)
    /** The collections chosen, by key (the name in lower case): their names. */
    val pickedCollections = mutableStateMapOf<String, String>()
    /** Books waiting for the collection they're to go into to be chosen (from the bar for chosen books, or a book's page). */
    var collectionFor by mutableStateOf<List<String>?>(null)
    /** The window for a new collection and its books is open. */
    var newCollection by mutableStateOf(false)
    /** The collection being renamed. */
    var renamingCollection by mutableStateOf<String?>(null)
    /** The collections being deleted (asked first). */
    var deletingCollections by mutableStateOf<List<String>?>(null)

    fun stopChoosingCollections() {
        choosingCollections = false
        pickedCollections.clear()
    }

    /** Chooses a collection, or lets it go, while choosing them. */
    fun toggleCollection(key: String, name: String) {
        if (pickedCollections.remove(key) == null) pickedCollections[key] = name
    }
    var query by mutableStateOf("")
    /** The modern top's search box is open (it is, too, while there's a search, of books or comics). */
    var searchOpen by mutableStateOf(false)
    /** The search was just opened from its button, so its box takes the typing. */
    var searchFocus by mutableStateOf(false)
    /** The sheet of the books' Filter, sort and display button (it moves with the top's look, the sheet staying open). */
    val displaySheet = dev.kolib.app.ui.components.DisplaySheetState()
    /** The comics' one. */
    val comicDisplaySheet = dev.kolib.app.ui.components.DisplaySheetState()

    /** The modern top's search button: the search box opens, ready to type in. */
    fun openSearch() {
        searchOpen = true
        searchFocus = true
    }
    val searchShown: Boolean get() = searchOpen || query.isNotEmpty() || comicQuery.isNotEmpty()

    /** The modern top's search closed: what was searched for goes. */
    fun closeSearch() {
        searchOpen = false
        query = ""
        comicQuery = ""
    }
    var filter by mutableStateOf(LibraryFilter.ALL)
    var collection by mutableStateOf<String?>(null)
    var tags by mutableStateOf<Set<String>>(emptySet())
    /** With several tags chosen: books need all of them (true) or any one (false). */
    var tagsMatchAll by mutableStateOf(true)
    var sort by mutableStateOf(LibrarySort.TITLE)
    var descending by mutableStateOf(false)
    /** How the books show: as covers (with their words under them, on them, or none) or a list. */
    var mode by mutableStateOf(dev.kolib.app.ui.components.ShelfMode.COMFORTABLE)
    /** The books show as covers, not a list. */
    val grid: Boolean get() = mode != dev.kolib.app.ui.components.ShelfMode.LIST
    var selectedId by mutableStateOf<String?>(null)
    /** Which tab is showing: the books (0), the collections (1) or the comics (2). */
    var tab by mutableIntStateOf(0)
    /** The Collections tab: the collection open in it (by its key, see libraryCollections), and the book of it open beside it. */
    var collectionKey by mutableStateOf<String?>(null)
    var collectionBookId by mutableStateOf<String?>(null)
    /** The Collections tab's own filters, for the books of the collection open (they're in the Books tab's order). */
    var collectionFilter by mutableStateOf(LibraryFilter.ALL)
    var collectionTags by mutableStateOf<Set<String>>(emptySet())
    var collectionTagsMatchAll by mutableStateOf(true)
    val collectionFiltered: Boolean get() = collectionFilter != LibraryFilter.ALL || collectionTags.isNotEmpty()

    fun clearCollectionFilters() {
        collectionFilter = LibraryFilter.ALL
        collectionTags = emptySet()
    }
    val collectionScroll = dev.kolib.app.ui.CollectionScroll()
    val gridState = LazyGridState()
    val listState = LazyListState()

    /** The Comics tab: its search and order, the series open in it (by its key, see ComicSeries), and comics being chosen. */
    var comicQuery by mutableStateOf("")
    var comicSort by mutableStateOf(ComicSort.TITLE)
    var comicKey by mutableStateOf<String?>(null)
    /** A comic of the series open, shown with its details in the series' place. */
    var comicBookId by mutableStateOf<String?>(null)
    /** The series chosen in the Comics tab (by key), or the comics chosen in the series open (by id). */
    val comicPicked = mutableStateMapOf<String, Boolean>()
    var comicSelecting by mutableStateOf<ComicSelecting?>(null)
    /** The series' comics newest first. */
    var comicIssuesDescending by mutableStateOf(false)
    val comicGrid = LazyGridState()
    val comicIssues = LazyListState()
    val comicIssueGrid = LazyGridState()

    /** The Comics tab is there; without it, comics are in the Books tab with the rest. */
    var comicsTab by mutableStateOf(true)
    /** On a wide screen, a series opens in place of the shelf (with no side panel), rather than beside it. */
    var seriesInPlace by mutableStateOf(false)
    /** Which series the Comics tab shows, by how far they've been read, and by whether they're on the Kobo. */
    var comicShow by mutableStateOf(ComicShow.ALL)
    var comicOnKobo by mutableStateOf<Boolean?>(null)
    val comicsFiltered: Boolean get() = comicShow != ComicShow.ALL || comicOnKobo != null
    /** How the Comics tab shows its series: as covers (and how), or a list. */
    var comicMode by mutableStateOf(dev.kolib.app.ui.components.ShelfMode.COMFORTABLE)
    val comicList = androidx.compose.foundation.lazy.LazyListState()
    /** How a series open in place of the shelf shows its comics: as covers (and how), or a list. */
    var seriesMode by mutableStateOf(dev.kolib.app.ui.components.ShelfMode.LIST)
    /** A series open in place of the shelf shows its comics as a grid of covers, rather than a list. */
    var seriesGrid: Boolean
        get() = seriesMode != dev.kolib.app.ui.components.ShelfMode.LIST
        set(value) { seriesMode = if (value) dev.kolib.app.ui.components.ShelfMode.COMFORTABLE else dev.kolib.app.ui.components.ShelfMode.LIST }

    // ---- choosing books in a collection ----
    /** Books of the collection open in the Collections tab are being chosen (a hold, or its Choose button). */
    var shelfPicking by mutableStateOf(false)
    val shelfPicked = mutableStateMapOf<String, Boolean>()
    private val shelfRange = PickRange()

    /** A tap while choosing a collection's books: chooses it, or lets it go. */
    fun toggleShelfPick(id: String) = shelfRange.toggle(shelfPicked, id)

    /** A hold on one of a collection's books: starts choosing them, and chooses a run, as in the Books tab. */
    fun holdShelfPick(id: String, shown: List<String>) {
        if (!shelfPicking) {
            shelfPicking = true
            shelfPicked.clear()
            shelfRange.reset()
        }
        shelfRange.hold(shelfPicked, id, shown)
    }

    fun clearShelfPicks() {
        shelfPicked.clear()
        shelfRange.reset()
    }

    fun invertShelfPicks(shown: List<String>) {
        shelfPicked.invertPicks(shown)
        shelfRange.reset()
    }

    fun stopShelfPicking() {
        shelfPicking = false
        shelfPicked.clear()
        shelfRange.reset()
    }

    fun stopComicSelecting() {
        comicSelecting = null
        comicPicked.clear()
    }


    /** Choosing several books (to send them, for instance). */
    var selecting by mutableStateOf(false)
    val picked = mutableStateMapOf<String, Boolean>()
    private val range = PickRange()

    /** A tap while choosing: chooses [id], or unchooses it. */
    fun togglePicked(id: String) = range.toggle(picked, id)

    /** A hold: see [PickRange.hold]; [shown] is the books in the order they're shown. */
    fun holdPick(id: String, shown: List<String>) {
        if (!selecting) {
            selecting = true
            picked.clear()
            range.reset()
        }
        range.hold(picked, id, shown)
    }

    /** Nothing chosen, still choosing. */
    fun deselectAll() {
        picked.clear()
        range.reset()
    }

    /** What's chosen of [shown] isn't, and what isn't is. */
    fun invertPicks(shown: List<String>) {
        picked.invertPicks(shown)
        range.reset()
    }

    fun stopSelecting() {
        selecting = false
        picked.clear()
        range.reset()
    }

    /** Picks [order], or flips the direction if it's already the order. */
    fun sortBy(order: LibrarySort) {
        if (sort == order) {
            descending = !descending
        } else {
            sort = order
            descending = order.startsDescending
        }
    }

    val sortDescription: String get() = "${dev.kolib.app.L10n.midSentence(sort.label)}, ${if (descending) sort.descending else sort.ascending}"

    val narrowed: Boolean get() = query.isNotBlank() || filter != LibraryFilter.ALL || collection != null || tags.isNotEmpty()

    fun clearFilters() {
        query = ""
        filter = LibraryFilter.ALL
        collection = null
        tags = emptySet()
    }
}

object LibrarySorting {

    private fun seriesNumber(b: LibraryBook) = b.meta.seriesIndex ?: Double.MAX_VALUE
    private val byTitle = compareBy<LibraryBook> { BookSorting.titleKey(it.meta.title) }

    /** What each order sorts by, in its "ascending" direction. */
    private fun primary(sort: LibrarySort, reading: (LibraryBook) -> KoboBook?, here: (LibraryBook) -> ReadHere?): Comparator<LibraryBook> =
        compareBy { primaryKey(sort, it, reading, here) }

    /** The value [primary] compares [b] by. */
    private fun primaryKey(sort: LibrarySort, b: LibraryBook, reading: (LibraryBook) -> KoboBook?, here: (LibraryBook) -> ReadHere?): Comparable<*> = when (sort) {
        LibrarySort.LAST_READ -> reading(b)?.lastReadMillis ?: 0L
        LibrarySort.READ_HERE -> here(b)?.at ?: 0L
        LibrarySort.TITLE -> BookSorting.titleKey(b.meta.title)
        LibrarySort.AUTHOR -> b.meta.authorSort.ifEmpty { "\uFFFF" }.lowercase()
        LibrarySort.SERIES -> b.meta.series?.lowercase() ?: ""
        LibrarySort.PUBLISHED -> b.meta.published ?: ""
        LibrarySort.ADDED -> b.addedAt
        LibrarySort.EDITED -> b.modifiedAt
        LibrarySort.SIZE -> b.fileSize
        LibrarySort.PAGES -> b.pages ?: 0
        LibrarySort.RATING -> b.meta.rating ?: 0
    }

    /** How ties are broken, the same way whichever direction: series in order, then A to Z. */
    private fun ties(sort: LibrarySort): Comparator<LibraryBook> = when (sort) {
        LibrarySort.TITLE -> compareBy { it.id }
        LibrarySort.AUTHOR, LibrarySort.SERIES -> compareBy<LibraryBook> { it.meta.series?.lowercase() ?: "\uFFFF" }
            .thenBy { seriesNumber(it) }
            .then(byTitle)
        else -> byTitle
    }

    /** Books without the sorted value (no series, no date, no rating) go after the rest either way. */
    private fun missing(sort: LibrarySort, b: LibraryBook, reading: (LibraryBook) -> KoboBook?, here: (LibraryBook) -> ReadHere?): Boolean = when (sort) {
        LibrarySort.LAST_READ -> reading(b)?.lastReadMillis == null
        LibrarySort.READ_HERE -> here(b) == null
        LibrarySort.SERIES -> b.meta.series.isNullOrBlank()
        LibrarySort.PUBLISHED -> b.meta.published.isNullOrBlank()
        LibrarySort.PAGES -> b.pages == null
        LibrarySort.RATING -> (b.meta.rating ?: 0) == 0
        LibrarySort.AUTHOR -> b.meta.authors.isEmpty()
        else -> false
    }

    fun comparator(
        sort: LibrarySort,
        descending: Boolean,
        reading: (LibraryBook) -> KoboBook? = { null },
        here: (LibraryBook) -> ReadHere? = { null },
    ): Comparator<LibraryBook> {
        val main = primary(sort, reading, here)
        return compareBy<LibraryBook> { missing(sort, it, reading, here) }
            .then(if (descending) main.reversed() else main)
            .then(ties(sort))
    }

    /** A book with what [comparator] compares it by, worked out once. */
    private class Keyed(
        val book: LibraryBook,
        val missing: Boolean,
        val main: Comparable<Any>,
        /** For ties: the series and number in it (by author or series), then the title, or the id when sorting by title. */
        val tieSeries: String,
        val tieNumber: Double,
        private val byId: Boolean,
    ) {
        private var last: String? = null

        /** The title (or the id), worked out the first time two books tie that far: sorted by date, they seldom do. */
        val tieLast: String get() = last ?: (if (byId) book.id else BookSorting.titleKey(book.meta.title)).also { last = it }
    }

    /**
     * [books] in [comparator]'s order. Each book's values are worked out once rather than at every comparison (a title's
     * is a regex replacement, and sorting thousands of books compares them tens of thousands of times).
     */
    @Suppress("UNCHECKED_CAST")
    fun sorted(
        books: List<LibraryBook>,
        sort: LibrarySort,
        descending: Boolean,
        reading: (LibraryBook) -> KoboBook? = { null },
        here: (LibraryBook) -> ReadHere? = { null },
    ): List<LibraryBook> {
        val bySeries = sort == LibrarySort.AUTHOR || sort == LibrarySort.SERIES
        val keyed = books.map { b ->
            val main = primaryKey(sort, b, reading, here) as Comparable<Any>
            Keyed(
                book = b,
                missing = missing(sort, b, reading, here),
                main = main,
                tieSeries = if (bySeries) (b.meta.series?.lowercase() ?: "\uFFFF") else "",
                tieNumber = if (bySeries) seriesNumber(b) else 0.0,
                byId = sort == LibrarySort.TITLE,
            )
        }
        // (A stable sort, as sortedWith is: books that compare the same stay in the order they came in.)
        return keyed.sortedWith { a, b ->
            var c = a.missing.compareTo(b.missing)
            if (c == 0) c = if (descending) b.main.compareTo(a.main) else a.main.compareTo(b.main)
            if (c == 0) c = a.tieSeries.compareTo(b.tieSeries)
            if (c == 0) c = a.tieNumber.compareTo(b.tieNumber)
            if (c == 0) c = a.tieLast.compareTo(b.tieLast)
            c
        }.map { it.book }
    }

    fun filter(
        books: List<LibraryBook>,
        query: String,
        filter: LibraryFilter,
        collection: String?,
        sort: LibrarySort,
        descending: Boolean = sort.startsDescending,
        tags: Set<String> = emptySet(),
        tagsMatchAll: Boolean = true,
        reading: (LibraryBook) -> KoboBook? = { null },
        here: (LibraryBook) -> ReadHere? = { null },
    ): List<LibraryBook> {
        val node = LibraryQuery.parse(query)
        val wantedTags = tags.map { it.lowercase() }.toSet()
        val twice = if (filter == LibraryFilter.DUPLICATES) Duplicates.ids(books) else emptySet()
        val upNext = if (filter == LibraryFilter.NEXT_IN_SERIES) UpNext.ids(books) { ReadingState.finished(reading(it), here(it)) } else emptySet()
        return books.asSequence()
            .filter {
                when (filter) {
                    LibraryFilter.ALL -> true
                    LibraryFilter.ON_KOBO -> it.koboPath != null
                    LibraryFilter.NOT_ON_KOBO -> it.koboPath == null
                    LibraryFilter.CHANGED -> it.changedSinceOnKobo
                    LibraryFilter.READING -> ReadingState.reading(reading(it), here(it))
                    LibraryFilter.NOT_STARTED -> ReadingState.notStarted(reading(it), here(it))
                    LibraryFilter.FINISHED -> ReadingState.finished(reading(it), here(it))
                    LibraryFilter.NEXT_IN_SERIES -> it.id in upNext
                    LibraryFilter.DUPLICATES -> it.id in twice
                }
            }
            .filter { b -> collection == null || b.collections.any { it.equals(collection, ignoreCase = true) } }
            .filter { b ->
                if (wantedTags.isEmpty()) return@filter true
                val has = b.meta.tags.map { it.lowercase() }.toSet()
                if (tagsMatchAll) has.containsAll(wantedTags) else has.any { it in wantedTags }
            }
            .filter { b -> node == null || node.matches(b, reading) }
            .toList()
            .let { sorted(it, sort, descending, reading, here) }
    }
}

/**
 * What the library is showing, as the AI is told it (in English, as the rest of what it's told is): which books,
 * picked out how and in what order, and which of them is open.
 */
fun libraryOnScreen(browse: LibraryBrowseState, visible: List<dev.kolib.app.library.LibraryBook>, open: String?): dev.kolib.app.ui.ai.LibraryOnScreen {
    if (browse.tab == 1) return dev.kolib.app.ui.ai.LibraryOnScreen("The library's Collections tab.", emptyList(), browse.collectionBookId)
    val which = when (browse.filter) {
        LibraryFilter.ALL -> "books"
        LibraryFilter.ON_KOBO -> "books that are on the Kobo"
        LibraryFilter.NOT_ON_KOBO -> "books that aren't on the Kobo"
        LibraryFilter.CHANGED -> "books changed since they were sent to the Kobo"
        LibraryFilter.READING -> "books being read"
        LibraryFilter.NOT_STARTED -> "books not started yet"
        LibraryFilter.FINISHED -> "finished books"
        LibraryFilter.NEXT_IN_SERIES -> "the next book to read in each series begun"
        LibraryFilter.DUPLICATES -> "books that may have been added more than once"
    }
    val order = when (browse.sort) {
        LibrarySort.TITLE -> "title"
        LibrarySort.AUTHOR -> "author"
        LibrarySort.SERIES -> "series"
        LibrarySort.PUBLISHED -> "date published"
        LibrarySort.ADDED -> "date added"
        LibrarySort.EDITED -> "when last edited"
        LibrarySort.SIZE -> "file size"
        LibrarySort.PAGES -> "length"
        LibrarySort.RATING -> "rating"
        LibrarySort.LAST_READ -> "when last read on the Kobo"
        LibrarySort.READ_HERE -> "when last read in KoLib"
    }
    val describe = buildString {
        append("The library, showing ").append(visible.size).append(' ').append(if (visible.size == 1) which.replaceFirst("books", "book") else which)
        browse.collection?.takeIf { it.isNotBlank() }?.let { append(" in the collection “").append(it).append("”") }
        if (browse.tags.isNotEmpty()) append(" tagged ").append(browse.tags.joinToString(if (browse.tagsMatchAll) " and " else " or ") { "“$it”" })
        browse.query.trim().takeIf { it.isNotEmpty() }?.let { append(" that match the search “").append(it).append("”") }
        append(", by ").append(order).append(if (browse.descending != browse.sort.startsDescending) ", the other way round" else "").append(", in this order.")
    }
    return dev.kolib.app.ui.ai.LibraryOnScreen(describe, visible.map { it.id }, open)
}

/**
 * What can be done with the library's collections, from the Collections tab, the bar for chosen books and a book's
 * page. Collections are kept with the books: one with no books in it isn't kept.
 */
class CollectionActions(
    /** Every collection name the app knows (the library's and the Kobo's), A to Z. */
    val names: () -> List<String>,
    /** Collection names the Kobo has, in lower case. */
    val onKobo: () -> Set<String>,
    /** Puts books (by id) in a collection, a new one or one there already. */
    val add: (ids: List<String>, name: String) -> Unit,
    val rename: (old: String, new: String) -> Unit,
    /** Deletes collections; with the second, their books go from the library too. */
    val delete: (names: List<String>, deleteBooks: Boolean) -> Unit,
    /** Adds books from this device: files, or a folder, then the collection they go into. */
    val addFiles: () -> Unit,
    val addFolder: () -> Unit,
)
