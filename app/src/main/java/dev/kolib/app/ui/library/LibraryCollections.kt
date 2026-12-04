package dev.kolib.app.ui.library

import androidx.compose.foundation.lazy.items
import dev.kolib.app.ui.components.shelfMinCell
import dev.kolib.app.ui.components.shelfCells
import dev.kolib.app.ui.components.chosenPerRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.SearchOff
import dev.kolib.app.ui.collectionFilterWords
import dev.kolib.app.ui.components.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kolib.app.kobo.KoboBook
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.library.LibraryCovers
import dev.kolib.app.tr
import dev.kolib.app.ui.CollectionHeader
import dev.kolib.app.ui.CollectionList
import dev.kolib.app.ui.CollectionRow
import dev.kolib.app.ui.CollectionsLayout
import dev.kolib.app.ui.NO_COLLECTION_KEY
import dev.kolib.app.ui.components.EmptyState
import dev.kolib.app.ui.components.Fmt
import dev.kolib.app.reader.ReadHere
import dev.kolib.app.ui.components.ShelfGridBox
import dev.kolib.app.ui.components.phoneLayout
import dev.kolib.app.ui.theme.LocalBookcase
import dev.kolib.app.ui.theme.ShelfColors
import dev.kolib.app.ui.CollectionPanes
import androidx.compose.material.icons.outlined.AutoStories

/** A collection in the library: [key] is its name in lower case (a book's collections are matched whatever their case). */
internal class LibraryCollection(val key: String, val name: String, val books: List<LibraryBook>)

/** The library's collections, A to Z, then the books in none. */
internal fun libraryCollections(books: List<LibraryBook>): List<LibraryCollection> {
    val names = LinkedHashMap<String, String>()
    val members = HashMap<String, MutableList<LibraryBook>>()
    for (b in books) for (c in b.collections) {
        val name = c.trim()
        if (name.isEmpty()) continue
        val key = name.lowercase()
        names.putIfAbsent(key, name)
        val list = members.getOrPut(key) { ArrayList() }
        if (list.none { it.id == b.id }) list += b
    }
    return names.entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.value })
        .map { (key, name) -> LibraryCollection(key, name, members[key].orEmpty()) } +
        LibraryCollection(NO_COLLECTION_KEY, tr("Not in any collection"), books.filter { b -> b.collections.none { it.isNotBlank() } })
}

/** How many collections the library has (not counting the books in none). */
internal fun libraryCollectionCount(books: List<LibraryBook>): Int =
    books.flatMap { b -> b.collections.map { it.trim().lowercase() } }.filter { it.isNotEmpty() }.distinct().size

/**
 * The library's collections, laid out as the Kobo's are (see CollectionsLayout): the list stays down the left, a
 * collection's books beside it, and a book tapped there opens beside them. [detail] is the book's details, with
 * [onBack] where it takes its collection's place. On a phone a book opens on a page of its own (see PhoneLibraryScreen).
 */
@Composable
internal fun LibraryCollectionsTab(
    books: List<LibraryBook>,
    covers: LibraryCovers,
    browse: LibraryBrowseState,
    koboConnected: Boolean,
    reading: (LibraryBook) -> KoboBook?,
    here: (LibraryBook) -> ReadHere?,
    onSend: (List<String>) -> Unit,
    detail: @Composable (book: LibraryBook, collection: String, onBack: (() -> Unit)?) -> Unit,
) {
    val collections = remember(books) { libraryCollections(books) }
    val chosen = collections.firstOrNull { it.key == browse.collectionKey }
    // The collection's books in the order the library is sorted in, through the Collections tab's own filters.
    val shown = remember(chosen, browse.sort, browse.descending, browse.collectionFilter, browse.collectionTags, browse.collectionTagsMatchAll, reading, here) {
        chosen?.let {
            LibrarySorting.filter(
                it.books, "", browse.collectionFilter, null, browse.sort, browse.descending, browse.collectionTags, browse.collectionTagsMatchAll,
                reading = reading, here = here,
            )
        }.orEmpty()
    }
    val book = browse.collectionBookId?.let { id -> shown.firstOrNull { it.id == id } }
    val count = collections.size - 1
    val rows = remember(collections) {
        collections.map { c ->
            val onKobo = c.books.count { it.koboPath != null }
            CollectionRow(c.key, c.name, c.books.size, if (onKobo > 0) tr(" · {0} on the Kobo", onKobo) else null)
        }
    }
    CollectionsLayout(
        hasCollection = chosen != null,
        hasBook = book != null,
        onOpenFirst = { collections.firstOrNull()?.let { browse.collectionKey = it.key } },
        onCloseCollection = { browse.collectionKey = null; browse.collectionBookId = null },
        onCloseBook = { browse.collectionBookId = null },
        list = { modifier, panes ->
            CollectionList(
                rows,
                heading = if (count == 0) tr("No collections yet. To add a book to one, tap Edit details.") else tr("{0} in your library", Fmt.plural(count, "collection")),
                selectedKey = chosen?.key,
                onSelect = { key ->
                    // With the books and a book both in view, a tap on the open collection changes nothing.
                    if (key != browse.collectionKey || panes != CollectionPanes.THREE) browse.collectionBookId = null
                    browse.collectionKey = key
                },
                modifier = modifier,
                state = browse.collectionScroll.list,
                opens = panes == CollectionPanes.ONE,
            )
        },
        books = { onBack ->
            if (chosen != null) CollectionShelf(chosen, shown, covers, browse, koboConnected, reading, here, book?.id, onBack, onSend)
        },
        detail = { onBack -> if (book != null && chosen != null) detail(book, chosen.name, onBack) },
        nothingChosen = { EmptyState(Icons.Outlined.CollectionsBookmark, tr("Tap a collection"), tr("Its books appear here.")) },
        noBookChosen = { EmptyState(Icons.Outlined.AutoStories, tr("Tap a book"), tr("Its details appear here.")) },
    )
}

@Composable
private fun CollectionShelf(
    collection: LibraryCollection,
    books: List<LibraryBook>,
    covers: LibraryCovers,
    browse: LibraryBrowseState,
    koboConnected: Boolean,
    reading: (LibraryBook) -> KoboBook?,
    here: (LibraryBook) -> ReadHere?,
    selectedId: String?,
    onBack: (() -> Unit)?,
    onSend: (List<String>) -> Unit,
) {
    // Books of the collection that aren't on the Kobo yet, to send in one go (as the Kobo's collections add theirs to the library).
    val notOnKobo = books.filter { it.koboPath == null }
    val phone = phoneLayout()
    // (With a filter on, it's those showing that are sent, so it says how many.)
    val sendLabel = if (notOnKobo.size == books.size && !browse.collectionFiltered) tr("Send all to Kobo") else tr("Send {0} to Kobo", notOnKobo.size)
    Column(Modifier.fillMaxSize()) {
        if (phone) Column(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Back to the collections")) }
                Spacer(Modifier.width(4.dp))
                Column(Modifier.weight(1f)) {
                    Text(collection.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(Fmt.plural(collection.books.size, "book"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (koboConnected && notOnKobo.isNotEmpty()) {
                FilledTonalButton(onClick = { onSend(notOnKobo.map { it.id }) }, modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp)) {
                    Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(sendLabel)
                }
            }
        } else CollectionHeader(
            name = collection.name,
            count = collection.books.size,
            onBack = onBack,
            action = if (koboConnected && notOnKobo.isNotEmpty()) ({
                FilledTonalButton(onClick = { onSend(notOnKobo.map { it.id }) }) {
                    Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(sendLabel)
                }
            }) else null,
            // Filter, Sort and Display, as over the Books tab. (On a phone, it's the button at the top.)
            display = { dev.kolib.app.ui.components.DisplayButton(browse.mode, { browse.mode = it }, extras = dev.kolib.app.ui.libraryCollectionShelfExtras(collection.books, browse)) },
        )
        // While filtered: how many are showing, by what, in what order, and a way back to them all.
        if (browse.collectionFiltered) dev.kolib.app.ui.ShelfLine(
            books.size, collection.books.size, narrowed = true, browse.collectionFilterWords(), tr("sorted by {0}", browse.sortDescription),
            onClear = { browse.clearCollectionFilters() }, modifier = Modifier.padding(start = 16.dp, end = 8.dp),
        )
        if (books.isEmpty()) {
            if (collection.books.isNotEmpty()) EmptyState(Icons.Outlined.SearchOff, tr("No matching books"), tr("Try other filters, or clear them."))
            else EmptyState(
                Icons.Outlined.CollectionsBookmark,
                tr("Empty collection"),
                if (collection.key == NO_COLLECTION_KEY) tr("Every book in your library is in at least one collection.") else tr("No books are in this collection."),
            )
            return@Column
        }
        val cellPadding = if (phone) 6.dp else 8.dp
        val perRow = chosenPerRow() ?: if (phone) 3 else null
        val minCell = shelfMinCell()
        if (browse.mode == dev.kolib.app.ui.components.ShelfMode.LIST) {
            // As a list, as the Books tab's is.
            val listState = androidx.compose.runtime.key(collection.key) { androidx.compose.foundation.lazy.rememberLazyListState() }
            dev.kolib.app.ui.components.FastScrolled(listState) {
            androidx.compose.foundation.lazy.LazyColumn(state = listState, contentPadding = PaddingValues(bottom = if (phone) 104.dp else 24.dp), modifier = Modifier.fillMaxSize()) {
                items(books, key = { it.id }) { book ->
                    LibraryListItem(
                        book, covers, picked = null, highlighted = book.id == selectedId,
                        sort = browse.sort, reading = reading(book), here = here(book),
                        onTap = { browse.collectionBookId = book.id }, onHold = { browse.collectionBookId = book.id }, onToggle = {},
                    )
                }
            }
            }
            return@Column
        }
        ShelfGridBox(minCell = minCell, coverPadding = cellPadding, columns = perRow, mode = browse.mode) {
            val bookcase = LocalBookcase.current
            val gridState = browse.collectionScroll.grid(collection.key)
            dev.kolib.app.ui.components.FastScrolled(gridState) {
            LazyVerticalGrid(
                columns = shelfCells(perRow, minCell),
                state = gridState,
                contentPadding = if (bookcase) PaddingValues(top = 8.dp, bottom = if (phone) 104.dp else 24.dp)
                else PaddingValues(start = if (phone) 8.dp else 12.dp, end = if (phone) 8.dp else 12.dp, top = 8.dp, bottom = if (phone) 104.dp else 24.dp),
                horizontalArrangement = Arrangement.spacedBy(if (bookcase || phone) 0.dp else 4.dp),
                verticalArrangement = Arrangement.spacedBy(if (phone) 4.dp else 8.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (bookcase) Modifier.background((dev.kolib.app.ui.theme.LocalKoLibStyle.current.shelf ?: ShelfColors).back) else Modifier),
            ) {
                itemsIndexed(books, key = { _, b -> b.id }) { index, book ->
                    LibraryGridItem(
                        book, covers, index, books.size,
                        picked = null,
                        highlighted = book.id == selectedId,
                        sort = browse.sort, reading = reading(book), here = here(book),
                        onTap = { browse.collectionBookId = book.id },
                        onHold = { browse.collectionBookId = book.id },
                        padding = cellPadding,
                    )
                }
            }
            }
        }
    }
}
