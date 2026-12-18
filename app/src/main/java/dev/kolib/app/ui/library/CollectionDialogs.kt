package dev.kolib.app.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kolib.app.library.CollectionEdits
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.library.LibraryCovers
import dev.kolib.app.tr
import dev.kolib.app.ui.components.AlertDialog
import dev.kolib.app.ui.components.Fmt
import dev.kolib.app.ui.components.FullScreenWindow
import dev.kolib.app.ui.components.LibraryCover

/**
 * The windows for managing collections, over the library: choosing the collection books go into, a new collection
 * and its books, renaming one and deleting some. Each opens from [browse]; nothing opens without [CollectionActions].
 */
@Composable
internal fun CollectionDialogs(browse: LibraryBrowseState, books: List<LibraryBook>, covers: LibraryCovers) {
    val actions = browse.collectionActions ?: return
    browse.collectionFor?.let { ids ->
        ChooseCollectionDialog(
            title = if (ids.size == 1) tr("Add to a collection") else tr("Add {0} to a collection", Fmt.plural(ids.size, "book")),
            names = remember(books) { actions.names() },
            onKobo = remember(books) { actions.onKobo() },
            books = books,
            onChoose = { name ->
                actions.add(ids, name)
                browse.collectionFor = null
                if (browse.selecting) browse.stopSelecting()
                if (browse.shelfPicking) browse.stopShelfPicking()
            },
            onDismiss = { browse.collectionFor = null },
        )
    }
    if (browse.newCollection) NewCollectionWindow(
        books = books,
        covers = covers,
        names = remember(books) { actions.names() },
        onMake = { name, ids ->
            actions.add(ids, name)
            browse.newCollection = false
            // It opens in the Collections tab, once its books are in it.
            browse.collectionBookId = null
            browse.collectionKey = name.trim().lowercase()
        },
        onDismiss = { browse.newCollection = false },
    )
    browse.renamingCollection?.let { old ->
        RenameCollectionDialog(
            old = old,
            names = remember(books) { actions.names() },
            onKobo = remember(books) { actions.onKobo() },
            onKoboBooks = remember(books, old) { CollectionEdits.booksIn(books, listOf(old)).count { it.koboPath != null } },
            onRename = { new ->
                actions.rename(old, new)
                browse.renamingCollection = null
                browse.stopChoosingCollections()
                if (browse.collectionKey == old.trim().lowercase()) browse.collectionKey = new.trim().lowercase()
            },
            onDismiss = { browse.renamingCollection = null },
        )
    }
    browse.deletingCollections?.let { names ->
        DeleteCollectionsDialog(
            names = names,
            books = books,
            onDelete = { deleteBooks ->
                actions.delete(names, deleteBooks)
                browse.deletingCollections = null
                browse.stopChoosingCollections()
                val keys = names.map { it.trim().lowercase() }
                if (browse.collectionKey in keys) {
                    browse.collectionKey = null
                    browse.collectionBookId = null
                }
            },
            onDismiss = { browse.deletingCollections = null },
        )
    }
}

/**
 * Which collection books go into: one there already (the library's and the Kobo's), or a new one, named here.
 * [books] gives how many each already has.
 */
@Composable
internal fun ChooseCollectionDialog(
    title: String,
    names: List<String>,
    onKobo: Set<String>,
    books: List<LibraryBook>,
    onChoose: (String) -> Unit,
    onDismiss: () -> Unit,
    confirmLabel: String = tr("Add"),
) {
    val counts = remember(books) {
        HashMap<String, Int>().also { m -> books.forEach { b -> b.collections.forEach { c -> m.merge(c.trim().lowercase(), 1, Int::plus) } } }
    }
    // With no collections yet, a new one is all there is.
    var chosen by remember { mutableStateOf<String?>(null) }
    var making by remember { mutableStateOf(names.isEmpty()) }
    var newName by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val problem = CollectionEdits.problem(newName)
    val there = if (making) names.firstOrNull { it.trim().equals(newName.trim(), ignoreCase = true) } else null
    val ready = if (making) problem == null else chosen != null
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.CollectionsBookmark, null) },
        title = { Text(title) },
        text = {
            Column {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = making, role = Role.RadioButton, onClick = { making = true; chosen = null })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = making, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(tr("A new collection"), style = MaterialTheme.typography.bodyLarge)
                }
                if (making) {
                    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text(tr("Name")) },
                        singleLine = true,
                        isError = problem == CollectionEdits.Problem.KOBO_OWN,
                        supportingText = when {
                            problem == CollectionEdits.Problem.KOBO_OWN -> ({ Text(tr("The Kobo keeps that name for itself. Try another.")) })
                            there != null -> ({ Text(tr("There's a collection called “{0}” already. The books go into it.", there)) })
                            else -> null
                        },
                        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 4.dp).focusRequester(focus).testTag("collection-new-name"),
                    )
                }
                if (names.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                        items(names, key = { it.lowercase() }) { name ->
                            val key = name.trim().lowercase()
                            val n = counts[key] ?: 0
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .selectable(selected = chosen == name, role = Role.RadioButton, onClick = { chosen = name; making = false })
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = chosen == name, onClick = null)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOfNotNull(
                                            if (n > 0) Fmt.plural(n, "book") else null,
                                            if (key in onKobo) tr("on your Kobo") else null,
                                        ).joinToString(" · ").ifEmpty { tr("No books yet") },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { (if (making) newName.trim() else chosen)?.let(onChoose) }, enabled = ready, modifier = Modifier.testTag("collection-choose")) {
                Text(confirmLabel)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}

/**
 * A new collection: its name, and its books, chosen from the library (a collection is kept with its books, so it needs
 * at least one). A search narrows the books to choose from.
 */
@Composable
internal fun NewCollectionWindow(
    books: List<LibraryBook>,
    covers: LibraryCovers,
    names: List<String>,
    onMake: (name: String, ids: List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    val picked = remember { mutableStateMapOf<String, Boolean>() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val sorted = remember(books) { books.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }) }
    val shown = remember(sorted, search) {
        val words = search.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) sorted
        else sorted.filter { b ->
            val text = listOfNotNull(b.title, b.authorLine, b.meta.series).joinToString(" ").lowercase()
            words.all { it in text }
        }
    }
    val problem = CollectionEdits.problem(name)
    val there = names.firstOrNull { it.trim().equals(name.trim(), ignoreCase = true) }
    val ready = problem == null && picked.isNotEmpty()
    FullScreenWindow(
        title = tr("New collection"),
        onBack = onDismiss,
        maxWidth = 720.dp,
        actions = {
            TextButton(
                onClick = { onMake(name.trim(), sorted.filter { picked.containsKey(it.id) }.map { it.id }) },
                enabled = ready,
                modifier = Modifier.testTag("collection-make"),
            ) { Text(tr("Make")) }
        },
    ) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(tr("Name")) },
                singleLine = true,
                isError = problem == CollectionEdits.Problem.KOBO_OWN,
                supportingText = when {
                    problem == CollectionEdits.Problem.KOBO_OWN -> ({ Text(tr("The Kobo keeps that name for itself. Try another.")) })
                    there != null -> ({ Text(tr("There's a collection called “{0}” already. The books go into it.", there)) })
                    else -> null
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("collection-name"),
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Choose its books"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(
                    if (picked.isEmpty()) tr("Choose at least one") else tr("{0} chosen", picked.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text(tr("Search by title, author or series")) },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (shown.isEmpty()) {
            Text(
                if (books.isEmpty()) tr("Your library has no books yet.") else tr("No books match."),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )
            return@FullScreenWindow
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)) {
            items(shown, key = { it.id }) { b ->
                val on = picked.containsKey(b.id)
                BookChoice(b, covers, on) { if (on) picked.remove(b.id) else picked[b.id] = true }
            }
        }
    }
}

/** A book to choose, with its cover, title and author, and a box that shows it's chosen. */
@Composable
private fun BookChoice(book: LibraryBook, covers: LibraryCovers, chosen: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = chosen, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = chosen, onCheckedChange = null)
        Spacer(Modifier.width(12.dp))
        LibraryCover(book, covers, large = false, modifier = Modifier.width(36.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(book.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            book.authorLine?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * A collection's new name. A name another collection has makes the two one. On the Kobo, its books go into the new
 * name once the Kobo has a collection called that (KoLib can't make collections there).
 */
@Composable
internal fun RenameCollectionDialog(
    old: String,
    names: List<String>,
    onKobo: Set<String>,
    onKoboBooks: Int,
    onRename: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(old) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val typed = name.trim()
    val problem = CollectionEdits.problem(typed)
    val other = names.firstOrNull { it.trim().equals(typed, ignoreCase = true) && !it.trim().equals(old.trim(), ignoreCase = true) }
    val koboNote = onKoboBooks > 0 && problem == null && typed.lowercase() !in onKobo && !typed.equals(old.trim(), ignoreCase = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Rename “{0}”", old)) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(tr("Name")) },
                    singleLine = true,
                    isError = problem == CollectionEdits.Problem.KOBO_OWN,
                    supportingText = when {
                        problem == CollectionEdits.Problem.KOBO_OWN -> ({ Text(tr("The Kobo keeps that name for itself. Try another.")) })
                        other != null -> ({ Text(tr("There's a collection called “{0}” already. The two become one.", other)) })
                        else -> null
                    },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("collection-rename-name"),
                )
                if (koboNote) Text(
                    tr("On your Kobo, its books go into “{0}” once the Kobo has a collection with that name.", typed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onRename(typed) }, enabled = problem == null && typed != old.trim(), modifier = Modifier.testTag("collection-rename")) {
                Text(tr("Rename"))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}

/**
 * Deleting collections: their books stay in the library unless the books are to go too, which is asked here. It says
 * how many books that is, and how many of them are in other collections too.
 */
@Composable
internal fun DeleteCollectionsDialog(
    names: List<String>,
    books: List<LibraryBook>,
    onDelete: (deleteBooks: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val keys = remember(names) { names.map { it.trim().lowercase() }.toSet() }
    val inThem = remember(books, names) { CollectionEdits.booksIn(books, names) }
    val alsoElsewhere = remember(inThem, keys) { inThem.count { b -> b.collections.any { it.trim().lowercase() !in keys } } }
    val one = names.size == 1
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (one) tr("Delete the collection “{0}”?", names[0]) else tr("Delete {0} collections?", names.size)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (one) tr("Its {0} stay in your library, just not in this collection.", Fmt.plural(inThem.size, "book"))
                    else tr("Their {0} stay in your library, just not in these collections.", Fmt.plural(inThem.size, "book"))
                )
                if (alsoElsewhere > 0) Text(
                    if (alsoElsewhere == 1) tr("1 of them is in another collection too.") else tr("{0} of them are in other collections too.", alsoElsewhere),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(tr("Do you want to delete the books from your library too?"), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { onDelete(true) }, modifier = Modifier.testTag("collection-delete-books")) {
                    Text(tr("Delete the books too"), color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = { onDelete(false) }, modifier = Modifier.testTag("collection-delete-only")) {
                    Text(tr("Keep the books"))
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}

/**
 * The line for a book's collections on its page: a chip for each (a tap opens it), and one to add the book to another.
 */
@Composable
internal fun BookCollectionChips(collections: List<String>, onCollection: (String) -> Unit, onAdd: (() -> Unit)?) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        collections.forEach { name ->
            androidx.compose.material3.AssistChip(
                onClick = { onCollection(name) },
                label = { Text(name) },
                leadingIcon = { Icon(Icons.Outlined.CollectionsBookmark, null, Modifier.size(18.dp)) },
            )
        }
        if (onAdd != null) androidx.compose.material3.AssistChip(
            onClick = onAdd,
            label = { Text(tr("Add to a collection")) },
            leadingIcon = { Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)) },
            modifier = Modifier.testTag("book-add-to-collection"),
        )
    }
}
