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
import androidx.compose.ui.platform.testTag
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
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
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.EditNote
import dev.kolib.app.ui.components.hasAll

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
    /** What can be done with books chosen in a collection, as in the Books tab (null: they can't be chosen). */
    pickedActions: (@Composable (count: Int, chosen: () -> List<String>, stop: () -> Unit) -> List<dev.kolib.app.ui.components.BarAction>)? = null,
    detail: @Composable (book: LibraryBook, collection: String, onBack: (() -> Unit)?) -> Unit,
) {
    val collections = remember(books) { libraryCollections(books) }
    val chosen = collections.firstOrNull { it.key == browse.collectionKey }
    // The collection's books in the order the library is sorted in, through the Collections tab's own filters.
    val shown = rememberCollectionShown(chosen, browse, reading, here)
    val book = browse.collectionBookId?.let { id -> shown.firstOrNull { it.id == id } }
    val count = collections.size - 1
    val rows = remember(collections) {
        collections.map { c ->
            val onKobo = c.books.count { it.koboPath != null }
            CollectionRow(c.key, c.name, c.books.size, if (onKobo > 0) tr(" · {0} on the Kobo", onKobo) else null)
        }
    }
    val actions = browse.collectionActions
    val choosing = browse.choosingCollections && actions != null
    // Back, or another tab, stops choosing.
    dev.kolib.app.ui.components.TabBackHandler(enabled = choosing) { browse.stopChoosingCollections() }
    val showing = dev.kolib.app.ui.components.LocalTabShowing.current
    androidx.compose.runtime.LaunchedEffect(showing) { if (!showing) { browse.stopChoosingCollections(); browse.stopShelfPicking() } }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { browse.stopChoosingCollections(); browse.stopShelfPicking() } }
    // Books chosen in one collection are let go of in another; Back stops choosing them.
    androidx.compose.runtime.LaunchedEffect(browse.collectionKey) { browse.stopShelfPicking() }
    dev.kolib.app.ui.components.TabBackHandler(enabled = browse.shelfPicking) { browse.stopShelfPicking() }
    // Choosing collections and choosing books in one don't go on at once.
    androidx.compose.runtime.LaunchedEffect(browse.choosingCollections) { if (browse.choosingCollections) browse.stopShelfPicking() }
    androidx.compose.runtime.LaunchedEffect(browse.shelfPicking) { if (browse.shelfPicking) browse.stopChoosingCollections() }
    // A collection that's gone (renamed, deleted, its books in others now) is no longer chosen.
    androidx.compose.runtime.LaunchedEffect(collections) {
        val keys = collections.map { it.key }.toSet()
        browse.pickedCollections.keys.filter { it !in keys }.forEach { browse.pickedCollections.remove(it) }
    }
    CollectionsLayout(
        hasCollection = chosen != null,
        hasBook = book != null,
        onOpenFirst = { collections.firstOrNull()?.let { browse.collectionKey = it.key } },
        // While books are being chosen, Back (on a phone, the collection's own Back comes first) only stops choosing.
        onCloseCollection = {
            if (browse.shelfPicking) browse.stopShelfPicking()
            else { browse.collectionKey = null; browse.collectionBookId = null }
        },
        onCloseBook = { browse.collectionBookId = null },
        list = { modifier, panes ->
            Column(modifier) {
                if (choosing) CollectionsChosenBar(
                    chosen = browse.pickedCollections.values.sortedWith(String.CASE_INSENSITIVE_ORDER),
                    onRename = { browse.renamingCollection = it },
                    onDelete = { browse.deletingCollections = it },
                    onStop = { browse.stopChoosingCollections() },
                    // Every book in the collections chosen, edited at once.
                    onEdit = browse.editMany?.let { edit ->
                        {
                            val keys = browse.pickedCollections.keys
                            val ids = collections.filter { it.key in keys }.flatMap { c -> c.books.map { it.id } }.distinct()
                            browse.stopChoosingCollections()
                            if (ids.isNotEmpty()) edit(ids)
                        }
                    },
                )
                CollectionList(
                    rows,
                    heading = when {
                        choosing -> tr("Tap the collections you want")
                        count == 0 -> tr("No collections yet. To make one, tap Add.")
                        else -> tr("{0} in your library", Fmt.plural(count, "collection"))
                    },
                    selectedKey = if (choosing) null else chosen?.key,
                    onSelect = { key ->
                        if (choosing) {
                            collections.firstOrNull { it.key == key }?.let { browse.toggleCollection(it.key, it.name) }
                            return@CollectionList
                        }
                        // With the books and a book both in view, a tap on the open collection changes nothing.
                        if (key != browse.collectionKey || panes != CollectionPanes.THREE) browse.collectionBookId = null
                        browse.collectionKey = key
                    },
                    modifier = Modifier.weight(1f),
                    state = browse.collectionScroll.list,
                    opens = panes == CollectionPanes.ONE,
                    picked = if (choosing) browse.pickedCollections.keys.toSet() else null,
                    // A long press starts choosing, with that collection chosen.
                    onHold = if (actions != null && !choosing) ({ key ->
                        collections.firstOrNull { it.key == key }?.let {
                            browse.choosingCollections = true
                            browse.toggleCollection(it.key, it.name)
                        }
                    }) else null,
                    headingAction = if (actions != null && !choosing && count > 0) ({
                        androidx.compose.material3.TextButton(onClick = { browse.choosingCollections = true }, modifier = Modifier.testTag("collections-choose")) {
                            Text(tr("Choose"))
                        }
                    }) else null,
                )
            }
        },
        books = { onBack ->
            if (chosen != null) CollectionShelf(chosen, shown, covers, browse, koboConnected, reading, here, book?.id, onBack, onSend, pickedActions)
        },
        detail = { onBack ->
            if (book != null && chosen != null) {
                // In the collection's place (no room for both): a swipe goes to its next book, or the one before.
                if (onBack == null) detail(book, chosen.name, null)
                else dev.kolib.app.ui.components.BookPages(shown, { it.id }, book, { browse.collectionBookId = it.id }) { b -> detail(b, chosen.name, onBack) }
            }
        },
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
    pickedActions: (@Composable (count: Int, chosen: () -> List<String>, stop: () -> Unit) -> List<dev.kolib.app.ui.components.BarAction>)? = null,
) {
    // Books of the collection that aren't on the Kobo yet, to send in one go (as the Kobo's collections add theirs to the library).
    val notOnKobo = books.filter { it.koboPath == null }
    val phone = phoneLayout()
    // (With a filter on, it's those showing that are sent, so it says how many.)
    val sendLabel = if (notOnKobo.size == books.size && !browse.collectionFiltered) tr("Send all to Kobo") else tr("Send {0} to Kobo", notOnKobo.size)
    // Choosing some of its books (as in the Books tab), and editing them all at once.
    val picking = browse.shelfPicking && pickedActions != null
    val shownIds = books.map { it.id }
    val chosen = { books.filter { browse.shelfPicked.containsKey(it.id) }.map { it.id } }
    val stop = { browse.stopShelfPicking() }
    val startPicking = {
        browse.collectionBookId = null
        browse.clearShelfPicks()
        browse.shelfPicking = true
    }
    val editAll = browse.editMany?.takeIf { books.isNotEmpty() }?.let { edit -> { edit(shownIds) } }
    val editLabel = if (browse.collectionFiltered) tr("Edit {0}", books.size) else tr("Edit all")
    if (picking && phone) dev.kolib.app.ui.components.HideBottomBar()
    // Only those showing: a filter changed while choosing hides some, and it's those showing that an action takes.
    val pickedCount = books.count { browse.shelfPicked.containsKey(it.id) }
    val pickedTitle = if (pickedCount == 0) tr("Tap books to select them") else if (pickedCount == 1) tr("1 book selected") else tr("{0} books selected", pickedCount)
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        if (picking && phone) ComicChoosingHeader(
            pickedTitle,
            onSelectAll = { books.forEach { browse.shelfPicked[it.id] = true } },
            onDeselectAll = { browse.clearShelfPicks() },
            anySelected = pickedCount > 0,
            onCancel = stop,
            onInvert = { browse.invertShelfPicks(shownIds) },
            allSelected = browse.shelfPicked.hasAll(shownIds),
        ) else if (phone) Column(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 4.dp)) {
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
            if (books.isNotEmpty() && (pickedActions != null || editAll != null)) Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (pickedActions != null) ShelfButton(Icons.Outlined.Checklist, tr("Choose"), startPicking, "collection-choose-books", Modifier.weight(1f))
                if (editAll != null) ShelfButton(Icons.Outlined.EditNote, editLabel, editAll, "collection-edit-all", Modifier.weight(1f))
            }
        } else CollectionHeader(
            name = collection.name,
            count = collection.books.size,
            onBack = onBack,
            action = if ((koboConnected && notOnKobo.isNotEmpty()) || (!picking && books.isNotEmpty() && (pickedActions != null || editAll != null))) ({
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!picking && books.isNotEmpty()) {
                        if (pickedActions != null) ShelfButton(Icons.Outlined.Checklist, tr("Choose"), startPicking, "collection-choose-books")
                        if (editAll != null) ShelfButton(Icons.Outlined.EditNote, editLabel, editAll, "collection-edit-all")
                    }
                    if (koboConnected && notOnKobo.isNotEmpty()) FilledTonalButton(onClick = { onSend(notOnKobo.map { it.id }) }) {
                        Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(sendLabel)
                    }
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
        // A tap opens a book, or chooses it while choosing; a hold starts choosing (with a run, as in the Books tab).
        val tapBook = { b: LibraryBook -> if (picking) browse.toggleShelfPick(b.id) else browse.collectionBookId = b.id }
        val holdBook = { b: LibraryBook ->
            if (pickedActions == null) browse.collectionBookId = b.id
            else {
                browse.collectionBookId = null
                browse.holdShelfPick(b.id, shownIds)
            }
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
                        book, covers, picked = if (picking) browse.shelfPicked.containsKey(book.id) else null, highlighted = book.id == selectedId,
                        sort = browse.sort, reading = reading(book), here = here(book),
                        onTap = { tapBook(book) }, onHold = { holdBook(book) }, onToggle = { browse.toggleShelfPick(book.id) },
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
                        picked = if (picking) browse.shelfPicked.containsKey(book.id) else null,
                        highlighted = book.id == selectedId,
                        sort = browse.sort, reading = reading(book), here = here(book),
                        onTap = { tapBook(book) },
                        onHold = { holdBook(book) },
                        padding = cellPadding,
                    )
                }
            }
            }
        }
    }
    if (picking && pickedActions != null) {
        val actions = pickedActions(pickedCount, chosen, stop)
        if (phone) dev.kolib.app.ui.components.PhoneActionBar(actions, Modifier.align(Alignment.BottomCenter), moreTag = "shelf-selection-more")
        else dev.kolib.app.ui.components.AtFoot {
            dev.kolib.app.ui.SelectionBar(
                count = pickedCount,
                onSelectAll = { books.forEach { browse.shelfPicked[it.id] = true } },
                onDeselectAll = { browse.clearShelfPicks() },
                onInvert = { browse.invertShelfPicks(shownIds) },
                allSelected = browse.shelfPicked.hasAll(shownIds),
                onCancel = stop,
                moreTag = "shelf-selection-more",
                actions = actions,
            )
        }
    }
    }
}

/** A quiet button over a collection's books: Choose, or Edit all. */
@Composable
private fun ShelfButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, tag: String, modifier: Modifier = Modifier) {
    androidx.compose.material3.OutlinedButton(onClick = onClick, modifier = modifier.testTag(tag), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
        Icon(icon, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Over the collections while choosing them: how many are chosen, Rename (for one) and Delete, and a way to stop.
 */
@Composable
private fun CollectionsChosenBar(chosen: List<String>, onRename: (String) -> Unit, onDelete: (List<String>) -> Unit, onStop: () -> Unit, onEdit: (() -> Unit)? = null) {
    androidx.compose.material3.Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (chosen.isEmpty()) tr("None chosen") else tr("{0} chosen", chosen.size),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onStop) { Icon(androidx.compose.material.icons.Icons.Outlined.Close, tr("Stop choosing")) }
            }
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                androidx.compose.material3.TextButton(
                    onClick = { chosen.singleOrNull()?.let(onRename) },
                    enabled = chosen.size == 1,
                    modifier = Modifier.testTag("collections-rename"),
                ) {
                    Icon(androidx.compose.material.icons.Icons.Outlined.DriveFileRenameOutline, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Rename"))
                }
                androidx.compose.material3.TextButton(
                    onClick = { onDelete(chosen) },
                    enabled = chosen.isNotEmpty(),
                    modifier = Modifier.testTag("collections-delete"),
                ) {
                    Icon(androidx.compose.material.icons.Icons.Outlined.Delete, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Delete"))
                }
                onEdit?.let { edit ->
                    androidx.compose.material3.TextButton(
                        onClick = edit,
                        enabled = chosen.isNotEmpty(),
                        modifier = Modifier.testTag("collections-edit-books"),
                    ) {
                        Icon(Icons.Outlined.EditNote, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Edit their books"))
                    }
                }
            }
        }
    }
}

/** A collection's books as its shelf shows them: in the order the library is sorted in, through the Collections tab's own filters. */
@Composable
internal fun rememberCollectionShown(
    chosen: LibraryCollection?,
    browse: LibraryBrowseState,
    reading: (LibraryBook) -> KoboBook?,
    here: (LibraryBook) -> ReadHere?,
): List<LibraryBook> = remember(chosen, browse.sort, browse.descending, browse.collectionFilter, browse.collectionTags, browse.collectionTagsMatchAll, reading, here) {
    chosen?.let {
        LibrarySorting.filter(
            it.books, "", browse.collectionFilter, null, browse.sort, browse.descending, browse.collectionTags, browse.collectionTagsMatchAll,
            reading = reading, here = here,
        )
    }.orEmpty()
}
