package dev.kolib.app.ui.backup

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kolib.app.RestartActivity
import dev.kolib.app.backup.BackupInfo
import dev.kolib.app.backup.BackupWork
import dev.kolib.app.backup.FullBackup
import dev.kolib.app.backup.FullBackups
import dev.kolib.app.tr
import dev.kolib.app.ui.ai.DownloadProgress
import dev.kolib.app.ui.components.Fmt
import dev.kolib.app.ui.components.FullScreenWindow
import kotlinx.coroutines.launch

/**
 * The backup window when it's open, wherever it was opened from (More, the library's menu, or the bar at the top of
 * the library: from the library it's a popup), and a word once a backup has been brought back. Goes once in the app's
 * screen.
 */
@Composable
fun BackupHost() {
    val context = LocalContext.current
    val backups = remember { FullBackups.of(context) }
    val open by backups.windowOpen.collectAsState()
    val popup by backups.popup.collectAsState()
    val restored by backups.restored.collectAsState()
    if (open) BackupWindow(backups, onHide = { backups.windowOpen.value = false }, popup = popup)
    restored?.let { info ->
        AlertDialog(
            onDismissRequest = { backups.restored.value = null },
            icon = { Icon(Icons.Outlined.CheckCircle, null) },
            title = { Text(tr("Backup restored")) },
            text = {
                Text(
                    if (info.made > 0) tr("Everything from your backup of {0} is back.", Fmt.dateTime(info.made).orEmpty())
                    else tr("Everything from your backup is back."),
                )
            },
            confirmButton = { TextButton(onClick = { backups.restored.value = null }) { Text(tr("OK")) } },
        )
    }
}

/** What's said of a backup at work, in a line: "Backing up KoLib · 45%". */
private fun headline(w: BackupWork): String = when {
    w.error != null -> if (w.restoring) tr("Couldn't restore the backup") else tr("Couldn't back up")
    w.finished && w.restoring -> tr("Backup ready to restore")
    w.finished -> tr("Backup saved")
    w.restoring -> tr("Restoring a backup")
    else -> tr("Backing up KoLib")
}

private fun percent(w: BackupWork): String? =
    w.progress.takeIf { w.running && !it.checking && it.total > 0 }?.let { "${(it.bytes * 100 / it.total).coerceIn(0, 100)}%" }

/** A line under Back up and restore in More: how a backup at work is going, or what backups are for. */
fun backupDetail(w: BackupWork?): String = when {
    w == null -> tr("Everything in KoLib in one file, to bring back after a reinstall")
    else -> listOfNotNull(headline(w), percent(w)).joinToString(" · ")
}

/**
 * A backup at work, at the top of the library, as files being sent are: what it is and how far it's got, while its
 * window is hidden; a tap shows the window again.
 */
@Composable
fun BackupStrip(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val backups = remember { FullBackups.of(context) }
    val work by backups.work.collectAsState()
    val open by backups.windowOpen.collectAsState()
    AnimatedVisibility(
        visible = work != null && !open,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier,
    ) {
        var last by remember { mutableStateOf(work) }
        work?.let { last = it }
        val w = last ?: return@AnimatedVisibility
        Surface(
            color = if (w.error != null) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.fillMaxWidth().clickable { backups.openWindow(popup = true) }.testTag("backup-strip"),
        ) {
            val on = if (w.error != null) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
            Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                Text(
                    headline(w) + when {
                        w.finished && w.restoring -> " · " + tr("Tap to restart KoLib and finish")
                        !w.running -> " · " + tr("Tap to see")
                        else -> ""
                    },
                    style = MaterialTheme.typography.labelLarge, color = on, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (w.running) {
                    Spacer(Modifier.height(6.dp))
                    val p = w.progress
                    if (p.checking || p.total <= 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else Row(verticalAlignment = Alignment.CenterVertically) {
                        LinearProgressIndicator(progress = { p.bytes.toFloat() / p.total }, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(10.dp))
                        Text(percent(w).orEmpty(), style = MaterialTheme.typography.labelMedium, color = on)
                    }
                }
            }
        }
    }
}

private tailrec fun android.content.Context.activity(): Activity? = when (this) {
    is Activity -> this
    is android.content.ContextWrapper -> baseContext.activity()
    else -> null
}

/** What's been picked to restore, and what's in it (or why it can't be). */
private class Picked(val uri: Uri, val info: BackupInfo?)

/**
 * Backing up everything in KoLib to one .zip, and bringing a backup back: how big one would be, where it goes (not
 * somewhere without room for it), how it's going (with its speed and time left, as the AI's downloads have), and,
 * before one's brought back, what that means. It can be hidden while it works; a bar at the top of the library
 * shows how it's going then. Opened from the library it's a [popup], as Send to Kobo is; from More, a screen of its own.
 */
@Composable
fun BackupWindow(backups: FullBackups, onHide: () -> Unit, popup: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val work by backups.work.collectAsState()
    var models by remember { mutableStateOf(false) }
    var plan by remember { mutableStateOf<FullBackup.Plan?>(null) }
    var picked by remember { mutableStateOf<Picked?>(null) }
    val idle = work == null

    LaunchedEffect(models, idle) {
        if (!idle) return@LaunchedEffect
        plan = null
        plan = runCatching { backups.plan(models) }.getOrNull()
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) backups.backUp(uri, models)
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { picked = Picked(uri, backups.read(uri)) }
    }

    val sections: @Composable () -> Unit = {
        val w = work
        if (w != null) Working(w, backups, onHide, popup)
        else {
            Card(Icons.Outlined.Backup, tr("Back up"), boxed = !popup) {
                Text(
                    tr("Saves everything in KoLib to one .zip file: your books, collections, reading progress, notes, fonts and settings. If you reinstall KoLib, restore it and everything is back as it was."),
                    style = MaterialTheme.typography.bodyMedium,
                )
                val p = plan
                if (p != null && p.modelsBytes > 0) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(models, role = Role.Switch, onValueChange = { models = it })
                            .padding(vertical = 8.dp)
                            .testTag("backup-models"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("Include AI models"), style = MaterialTheme.typography.titleSmall)
                            Text(
                                tr("{0} more. You can download them again instead.", Fmt.bytes(context, p.modelsBytes).orEmpty()),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = models, onCheckedChange = null)
                    }
                }
                Text(
                    if (p == null) tr("Working out the size…") else tr("About {0}", Fmt.bytes(context, p.bytes).orEmpty()),
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("backup-size"),
                )
                Text(
                    tr("With a big library this can take a while. Keep KoLib open until it's done. You can hide this window and carry on."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = { save.launch(FullBackups.suggestedName()) }, enabled = p != null, modifier = Modifier.testTag("backup-start")) {
                    Text(tr("Back up"))
                }
            }
            Card(Icons.Outlined.Restore, tr("Restore"), boxed = !popup) {
                Text(
                    tr("Brings back everything from a backup. What's in KoLib now is replaced."),
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(
                    onClick = { open.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                    modifier = Modifier.testTag("backup-restore"),
                ) { Text(tr("Restore from a backup")) }
            }
        }
    }

    if (popup) {
        dev.kolib.app.ui.components.AlertDialog(
            onDismissRequest = onHide,
            modifier = Modifier.testTag("backup-popup"),
            icon = { Icon(Icons.Outlined.SettingsBackupRestore, null) },
            title = { Text(tr("Back up and restore")) },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    sections()
                }
            },
            confirmButton = {
                TextButton(onClick = onHide, modifier = Modifier.testTag("backup-close")) {
                    Text(if (work?.running == true) tr("Hide") else tr("Close"))
                }
            },
        )
    } else {
        FullScreenWindow(tr("Back up and restore"), onBack = onHide, modifier = Modifier.testTag("backup-window"), backTag = "backup-back", maxWidth = 760.dp) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                sections()
            }
        }
    }

    picked?.let { p -> RestoreDialog(p, backups, onDismiss = { picked = null }) }
}

/** A part of the window, with its heading: on a card of its own, or ([boxed] false, in the popup) just under its heading. */
@Composable
private fun Card(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, boxed: Boolean = true, content: @Composable () -> Unit) {
    val part: @Composable () -> Unit = {
        Column(Modifier.padding(if (boxed) 16.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
    if (boxed) Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) { part() }
    else part()
}

/** A backup at work, or what came of it. */
@Composable
private fun Working(w: BackupWork, backups: FullBackups, onHide: () -> Unit, popup: Boolean = false) {
    val context = LocalContext.current
    Card(
        when {
            w.error != null -> Icons.Outlined.ErrorOutline
            w.finished -> Icons.Outlined.CheckCircle
            w.restoring -> Icons.Outlined.Restore
            else -> Icons.Outlined.Backup
        },
        headline(w),
        boxed = !popup,
    ) {
        if (w.name.isNotEmpty()) Text("“${w.name}”", style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        when {
            w.error != null -> {
                Text(w.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { backups.dismiss() }, modifier = Modifier.testTag("backup-ok")) { Text(tr("OK")) }
            }
            w.finished && w.restoring -> {
                Text(tr("Everything's ready. KoLib restarts to finish."), style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { context.activity()?.let { RestartActivity.restart(it) } }, modifier = Modifier.testTag("backup-restart")) {
                        Text(tr("Restart now"))
                    }
                    TextButton(onClick = { backups.stop() }) { Text(tr("Don't restore")) }
                }
                Text(
                    tr("If you don't restart now, it's restored the next time KoLib starts."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            w.finished -> {
                Text(tr("Saved, {0}. Keep it somewhere safe, away from this device too.", Fmt.bytes(context, w.progress.total).orEmpty()), style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { backups.dismiss() }, modifier = Modifier.testTag("backup-done")) { Text(tr("Done")) }
            }
            else -> {
                DownloadProgress(w.progress)
                Text(
                    tr("Keep KoLib open until it's done. You can hide this window and carry on: a bar at the top of the library shows how it's going."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // The popup has its own Hide, at the bottom.
                    if (!popup) Button(onClick = onHide, modifier = Modifier.testTag("backup-hide")) { Text(tr("Hide")) }
                    TextButton(onClick = { backups.stop() }, modifier = Modifier.testTag("backup-stop")) { Text(tr("Stop")) }
                }
            }
        }
    }
}

/** What's in a backup that's been picked, and what bringing it back means, before it's begun. */
@Composable
private fun RestoreDialog(p: Picked, backups: FullBackups, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val info = p.info
    val problem = when {
        info == null -> tr("This isn't a KoLib backup.")
        backups.engine.tooNew(info) -> tr("This backup was made by a newer KoLib ({0}). Update KoLib, then try again.", info.versionName)
        !backups.roomToRestore(info.bytes) -> backups.notRoomToRestore(info.bytes)
        else -> null
    }
    if (info == null || problem != null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(tr("Can't restore this")) },
            text = { Text(problem.orEmpty()) },
            confirmButton = { TextButton(onClick = onDismiss) { Text(tr("OK")) } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Restore, null) },
        title = { Text(tr("Restore this backup?")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    listOfNotNull(
                        tr("Made {0}", Fmt.dateTime(info.made).orEmpty()),
                        info.versionName.takeIf { it.isNotEmpty() }?.let { tr("KoLib {0}", it) },
                        Fmt.plural(info.books, "book"),
                        Fmt.bytes(context, info.bytes),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(tr("Everything in KoLib now is replaced by what's in the backup."))
                if (!info.models) Text(tr("It has no AI models, so the ones on this device stay."))
                Text(tr("With a big library this can take a while. Keep KoLib open until it's done. You can hide this window and carry on: a bar at the top of the library shows how it's going."))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                backups.restore(p.uri, info)
                onDismiss()
            }, modifier = Modifier.testTag("backup-restore-confirm")) { Text(tr("Restore")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}
