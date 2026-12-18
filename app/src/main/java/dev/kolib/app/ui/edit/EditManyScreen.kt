@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.kolib.app.ui.edit

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.kolib.app.KoLibApp
import dev.kolib.app.ai.AiException
import dev.kolib.app.ai.AiHub
import dev.kolib.app.ai.DetailField
import dev.kolib.app.ai.DetailsAi
import dev.kolib.app.epub.Names
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.library.LibraryCovers
import dev.kolib.app.library.SeriesNumbers
import dev.kolib.app.library.TitleFormat
import dev.kolib.app.tr
import dev.kolib.app.ui.ai.AiSetupDialog
import dev.kolib.app.ui.ai.OnlineSwitch
import dev.kolib.app.ui.components.AlertDialog
import dev.kolib.app.ui.components.FilledTonalButton
import dev.kolib.app.ui.components.GoldButton
import dev.kolib.app.ui.components.LibraryCover
import dev.kolib.app.ui.components.OutlinedButton
import dev.kolib.app.ui.components.PartOf
import dev.kolib.app.ui.components.TabPages
import dev.kolib.app.ui.edit.MassEdit.Numbering
import dev.kolib.app.ui.edit.MassEdit.Way
import dev.kolib.app.ui.languageName
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the preview's made from: when any of it changes, every book is worked out again. */
private data class Inputs(
    val plan: MassEdit.Plan,
    val left: Set<String>,
    val asked: Map<String, Double>,
    val typed: Map<String, Double?>,
    val found: Map<String, Map<DetailField, DetailsAi.Suggestion>>,
)

// How the names chosen, the numbers typed and the books left out are kept while Android has KoLib closed.
private val namesSaver = listSaver<SnapshotStateList<String>, String>({ it.toList() }, { it.toMutableStateList() })
private val leftSaver = listSaver<SnapshotStateMap<String, Boolean>, String>({ it.keys.toList() }, { ids -> mutableStateMapOf(*ids.map { it to true }.toTypedArray()) })
private val numbersSaver = listSaver<SnapshotStateMap<String, Double?>, String>(
    { m -> m.map { (id, n) -> id + "\u0000" + (n?.toString() ?: "") } },
    { saved -> mutableStateMapOf(*saved.map { it.substringBefore('\u0000') to it.substringAfter('\u0000').toDoubleOrNull() }.toTypedArray()) },
)

/** Every book as it will be: those left out as they are now. */
private fun work(books: List<LibraryBook>, i: Inputs): List<MassEdit.Result> {
    val kept = books.filter { it.id !in i.left }
    val numbers = MassEdit.numbers(kept, i.plan, i.asked, i.typed, i.found)
    return books.map { b ->
        if (b.id in i.left) MassEdit.Result(b, b.meta, b.collections)
        else MassEdit.apply(b, i.plan, numbers[b.id], i.found[b.id])
    }
}

/** The details the AI is asked for, for a book that will be [r]: only what it has nothing for. */
private fun missing(r: MassEdit.Result): List<DetailField> = buildList {
    val m = r.meta
    if (m.authors.isEmpty()) add(DetailField.AUTHORS)
    if (m.series.isNullOrBlank()) add(DetailField.SERIES)
    if (m.tags.isEmpty()) add(DetailField.TAGS)
    if (m.publisher.isNullOrBlank()) add(DetailField.PUBLISHER)
    if (m.published.isNullOrBlank()) add(DetailField.PUBLISHED)
    if (m.language.isNullOrBlank()) add(DetailField.LANGUAGE)
    if (m.isbn.isNullOrBlank()) add(DetailField.ISBN)
}

/**
 * Edits the details of many [books] at once (in the order they're shown, which In this order numbers them by): how
 * their titles look, with their number in their series where wanted, and old numbers taken out of them; their series
 * and the numbers in it, worked out from their titles, their order or their dates, or asked of the AI; their authors,
 * tags and Kobo collections, set, added to or taken from; publisher and language; and, by the AI, whatever each is
 * missing. Beside the changes, or under Preview on a phone, each book shows as it will be, to leave out or give a number
 * of its own. Nothing's saved until Save ([onSave]: false if it couldn't start, and the screen stays).
 */
@Composable
fun EditManyScreen(
    books: List<LibraryBook>,
    covers: LibraryCovers,
    suggestions: EditSuggestions,
    onSave: (List<MassEdit.Result>) -> Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as KoLibApp
    val hub = app.ai
    val ai by hub.settings.collectAsState()
    val files by hub.filesChanged.collectAsState()
    val ready = remember(ai, files) { hub.ready(ai) }
    val busy by hub.busy.collectAsState()
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("mass_edit", Context.MODE_PRIVATE) }
    val lastFormat = remember { prefs.getString("title_format", null) }

    var authorsWay by rememberSaveable { mutableStateOf(Way.LEAVE) }
    // Kept like the choices beside them, so the names chosen and the books left out are still there if Android
    // closes KoLib in the background.
    val authorNames = rememberSaveable(saver = namesSaver) { mutableStateListOf<String>() }
    var seriesWay by rememberSaveable { mutableStateOf(Way.LEAVE) }
    var seriesName by rememberSaveable { mutableStateOf(MassEdit.commonSeries(books).orEmpty()) }
    var numbering by rememberSaveable { mutableStateOf(Numbering.LEAVE) }
    var firstNumber by rememberSaveable { mutableStateOf("1") }
    var typedFormat by rememberSaveable { mutableStateOf("") }
    // A format typed in words KoLib can't read, as the AI read it: what was typed, and the format.
    var aiFormat by remember { mutableStateOf<Pair<String, TitleFormat>?>(null) }
    var stripNumbers by rememberSaveable { mutableStateOf(false) }
    var tagsWay by rememberSaveable { mutableStateOf(Way.LEAVE) }
    val tagNames = rememberSaveable(saver = namesSaver) { mutableStateListOf<String>() }
    var collectionsWay by rememberSaveable { mutableStateOf(Way.LEAVE) }
    val collectionNames = rememberSaveable(saver = namesSaver) { mutableStateListOf<String>() }
    var publisherWay by rememberSaveable { mutableStateOf(Way.LEAVE) }
    var publisherName by rememberSaveable { mutableStateOf("") }
    var languageWay by rememberSaveable { mutableStateOf(Way.LEAVE) }
    var languageCode by rememberSaveable { mutableStateOf("") }
    val asked = remember { mutableStateMapOf<String, Double>() }
    val typedNumbers = rememberSaveable(saver = numbersSaver) { mutableStateMapOf<String, Double?>() }
    val found = remember { mutableStateMapOf<String, Map<DetailField, DetailsAi.Suggestion>>() }
    val left = rememberSaveable(saver = leftSaver) { mutableStateMapOf<String, Boolean>() }

    // The AI's work: what it's doing, how far it's got, and what came of it.
    var working by remember { mutableStateOf<String?>(null) }
    var workingOn by remember { mutableStateOf<String?>(null) }
    var fraction by remember { mutableFloatStateOf(0f) }
    var numbersNote by remember { mutableStateOf<String?>(null) }
    var fillNote by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var setup by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var numberFor by remember { mutableStateOf<MassEdit.Result?>(null) }

    val titleWord = tr("Title")
    val seriesWord = tr("Series")
    val readFormat = remember(typedFormat, titleWord, seriesWord) { TitleFormat.read(typedFormat, listOf(titleWord), listOf(seriesWord)) }
    val format = readFormat ?: aiFormat?.takeIf { it.first == typedFormat }?.second

    val plan = MassEdit.Plan(
        authors = authorsWay, authorNames = authorNames.toList(),
        series = seriesWay, seriesName = seriesName,
        numbering = numbering, firstNumber = firstNumber.toIntOrNull()?.coerceIn(0, 99_999) ?: 1,
        format = format, stripNumbers = stripNumbers,
        tags = tagsWay, tagNames = tagNames.toList(),
        collections = collectionsWay, collectionNames = collectionNames.toList(),
        publisher = publisherWay, publisherName = publisherName,
        language = languageWay, languageCode = languageCode,
    )
    val inputs = Inputs(plan, left.keys.toSet(), asked.toMap(), typedNumbers.toMap(), found.toMap())
    // Worked out away from the screen's thread, so typing stays smooth however many books there are.
    var results by remember { mutableStateOf(work(books, inputs)) }
    LaunchedEffect(inputs, books) { results = withContext(Dispatchers.Default) { work(books, inputs) } }
    val toSave = results.filter { it.changed && it.book.id !in left }
    val touched = inputs != Inputs(MassEdit.Plan(seriesName = seriesName), emptySet(), emptyMap(), emptyMap(), emptyMap())
    val tryClose = { if (touched) confirmDiscard = true else onClose() }

    fun numberThem() {
        val look = ai.fillOnline
        job?.cancel()
        job = scope.launch {
            numbersNote = null
            val kept = books.filter { it.id !in left }
            val groups = MassEdit.bySeries(kept, plan, found.toMap())
            if (groups.isEmpty()) {
                numbersNote = tr("None of these books is in a series yet. Put them in one first.")
                return@launch
            }
            val model = hub.name()
            var got = 0
            var tried = 0
            app.aiStarted()
            try {
                for ((series, list) in groups) {
                    workingOn = "numbers"
                    working = tr("Working out the numbers in {0}…", series)
                    fraction = 0f
                    val author = list.mapNotNull { it.meta.authors.firstOrNull() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                    val asking = list.map { SeriesNumbers.strip(it.meta.title, it.meta.series ?: series) to it.meta.published }
                    val out = DetailsAi.numbers(hub, series, author, asking, look) { s ->
                        working = if (s is DetailsAi.Step.Asking) tr("Working out the numbers in {0}…", series) else fillStepText(s, model)
                        fraction = (s as? DetailsAi.Step.Asking)?.fraction ?: 0f
                    }
                    tried += list.size
                    out?.forEach { (i, n) ->
                        list.getOrNull(i)?.let {
                            asked[it.id] = n
                            got++
                        }
                    }
                }
                numbersNote = if (got == 0) tr("The AI couldn't work out their numbers.") else tr("The AI numbered {0} of {1} books.", got, tried)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                numbersNote = (e as? AiException)?.message ?: tr("The model couldn't answer.")
            } finally {
                working = null
                workingOn = null
                app.aiFinished(tr("Series numbers"), null)
            }
        }
    }

    fun fillThem() {
        val look = ai.fillOnline
        job?.cancel()
        job = scope.launch {
            fillNote = null
            val now = results.filter { it.book.id !in left }
            val model = hub.name()
            var filled = 0
            var asking = 0
            var problem: String? = null
            app.aiStarted()
            try {
                for ((i, r) in now.withIndex()) {
                    val fields = missing(r)
                    if (fields.isEmpty()) continue
                    asking++
                    workingOn = "fill"
                    working = tr("Book {0} of {1}: {2}", i + 1, now.size, r.meta.title)
                    val book = r.book.copy(meta = r.meta, collections = r.collections)
                    val known = knownOf(book, DetailsDraft(r.meta, r.collections), openingOf(app, book), suggestions.tags)
                    when (val out = DetailsAi.fill(hub, known, fields, look, null, 0.3f) { s ->
                        if (s !is DetailsAi.Step.Asking) working = tr("Book {0} of {1}: {2}", i + 1, now.size, fillStepText(s, model))
                        fraction = (i + ((s as? DetailsAi.Step.Asking)?.fraction ?: 0f)) / now.size
                    }) {
                        is DetailsAi.Outcome.Filled -> {
                            val got = out.found.filterKeys { it in fields }
                            if (got.isNotEmpty()) {
                                found[r.book.id] = (found[r.book.id].orEmpty()) + got
                                filled++
                            }
                        }
                        DetailsAi.Outcome.Stopped -> break
                        DetailsAi.Outcome.TooLong -> Unit
                        is DetailsAi.Outcome.Failed -> problem = out.why ?: tr("The model couldn't answer.")
                    }
                }
                fillNote = when {
                    asking == 0 -> tr("None of these books is missing anything the AI fills in.")
                    filled == 0 -> problem ?: tr("The AI didn't find anything to add.")
                    else -> tr("The AI filled in details for {0} of {1} books.", filled, asking)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fillNote = (e as? AiException)?.message ?: tr("The model couldn't answer.")
            } finally {
                working = null
                workingOn = null
                app.aiFinished(tr("Details for {0} books", now.size), null)
            }
        }
    }

    fun readFormatWithAi() {
        val typed = typedFormat
        job?.cancel()
        job = scope.launch {
            workingOn = "format"
            working = tr("Reading the format…")
            app.aiStarted()
            try {
                val read = DetailsAi.format(hub, typed)
                if (read != null) aiFormat = typed to read
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // KoLib's own reading of it stays: "KoLib can't read that".
            } finally {
                working = null
                workingOn = null
                app.aiFinished(tr("Title format"), null)
            }
        }
    }

    BackHandler { tryClose() }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = tryClose) { Icon(Icons.Filled.Close, tr("Close")) } },
                title = { Text(tr("Edit {0} books", books.size), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = {
                    GoldButton(
                        onClick = {
                            // As the format is now (the preview is worked out a moment behind), in words KoLib
                            // reads without the AI.
                            if (format != null) prefs.edit().putString("title_format", format.example(titleWord, seriesWord)).apply()
                            onSave(work(books, inputs).filter { it.changed && it.book.id !in left })
                        },
                        enabled = toSave.isNotEmpty() && working == null,
                        modifier = Modifier.padding(end = 12.dp).testTag("many-save"),
                    ) { Text(if (toSave.isEmpty()) tr("Save") else tr("Save {0}", toSave.size)) }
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
            val wide = maxWidth >= 840.dp
            val changesWidth = if (maxWidth >= 1180.dp) 520.dp else 420.dp
            val roomy = maxWidth >= 600.dp
            // Kept here, so each side keeps its place while the other is showing on a phone.
            val changesScroll = rememberScrollState()
            val previewList = rememberLazyListState()
            val changes: @Composable (Modifier) -> Unit = { m ->
                Column(m.verticalScroll(changesScroll).padding(bottom = 24.dp)) {
                    Caption(
                        tr("Choose what to change in all of them. Each book shows as it will be; nothing changes until you save."),
                        Modifier.padding(start = 4.dp, top = 4.dp),
                    )
                    TitlesCard(
                        typed = typedFormat, onTyped = { typedFormat = it }, format = format, readByAi = readFormat == null && format != null,
                        lastFormat = lastFormat, titleWord = titleWord, seriesWord = seriesWord,
                        strip = stripNumbers, onStrip = { stripNumbers = it },
                        canAsk = ready && working == null, reading = workingOn == "format", onAsk = ::readFormatWithAi,
                    )
                    EditCard(tr("Series"), 1) {
                        WayChips(
                            seriesWay, listOf(Way.LEAVE to tr("Leave as it is"), Way.SET to tr("Put in a series"), Way.CLEAR to tr("Take out of a series")),
                            "many-series",
                        ) { seriesWay = it }
                        if (seriesWay == Way.SET) {
                            SuggestField(seriesName, { seriesName = it }, tr("Series"), suggestions.series, Modifier.fillMaxWidth().padding(top = 8.dp))
                        }
                        if (seriesWay != Way.CLEAR) {
                            Text(tr("Numbers"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 14.dp, bottom = 2.dp))
                            WayChips(
                                numbering,
                                listOf(
                                    Numbering.LEAVE to tr("Leave them"), Numbering.FROM_TITLES to tr("From the titles"),
                                    Numbering.IN_ORDER to tr("In this order"), Numbering.BY_DATE to tr("By date published"),
                                    Numbering.AI to tr("Ask the AI"),
                                ),
                                "many-numbers",
                            ) { numbering = it }
                            if (numbering == Numbering.IN_ORDER || numbering == Numbering.BY_DATE) {
                                OutlinedTextField(
                                    value = firstNumber,
                                    onValueChange = { s -> firstNumber = s.filter { it.isDigit() }.take(5) },
                                    label = { Text(tr("Start at")) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                                    modifier = Modifier.width(140.dp).padding(top = 8.dp).testTag("many-start"),
                                )
                            }
                            if (numbering == Numbering.AI) {
                                if (!ready) {
                                    Caption(tr("With an AI model set up, it can work out which book is which in a series."), Modifier.padding(top = 8.dp))
                                    OutlinedButton(onClick = { setup = true }, modifier = Modifier.padding(top = 8.dp)) { Text(tr("Set up AI")) }
                                } else {
                                    OnlineSwitch(
                                        ai.fillOnline, enabled = working == null, onChange = { hub.settingsStore.set(hub.settings.value.copy(fillOnline = it)) },
                                        tag = "many-numbers-online", onText = tr("The AI also looks the series up on book sites and the web."),
                                    )
                                    AiWork(
                                        label = if (asked.isEmpty()) tr("Ask the AI") else tr("Ask again"), tag = "many-numbers-ask",
                                        working = working.takeIf { workingOn == "numbers" }, opening = busy == AiHub.State.OPENING, readying = hub.readying(),
                                        fraction = fraction, note = numbersNote, enabled = working == null,
                                        onGo = ::numberThem, onStop = { job?.cancel() },
                                    )
                                }
                            }
                            Caption(tr("To give a book a number of your own, tap its number in the preview."), Modifier.padding(top = 8.dp))
                        }
                    }
                    EditCard(tr("Authors"), 2) {
                        WayChips(
                            authorsWay, listOf(Way.LEAVE to tr("Leave as they are"), Way.SET to tr("Replace"), Way.ADD to tr("Add"), Way.REMOVE to tr("Take out")),
                            "many-authors",
                        ) { authorsWay = it }
                        if (authorsWay != Way.LEAVE) {
                            ChipsField(
                                values = authorNames, onAdd = { authorNames.add(it) }, onRemove = { authorNames.removeAt(it) },
                                suggestions = suggestions.authors, addLabel = tr("Add an author"), newItemLabel = { tr("Add “{0}”", it) },
                                chipIcon = Icons.Outlined.Person, commitOnComma = false, modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                    EditCard(tr("Tags"), 3) {
                        WayChips(
                            tagsWay,
                            listOf(Way.LEAVE to tr("Leave as they are"), Way.ADD to tr("Add"), Way.REMOVE to tr("Take out"), Way.SET to tr("Replace"), Way.CLEAR to tr("Remove all")),
                            "many-tags",
                        ) { tagsWay = it }
                        if (tagsWay != Way.LEAVE && tagsWay != Way.CLEAR) {
                            ChipsField(
                                values = tagNames, onAdd = { tagNames.add(it) }, onRemove = { tagNames.removeAt(it) },
                                suggestions = suggestions.tags, addLabel = tr("Add a tag"), newItemLabel = { tr("New tag “{0}”", it) },
                                chipIcon = null, modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                    EditCard(tr("Kobo collections"), 4) {
                        WayChips(
                            collectionsWay,
                            listOf(Way.LEAVE to tr("Leave as they are"), Way.ADD to tr("Add to"), Way.REMOVE to tr("Take out of"), Way.SET to tr("Replace"), Way.CLEAR to tr("Take out of all")),
                            "many-collections",
                        ) { collectionsWay = it }
                        if (collectionsWay != Way.LEAVE && collectionsWay != Way.CLEAR) {
                            ChipsField(
                                values = collectionNames, onAdd = { collectionNames.add(it) }, onRemove = { collectionNames.removeAt(it) },
                                suggestions = suggestions.collections, addLabel = tr("Add to a collection"), newItemLabel = { tr("New collection “{0}”", it) },
                                chipIcon = null, modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                    EditCard(tr("Publisher and language"), 5) {
                        Text(tr("Publisher"), style = MaterialTheme.typography.titleSmall)
                        WayChips(publisherWay, listOf(Way.LEAVE to tr("Leave as it is"), Way.SET to tr("Set"), Way.CLEAR to tr("Clear")), "many-publisher") { publisherWay = it }
                        if (publisherWay == Way.SET) {
                            SuggestField(publisherName, { publisherName = it }, tr("Publisher"), suggestions.publishers, Modifier.fillMaxWidth().padding(top = 4.dp))
                        }
                        Text(tr("Language"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                        WayChips(languageWay, listOf(Way.LEAVE to tr("Leave as it is"), Way.SET to tr("Set")), "many-language") { languageWay = it }
                        if (languageWay == Way.SET) LanguageField(languageCode, { languageCode = it }, Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                    EditCard(tr("Fill in what's missing"), 6) {
                        Caption(tr("The AI fills in what each book is missing: authors, series and number, tags, publisher, date, language and ISBN. What a book has already stays as it is."))
                        if (!ready) {
                            OutlinedButton(onClick = { setup = true }, modifier = Modifier.padding(top = 8.dp)) { Text(tr("Set up AI")) }
                        } else {
                            OnlineSwitch(
                                ai.fillOnline, enabled = working == null, onChange = { hub.settingsStore.set(hub.settings.value.copy(fillOnline = it)) },
                                tag = "many-fill-online", onText = tr("The AI also looks each book up on book sites and the web."),
                            )
                            AiWork(
                                label = if (found.isEmpty()) tr("Fill in with AI") else tr("Fill in again"), tag = "many-fill",
                                working = working.takeIf { workingOn == "fill" }, opening = busy == AiHub.State.OPENING, readying = hub.readying(),
                                fraction = fraction, note = fillNote, enabled = working == null,
                                onGo = ::fillThem, onStop = { job?.cancel() },
                            )
                        }
                    }
                }
            }
            val preview: @Composable (Modifier) -> Unit = { m ->
                Preview(
                    results, covers, left = left.keys, count = toSave.size, roomy = roomy, modifier = m, state = previewList,
                    onToggle = { id -> if (left.remove(id) == null) left[id] = true },
                    onKeepAll = { left.clear() },
                    onNumber = { numberFor = it },
                )
            }
            if (wide) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    changes(Modifier.width(changesWidth).fillMaxHeight())
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.weight(1f).fillMaxHeight().padding(top = 16.dp, bottom = 16.dp),
                    ) { preview(Modifier.fillMaxSize()) }
                }
            } else {
                val pager = rememberPagerState { 2 }
                // A box still being typed in would pull the pages back to it, and the keyboard would hide the preview:
                // moving between Changes and Preview puts the keyboard away first.
                val focus = LocalFocusManager.current
                LaunchedEffect(pager) { snapshotFlow { pager.isScrollInProgress }.collect { moving -> if (moving) focus.clearFocus() } }
                val toPage = { page: Int -> focus.clearFocus(); scope.launch { pager.animateScrollToPage(page) }; Unit }
                Column(Modifier.fillMaxSize()) {
                    PrimaryTabRow(selectedTabIndex = pager.currentPage, containerColor = Color.Transparent) {
                        Tab(pager.currentPage == 0, onClick = { toPage(0) }, text = { Text(tr("Changes")) }, modifier = Modifier.testTag("many-tab-changes"))
                        Tab(
                            pager.currentPage == 1, onClick = { toPage(1) },
                            text = { Text(if (toSave.isEmpty()) tr("Preview") else tr("Preview ({0})", toSave.size)) },
                            modifier = Modifier.testTag("many-tab-preview"),
                        )
                    }
                    TabPages(pager, Modifier.weight(1f)) { page ->
                        if (page == 0) changes(Modifier.fillMaxSize().padding(horizontal = 12.dp))
                        else preview(Modifier.fillMaxSize())
                    }
                }
            }
        }
    }

    numberFor?.let { r ->
        NumberDialog(
            r, typed = r.book.id in typedNumbers,
            onUse = { n ->
                typedNumbers[r.book.id] = n
                numberFor = null
            },
            onReset = {
                typedNumbers.remove(r.book.id)
                numberFor = null
            },
            onDismiss = { numberFor = null },
        )
    }
    if (setup) AiSetupDialog(onDismiss = { setup = false })
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(tr("Discard your changes?")) },
            text = { Text(tr("None of the books will change.")) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    job?.cancel()
                    onClose()
                }) { Text(tr("Discard")) }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(tr("Keep editing")) } },
        )
    }
}

/** How the titles are to look: typed by example, or picked from a few. */
@Composable
private fun TitlesCard(
    typed: String, onTyped: (String) -> Unit, format: TitleFormat?, readByAi: Boolean, lastFormat: String?,
    titleWord: String, seriesWord: String, strip: Boolean, onStrip: (Boolean) -> Unit,
    canAsk: Boolean, reading: Boolean, onAsk: () -> Unit,
) {
    val examples = remember(titleWord, seriesWord, lastFormat) {
        // "Book {0}" as each language has it, round the number: "Book 1", "Tome 1", "第1巻".
        val book = tr("Book {0}", "\u0001").split("\u0001")
        val before = book.getOrElse(0) { "" }
        val after = book.getOrElse(1) { "" }
        val made = listOfNotNull(
            TitleFormat.of(TitleFormat.Part.Number(2), TitleFormat.Part.Text(" "), TitleFormat.Part.Title),
            TitleFormat.of(TitleFormat.Part.Number(3), TitleFormat.Part.Text(" "), TitleFormat.Part.Title),
            TitleFormat.of(TitleFormat.Part.Title, TitleFormat.Part.Text(" $before"), TitleFormat.Part.Number(1), TitleFormat.Part.Text(after)),
            TitleFormat.of(TitleFormat.Part.Title, TitleFormat.Part.Text(" $before"), TitleFormat.Part.Number(2), TitleFormat.Part.Text(after)),
            TitleFormat.of(TitleFormat.Part.Series, TitleFormat.Part.Text(" "), TitleFormat.Part.Number(2), TitleFormat.Part.Text(" - "), TitleFormat.Part.Title),
        ).map { it.example(titleWord, seriesWord) }
        (made + listOfNotNull(lastFormat)).distinct()
    }
    EditCard(tr("Titles"), 0) {
        OutlinedTextField(
            value = typed,
            onValueChange = onTyped,
            label = { Text(tr("How titles look")) },
            placeholder = { Text(examples.first()) },
            singleLine = true,
            isError = typed.isNotBlank() && format == null && !reading,
            supportingText = {
                Text(
                    when {
                        typed.isBlank() -> tr("Leave it empty to keep the titles as they are.")
                        reading -> tr("The AI is reading it…")
                        format == null -> tr("KoLib can't read that. Type an example, with the word {0} where the book's title goes.", titleWord)
                        readByAi -> tr("As the AI read it: {0}", format.example(titleWord, seriesWord))
                        else -> tr("{0} is each book's own title, {1} its series, and the number its number in the series.", titleWord, seriesWord)
                    }
                )
            },
            modifier = Modifier.fillMaxWidth().testTag("many-format"),
        )
        if (typed.isNotBlank() && format == null && !reading && canAsk) {
            TextButton(onClick = onAsk, modifier = Modifier.testTag("many-format-ai")) {
                Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("Ask the AI to read it"))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            examples.forEachIndexed { i, e ->
                FilterChip(
                    selected = typed == e, onClick = { onTyped(if (typed == e) "" else e) },
                    label = { Text(e) }, modifier = Modifier.testTag("many-format-$i"),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = format?.hasNumber != true) { onStrip(!strip) }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(tr("Take numbers out of titles"), style = MaterialTheme.typography.bodyLarge)
                Caption(
                    if (format?.hasNumber == true) tr("Numbers already in titles come out first, so they aren't there twice.")
                    else tr("“The Fall (Dust #3)” becomes “The Fall”.")
                )
            }
            Switch(checked = strip || format?.hasNumber == true, onCheckedChange = onStrip, enabled = format?.hasNumber != true, modifier = Modifier.testTag("many-strip"))
        }
    }
}

/** A choice of how something changes, as chips. */
@Composable
private fun <T> WayChips(now: T, ways: List<Pair<T, String>>, tag: String, onPick: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((w, label) in ways) {
            FilterChip(
                selected = now == w, onClick = { onPick(w) }, label = { Text(label) },
                modifier = Modifier.testTag("$tag-${w.toString().lowercase()}"),
            )
        }
    }
}

/** A piece of work the AI does: its button, how far it's got with Stop, and what came of it. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.AiWork(
    label: String, tag: String, working: String?, opening: Boolean, readying: String, fraction: Float, note: String?, enabled: Boolean,
    onGo: () -> Unit, onStop: () -> Unit,
) {
    PartOf(working) {
        Column(Modifier.padding(top = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (opening) readying else it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = onStop, modifier = Modifier.testTag("$tag-stop")) { Text(tr("Stop")) }
            }
            if (fraction > 0f && fraction < 1f) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
            else LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
        }
    }
    if (working == null) {
        FilledTonalButton(onClick = onGo, enabled = enabled, modifier = Modifier.padding(top = 8.dp).testTag(tag), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
            Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label)
        }
        PartOf(note) { Caption(it, Modifier.padding(top = 6.dp).testTag("$tag-note")) }
    }
}

/** Each book as it will be, to leave out or give a number of its own. */
@Composable
private fun Preview(
    results: List<MassEdit.Result>, covers: LibraryCovers, left: Set<String>, count: Int, roomy: Boolean, modifier: Modifier,
    state: androidx.compose.foundation.lazy.LazyListState,
    onToggle: (String) -> Unit, onKeepAll: () -> Unit, onNumber: (MassEdit.Result) -> Unit,
) {
    LazyColumn(modifier.testTag("many-preview"), state = state, contentPadding = PaddingValues(start = if (roomy) 12.dp else 4.dp, end = if (roomy) 12.dp else 4.dp, top = 8.dp, bottom = 24.dp)) {
        item(key = "head") {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Preview"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Caption(
                        when {
                            count == 0 -> tr("Nothing changes yet.")
                            count == 1 -> tr("1 of {0} books changes.", results.size)
                            else -> tr("{0} of {1} books change.", count, results.size)
                        }
                    )
                }
                if (left.isNotEmpty()) TextButton(onClick = onKeepAll) { Text(tr("Include all")) }
            }
        }
        items(results, key = { it.book.id }) { r ->
            PreviewRow(r, covers, included = r.book.id !in left, onToggle = { onToggle(r.book.id) }, onNumber = { onNumber(r) }, modifier = Modifier.animateItem())
        }
    }
}

@Composable
private fun PreviewRow(r: MassEdit.Result, covers: LibraryCovers, included: Boolean, onToggle: () -> Unit, onNumber: () -> Unit, modifier: Modifier) {
    val m = r.meta
    val old = r.book.meta
    val changedColor = MaterialTheme.colorScheme.primary
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .testTag("many-row-${r.book.id}"),
        verticalAlignment = Alignment.Top,
    ) {
        Checkbox(included, { onToggle() }, Modifier.testTag("many-keep-${r.book.id}"))
        Row(Modifier.weight(1f).alpha(if (included) 1f else 0.5f)) {
            LibraryCover(r.book, covers, large = false, modifier = Modifier.width(46.dp).padding(top = 4.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(top = 2.dp)) {
                Text(
                    m.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    color = if (r.titleChanged) changedColor else MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (r.titleChanged) {
                    Text(old.title, style = MaterialTheme.typography.bodySmall, color = quiet, textDecoration = TextDecoration.LineThrough, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                when {
                    m.authors.isNotEmpty() -> Text(m.authors.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = if (r.authorsChanged) changedColor else quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    old.authors.isNotEmpty() -> Text(tr("No authors"), style = MaterialTheme.typography.bodySmall, color = changedColor)
                }
                val series = m.series?.let { s -> s + (m.seriesIndex?.let { " · " + tr("Book {0}", Names.formatIndex(it)) } ?: "") }
                val wasSeries = old.series?.let { s -> s + (old.seriesIndex?.let { " · " + tr("Book {0}", Names.formatIndex(it)) } ?: "") }
                when {
                    series != null -> Text(series, style = MaterialTheme.typography.bodySmall, color = if (r.seriesChanged) changedColor else quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    wasSeries != null -> Text(tr("Not in a series any more"), style = MaterialTheme.typography.bodySmall, color = changedColor)
                }
                val notes = buildList {
                    r.tagsAdded.forEach { add("+ $it") }
                    r.tagsTaken.forEach { add("− $it") }
                    if (r.collectionsChanged) add(if (r.collections.isEmpty()) tr("In no collection") else tr("Collections: {0}", r.collections.joinToString(", ")))
                    if (m.publisher != old.publisher) add(m.publisher?.let { tr("Publisher: {0}", it) } ?: tr("No publisher"))
                    if (m.published != old.published) m.published?.let { add(tr("Published: {0}", it)) }
                    if (m.language != old.language) add(m.language?.let { tr("Language: {0}", languageName(it)) } ?: tr("No language"))
                    if (m.isbn != old.isbn) m.isbn?.let { add("ISBN: $it") }
                }
                if (notes.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
                        notes.forEach { n ->
                            Surface(color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f), shape = RoundedCornerShape(8.dp)) {
                                Text(n, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                            }
                        }
                    }
                }
                when {
                    !included -> Caption(tr("Left as it is"), Modifier.padding(top = 2.dp))
                    !r.changed -> Caption(tr("No changes"), Modifier.padding(top = 2.dp))
                }
            }
        }
        if (included && m.series != null) {
            Surface(
                onClick = onNumber,
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.padding(start = 8.dp, top = 6.dp, end = 4.dp).widthIn(min = 44.dp).testTag("many-number-${r.book.id}"),
            ) {
                Text(
                    m.seriesIndex?.let { "#" + Names.formatIndex(it) } ?: "#?",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/** Typing a book's number in its series, over the one worked out for it. */
@Composable
private fun NumberDialog(r: MassEdit.Result, typed: Boolean, onUse: (Double?) -> Unit, onReset: () -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(r.meta.seriesIndex?.let { Names.formatIndex(it) }.orEmpty()) }
    val number = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it >= 0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Number in the series")) },
        text = {
            Column {
                Text(r.meta.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { s -> text = s.filter { it.isDigit() || it == '.' || it == ',' }.take(8) },
                    label = { Text(tr("Number")) },
                    singleLine = true,
                    isError = text.isNotBlank() && number == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth().testTag("many-number-field"),
                )
                Caption(tr("Leave it empty for no number."), Modifier.padding(top = 4.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = { onUse(number) }, enabled = text.isBlank() || number != null, modifier = Modifier.testTag("many-number-use")) { Text(tr("Use")) }
        },
        dismissButton = {
            Row {
                if (typed) TextButton(onClick = onReset) { Text(tr("Undo")) }
                TextButton(onClick = onDismiss) { Text(tr("Cancel")) }
            }
        },
        // Its own width rather than the window's: a text box in a window that sizes itself to what's in it can keep
        // measuring itself over and over at a phone's width. The same 40 dp from each side, and no wider than other windows.
        modifier = Modifier.padding(horizontal = 40.dp).widthIn(max = 560.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
    )
}
