package dev.kolib.app.ui.reader

import android.graphics.Typeface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kolib.app.KoLibApp
import dev.kolib.app.ai.AiDownload
import dev.kolib.app.reader.FontSearch
import dev.kolib.app.reader.FoundFont
import dev.kolib.app.reader.ReaderSettings
import dev.kolib.app.reader.UserFonts
import dev.kolib.app.tr
import dev.kolib.app.ui.ai.DownloadProgress
import dev.kolib.app.ui.ai.displayName
import dev.kolib.app.ui.components.FullScreenWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** The kinds of font to narrow the search to, as Fontsource sorts them (null: any). */
private val kinds: List<String?> = listOf(null, "serif", "sans-serif", "handwriting", "display", "monospace")

private fun kindLabel(kind: String?): String = when (kind) {
    null -> tr("All")
    "serif" -> tr("Serif")
    "sans-serif" -> tr("Sans serif")
    "handwriting" -> tr("Handwriting")
    "display" -> tr("Display")
    "monospace" -> tr("Monospace")
    else -> kind.replaceFirstChar { it.uppercase() }
}

/** A line of text to see a font by. */
private const val SAMPLE = "The quick brown fox jumps over the lazy dog"

/**
 * The reader's fonts, as the AI's models are: the ones added (to choose or remove), one to add from a file, and free
 * fonts to find online, each shown in itself, downloaded with how far it's got, its speed and the time it has left.
 */
@Composable
internal fun FontsWindow(s: ReaderSettings, onChange: (ReaderSettings) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as KoLibApp
    val fonts = app.fonts
    val downloads = app.fontDownloads
    val version by fonts.version.collectAsState()
    val families = remember(version) { fonts.families() }
    val going by downloads.downloads.collectAsState()
    val scope = rememberCoroutineScope()
    val now by rememberUpdatedState(s)
    val change by rememberUpdatedState(onChange)
    val focus = LocalFocusManager.current
    var typed by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf<String?>(null) }
    var all by remember { mutableStateOf<List<FoundFont>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var tries by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    val gate = remember { Semaphore(4) }

    LaunchedEffect(tries) {
        failed = false
        all = try {
            withContext(Dispatchers.IO) { FontSearch.all() }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            failed = true
            null
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            var added: String? = null
            val failedWhy = withContext(Dispatchers.IO) {
                var why: String? = null
                for (uri in uris) {
                    try {
                        val name = displayName(context, uri) ?: "font"
                        context.contentResolver.openInputStream(uri)?.use { added = fonts.add(name, it) }
                    } catch (e: Exception) {
                        why = e.message ?: tr("That font couldn't be added.")
                    }
                }
                why
            }
            problem = failedWhy
            added?.let { change(now.copy(userFont = it)) }
        }
    }

    FullScreenWindow(
        tr("Fonts"), onBack = onDismiss, modifier = Modifier.testTag("fonts-window"), backTag = "fonts-back", maxWidth = 760.dp,
        actions = {
            IconButton(onClick = { pick.launch(arrayOf("*/*")) }, modifier = Modifier.testTag("fonts-from-file")) {
                Icon(Icons.Outlined.FileOpen, tr("Add from a file"))
            }
        },
    ) {
        OutlinedTextField(
            value = typed, onValueChange = { typed = it }, singleLine = true,
            placeholder = { Text(tr("Search free fonts online")) }, leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = if (typed.isNotEmpty()) ({ IconButton(onClick = { typed = "" }) { Icon(Icons.Outlined.Close, tr("Clear")) } }) else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("fonts-search"),
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            kinds.forEach { k ->
                FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(kindLabel(k)) }, modifier = Modifier.testTag("fonts-kind-${k ?: "all"}"))
            }
        }
        val found = remember(all, typed, kind) { all?.let { FontSearch.matching(it, typed, kind) } }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().imePadding(), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            if (typed.isBlank()) {
                item(key = "yours") { Heading(tr("Your fonts")) }
                if (families.isEmpty()) {
                    item(key = "none") {
                        Text(
                            tr("Fonts you download or add from a file show here."),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                        )
                    }
                }
                items(families, key = { "have-" + it.name }) { family ->
                    YourFontRow(fonts, family.name, s.userFont == family.name, onUse = { onChange(s.copy(userFont = family.name)) }, onRemove = { removing = family.name })
                }
                item(key = "file") {
                    TextButton(onClick = { pick.launch(arrayOf("*/*")) }, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Icon(Icons.Outlined.FileOpen, null)
                        Text(tr("Add from a file"), Modifier.padding(start = 8.dp))
                    }
                }
                item(key = "online") { Heading(tr("Free fonts online")) }
            }
            item(key = "from") {
                Text(
                    tr("From Fontsource: open-source fonts that anyone may use and share."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            when {
                failed -> item(key = "failed") {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                        Text(tr("Couldn't reach Fontsource. Check the internet connection."), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { tries++ }) { Text(tr("Try again")) }
                    }
                }
                found == null -> item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) }
                found.isEmpty() -> item(key = "nothing") {
                    Text(tr("Nothing found."), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
                }
                else -> items(found, key = { "found-" + it.id }) { font ->
                    val here = families.any { it.name == font.family }
                    FoundFontRow(
                        font, going[font.id], gate,
                        here = here, inUse = here && s.userFont == font.family,
                        onDownload = { downloads.download(font) },
                        onStop = { downloads.stop(font) },
                        onUse = { onChange(s.copy(userFont = font.family)) },
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                }
            }
        }
    }

    problem?.let { why ->
        AlertDialog(
            onDismissRequest = { problem = null },
            title = { Text(tr("Couldn't add the font")) },
            text = { Text(why) },
            confirmButton = { TextButton(onClick = { problem = null }) { Text(tr("OK")) } },
        )
    }
    removing?.let { name ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(tr("Remove “{0}”?", name)) },
            text = { Text(tr("Books set in it go back to {0}.", s.font.label)) },
            confirmButton = {
                TextButton(onClick = {
                    fonts.remove(name)
                    removing = null
                    if (now.userFont == name) change(now.copy(userFont = ""))
                }, modifier = Modifier.testTag("fonts-remove-confirm")) { Text(tr("Remove")) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(tr("Cancel")) } },
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
    )
}

/** A font that's been added: its name and a line set in it, and choosing or removing it. */
@Composable
private fun YourFontRow(fonts: UserFonts, name: String, inUse: Boolean, onUse: () -> Unit, onRemove: () -> Unit) {
    val face = remember(name, fonts.version.value) {
        fonts.fileOf(name)?.let { f -> runCatching { FontFamily(Typeface.createFromFile(f)) }.getOrNull() }
    }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp).testTag("fonts-have-$name"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, fontFamily = face, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(SAMPLE, style = MaterialTheme.typography.bodyMedium, fontFamily = face, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (inUse) Text(tr("In use"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 12.dp))
        else TextButton(onClick = onUse) { Text(tr("Use")) }
        IconButton(onClick = onRemove, modifier = Modifier.testTag("fonts-remove-$name")) { Icon(Icons.Outlined.Delete, tr("Remove this font")) }
    }
}

/** A font found online: its name and a line set in it (once that's been fetched), what it has, and its download. */
@Composable
private fun FoundFontRow(
    font: FoundFont,
    download: AiDownload?,
    gate: Semaphore,
    here: Boolean,
    inUse: Boolean,
    onDownload: () -> Unit,
    onStop: () -> Unit,
    onUse: () -> Unit,
) {
    val app = LocalContext.current.applicationContext as KoLibApp
    var face by remember(font.id) { mutableStateOf<FontFamily?>(null) }
    LaunchedEffect(font.id) {
        face = try {
            gate.withPermit {
                withContext(Dispatchers.IO) { app.fontDownloads.preview(font)?.let { FontFamily(Typeface.createFromFile(it)) } }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("fonts-found-${font.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(font.family, style = MaterialTheme.typography.titleMedium, fontFamily = face, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(SAMPLE, style = MaterialTheme.typography.bodyMedium, fontFamily = face, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(
                        kindLabel(font.category),
                        when {
                            font.hasBold && font.hasItalic -> tr("Bold and italic")
                            font.hasBold -> tr("Bold, no italic")
                            font.hasItalic -> tr("Italic, no bold")
                            else -> tr("Regular only")
                        },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when {
                inUse -> Text(tr("In use"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 12.dp))
                here && download == null -> TextButton(onClick = onUse, modifier = Modifier.testTag("fonts-use-${font.id}")) { Text(tr("Use")) }
                download != null && download.error == null -> TextButton(onClick = onStop, modifier = Modifier.testTag("fonts-stop-${font.id}")) { Text(tr("Stop")) }
                download != null -> TextButton(onClick = onDownload) { Text(tr("Try again")) }
                else -> TextButton(onClick = onDownload, modifier = Modifier.testTag("fonts-download-${font.id}")) { Text(tr("Download")) }
            }
        }
        DownloadProgress(download)
    }
}
