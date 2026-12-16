package dev.kolib.app.ui.reader

import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ExpandLess
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import dev.kolib.app.KoLibApp
import dev.kolib.app.log.AppLog
import dev.kolib.app.ai.AiEnd
import dev.kolib.app.ai.AiException
import dev.kolib.app.ai.AiHub
import dev.kolib.app.ai.BookAi
import dev.kolib.app.ai.BookText
import dev.kolib.app.ai.Prompts
import dev.kolib.app.ai.cleanAnswer
import dev.kolib.app.dict.DictResult
import dev.kolib.app.dict.Wiktionary
import dev.kolib.app.reader.LookUp
import dev.kolib.app.reader.ReaderController
import dev.kolib.app.reader.ReaderSettings
import dev.kolib.app.tr
import dev.kolib.app.ui.ai.AiSetupDialog
import dev.kolib.app.ui.components.InAppWeb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.ui.text.font.FontWeight
import dev.kolib.app.ui.components.PointerCard
import dev.kolib.app.ui.components.StreamingText
import dev.kolib.app.ui.components.grows
import kotlinx.coroutines.delay

/** What the dictionary has said so far about the words being looked up. */
private sealed interface Dict {
    data object Off : Dict
    data object Looking : Dict
    data object None : Dict
    data object Unreachable : Dict
    /** There's no dictionary on the device for the book's language, and Wiktionary isn't to be asked online. */
    data object Missing : Dict
    data class Found(val result: DictResult) : Dict
}

/**
 * Looking words up without leaving the book, in a window floating by them: what they mean (from the AI model, if one is
 * set up), with what they mean in the sentence they're in a tap away; their dictionary entry (Wiktionary); and Google,
 * Wikipedia and the dictionary apps installed for more.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LookUpSheet(controller: ReaderController, settings: ReaderSettings, onSettings: (ReaderSettings) -> Unit, language: String?, lore: dev.kolib.app.ai.LoreMemory? = null) {
    // (Looked up as lore, it's the lore card's: see LoreCard.)
    val text = controller.lookUpText?.takeIf { !controller.lookUpLore } ?: return
    val context = LocalContext.current
    val apps = remember { LookUp.apps(context) }
    val hub = (context.applicationContext as KoLibApp).ai
    val ai by hub.settings.collectAsState()
    val files by hub.filesChanged.collectAsState()
    val word = remember(text) { text.replace(Regex("\\s+"), " ").trim() }
    val phrase = remember(word) { BookAi.isPhrase(word) }
    var setup by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf<Pair<String, String>?>(null) }

    var dict by remember(word) { mutableStateOf<Dict>(Dict.Off) }
    val dictionaries by hub.dictionariesChanged.collectAsState()
    LaunchedEffect(word, ai.dictionary, ai.explainIn, dictionaries) {
        if (Wiktionary.candidates(word).isEmpty()) {
            dict = Dict.Off
            return@LaunchedEffect
        }
        // The dictionaries on the device first; Wiktionary online, if it's to be asked, for a language with none here
        // or a word they don't have (some Wiktionaries' dictionaries miss common words: the German one has no "gehen").
        val (here, any) = withContext(Dispatchers.IO) { hub.dictionaries.covers(language) to hub.dictionaries.installed().isNotEmpty() }
        if (!here && !ai.dictionary) {
            dict = if (any) Dict.Missing else Dict.Off
            return@LaunchedEffect
        }
        dict = Dict.Looking
        dict = withContext(Dispatchers.IO) {
            val found = if (here) runCatching { hub.dictionaries.lookUp(word, language, ai.explainIn) }
                .onFailure { AppLog.w("Dictionary", "Couldn't look the word up", it) }.getOrNull() else null
            when {
                found != null -> Dict.Found(found)
                here && !ai.dictionary -> Dict.None
                else -> try {
                    Wiktionary.lookUp(word, language)?.let { Dict.Found(it) } ?: Dict.None
                } catch (e: Exception) {
                    if (here) Dict.None else Dict.Unreachable
                }
            }
        }
    }

    val ready = remember(ai, files) { hub.ready(ai) }
    // What Lore has said of it already (written no further on than the reader is), for a name: told as the story has it.
    var known by remember(word) { mutableStateOf("") }
    // What the model was asked, kept: what it means here, if the answer leaves it out, carries on from it.
    var asked by remember(word, ai.source, ai.explainIn) { mutableStateOf<List<dev.kolib.app.ai.AiMessage>?>(null) }
    val said = remember(word, ai.source, ai.explainIn) { MutableStateFlow("") }
    val saidNow by said.collectAsState()
    var working by remember(word, ai.source, ai.explainIn) { mutableStateOf(false) }
    var failed by remember(word, ai.source, ai.explainIn) { mutableStateOf<String?>(null) }
    var seconds by remember(word, ai.source, ai.explainIn) { mutableStateOf<Float?>(null) }
    val busy by hub.busy.collectAsState()
    LaunchedEffect(word, ai.source, ready, ai.explainIn) {
        if (!ready) return@LaunchedEffect
        working = true
        failed = null
        val started = System.nanoTime()
        try {
            val sentence = BookText.sentenceWith(controller.lookUpParagraph, word)
            val book = BookAi.Book(controller.bookTitle, controller.bookAuthor, language)
            // In the language the AI answers in, chosen in the AI settings (the dictionaries explain words in it too).
            val answerIn = Prompts.languageName(ai.explainIn)
            if (phrase && lore != null) {
                val progress = controller.bookProgress
                known = withContext(Dispatchers.IO) { runCatching { lore.usable(word, progress, language = ai.explainIn)?.let { Prompts.readLore(it.answer).what } }.getOrNull() }.orEmpty()
            }
            var lastWord = 0L
            val (end, error) = hub.use { engine ->
                BookAi.explain(engine, word, sentence, book, answerIn, {}, known) { piece ->
                    lastWord = System.nanoTime()
                    said.update { it + piece }
                } to engine.lastError
            }
            if (end == AiEnd.FAILED || end == AiEnd.TOO_LONG) failed = error ?: tr("The model couldn't answer.")
            else {
                val now = System.nanoTime()
                seconds = (now - started) / 1e9f
                // The timer should stop with the answer: noted where it didn't.
                if (lastWord != 0L && now - lastWord > 300_000_000L) {
                    dev.kolib.app.log.AppLog.i("LookUp", "The timer stopped %.1f s after the answer's last word".format(java.util.Locale.ROOT, (now - lastWord) / 1e9))
                }
                if (end != AiEnd.CANCELLED) asked = BookAi.explaining(word, sentence, book, answerIn, known)
            }
        } catch (e: AiException) {
            failed = e.message
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Never a reason to close KoLib.
            dev.kolib.app.log.AppLog.w("LookUp", "Couldn't look “$word” up", e)
            failed = tr("The model couldn't answer.")
        } finally {
            working = false
        }
    }

    // The time it's taking, counted while the answer is written.
    var elapsed by remember(word, ai.source, ai.explainIn) { mutableStateOf(0f) }
    LaunchedEffect(working) {
        if (!working) return@LaunchedEffect
        val from = System.nanoTime()
        while (true) {
            elapsed = (System.nanoTime() - from) / 1e9f
            delay(100)
        }
    }
    // The dictionary entry in full: asked for, when there's an answer from the model to read first.
    var dictOpen by remember(word) { mutableStateOf(false) }
    // What it means in the sentence it's in: written along with its meaning, shown when asked for.
    var hereOpen by remember(word) { mutableStateOf(false) }
    // Asked for on its own when the answer left it out.
    val hereSaid = remember(word, ai.source, ai.explainIn) { MutableStateFlow("") }
    val hereSaidNow by hereSaid.collectAsState()
    var hereWorking by remember(word, ai.source, ai.explainIn) { mutableStateOf(false) }
    var hereAsked by remember(word, ai.source, ai.explainIn) { mutableStateOf(false) }
    LaunchedEffect(hereOpen, working) {
        if (!hereOpen || working || hereAsked || !ready || !phrase || failed != null) return@LaunchedEffect
        if (Prompts.readLookUp(said.value).here.isNotEmpty()) return@LaunchedEffect
        hereAsked = true
        hereWorking = true
        try {
            val sentence = BookText.sentenceWith(controller.lookUpParagraph, word)
            // Carrying on from the look-up, the model has read the sentence already: only this is new to it.
            val before = asked
            val messages = if (before != null && said.value.isNotBlank()) before + dev.kolib.app.ai.AiMessage.assistant(said.value) + Prompts.lookUpHere(word)
            else Prompts.inSentence(word, sentence.ifBlank { word }, controller.bookTitle, controller.bookAuthor, Prompts.languageName(ai.explainIn), known)
            hub.use { engine -> engine.generate(messages, 200, 0.2f, {}) { piece -> hereSaid.update { it + piece } } }
        } catch (e: AiException) {
            hereSaid.value = e.message.orEmpty()
        } finally {
            hereWorking = false
        }
    }

    // A small card by the words looked up, pointing at them: as big as what's in it, growing as the answer is written.
    val screen = LocalConfiguration.current
    val rect = controller.lookUpRect ?: android.graphics.RectF(screen.screenWidthDp / 2f - 40f, screen.screenHeightDp * 0.22f, screen.screenWidthDp / 2f + 40f, screen.screenHeightDp * 0.22f + 24f)
    PointerCard(rect, controller.lookUpLines, onDismiss = { controller.lookUpText = null }, modifier = Modifier.testTag("look-up-card")) { close ->
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                word.take(80), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (ready && (working || seconds != null)) {
                Text(
                    tr("{0} s", "%.1f".format(seconds ?: elapsed)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(start = 8.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp).testTag("look-up-time"),
                )
            }
            IconButton(onClick = close, modifier = Modifier.size(44.dp)) { Icon(Icons.Filled.Close, tr("Close"), Modifier.size(20.dp)) }
        }

        // What it means, then the dictionary. This is the part that grows; what's under it rides its edge.
        Column(Modifier.weight(1f, fill = false).grows().verticalScroll(rememberScrollState()).fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 2.dp).testTag("look-up")) {
            if (ready) {
                val looked = if (phrase) Prompts.readLookUp(saidNow) else Prompts.LookedUp(cleanAnswer(saidNow), "")
                when {
                    looked.meaning.isNotEmpty() -> StreamingText(looked.meaning, working && looked.here.isEmpty(), Modifier.testTag("look-up-ai"), style = MaterialTheme.typography.bodyLarge)
                    working -> StreamingText(
                        if (busy == AiHub.State.OPENING) hub.readying(ai) else tr("Thinking…"), true,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // What it means where it's used: there for the asking.
                if (phrase && (looked.meaning.isNotEmpty() || looked.here.isNotEmpty())) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).clickable { hereOpen = !hereOpen }.padding(vertical = 4.dp)
                            .testTag("look-up-here-button"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(tr("What it means in this sentence"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                        Icon(if (hereOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    }
                    val here = looked.here.ifEmpty { cleanAnswer(hereSaidNow) }
                    if (hereOpen) when {
                        here.isNotEmpty() -> StreamingText(here, working || hereWorking, Modifier.testTag("look-up-here"), style = MaterialTheme.typography.bodyMedium)
                        working || hereWorking || !hereAsked -> StreamingText(tr("Thinking…"), true, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                failed?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            }
            // Its dictionary entry: the gist when that's all there is, all of it when asked for.
            if (dict != Dict.Off && (!ready || dictOpen)) {
                if (ready) Label(tr("Dictionary"), top = 12)
                when (val d = dict) {
                    Dict.Off -> {}
                    Dict.Looking -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    Dict.None -> Text(tr("No dictionary entry for “{0}”.", word.take(40)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Dict.Unreachable -> Text(tr("Couldn't reach the dictionary. Check the internet connection."), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Dict.Missing -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tr("There's no {0} dictionary on this device.", dev.kolib.app.ui.languageName(dev.kolib.app.dict.Dictionaries.code(language))),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { setup = true }) { Text(tr("Get one")) }
                    }
                    is Dict.Found -> {
                        // The gist: what it's a form of, and the first meanings.
                        val senses = d.result.entries.sumOf { it.senses.size }
                        var left = if (dictOpen) Int.MAX_VALUE else 2
                        Column(Modifier.testTag("look-up-dictionary")) {
                            d.result.form?.takeIf { d.result.formOf != null }?.let {
                                Text(it, style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic, modifier = Modifier.padding(bottom = 2.dp))
                            }
                            for (entry in d.result.entries) {
                                if (left <= 0) break
                                if (entry.partOfSpeech.isNotBlank()) {
                                    // English kinds of word in small letters ("noun"), as before; other Wiktionaries' as they write them
                                    // (German nouns keep their capital: "Substantiv").
                                    Text(if (d.result.edition == "en") entry.partOfSpeech.lowercase() else entry.partOfSpeech, style = MaterialTheme.typography.labelLarge, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                                }
                                entry.senses.take(left).forEachIndexed { i, sense ->
                                    Text(if (entry.senses.size > 1) "${i + 1}. $sense" else sense, style = MaterialTheme.typography.bodyMedium)
                                }
                                left -= entry.senses.size
                            }
                        }
                        val page = d.result.formOf ?: d.result.word
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                            if (!dictOpen && senses > 2) {
                                Text(
                                    tr("More"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clickable { dictOpen = true }.padding(vertical = 6.dp).padding(end = 16.dp).testTag("look-up-more"),
                                )
                            }
                            Text(
                                tr("From Wiktionary"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clickable { web = "Wiktionary" to Wiktionary.page(page, d.result.edition) }.padding(vertical = 6.dp),
                            )
                        }
                    }
                }
            }
            if (!ready) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).clickable { setup = true }) {
                    Icon(Icons.Outlined.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tr("What it means in this sentence"), style = MaterialTheme.typography.labelLarge)
                        Text(tr("An AI model on this device can tell you."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { setup = true }) { Text(tr("Set up")) }
                }
            }
        }

        // More, elsewhere: small buttons in a row that slides when there are many.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (ready && dict != Dict.Off) {
                Pill(tr("Dictionary"), Icons.AutoMirrored.Outlined.MenuBook, chosen = dictOpen, modifier = Modifier.testTag("look-up-dictionary-button")) { dictOpen = !dictOpen }
            }
            // Who or what it is in the story so far, for a name or a word: the lore card, for the same words.
            if (phrase) Pill(tr("Lore"), Icons.Outlined.AutoStories, modifier = Modifier.testTag("look-up-lore")) { controller.lookUpLore = true }
            Pill("Google", Icons.Outlined.Search, modifier = Modifier.testTag("look-up-google")) {
                web = "Google" to "https://www.google.com/search?q=" + Uri.encode(LookUp.defineQuery(text))
            }
            Pill(tr("Wikipedia"), Icons.Outlined.Language) {
                val lang = language?.substringBefore('-')?.lowercase()?.takeIf { it.length in 2..3 } ?: "en"
                web = tr("Wikipedia") to "https://$lang.wikipedia.org/wiki/Special:Search?search=" + Uri.encode(word)
            }
            apps.forEach { app ->
                Pill(app.label, picture = app.icon) {
                    LookUp.open(context, app, text)
                    controller.lookUpText = null
                }
            }
            IconButton(onClick = { setup = true }, modifier = Modifier.size(44.dp)) { Icon(Icons.Outlined.Settings, tr("AI and dictionary settings"), Modifier.size(20.dp)) }
        }
    }
    if (setup) AiSetupDialog(onDismiss = { setup = false })
    web?.let { (title, url) -> InAppWeb(title, url) { web = null } }
}

@Composable
internal fun Label(text: String, top: Int = 0) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = top.dp, bottom = 2.dp))
}

/** One of the small buttons along the bottom of the card. */
@Composable
internal fun Pill(
    label: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, picture: android.graphics.drawable.Drawable? = null,
    chosen: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    Surface(
        onClick = onClick, shape = CircleShape, modifier = modifier,
        color = if (chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (chosen) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Row(Modifier.height(32.dp).padding(start = 10.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                icon != null -> Icon(icon, null, Modifier.size(16.dp))
                picture != null -> Image(picture.toBitmap(64, 64).asImageBitmap(), null, Modifier.size(16.dp))
            }
            if (icon != null || picture != null) Spacer(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}
