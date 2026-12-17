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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.kolib.app.KoLibApp
import dev.kolib.app.ai.AiException
import dev.kolib.app.ai.AiHub
import dev.kolib.app.ai.BookAi
import dev.kolib.app.ai.EditorAi
import dev.kolib.app.ai.Prompts
import dev.kolib.app.ai.ReadAhead
import dev.kolib.app.epub.EpubText
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.tr
import dev.kolib.app.ui.ai.AiSetupDialog
import dev.kolib.app.ui.ai.OnlineSwitch
import dev.kolib.app.ui.components.Button
import dev.kolib.app.ui.components.FloatingWindow
import dev.kolib.app.ui.components.Part
import dev.kolib.app.ui.components.PartOf
import dev.kolib.app.ui.components.StreamingText
import dev.kolib.app.ui.components.grows
import dev.kolib.app.ui.reader.stepFraction
import dev.kolib.app.ui.reader.stepText
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A way of writing a description, as it's named on its chip. */
private fun styleName(style: ReadAhead.Style): String = when (style) {
    ReadAhead.Style.BACK_COVER -> tr("Back cover")
    ReadAhead.Style.PLAIN -> tr("Plain and simple")
    ReadAhead.Style.SHORT -> tr("Short")
    ReadAhead.Style.LITERARY -> tr("Literary")
    ReadAhead.Style.GRIPPING -> tr("Gripping")
    ReadAhead.Style.LIGHT -> tr("Light and fun")
}

/** Whether the description is told by the book's main character, in the first person, whichever way it's written. */
@Composable
private fun FirstPersonSwitch(on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!on) }.padding(top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr("In the first person"), style = MaterialTheme.typography.titleSmall)
            Text(
                if (on) tr("Told by the main character, in their own voice.") else tr("Off, it's written the usual way, about the book."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = on, onCheckedChange = onChange, enabled = enabled, modifier = Modifier.testTag("describe-first-person"))
    }
}

/**
 * Has the AI read [book] and write a description of it that gives nothing away, in a way chosen from several,
 * for Edit details: tried again as often as wanted, and put in the description box with Use this ([onUse], with the
 * description's HTML). [title], [authors], [series] and [currentHtml]: the details as they are on the screen now.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiDescriptionWindow(
    book: LibraryBook, title: String, authors: String?, series: String?, currentHtml: String?,
    onUse: (String) -> Unit, onDismiss: () -> Unit,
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
    val style = ReadAhead.Style.of(ai.describeStyle)
    val online = ai.describeOnline
    val firstPerson = ai.describeFirstPerson
    val written = remember { MutableStateFlow("") }
    val shown by written.collectAsState()
    var working by remember { mutableStateOf<String?>(null) }
    var fraction by remember { mutableFloatStateOf(0f) }
    var failed by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val noText = book.isComic || book.isScan

    fun write(fresh: Boolean) {
        val chosen = style
        val look = online
        val me = firstPerson
        job?.cancel()
        job = scope.launch {
            failed = null
            result = null
            written.value = ""
            val model = hub.name()
            working = tr("Getting {0} ready…", model)
            fraction = 0f
            app.aiStarted()
            try {
                val about = currentHtml?.let { EpubText.plainText(it).replace(Regex("\\s+"), " ").trim() }?.takeIf { it.isNotBlank() }
                val details = BookAi.Book(title.ifBlank { book.title }, authors, book.meta.language, about, series?.takeIf { it.isNotBlank() })
                val answerIn = hub.settings.value.explainIn
                val outcome = ReadAhead.write(
                    hub, app.summaries,
                    load = { ReadAhead.chaptersOf(app.library.epubFile(book.id)) },
                    book = details, spoilers = ReadAhead.Spoilers.NONE, online = look, kind = "description:${chosen.name}" + (if (me) ":first-person" else ""), fresh = fresh,
                    onStep = { s ->
                        working = if (s is ReadAhead.Step.Writing) tr("Writing the description…") else stepText(s, model)
                        fraction = stepFraction(s)
                    },
                ) { engine, notes, found, onStage ->
                    ReadAhead.describe(
                        engine, notes, details, chosen, Prompts.languageName(answerIn), found, onStage,
                        onText = { piece -> written.update { it + piece } }, temperature = if (fresh) 0.85f else 0.7f, firstPerson = me,
                    )
                }
                when (outcome) {
                    is ReadAhead.Outcome.Written -> result = outcome.text
                    ReadAhead.Outcome.TooLittle -> failed = tr("There's too little text in this book for the AI to describe it.")
                    ReadAhead.Outcome.TooLong -> failed = tr("This book is too long for the model.")
                    ReadAhead.Outcome.Stopped -> written.value = ""
                    is ReadAhead.Outcome.Failed -> failed = outcome.why ?: tr("The model couldn't answer.")
                }
            } catch (e: AiException) {
                failed = e.message
            } catch (e: java.io.IOException) {
                failed = tr("The book couldn't be opened.")
            } catch (e: dev.kolib.app.epub.EpubException) {
                failed = tr("The book couldn't be opened.")
            } finally {
                working = null
                app.aiFinished(tr("A description of “{0}”", title.ifBlank { book.title }), null)
            }
        }
    }

    FloatingWindow(onDismiss, maxWidth = 560.dp) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 16.dp).testTag("describe-window")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                Text(tr("Write with AI"), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 12.dp))
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, tr("Close")) }
            }
            Column(Modifier.padding(end = 8.dp)) {
                if (noText) {
                    Text(
                        tr("The AI reads the words of a book, and this one has only pictures."),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    return@Column
                }
                if (!ready) {
                    Text(
                        tr("With an AI model set up, it can read the book and write a description of it that gives nothing away."),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { setup = true }) { Text(tr("Set up AI")) }
                    return@Column
                }
                Text(
                    tr("The AI reads the start of the book and dips into the rest, but never the end, and writes a description that gives nothing away."),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(tr("How it's written"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 2.dp)) {
                    for (s in ReadAhead.Style.entries) {
                        FilterChip(
                            selected = s == style, enabled = working == null,
                            onClick = { hub.settingsStore.set(hub.settings.value.copy(describeStyle = s.name)) },
                            label = { Text(styleName(s)) }, modifier = Modifier.testTag("describe-style-${s.name.lowercase()}"),
                        )
                    }
                }
                FirstPersonSwitch(firstPerson, enabled = working == null) { hub.settingsStore.set(hub.settings.value.copy(describeFirstPerson = it)) }
                OnlineSwitch(online, enabled = working == null, onChange = { hub.settingsStore.set(hub.settings.value.copy(describeOnline = it)) }, tag = "describe-online")
                // What it's doing, and what it's written so far.
                PartOf(working) {
                    Column {
                        Text(if (busy == AiHub.State.OPENING) hub.readying() else it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                        if (fraction > 0f && fraction < 1f) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        else LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    }
                }
                Part(shown.isNotBlank() && working != null || result != null) {
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLowest, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        StreamingText(
                            EditorAi.plain(result ?: shown), working != null,
                            Modifier.grows().heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(12.dp).testTag("describe-text"),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                Part(working != null) { TextButton(onClick = { job?.cancel() }) { Text(tr("Stop")) } }
                PartOf(failed) { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp)) }
                Part(working == null) {
                    Column {
                        val done = result
                        if (done != null) {
                            Text(
                                tr("Use this puts it in the description box. Tap Save to keep it."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                            if (done != null) {
                                Button(onClick = { onUse(EditorAi.html(done)) }, modifier = Modifier.testTag("describe-use")) { Text(tr("Use this")) }
                                TextButton(onClick = { write(fresh = true) }, modifier = Modifier.testTag("describe-again")) { Text(tr("Try again")) }
                            } else if (failed != null) {
                                Button(onClick = { write(fresh = false) }, modifier = Modifier.testTag("describe-write")) { Text(tr("Try again")) }
                            } else {
                                Button(onClick = { write(fresh = false) }, modifier = Modifier.testTag("describe-write")) { Text(tr("Write it")) }
                            }
                        }
                        if (done == null) Text(
                            tr("On a phone this can take a few minutes."),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
        }
    }
    if (setup) AiSetupDialog(onDismiss = { setup = false })
}
