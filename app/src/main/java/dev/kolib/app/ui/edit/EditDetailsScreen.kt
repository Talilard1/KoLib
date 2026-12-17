@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.kolib.app.ui.edit

import dev.kolib.app.tr
import dev.kolib.app.ui.components.GoldButton
import androidx.compose.ui.graphics.Color
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Person
import dev.kolib.app.ui.components.AlertDialog
import dev.kolib.app.ui.components.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import dev.kolib.app.ui.components.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kolib.app.epub.BookMetadata
import dev.kolib.app.epub.Names
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.library.LibraryCovers
import dev.kolib.app.ui.components.LibraryCover
import dev.kolib.app.ui.components.FilledTonalButton
import dev.kolib.app.ui.components.SettingsCard
import dev.kolib.app.ui.components.rises
import dev.kolib.app.ai.DetailField
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.text.font.FontWeight
import dev.kolib.app.ui.descriptionText

/** Names already used in the library, offered while typing. */
data class EditSuggestions(
    val authors: List<String> = emptyList(),
    val series: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val publishers: List<String> = emptyList(),
    /** Every collection the app knows of: on the Kobo and in the library. */
    val collections: List<String> = emptyList(),
    /** Collections that exist on the Kobo (lower case), so new ones can be pointed out. */
    val onKobo: Set<String> = emptySet(),
) {
    companion object {
        fun from(books: List<LibraryBook>, collections: List<String>, koboCollections: List<String>): EditSuggestions {
            fun sorted(values: Sequence<String>) = values.map { it.trim() }.filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }.sortedWith(String.CASE_INSENSITIVE_ORDER).toList()
            return EditSuggestions(
                authors = sorted(books.asSequence().flatMap { it.meta.authors }),
                series = sorted(books.asSequence().mapNotNull { it.meta.series }),
                tags = sorted(books.asSequence().flatMap { it.meta.tags }),
                publishers = sorted(books.asSequence().mapNotNull { it.meta.publisher }),
                collections = collections,
                onKobo = koboCollections.map { it.lowercase() }.toSet(),
            )
        }
    }
}

@Composable
fun EditDetailsScreen(
    book: LibraryBook,
    covers: LibraryCovers,
    suggestions: EditSuggestions,
    saving: Boolean,
    onSave: (BookMetadata, List<String>) -> Unit,
    onClose: () -> Unit,
) {
    val draft = remember(book.id) { DetailsDraft(book.meta, book.collections) }
    val scroll = rememberScrollState()
    var editingDescription by rememberSaveable { mutableStateOf(false) }
    var describing by remember { mutableStateOf(false) }
    // The details the AI is asked to fill in, and whether it starts at once (it does when asked from a card).
    var filling by remember { mutableStateOf<Pair<Set<DetailField>, Boolean>?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var editAuthor by remember { mutableStateOf<Int?>(null) }

    val tryClose = { if (draft.isDirty) confirmDiscard = true else onClose() }

    if (editingDescription) {
        DescriptionEditor(
            initialHtml = draft.description.orEmpty(),
            bookTitle = draft.title.ifBlank { book.title },
            onDone = { html ->
                if (html != null) draft.description = html
                editingDescription = false
            },
            onCancel = { editingDescription = false },
        )
        return
    }

    BackHandler { tryClose() }
    val problems = draft.problems
    val canSave = draft.isDirty && problems.isEmpty() && !saving

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = tryClose) { Icon(Icons.Filled.Close, tr("Close")) } },
                title = { Text(tr("Edit details")) },
                actions = {
                    if (saving) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(16.dp))
                    }
                    GoldButton(
                        onClick = { onSave(draft.toMetadata(), draft.collectionList()) },
                        enabled = canSave,
                        modifier = Modifier.padding(end = 12.dp),
                    ) { Text(tr("Save")) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        BoxWithConstraints(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .fillMaxSize()
                .imePadding()
        ) {
            // A tablet on its side has the cover beside the cards, in two columns; held upright, or on a phone,
            // the book sits at the top with the cards under it.
            val wide = maxWidth >= 840.dp
            val twoColumns = maxWidth >= 1180.dp
            val roomy = maxWidth >= 600.dp
            val fillAll = { filling = DetailField.entries.toSet() to false }
            val fill = { fields: Set<DetailField> -> filling = fields to true }
            val titleCard: @Composable (Int) -> Unit = { o ->
                TitleAndAuthors(draft, suggestions, o, onFill = { fill(setOf(DetailField.TITLE, DetailField.AUTHORS)) }, onEditAuthor = { editAuthor = it })
            }
            val seriesCard: @Composable (Int) -> Unit = { o -> SeriesCard(draft, suggestions, roomy, o, onFill = { fill(setOf(DetailField.SERIES)) }) }
            val collectionsCard: @Composable (Int) -> Unit = { o -> CollectionsCard(draft, suggestions, onKobo = book.koboPath != null, o) }
            val tagsCard: @Composable (Int) -> Unit = { o -> TagsCard(draft, suggestions, o, onFill = { fill(setOf(DetailField.TAGS)) }) }
            val moreCard: @Composable (Int) -> Unit = { o ->
                MoreDetailsCard(draft, suggestions, roomy, o, onFill = { fill(setOf(DetailField.PUBLISHER, DetailField.PUBLISHED, DetailField.LANGUAGE, DetailField.ISBN)) })
            }
            val descriptionCard: @Composable (Int) -> Unit = { o ->
                DescriptionCard(
                    draft.description, o, onEdit = { editingDescription = true },
                    // The AI reads a book's words: a comic or a scan has none.
                    onAi = if (book.isComic || book.isScan) null else ({ describing = true }),
                )
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    Modifier
                        .widthIn(max = if (twoColumns) 1360.dp else 1040.dp)
                        .fillMaxWidth()
                        .padding(horizontal = if (roomy) 24.dp else 12.dp)
                        .padding(bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (twoColumns) 28.dp else 24.dp),
                ) {
                    if (wide) CoverColumn(book, covers, draft, onFill = fillAll, modifier = Modifier.width(if (twoColumns) 220.dp else 190.dp).padding(top = 16.dp))
                    Column(Modifier.weight(1f)) {
                        if (!wide) BookHeader(book, covers, draft, onFill = fillAll)
                        if (problems.isNotEmpty() && draft.isDirty) {
                            Spacer(Modifier.height(16.dp))
                            ProblemBanner(problems)
                        }
                        if (twoColumns) {
                            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                                Column(Modifier.weight(1f)) {
                                    titleCard(0)
                                    seriesCard(2)
                                    moreCard(4)
                                }
                                Column(Modifier.weight(1f)) {
                                    descriptionCard(1)
                                    collectionsCard(3)
                                    tagsCard(5)
                                }
                            }
                        } else {
                            titleCard(1)
                            seriesCard(2)
                            collectionsCard(3)
                            tagsCard(4)
                            moreCard(5)
                            descriptionCard(6)
                        }
                        book.meta.identifier?.let {
                            Text(
                                tr("Book identifier: {0}", it),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 12.dp, top = 20.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (describing) {
        AiDescriptionWindow(
            book = book, title = draft.title, authors = draft.authors.filter { it.isNotBlank() }.joinToString(", ").ifBlank { null },
            series = draft.series, currentHtml = draft.description,
            onUse = { html ->
                draft.description = html
                describing = false
            },
            onDismiss = { describing = false },
        )
    }

    filling?.let { (fields, now) ->
        AiFillWindow(book, draft, suggestions.tags, start = fields, runNow = now, onDismiss = { filling = null })
    }

    editAuthor?.let { index ->
        val name = draft.authors.getOrNull(index)
        if (name == null) {
            editAuthor = null
        } else {
            AuthorDialog(
                name = name,
                sortName = draft.sortNameFor(name),
                isFirst = index == 0,
                onSave = { newName, sort ->
                    draft.renameAuthor(index, newName, sort)
                    editAuthor = null
                },
                onMakeFirst = {
                    draft.moveAuthorToFront(index)
                    editAuthor = null
                },
                onRemove = {
                    draft.authors.removeAt(index)
                    editAuthor = null
                },
                onDismiss = { editAuthor = null },
            )
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(tr("Discard your changes?")) },
            text = { Text(tr("The book's details won't change.")) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    onClose()
                }) { Text(tr("Discard")) }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(tr("Keep editing")) } },
        )
    }
}

/** A card of [EditDetailsScreen], with its name over it and, where the AI can fill it in, a button for that. */
@Composable
internal fun EditCard(title: String, order: Int, onFill: (() -> Unit)? = null, fillTag: String? = null, content: @Composable ColumnScope.() -> Unit) {
    SettingsCard(
        title, order = order, inner = PaddingValues(16.dp),
        action = onFill?.let { go -> { FillButton(go, fillTag) } },
        content = content,
    )
}

/** The small button on a card's line that has the AI fill in what's on it. */
@Composable
private fun FillButton(onClick: () -> Unit, tag: String?) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier = (if (tag != null) Modifier.testTag(tag) else Modifier).height(34.dp),
    ) {
        Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(tr("Fill in"), style = MaterialTheme.typography.labelLarge)
    }
}

/** The button that has the AI fill in all of a book's details. */
@Composable
private fun FillAllButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalButton(onClick = onClick, modifier = modifier.testTag("fill-all"), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(tr("Fill in with AI"), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Held upright, or on a phone: the book at the top, its cover, title and authors, and Fill in with AI. */
@Composable
private fun BookHeader(book: LibraryBook, covers: LibraryCovers, draft: DetailsDraft, onFill: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp).rises(0), verticalAlignment = Alignment.CenterVertically) {
        LibraryCover(book, covers, large = false, modifier = Modifier.width(72.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                draft.title.ifBlank { book.title }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            val by = draft.authors.filter { it.isNotBlank() }.joinToString(", ")
            if (by.isNotEmpty()) Text(by, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            FillAllButton(onFill)
        }
    }
}

/** On a tablet on its side: the cover beside the cards, with the book's title, authors and Fill in with AI under it. */
@Composable
private fun CoverColumn(book: LibraryBook, covers: LibraryCovers, draft: DetailsDraft, onFill: () -> Unit, modifier: Modifier) {
    Column(modifier.rises(0)) {
        LibraryCover(book, covers, large = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(14.dp))
        Text(
            draft.title.ifBlank { book.title }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
        val by = draft.authors.filter { it.isNotBlank() }.joinToString(", ")
        if (by.isNotEmpty()) Text(by, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(14.dp))
        FillAllButton(onFill, Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        Text(
            tr("To change the cover, tap Change cover on the book's page."),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ProblemBanner(problems: List<String>) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(tr("Fix these problems to save:"), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                problems.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer) }
            }
        }
    }
}

@Composable
internal fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

@Composable
private fun TitleAndAuthors(draft: DetailsDraft, suggestions: EditSuggestions, order: Int, onFill: () -> Unit, onEditAuthor: (Int) -> Unit) {
    EditCard(tr("Title and authors"), order, onFill, "fill-title") {
        OutlinedTextField(
            value = draft.title,
            onValueChange = { draft.title = it },
            label = { Text(tr("Title")) },
            singleLine = true,
            isError = draft.titleProblem != null,
            supportingText = draft.titleProblem?.let { { Text(it) } },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        val manualSort = draft.titleSort
        if (manualSort == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Caption(tr("Sorted as “{0}”", Names.titleSort(draft.title)), Modifier.weight(1f, fill = false))
                TextButton(onClick = { draft.titleSort = Names.titleSort(draft.title) }) { Text(tr("Change")) }
            }
        } else {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = manualSort,
                    onValueChange = { draft.titleSort = it },
                    label = { Text(tr("Sort as")) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { draft.titleSort = null }, modifier = Modifier.padding(start = 8.dp)) { Text(tr("Reset")) }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(tr("Authors"), style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        ChipsField(
            values = draft.authors,
            onAdd = { draft.authors.add(it) },
            onRemove = { draft.authors.removeAt(it) },
            suggestions = suggestions.authors,
            addLabel = tr("Add an author"),
            newItemLabel = { tr("Add “{0}”", it) },
            chipIcon = Icons.Outlined.Person,
            emptyText = tr("No author. The Kobo will show “Unknown author”."),
            commitOnComma = false,
            onChipClick = onEditAuthor,
        )
        if (draft.authors.isNotEmpty()) {
            Caption(tr("Tap an author to edit their name, change how it's sorted, or make them the first author."), Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun SeriesCard(draft: DetailsDraft, suggestions: EditSuggestions, roomy: Boolean, order: Int, onFill: () -> Unit) {
    EditCard(tr("Series"), order, onFill, "fill-series") {
        val name: @Composable (Modifier) -> Unit = { m ->
            SuggestField(
                value = draft.series,
                onValueChange = { draft.series = it },
                label = tr("Series"),
                suggestions = suggestions.series,
                modifier = m,
            )
        }
        val number: @Composable () -> Unit = {
            SeriesNumberField(
                value = draft.seriesIndex,
                onValueChange = { draft.seriesIndex = it },
                enabled = draft.series.isNotBlank(),
                error = draft.seriesIndexProblem,
            )
        }
        if (roomy) {
            Row(verticalAlignment = Alignment.Top) {
                name(Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                number()
            }
        } else {
            name(Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            number()
        }
        if (draft.series.isBlank()) Caption(tr("Not in a series."), Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun CollectionsCard(draft: DetailsDraft, suggestions: EditSuggestions, onKobo: Boolean, order: Int) {
    EditCard(tr("Kobo collections"), order) {
        ChipsField(
            values = draft.collections,
            onAdd = { draft.collections.add(it) },
            onRemove = { draft.collections.removeAt(it) },
            suggestions = suggestions.collections,
            addLabel = tr("Add to a collection"),
            newItemLabel = { tr("New collection “{0}”", it) },
            chipIcon = null,
            emptyText = tr("Not in any collection yet."),
            chipBadge = { i -> if (draft.collections[i].lowercase() !in suggestions.onKobo && suggestions.onKobo.isNotEmpty()) tr("not on the Kobo") else null },
        )
        Caption(
            if (onKobo) tr("Updated on the Kobo when you send the book.")
            else tr("Applied when you send the book. KoLib can't create collections on the Kobo, so create missing ones there first."),
            Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun TagsCard(draft: DetailsDraft, suggestions: EditSuggestions, order: Int, onFill: () -> Unit) {
    EditCard(tr("Tags"), order, onFill, "fill-tags") {
        ChipsField(
            values = draft.tags,
            onAdd = { draft.tags.add(it) },
            onRemove = { draft.tags.removeAt(it) },
            suggestions = suggestions.tags,
            addLabel = tr("Add a tag"),
            newItemLabel = { tr("New tag “{0}”", it) },
            chipIcon = null,
            emptyText = tr("No tags."),
        )
        Caption(tr("Tags are saved inside the book file, where Calibre and other apps can see them. The Kobo doesn't use tags; it uses collections."), Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun MoreDetailsCard(draft: DetailsDraft, suggestions: EditSuggestions, roomy: Boolean, order: Int, onFill: () -> Unit) {
    EditCard(tr("More details"), order, onFill, "fill-more") {
        val publisher: @Composable (Modifier) -> Unit = { m ->
            SuggestField(draft.publisher, { draft.publisher = it }, tr("Publisher"), suggestions.publishers, m)
        }
        val published: @Composable (Modifier) -> Unit = { m ->
            PublishedField(draft.published, { draft.published = it }, draft.publishedProblem, m)
        }
        val language: @Composable (Modifier) -> Unit = { m -> LanguageField(draft.language, { draft.language = it }, m) }
        val isbn: @Composable (Modifier) -> Unit = { m ->
            OutlinedTextField(
                value = draft.isbn,
                onValueChange = { s -> draft.isbn = s.filter { it.isDigit() || it in "Xx- " }.take(20) },
                label = { Text("ISBN") },
                singleLine = true,
                isError = draft.isbnProblem != null,
                supportingText = (draft.isbnProblem ?: draft.isbnWarning)?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
                modifier = m,
            )
        }
        if (roomy) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                publisher(Modifier.weight(1f))
                published(Modifier.width(230.dp))
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                language(Modifier.weight(1f))
                isbn(Modifier.weight(1f))
            }
        } else {
            publisher(Modifier.fillMaxWidth())
            published(Modifier.fillMaxWidth())
            language(Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            isbn(Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(12.dp))
        Text(tr("Your rating"), style = MaterialTheme.typography.titleSmall)
        RatingField(draft.rating) { draft.rating = it }
    }
}

@Composable
private fun DescriptionCard(html: String?, order: Int, onEdit: () -> Unit, onAi: (() -> Unit)?) {
    EditCard(tr("Description"), order) {
        val text = remember(html) { html?.let { descriptionText(it) } }
        if (text == null || text.isBlank()) {
            Caption(tr("No description yet."))
        } else {
            Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 12, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onEdit) {
                Icon(Icons.Outlined.Edit, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (text == null || text.isBlank()) tr("Write a description") else tr("Edit description"))
            }
            if (onAi != null) OutlinedButton(onClick = onAi, modifier = Modifier.testTag("describe-open")) {
                Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(tr("Write with AI"))
            }
        }
    }
}

@Composable
private fun AuthorDialog(
    name: String,
    sortName: String,
    isFirst: Boolean,
    onSave: (String, String) -> Unit,
    onMakeFirst: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    var newName by remember { mutableStateOf(name) }
    var sort by remember { mutableStateOf(sortName) }
    var sortFollowsName by remember { mutableStateOf(sortName == Names.authorSort(name)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Author")) },
        text = {
            Column {
                OutlinedTextField(
                    value = newName,
                    onValueChange = {
                        newName = it
                        if (sortFollowsName) sort = Names.authorSort(it)
                    },
                    label = { Text(tr("Name")) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = sort,
                    onValueChange = {
                        sort = it
                        sortFollowsName = false
                    },
                    label = { Text(tr("Sort as")) },
                    supportingText = { Text(tr("Used when books are sorted by author, like “Doyle, Arthur Conan”.")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!isFirst) TextButton(onClick = onMakeFirst) { Text(tr("Make first author")) }
                    TextButton(onClick = onRemove) { Text(tr("Remove"), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(newName, sort) }, enabled = newName.isNotBlank()) { Text(tr("Done")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}
