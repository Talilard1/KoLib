package dev.kolib.app.ui.library

import dev.kolib.app.tr
import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.kolib.app.AppLanguage
import dev.kolib.app.library.FolderScan
import dev.kolib.app.ui.components.AlertDialog
import dev.kolib.app.ui.components.Fmt

/**
 * A folder chosen to add books from: being looked through, then how many books it has, to add them. When some are in
 * folders inside it, [onFolderNames] gives a switch to use those folders' names as tags and collections.
 */
@Composable
fun FolderScanDialog(
    scan: FolderScan,
    onAdd: () -> Unit,
    onChooseAnother: () -> Unit,
    onDismiss: () -> Unit,
    folderNames: Boolean = false,
    onFolderNames: ((Boolean) -> Unit)? = null,
    /** The collection the books go into, when the folder was chosen for one. */
    into: String? = null,
) {
    val found = scan as? FolderScan.Found
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.FolderOpen, null) },
        title = { Text(scan.folder) },
        text = {
            when (scan) {
                is FolderScan.Looking -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(if (scan.found == 0) tr("Looking for books…") else tr("Looking for books… {0} so far.", Fmt.plural(scan.found, "book")))
                }
                is FolderScan.Found -> Column {
                    Text(
                        when {
                            scan.books.isEmpty() -> tr("No books found in this folder.")
                            // Into a collection: a book the library has already goes into it too, not added again.
                            into != null && scan.books.size == 1 -> tr("1 book found. It goes into the collection “{0}”. If it's in your library already, that copy goes into it.", into)
                            into != null -> tr("{0} books found. They go into the collection “{1}”. Ones already in your library go into it without being added again.", scan.books.size, into)
                            scan.books.size == 1 -> tr("1 book found. It's skipped if it's already in your library.")
                            else -> tr("{0} books found. Ones already in your library are skipped.", scan.books.size)
                        },
                    )
                    if (onFolderNames != null && scan.books.any { it.folder != null }) {
                        Spacer(Modifier.height(12.dp))
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                .toggleable(value = folderNames, role = Role.Switch, onValueChange = onFolderNames)
                                .testTag("folder-names"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(tr("Use folder names as tags and collections"), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    tr("Books in Fantasy/Epic go in the collections Fantasy and Epic, with those tags too."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(checked = folderNames, onCheckedChange = null)
                        }
                    }
                }
                is FolderScan.Failed -> Text(tr("Couldn't open this folder. Choose it again, or another one."))
                is FolderScan.Adding -> Unit
            }
        },
        confirmButton = {
            when {
                found != null && found.books.isNotEmpty() -> TextButton(onClick = onAdd) {
                    Text(if (found.books.size == 1) tr("Add 1 book") else tr("Add {0} books", found.books.size))
                }
                scan is FolderScan.Looking -> Unit
                else -> TextButton(onClick = onChooseAnother) { Text(tr("Choose another folder")) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}

/**
 * The language KoLib is in: the device's, or another. KoLib restarts to change it, so it can't be changed
 * while it's [busy] sending or adding books, or saving to the Kobo.
 */
@Composable
fun LanguageDialog(onDismiss: () -> Unit, busy: Boolean = false) {
    val context = LocalContext.current
    val current = remember { AppLanguage.current(context) }
    val device = remember { AppLanguage.deviceLanguage() }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Language, null) },
        title = { Text(tr("Language")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                if (busy) {
                    Text(
                        tr("Changing the language restarts KoLib. Wait until it has finished sending or adding books."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                for (tag in AppLanguage.supported) {
                    val selected = tag == current
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .selectable(selected = selected, enabled = !busy, role = Role.RadioButton) {
                                onDismiss()
                                generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
                                    .filterIsInstance<Activity>().firstOrNull()?.let { AppLanguage.choose(it, tag) }
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = null, enabled = !busy)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(AppLanguage.nativeName(tag), style = MaterialTheme.typography.titleSmall)
                            val local = AppLanguage.localName(tag, context)
                            val note = listOfNotNull(
                                local.takeIf { it != AppLanguage.nativeName(tag) },
                                androidx.compose.ui.res.stringResource(dev.kolib.app.R.string.intro_device_language).takeIf { tag == device },
                            ).joinToString(" · ")
                            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Done")) } },
    )
}
