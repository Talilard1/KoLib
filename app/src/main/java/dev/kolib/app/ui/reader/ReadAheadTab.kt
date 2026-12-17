package dev.kolib.app.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.kolib.app.KoLibApp
import dev.kolib.app.ai.AiException
import dev.kolib.app.ai.AiHub
import dev.kolib.app.ai.BookAi
import dev.kolib.app.ai.Prompts
import dev.kolib.app.ai.ReadAhead
import dev.kolib.app.reader.ReaderController
import dev.kolib.app.tr
import dev.kolib.app.ui.ai.OnlineSwitch
import dev.kolib.app.ui.components.Button
import dev.kolib.app.ui.components.grows
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the window says the reading's doing. */
internal fun stepText(step: ReadAhead.Step, model: String): String = when (step) {
    ReadAhead.Step.Online -> tr("Looking the book up online…")
    ReadAhead.Step.Opening -> tr("Getting {0} ready…", model)
    is ReadAhead.Step.Reading -> if (step.parts == 1) tr("Reading the book…") else tr("Reading part {0} of {1}…", step.part, step.parts)
    is ReadAhead.Step.Writing -> tr("Writing it up…")
}

/** How far the step it's on has got, where that's known. */
internal fun stepFraction(step: ReadAhead.Step): Float = when (step) {
    is ReadAhead.Step.Reading -> step.fraction
    is ReadAhead.Step.Writing -> step.fraction
    else -> 0f
}

/**
 * Read ahead, in the book's AI window: what the book is really about, with no spoilers or only minor ones, never
 * major ones. Like the summary, it's written whether the window is open or not, and kept while the book is open;
 * only Stop stops it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.ReadAheadTab(controller: ReaderController, state: CompanionState, hub: AiHub, language: String?) {
    val context = LocalContext.current
    val app = context.applicationContext as KoLibApp
    val text by state.ahead.collectAsState()
    val stage by state.aheadStage.collectAsState()
    val fraction by state.aheadFraction.collectAsState()
    val failed by state.aheadFailed.collectAsState()
    val busy by hub.busy.collectAsState()
    val ai by hub.settings.collectAsState()
    val spoilers = state.aheadSpoilers
    val online = ai.readAheadOnline
    // One with other spoilers, or looked up online or not, or in another language, isn't the one asked for now.
    val current = state.aheadOf == Triple(spoilers, online, ai.explainIn)

    fun start(fresh: Boolean) {
        val chosen = spoilers
        val look = online
        state.aheadJob?.cancel()
        state.aheadJob = state.scope.launch {
            state.aheadFailed.value = null
            state.ahead.value = ""
            val answerIn = hub.settings.value.explainIn
            state.aheadOf = Triple(chosen, look, answerIn)
            var written: String? = null
            val model = hub.name()
            state.aheadStage.value = tr("Getting {0} ready…", model)
            state.aheadFraction.value = 0f
            app.aiStarted()
            try {
                val book = BookAi.Book(controller.bookTitle, controller.bookAuthor, language, controller.bookDescription, controller.bookSeries)
                val outcome = ReadAhead.write(
                    hub, app.summaries,
                    load = { controller.chapters.withIndex().filter { it.value.linear }.map { (i, c) -> ReadAhead.Chapter(c.title, controller.paragraphsOf(i)) } },
                    book = book, spoilers = chosen, online = look, kind = "read ahead", fresh = fresh,
                    onStep = { s ->
                        state.aheadStage.value = stepText(s, model)
                        state.aheadFraction.value = stepFraction(s)
                    },
                ) { engine, notes, found, onStage ->
                    ReadAhead.gist(
                        engine, notes, book, chosen, Prompts.languageName(answerIn), found, onStage,
                        onText = { piece -> state.ahead.update { it + piece } }, temperature = if (fresh) 0.6f else 0.3f,
                    )
                }
                when (outcome) {
                    is ReadAhead.Outcome.Written -> {
                        state.ahead.value = outcome.text
                        written = outcome.text
                    }
                    ReadAhead.Outcome.TooLittle -> state.aheadFailed.value = tr("There's too little text in this book to read ahead.")
                    ReadAhead.Outcome.TooLong -> state.aheadFailed.value = tr("This book is too long for the model.")
                    ReadAhead.Outcome.Stopped -> state.ahead.value = ""
                    is ReadAhead.Outcome.Failed -> state.aheadFailed.value = outcome.why ?: tr("The model couldn't answer.")
                }
            } catch (e: AiException) {
                state.aheadFailed.value = e.message
            } finally {
                state.aheadStage.value = null
                app.aiFinished(tr("Read ahead for “{0}”", controller.bookTitle), written)
            }
        }
    }

    val scroll = rememberScrollState()
    // While it's being written, what's newest stays in view.
    LaunchedEffect(stage != null) { if (stage != null) snapshotFlow { scroll.maxValue }.collect { scroll.scrollTo(it) } }
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).grows().verticalScroll(scroll).padding(horizontal = 24.dp).padding(top = 12.dp, bottom = 18.dp)) {
        Text(controller.bookTitle, style = MaterialTheme.typography.titleLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            FilterChip(
                selected = spoilers == ReadAhead.Spoilers.NONE, onClick = { state.aheadSpoilers = ReadAhead.Spoilers.NONE },
                label = { Text(tr("No spoilers")) }, enabled = stage == null, modifier = Modifier.testTag("readahead-none"),
            )
            FilterChip(
                selected = spoilers == ReadAhead.Spoilers.MINOR, onClick = { state.aheadSpoilers = ReadAhead.Spoilers.MINOR },
                label = { Text(tr("Minor spoilers")) }, enabled = stage == null, modifier = Modifier.testTag("readahead-minor"),
            )
        }
        OnlineSwitch(online, enabled = stage == null, onChange = { hub.settingsStore.set(hub.settings.value.copy(readAheadOnline = it)) }, tag = "readahead-online")
        Spacer(Modifier.height(6.dp))
        when {
            stage != null -> {
                Text(if (busy == AiHub.State.OPENING) hub.readying() else stage.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (fraction > 0f && fraction < 1f) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                else LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                if (text.isNotBlank()) SummaryText(text, writing = true, tag = "readahead-text")
                TextButton(onClick = { state.aheadJob?.cancel() }) { Text(tr("Stop")) }
            }
            current && failed != null -> {
                Text(failed.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { start(fresh = false) }) { Text(tr("Try again")) }
            }
            current && text.isNotBlank() -> {
                SummaryText(text, tag = "readahead-text")
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Text(hub.name(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = { start(fresh = true) }, modifier = Modifier.testTag("readahead-again")) { Text(tr("Write it again")) }
                }
            }
            else -> {
                Text(
                    if (spoilers == ReadAhead.Spoilers.NONE) tr("What this book is really about, with nothing given away. The AI reads the start and dips into the rest, but never the end.")
                    else tr("What this book is really about and where it's heading, with a few small hints. The AI reads the start and dips into the rest, but never the end, so nothing big is given away."),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(tr("On a phone this can take a few minutes."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(12.dp))
                Button(onClick = { start(fresh = false) }, modifier = Modifier.testTag("readahead-start")) { Text(tr("Read ahead")) }
            }
        }
    }
}
