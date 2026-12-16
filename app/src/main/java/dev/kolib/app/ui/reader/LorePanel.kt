package dev.kolib.app.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kolib.app.KoLibApp
import dev.kolib.app.ai.AiEnd
import dev.kolib.app.ai.AiException
import dev.kolib.app.ai.AiHub
import dev.kolib.app.ai.BookAi
import dev.kolib.app.ai.BookText
import dev.kolib.app.ai.LocalEngine
import dev.kolib.app.ai.Lore
import dev.kolib.app.ai.LoreMemory
import dev.kolib.app.ai.Prompts
import dev.kolib.app.ai.WebLookup
import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import dev.kolib.app.ui.ai.AiSetupDialog
import dev.kolib.app.ui.ai.ChatPlace
import dev.kolib.app.ui.ai.phraseOf
import dev.kolib.app.ui.components.InAppWeb
import dev.kolib.app.ui.components.PointerCard
import dev.kolib.app.ui.components.StreamingText
import dev.kolib.app.ui.components.grows
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** What's been found online about a name or word: asked for with a tap. */
private sealed interface LoreOnline {
    data object Off : LoreOnline
    data object Looking : LoreOnline
    data object None : LoreOnline
    data class Found(val pages: List<WebLookup.Found>) : LoreOnline
}

/** Looks pages up online (with the user's search key, in a language, for a query): changed in tests. */
internal var loreSearch: (String, String, String) -> List<WebLookup.Found> = { key, language, query -> WebLookup(key, language).search(query, 3) }

/**
 * Lore: who or what a name or word is in the story so far, in a window by it. Where it first came up, how often it has
 * since, the last time before here and the names it comes up with are there straight away, with no model needed. Then
 * come a line on what it is, a few points about it, and, when asked for, what it means in the sentence it was found in.
 * The answer's kept with the book: the next time, it's there at once (with a way to bring it up to date once the name's
 * come up again). It's only ever told what's been read, and never shown what was written further on, so nothing ahead
 * is given away. The names that go with it are tapped for theirs, carrying on from what the model has just read. What's
 * online about it is there when asked for, covered until it's wanted: pages online can give away what happens later.
 * The window is as big as what's in it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LoreCard(place: ChatPlace.Book) {
    val controller = place.controller
    val text = controller.lookUpText?.takeIf { controller.lookUpLore } ?: return
    val context = LocalContext.current
    val hub = (context.applicationContext as KoLibApp).ai
    val ai by hub.settings.collectAsState()
    val files by hub.filesChanged.collectAsState()
    val ready = remember(ai, files) { hub.ready(ai) }
    val busy by hub.busy.collectAsState()
    val scope = rememberCoroutineScope()
    val words = remember(text) { text.replace(Regex("\\s+"), " ").trim() }
    val first = remember(words) { Lore.term(words).ifEmpty { words.take(60) } }
    // The names tapped in the card, to go back through.
    val trail = remember(text) { mutableStateListOf<String>() }
    var term by remember(text) { mutableStateOf(first) }
    var setup by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf<Pair<String, String>?>(null) }

    // What's been read of the story, to the end of the page: the book as far as the reader knows it.
    val read by produceState<List<Triple<Int, String, List<String>>>?>(null, text) {
        val index = controller.chapterIndex
        val progress = controller.chapterProgress
        val screen = controller.onScreen()?.text?.takeIf { it.isNotBlank() }
        value = withContext(Dispatchers.Default) {
            try {
                Lore.story(controller.readSoFar(index, progress, screen))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Never a reason to close KoLib: the card says what it can without it.
                AppLog.w("Lore", "Couldn't gather what's been read", e)
                emptyList()
            }
        }
    }
    // Where it comes up in that: there at once.
    val seen by produceState<Lore.Seen?>(null, read, term) {
        value = null
        val r = read ?: return@produceState
        value = withContext(Dispatchers.Default) { runCatching { Lore.seen(r, term) }.getOrNull() }
    }
    // The last time it came up before here, to go to.
    val lastSeen by produceState<Lore.Mention?>(null, read, term) {
        value = null
        val r = read ?: return@produceState
        val paragraph = if (term == first) controller.lookUpParagraph else ""
        value = withContext(Dispatchers.Default) { runCatching { Lore.lastBefore(r, term, paragraph) }.getOrNull() }
    }
    // The names it comes up with most: there at once, with no model.
    val alongside by produceState(emptyList<String>(), read, term) {
        value = emptyList()
        val r = read ?: return@produceState
        value = withContext(Dispatchers.Default) { runCatching { Lore.alongside(r, term, 5, place.language) }.getOrDefault(emptyList()) }
    }

    // What it is in the story so far, from the places it comes up: written as it's read in, or kept from before.
    val memory = place.lore
    val said = remember(term, ai.source, ai.explainIn) { MutableStateFlow("") }
    val saidNow by said.collectAsState()
    var working by remember(term, ai.source, ai.explainIn) { mutableStateOf(false) }
    var failed by remember(term, ai.source, ai.explainIn) { mutableStateOf<String?>(null) }
    var seconds by remember(term, ai.source, ai.explainIn) { mutableStateOf<Float?>(null) }
    // What was kept from before, when that's what's shown; how often it's come up now; and asked afresh (Update).
    var kept by remember(term) { mutableStateOf<LoreMemory.Kept?>(null) }
    var timesNow by remember(term) { mutableStateOf(0) }
    var afresh by remember(term) { mutableStateOf(false) }
    // The conversation just had, for a name tapped in the card to carry on from.
    var talk by remember(text) { mutableStateOf<BookAi.LoreTalk?>(null) }
    LaunchedEffect(term, ai.source, ready, afresh, ai.explainIn) {
        val r = snapshotFlow { read }.filterNotNull().first()
        val times = withContext(Dispatchers.Default) { runCatching { Lore.seen(r, term).times }.getOrDefault(0) }
        timesNow = times
        val progress = controller.bookProgress
        // Kept from before (and never from further on): there at once.
        val before = if (afresh) null else withContext(Dispatchers.IO) { runCatching { memory.usable(term, progress, times, ai.explainIn) }.getOrNull() }
        if (before != null) {
            kept = before
            said.value = before.answer
            seconds = null
            failed = null
            return@LaunchedEffect
        }
        kept = null
        if (!ready) return@LaunchedEffect
        said.value = ""
        seconds = null
        failed = null
        working = true
        val started = System.nanoTime()
        try {
            val percent = (controller.bookProgress * 100).roundToInt().coerceIn(0, 100)
            val notes = runCatching { place.notesSoFar() }.getOrDefault(emptyList())
            // A name tapped here straight after another: carried on from what the model has just read, so only what's new is read.
            val carryOn = talk?.takeIf { term != first && !afresh && it.term != term }
            var asked: BookAi.LoreTalk? = null
            val (end, error) = hub.use { engine ->
                val ask = BookAi.loreAsk(
                    engine, term, r, controller.chapterTitle, percent, place.book, Prompts.languageName(ai.explainIn),
                    (engine as? LocalEngine)?.readSpeed, notes, carryOn,
                )
                asked = ask
                BookAi.loreAnswer(engine, ask.messages) { piece -> said.update { it + piece } } to engine.lastError
            }
            if (end == AiEnd.FAILED || end == AiEnd.TOO_LONG) failed = error ?: tr("The model couldn't answer.")
            else if (end != AiEnd.CANCELLED) {
                seconds = (System.nanoTime() - started) / 1e9f
                asked?.let { talk = it.answered(said.value) }
                // Kept with the book, for the next time.
                val answer = said.value
                if (Prompts.readLore(answer).what.isNotBlank()) {
                    withContext(Dispatchers.IO) { runCatching { memory.put(term, LoreMemory.Kept(answer, times, progress, language = ai.explainIn)) } }
                }
            }
        } catch (e: AiException) {
            failed = e.message
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Never a reason to close KoLib.
            AppLog.w("Lore", "Couldn't say what “$term” is", e)
            failed = tr("The model couldn't answer.")
        } finally {
            working = false
        }
    }
    // The time it's taking, counted while the answer is written.
    var elapsed by remember(term, ai.source, ai.explainIn) { mutableStateOf(0f) }
    LaunchedEffect(working) {
        if (!working) return@LaunchedEffect
        val from = System.nanoTime()
        while (true) {
            elapsed = (System.nanoTime() - from) / 1e9f
            delay(100)
        }
    }
    val lore = remember(saidNow) { Prompts.readLore(saidNow) }

    // The names that go with it: the model's, as far as they're in what's been read, then the ones it comes up with most.
    val named by produceState(emptyList<String>(), read, term, lore.related) {
        val r = read ?: return@produceState
        val given = lore.related.filter { !it.equals(term, ignoreCase = true) }
        value = withContext(Dispatchers.Default) { runCatching { Lore.inRead(r, given) }.getOrDefault(emptyList()) }
    }
    val related = remember(named, alongside, term) { (named + alongside).filter { !it.equals(term, ignoreCase = true) }.distinctBy { it.lowercase() }.take(6) }
    var online by remember(term) { mutableStateOf<LoreOnline>(LoreOnline.Off) }
    var uncovered by remember(term) { mutableStateOf(false) }
    fun lookOnline() {
        online = LoreOnline.Looking
        val lang = place.language?.substringBefore('-')?.lowercase()?.takeIf { it.length in 2..3 } ?: "en"
        val query = listOfNotNull(term, controller.bookTitle.takeIf { it.isNotBlank() }, controller.bookAuthor?.takeIf { it.isNotBlank() }).joinToString(" ")
        val key = ai.searchKey
        scope.launch {
            val pages = withContext(Dispatchers.IO) { runCatching { loreSearch(key, lang, query) }.getOrDefault(emptyList()) }
            online = if (pages.isEmpty()) LoreOnline.None else LoreOnline.Found(pages)
        }
    }

    fun goTo(m: Lore.Mention) {
        scope.launch {
            val phrase = phraseOf(m.text) ?: return@launch
            val hits = controller.search(phrase)
            val hit = hits.firstOrNull { it.chapterIndex == m.chapter } ?: hits.firstOrNull() ?: return@launch
            controller.lookUpText = null
            controller.goToHit(hit)
        }
    }

    val screen = LocalConfiguration.current
    val rect = controller.lookUpRect ?: android.graphics.RectF(screen.screenWidthDp / 2f - 40f, screen.screenHeightDp * 0.22f, screen.screenWidthDp / 2f + 40f, screen.screenHeightDp * 0.22f + 24f)
    PointerCard(rect, controller.lookUpLines, onDismiss = { controller.lookUpText = null }, modifier = Modifier.testTag("lore-card")) { close ->
        Row(Modifier.padding(start = if (trail.isEmpty()) 16.dp else 4.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (trail.isNotEmpty()) {
                IconButton(onClick = { term = trail.removeAt(trail.lastIndex) }, modifier = Modifier.size(44.dp).testTag("lore-back")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Back"), Modifier.size(20.dp))
                }
            }
            Icon(Icons.Outlined.AutoStories, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                term.take(80), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("lore-term"),
            )
            if (ready && kept == null && (working || seconds != null)) {
                Text(
                    tr("{0} s", "%.1f".format(seconds ?: elapsed)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(start = 8.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            IconButton(onClick = close, modifier = Modifier.size(44.dp)) { Icon(Icons.Filled.Close, tr("Close"), Modifier.size(20.dp)) }
        }

        // What's known of it, growing as it's written; what's under it rides its edge.
        Column(Modifier.weight(1f, fill = false).grows().verticalScroll(rememberScrollState()).fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 2.dp).testTag("lore")) {
            // Where it comes up in what's been read.
            seen?.takeIf { it.times > 0 }?.let { s ->
                val where = s.first?.name?.takeIf { it.isNotBlank() && !BookText.frontMatter(it) }
                Text(
                    when {
                        s.times == 1 -> tr("This is the first time it comes up.")
                        where != null -> tr("Comes up {0} times so far, first in “{1}”.", s.times, where)
                        else -> tr("Comes up {0} times so far.", s.times)
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp).testTag("lore-seen"),
                )
                // The last time before here, where that isn't the first.
                val last = lastSeen?.takeIf { l -> s.times > 1 && s.first?.let { it.chapter == l.chapter && it.paragraph == l.paragraph } != true }
                last?.name?.takeIf { it.isNotBlank() && !BookText.frontMatter(it) }?.let { name ->
                    Text(
                        tr("Last came up in “{0}”.", name), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp).testTag("lore-last-seen"),
                    )
                }
                if (s.times > 1) Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                    s.first?.let { m ->
                        Text(
                            tr("Go to the first time"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable { goTo(m) }.testTag("lore-first"),
                        )
                    }
                    last?.let { m ->
                        Text(
                            tr("Go to the last time"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable { goTo(m) }.testTag("lore-last"),
                        )
                    }
                }
            }
            if (ready || kept != null) {
                // What it is.
                if (lore.what.isNotEmpty()) {
                    StreamingText(lore.what, working && lore.facts.isEmpty(), Modifier.testTag("lore-what"), style = MaterialTheme.typography.bodyLarge)
                }
                // What the passages show of it.
                if (lore.facts.isNotEmpty()) {
                    Label(tr("So far in the story"), top = 10)
                    lore.facts.forEachIndexed { i, fact ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 2.dp).testTag("lore-fact")) {
                            Text("•", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(14.dp))
                            StreamingText(
                                fact, working && i == lore.facts.lastIndex && lore.related.isEmpty(), Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
                if (working && lore.what.isEmpty() && lore.facts.isEmpty()) {
                    StreamingText(
                        if (busy == AiHub.State.OPENING) hub.readying(ai) else tr("Reading where it comes up…"), true,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                failed?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                // Kept from before, and it's come up since: brought up to date when asked.
                kept?.let { k ->
                    val since = timesNow - k.times
                    if (since > 0 && !working) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("lore-since")) {
                            Text(
                                if (since == 1) tr("It has come up once more since.") else tr("It has come up {0} more times since.", since),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                            )
                            if (ready) TextButton(onClick = { afresh = true }, modifier = Modifier.testTag("lore-update")) { Text(tr("Update")) }
                        }
                    }
                }
            }
            // The names that go with it: tapped, the same for them.
            if (related.isNotEmpty()) {
                Label(tr("Related"), top = 10)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                    related.forEach { name ->
                        Pill(name, Icons.Outlined.AutoStories, modifier = Modifier.testTag("lore-related")) {
                            trail.add(term)
                            term = name
                        }
                    }
                }
            }
            if (!ready && kept == null) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).clickable { setup = true }) {
                    Icon(Icons.Outlined.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tr("Who or what it is in the story"), style = MaterialTheme.typography.labelLarge)
                        Text(tr("An AI model on this device can tell you, from what you've read so far."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { setup = true }) { Text(tr("Set up")) }
                }
            }
            // What's online about it: covered until it's wanted.
            when (val o = online) {
                LoreOnline.Off -> {}
                LoreOnline.Looking -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 10.dp))
                LoreOnline.None -> Text(
                    tr("Nothing found online. Check the internet connection."), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
                )
                is LoreOnline.Found -> {
                    Label(tr("Online"), top = 12)
                    if (!uncovered) {
                        Surface(
                            onClick = { uncovered = true }, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("lore-online-covered"),
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(tr("Pages online can give away what happens later in the book."), style = MaterialTheme.typography.bodyMedium)
                                Text(tr("Tap to show"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    } else {
                        Column(Modifier.testTag("lore-online")) {
                            o.pages.forEach { page ->
                                val about = page.text.replace(Regex("\\s+"), " ").trim()
                                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { web = page.title to page.url }.padding(vertical = 6.dp)) {
                                    Text(page.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(WebLookup.hostOf(page.url), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        if (about.length > 320) about.take(318).trimEnd() + "…" else about,
                                        style = MaterialTheme.typography.bodySmall, maxLines = 5, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // More: small buttons in a row that slides when there are many.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Pill(tr("Online"), Icons.Outlined.TravelExplore, chosen = online !is LoreOnline.Off, modifier = Modifier.testTag("lore-online-button")) {
                if (online is LoreOnline.Off || online is LoreOnline.None) lookOnline() else if (online !is LoreOnline.Looking) online = LoreOnline.Off
            }
            // The dictionary's card, for the words selected.
            if (trail.isEmpty()) Pill(tr("Look up"), Icons.AutoMirrored.Outlined.MenuBook, modifier = Modifier.testTag("lore-look-up")) { controller.lookUpLore = false }
            Pill(tr("Ask AI"), Icons.Outlined.AutoAwesome, modifier = Modifier.testTag("lore-ask")) {
                controller.askRequest = term
                controller.lookUpText = null
            }
            IconButton(onClick = { setup = true }, modifier = Modifier.size(44.dp)) { Icon(Icons.Outlined.Settings, tr("AI and dictionary settings"), Modifier.size(20.dp)) }
        }
    }
    if (setup) AiSetupDialog(onDismiss = { setup = false })
    web?.let { (title, url) -> InAppWeb(title, url) { web = null } }
}
