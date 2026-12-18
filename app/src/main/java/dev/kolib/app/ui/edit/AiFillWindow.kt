package dev.kolib.app.ui.edit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kolib.app.KoLibApp
import dev.kolib.app.ai.AiException
import dev.kolib.app.ai.AiHub
import dev.kolib.app.ai.DetailField
import dev.kolib.app.ai.DetailsAi
import dev.kolib.app.ai.ReadAhead
import dev.kolib.app.epub.EpubText
import dev.kolib.app.epub.Names
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.tr
import dev.kolib.app.ui.ai.AiSetupDialog
import dev.kolib.app.ui.ai.OnlineSwitch
import dev.kolib.app.ui.components.Button
import dev.kolib.app.ui.components.FloatingWindow
import dev.kolib.app.ui.components.Part
import dev.kolib.app.ui.components.PartOf
import dev.kolib.app.ui.languageName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A detail's name, as it's shown. */
internal fun fieldName(f: DetailField): String = when (f) {
    DetailField.TITLE -> tr("Title")
    DetailField.AUTHORS -> tr("Authors")
    DetailField.SERIES -> tr("Series")
    DetailField.TAGS -> tr("Tags")
    DetailField.PUBLISHER -> tr("Publisher")
    DetailField.PUBLISHED -> tr("Published")
    DetailField.LANGUAGE -> tr("Language")
    DetailField.ISBN -> "ISBN"
}

/** What [draft] has for [f] now, as it's shown; blank where it has nothing. */
internal fun nowShown(draft: DetailsDraft, f: DetailField): String = when (f) {
    DetailField.TITLE -> draft.title
    DetailField.AUTHORS -> draft.authors.joinToString(", ")
    DetailField.SERIES -> if (draft.series.isBlank()) "" else draft.series + (draft.seriesIndex.takeIf { it.isNotBlank() }?.let { " · " + tr("Book {0}", it) } ?: "")
    DetailField.TAGS -> draft.tags.joinToString(", ")
    DetailField.PUBLISHER -> draft.publisher
    DetailField.PUBLISHED -> draft.published
    DetailField.LANGUAGE -> draft.language.takeIf { it.isNotBlank() }?.let { languageName(it) }.orEmpty()
    DetailField.ISBN -> draft.isbn
}

/** [s] as it's shown. */
internal fun suggestionShown(s: DetailsAi.Suggestion): String = when (s.field) {
    DetailField.AUTHORS, DetailField.TAGS -> s.list.joinToString(", ")
    DetailField.SERIES -> if (s.text.isEmpty()) tr("Not in a series") else s.text + (s.number?.let { " · " + tr("Book {0}", Names.formatIndex(it)) } ?: "")
    DetailField.LANGUAGE -> languageName(s.text)
    else -> s.text
}

/** Whether putting [s] in [draft] would change it. Tags are added to the book's own, so only new ones change it. */
internal fun changes(draft: DetailsDraft, s: DetailsAi.Suggestion): Boolean = when (s.field) {
    DetailField.TITLE -> Names.normalizeSpace(draft.title) != s.text
    DetailField.AUTHORS -> draft.authors.map { Names.normalizeSpace(it).lowercase() } != s.list.map { it.lowercase() }
    DetailField.SERIES -> Names.normalizeSpace(draft.series) != s.text ||
        (s.text.isNotEmpty() && s.number != null && DetailsDraft.parseSeriesIndex(draft.seriesIndex) != s.number)
    DetailField.TAGS -> s.list.any { t -> draft.tags.none { it.equals(t, ignoreCase = true) } }
    DetailField.PUBLISHER -> Names.normalizeSpace(draft.publisher) != s.text
    DetailField.PUBLISHED -> draft.published.trim() != s.text
    DetailField.LANGUAGE -> !draft.language.trim().equals(s.text, ignoreCase = true)
    DetailField.ISBN -> dev.kolib.app.epub.Isbn.normalize(draft.isbn) != s.text
}

/**
 * Whether [s] is ticked to be used from the start: where it changes something, but not where it would empty a detail
 * the book has (an unsure "not in a series") or put another ISBN in place of a valid one. Those can still be ticked.
 */
internal fun tickedAtFirst(draft: DetailsDraft, s: DetailsAi.Suggestion): Boolean = changes(draft, s) && when (s.field) {
    DetailField.SERIES -> s.text.isNotEmpty() || draft.series.isBlank()
    DetailField.AUTHORS -> s.list.isNotEmpty() || draft.authors.isEmpty()
    DetailField.ISBN -> !dev.kolib.app.epub.Isbn.isValid(draft.isbn)
    else -> s.text.isNotEmpty() || s.list.isNotEmpty()
}

/** Puts [s] in [draft]: tags are added to those it has; every other detail takes the place of what's there. */
internal fun applyTo(draft: DetailsDraft, s: DetailsAi.Suggestion) {
    when (s.field) {
        DetailField.TITLE -> draft.title = s.text
        DetailField.AUTHORS -> {
            draft.authors.clear()
            draft.authors.addAll(s.list)
        }
        DetailField.SERIES -> {
            draft.series = s.text
            if (s.text.isEmpty()) draft.seriesIndex = "" else s.number?.let { draft.seriesIndex = Names.formatIndex(it) }
        }
        DetailField.TAGS -> s.list.forEach { t -> if (draft.tags.none { it.equals(t, ignoreCase = true) }) draft.tags.add(t) }
        DetailField.PUBLISHER -> draft.publisher = s.text
        DetailField.PUBLISHED -> draft.published = s.text
        DetailField.LANGUAGE -> draft.language = s.text
        DetailField.ISBN -> draft.isbn = s.text
    }
}

/** Where a detail came from, as it's shown under it. */
private fun fromText(s: DetailsAi.Suggestion): String = when (s.from) {
    null -> tr("From the AI")
    DetailsAi.FROM_BOOK -> tr("From the book itself")
    else -> tr("From {0}", s.from)
}

/** What's known of [book] for the AI: the details on the screen ([draft]) and what the book itself says. */
internal fun knownOf(book: LibraryBook, draft: DetailsDraft, opening: String?, libraryTags: List<String>): DetailsAi.Known = DetailsAi.Known(
    title = Names.normalizeSpace(draft.title).ifEmpty { book.title },
    authors = draft.authors.map { Names.normalizeSpace(it) }.filter { it.isNotEmpty() },
    series = draft.series.takeIf { it.isNotBlank() },
    seriesNumber = draft.seriesIndex.takeIf { it.isNotBlank() },
    tags = draft.tags.toList(),
    publisher = draft.publisher.takeIf { it.isNotBlank() },
    published = draft.published.takeIf { it.isNotBlank() },
    language = draft.language.takeIf { it.isNotBlank() },
    isbn = draft.isbn.takeIf { it.isNotBlank() },
    description = draft.description?.let { EpubText.plainText(it).replace(Regex("\\s+"), " ").trim() }?.takeIf { it.isNotBlank() },
    fileName = book.originalName,
    opening = opening,
    libraryTags = libraryTags,
)

/** The start of [book]'s text, for the AI: none for a comic or a scan, or a book that can't be opened. */
internal suspend fun openingOf(app: KoLibApp, book: LibraryBook): String? {
    if (book.isComic || book.isScan) return null
    return withContext(Dispatchers.IO) {
        runCatching { DetailsAi.opening(ReadAhead.chaptersOf(app.library.epubFile(book.id))) }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}

/** What the work is doing, as it's said. */
internal fun fillStepText(step: DetailsAi.Step, model: String): String = when (step) {
    DetailsAi.Step.LookingUp -> tr("Looking the book up online…")
    DetailsAi.Step.Opening -> tr("Getting {0} ready…", model)
    is DetailsAi.Step.Asking -> tr("Filling in the details…")
}

/**
 * Has the AI fill in a book's details, the ones in [start] to begin with: the title, authors, series and its
 * number, tags, publisher, date, language and ISBN, from what the book says of itself and, with Look up online, from
 * book sites and the web. Each detail it finds is shown beside what's there now, to keep or not, and can be asked
 * for again on its own. Use these puts the ones kept in [draft]'s boxes; nothing is saved until Save. [runNow]: start
 * at once (asked from a card), rather than wait for Fill in (asked for everything, to choose first).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiFillWindow(
    book: LibraryBook, draft: DetailsDraft, libraryTags: List<String>, start: Set<DetailField>, runNow: Boolean, onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as KoLibApp
    val hub = app.ai
    val ai by hub.settings.collectAsState()
    val files by hub.filesChanged.collectAsState()
    val ready = remember(ai, files) { hub.ready(ai) }
    val busy by hub.busy.collectAsState()
    val scope = rememberCoroutineScope()
    var setup by remember { mutableStateOf(false) }
    val online = ai.fillOnline
    val fields = remember { mutableStateListOf<DetailField>().apply { addAll(DetailField.entries.filter { it in start }) } }
    val found = remember { mutableStateMapOf<DetailField, DetailsAi.Suggestion>() }
    val kept = remember { mutableStateMapOf<DetailField, Boolean>() }
    // Asked about and not found: the AI wasn't sure.
    val missing = remember { mutableStateListOf<DetailField>() }
    var facts by remember { mutableStateOf<DetailsAi.Facts?>(null) }
    var factsOnline by remember { mutableStateOf(false) }
    var opening by remember { mutableStateOf<String?>(null) }
    var openingRead by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf<String?>(null) }
    var again by remember { mutableStateOf<DetailField?>(null) }
    var fraction by remember { mutableFloatStateOf(0f) }
    var failed by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val one = start.size == 1

    fun run(asked: List<DetailField>, fresh: Boolean) {
        if (asked.isEmpty()) return
        val look = online
        job?.cancel()
        job = scope.launch {
            failed = null
            again = if (asked.size == 1 && found.isNotEmpty()) asked.single() else null
            val model = hub.name()
            working = tr("Reading the book…")
            fraction = 0f
            app.aiStarted()
            try {
                if (!openingRead) {
                    opening = openingOf(app, book)
                    openingRead = true
                }
                val known = knownOf(book, draft, opening, libraryTags)
                // What was looked up is kept for trying again, unless the switch has been turned on since.
                val before = facts?.takeIf { !look || factsOnline }
                val outcome = DetailsAi.fill(hub, known, asked, look, before, temperature = if (fresh) 0.8f else 0.3f) { s ->
                    working = fillStepText(s, model)
                    fraction = (s as? DetailsAi.Step.Asking)?.fraction ?: 0f
                }
                when (outcome) {
                    is DetailsAi.Outcome.Filled -> {
                        if (before == null) {
                            facts = outcome.facts
                            factsOnline = look
                        }
                        for (f in asked) {
                            val s = outcome.found[f]
                            if (s == null) {
                                // Asked again and not found: what was found before stays.
                                if (f !in found && f !in missing) missing += f
                            } else {
                                found[f] = s
                                missing.remove(f)
                                kept[f] = tickedAtFirst(draft, s)
                            }
                        }
                    }
                    DetailsAi.Outcome.TooLong -> failed = tr("This book is too long for the model.")
                    DetailsAi.Outcome.Stopped -> Unit
                    is DetailsAi.Outcome.Failed -> failed = outcome.why ?: tr("The model couldn't answer.")
                }
            } catch (e: AiException) {
                failed = e.message
            } catch (e: java.io.IOException) {
                failed = tr("The book couldn't be opened.")
            } finally {
                working = null
                again = null
                app.aiFinished(tr("Details for “{0}”", draft.title.ifBlank { book.title }), null)
            }
        }
    }

    // Asked from a card, the AI starts as soon as the window opens: that's what the card's button was for.
    LaunchedEffect(ready) { if (ready && runNow && found.isEmpty() && missing.isEmpty() && working == null) run(fields.toList(), fresh = false) }

    FloatingWindow(onDismiss, maxWidth = 600.dp) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 16.dp).testTag("fill-window")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    if (one) tr("Fill in with AI: {0}", fieldName(start.single())) else tr("Fill in with AI"),
                    style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, tr("Close")) }
            }
            Column(Modifier.padding(end = 8.dp)) {
                if (!ready) {
                    Text(
                        tr("With an AI model set up, it can fill in a book's details from what the book says of itself, and look it up online."),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { setup = true }) { Text(tr("Set up AI")) }
                    return@Column
                }
                Text(
                    tr("The AI reads the book's title page and what it says of itself, and gives what it finds. You choose what to keep."),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(tr("What to fill in"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 2.dp)) {
                    for (f in DetailField.entries) {
                        FilterChip(
                            selected = f in fields, enabled = working == null,
                            onClick = { if (f in fields) fields.remove(f) else fields.add(f) },
                            label = { Text(fieldName(f)) }, modifier = Modifier.testTag("fill-field-${f.name.lowercase()}"),
                        )
                    }
                }
                OnlineSwitch(
                    online, enabled = working == null, onChange = { hub.settingsStore.set(hub.settings.value.copy(fillOnline = it)) },
                    tag = "fill-online", onText = tr("The AI also looks the book up on book sites and the web."),
                )
                PartOf(working.takeIf { again == null }) {
                    Column {
                        Text(if (busy == AiHub.State.OPENING) hub.readying() else it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                        if (fraction > 0f && fraction < 1f) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        else LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    }
                }
                PartOf(failed) { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp)) }
                // What it found, each beside what's there now.
                Part(found.isNotEmpty() || missing.isNotEmpty()) {
                    Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (f in DetailField.entries) {
                            val s = found[f]
                            if (s != null) {
                                FoundRow(
                                    s, now = nowShown(draft, f), changes = changes(draft, s), kept = kept[f] == true,
                                    trying = again == f, enabled = working == null,
                                    onKeep = { kept[f] = it }, onAgain = { run(listOf(f), fresh = true) },
                                )
                            } else if (f in missing) {
                                MissingRow(f, trying = again == f, enabled = working == null, onAgain = { run(listOf(f), fresh = true) })
                            }
                        }
                    }
                }
                Part(working == null || again != null) {
                    Column {
                        val chosen = found.values.filter { kept[it.field] == true }
                        if (found.isNotEmpty()) Text(
                            when {
                                found.values.none { changes(draft, it) } -> tr("The AI found what's there already.")
                                chosen.size <= 1 -> tr("Use puts it in its box. Tap Save to keep it.")
                                else -> tr("Use these puts them in the boxes. Tap Save to keep them.")
                            },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                            if (found.isNotEmpty()) {
                                Button(
                                    onClick = {
                                        chosen.forEach { applyTo(draft, it) }
                                        onDismiss()
                                    },
                                    enabled = chosen.isNotEmpty() && working == null, modifier = Modifier.testTag("fill-use"),
                                ) { Text(if (chosen.size <= 1) tr("Use") else tr("Use these {0}", chosen.size)) }
                                TextButton(onClick = { run(fields.toList(), fresh = true) }, enabled = fields.isNotEmpty() && working == null, modifier = Modifier.testTag("fill-again")) {
                                    Text(tr("Try all again"))
                                }
                            } else {
                                Button(onClick = { run(fields.toList(), fresh = false) }, enabled = fields.isNotEmpty() && working == null, modifier = Modifier.testTag("fill-run")) {
                                    Text(if (failed != null) tr("Try again") else tr("Fill in"))
                                }
                            }
                        }
                    }
                }
                Part(working != null) { TextButton(onClick = { job?.cancel() }) { Text(tr("Stop")) } }
            }
        }
    }
    if (setup) AiSetupDialog(onDismiss = { setup = false })
}

/** One detail the AI found: what it is now, what it found and where from, a box to keep it, and Try again. */
@Composable
private fun FoundRow(
    s: DetailsAi.Suggestion, now: String, changes: Boolean, kept: Boolean, trying: Boolean, enabled: Boolean,
    onKeep: (Boolean) -> Unit, onAgain: () -> Unit,
) {
    Surface(
        color = if (kept) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().testTag("fill-found-${s.field.name.lowercase()}"),
    ) {
        Row(
            Modifier.clickable(enabled = enabled && changes) { onKeep(!kept) }.padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = kept, onCheckedChange = onKeep, enabled = enabled && changes, modifier = Modifier.testTag("fill-keep-${s.field.name.lowercase()}"))
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                Text(fieldName(s.field), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(
                    suggestionShown(s), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                val note = when {
                    !changes -> tr("Same as now")
                    now.isBlank() -> tr("Empty now")
                    s.field == DetailField.TAGS -> tr("Added to: {0}", now)
                    else -> null
                }
                if (note != null) {
                    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                } else {
                    Text(
                        tr("Now: {0}", now), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textDecoration = if (kept) TextDecoration.LineThrough else null, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(fromText(s), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AgainButton(trying, enabled, s.field, onAgain)
        }
    }
}

/** A detail asked for that the AI wasn't sure of. */
@Composable
private fun MissingRow(f: DetailField, trying: Boolean, enabled: Boolean, onAgain: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLowest, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(fieldName(f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(tr("The AI wasn't sure, so it left this as it is."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AgainButton(trying, enabled, f, onAgain)
        }
    }
}

@Composable
private fun AgainButton(trying: Boolean, enabled: Boolean, f: DetailField, onAgain: () -> Unit) {
    if (trying) {
        CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp), strokeWidth = 2.dp)
    } else {
        IconButton(onClick = onAgain, enabled = enabled, modifier = Modifier.testTag("fill-again-${f.name.lowercase()}")) {
            Icon(Icons.Outlined.Refresh, tr("Try again"))
        }
    }
    Spacer(Modifier.width(2.dp))
}
