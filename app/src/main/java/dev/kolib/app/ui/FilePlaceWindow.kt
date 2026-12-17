package dev.kolib.app.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.kolib.app.KoLibApp
import dev.kolib.app.RestartActivity
import dev.kolib.app.storage.FilePlace
import dev.kolib.app.storage.FilePlaces
import dev.kolib.app.storage.MoveCheck
import dev.kolib.app.tr
import dev.kolib.app.ui.components.Fmt
import dev.kolib.app.ui.components.FullScreenWindow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** A place picked for KoLib's files: [folder] (and as the folder picker gave it, [uri]) for a folder of the person's choosing. */
private class Picked(val place: FilePlace, val folder: File? = null, val uri: Uri? = null)

/** What the window is asking. */
private sealed interface Asking {
    /** May KoLib use folders (All files access)? Then [picked] is gone on with. */
    class Access(val picked: Picked) : Asking

    /** Move the files ([check]) to [picked]? */
    class Move(val check: MoveCheck.Move, val picked: Picked) : Asking

    /** Use [picked] from now on, with nothing to move ([check])? */
    class Switch(val check: MoveCheck.Switch, val picked: Picked) : Asking

    /** Why it can't be done. */
    class Problem(val text: String) : Asking
}

/**
 * Where KoLib keeps your books (from Settings and Storage): the phone's own storage, as it always has; KoLib's own
 * space on the SD card; or a folder of the person's choosing on any drive (the books folder, say). Choosing another
 * moves them there ([dev.kolib.app.storage.FileMoves]), then KoLib starts again to use it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilePlaceWindow(
    onBack: () -> Unit,
    /** The books folder (Settings), to start the folder picker in, and to offer as it is. */
    booksFolder: Uri? = null,
    /** Books are being sent or saved to the Kobo just now: nothing's moved meanwhile. */
    busy: Boolean = false,
) {
    val context = LocalContext.current
    val app = context.applicationContext as KoLibApp
    val moves = app.fileMoves
    val work by moves.work.collectAsState()
    val scope = rememberCoroutineScope()
    val now = remember { FilePlaces.place(context) }
    val root = remember { FilePlaces.root(context) }
    val card = remember { FilePlaces.sdCard(context) }
    val books = remember(booksFolder) { booksFolder?.let { FilePlaces.pathOf(context, it) } }
    var asking by remember { mutableStateOf<Asking?>(null) }
    var checking by remember { mutableStateOf(false) }
    fun bytes(b: Long) = Fmt.bytes(context, b).orEmpty()

    fun go(p: Picked) {
        if (checking) return
        if (busy || app.filesBusy) {
            asking = Asking.Problem(tr("KoLib is busy just now, sending, downloading or backing up. Try again once that's finished."))
            return
        }
        if (p.place == FilePlace.FOLDER && !FilePlaces.canUseFolders(context)) {
            asking = Asking.Access(p)
            return
        }
        checking = true
        scope.launch {
            val c = moves.check(p.place, p.folder)
            checking = false
            asking = when (c) {
                MoveCheck.Same -> null
                MoveCheck.Inside -> Asking.Problem(tr("That folder is inside KoLib's own files. Choose another folder."))
                MoveCheck.CantWrite -> Asking.Problem(tr("KoLib can't put files there. Choose another place."))
                MoveCheck.FilesThere -> Asking.Problem(tr("There are KoLib files there already, from before. KoLib won't put your books over them. Choose another place, or remove those first."))
                is MoveCheck.NoRoom -> Asking.Problem(tr("There isn't room for it there. It needs about {0}, and there's {1} free. Choose another place, or make room.", bytes(c.needs), bytes(c.free)))
                is MoveCheck.Switch -> Asking.Switch(c, p)
                is MoveCheck.Move -> Asking.Move(c, p)
            }
        }
    }

    fun folder(uri: Uri?) {
        uri ?: return
        val path = FilePlaces.pathOf(context, uri)
        if (path == null) {
            asking = Asking.Problem(tr("KoLib can only use a folder in main storage, on an SD card or on a USB drive. Choose another folder."))
            return
        }
        go(Picked(FilePlace.FOLDER, path, uri))
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder(it) }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val waiting = asking as? Asking.Access
        asking = null
        if (granted && waiting != null) go(waiting.picked)
    }
    // Back from Android's All files access: if it's on now, the folder is gone on with.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val waiting = asking as? Asking.Access
                if (waiting != null && FilePlaces.canUseFolders(context)) {
                    asking = null
                    go(waiting.picked)
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val w = work
    FullScreenWindow(
        tr("Where your books are stored"),
        // Not while they're being moved: Stop stops it.
        onBack = { if (w?.running != true) onBack() },
        modifier = Modifier.testTag("file-place-window"),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
                when {
                    w != null && w.finished -> {
                        Text(
                            if (w.progress.total > 0) tr("Everything's copied. KoLib is starting again…") else tr("KoLib is starting again…"),
                            style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("file-place-restarting"),
                        )
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
                        LaunchedEffect(Unit) {
                            delay(700)
                            val activity = context.activity()
                            if (activity != null) RestartActivity.restart(activity) else Process.killProcess(Process.myPid())
                        }
                    }
                    w != null && w.running -> {
                        Text(tr("Moving your books…"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("file-place-moving"))
                        val d = w.progress
                        if (d.checking || d.total <= 0) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
                        else LinearProgressIndicator(progress = { (d.bytes.toFloat() / d.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
                        if (!d.checking && d.total > 0) {
                            Text(
                                dev.kolib.app.ui.ai.downloadLine(context, d), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        Text(
                            tr("Your books stay where they are until everything's copied. Then KoLib starts again, and clears away the old copies."),
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 16.dp),
                        )
                        OutlinedButton(onClick = { moves.stop() }, modifier = Modifier.padding(top = 16.dp).testTag("file-place-stop")) { Text(tr("Stop")) }
                    }
                    else -> {
                        Text(
                            tr("KoLib stores your books and comics here, with their covers, AI models, dictionaries, fonts and text recognition files. Your library's records and settings always stay in main storage."),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (FilePlaces.away) {
                            Text(
                                awayText(context), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 12.dp).testTag("file-place-away"),
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        PlaceRow(
                            selected = now == FilePlace.PHONE, title = tr("Main storage"),
                            detail = tr("KoLib's own space in main storage. Nothing else can see your books there, and they're removed if you uninstall KoLib."),
                            free = tr("{0} free", bytes(context.filesDir.usableSpace)),
                            tag = "file-place-phone", enabled = !checking,
                            onClick = { go(Picked(FilePlace.PHONE)) },
                        )
                        PlaceRow(
                            selected = now == FilePlace.SD_CARD, title = tr("SD card"),
                            detail = tr("KoLib's own space on the SD card. Nothing else can see your books there, and they're removed if you uninstall KoLib."),
                            free = if (card != null) tr("{0} free", bytes(FilePlaces.freeAt(card))) else tr("There's no SD card in this device."),
                            tag = "file-place-card", enabled = !checking && card != null,
                            onClick = { go(Picked(FilePlace.SD_CARD)) },
                        )
                        PlaceRow(
                            selected = now == FilePlace.FOLDER, title = tr("A folder you choose"),
                            detail = tr("Any folder in main storage, on an SD card or on a USB drive. KoLib makes a folder called KoLib files in it, and your books stay there if you uninstall KoLib."),
                            free = if (now == FilePlace.FOLDER) FilePlaces.folder(context)?.let { f -> tr("Now in {0} · {1} free", folderName(context, f), bytes(FilePlaces.freeAt(root))) } else null,
                            tag = "file-place-folder", enabled = !checking,
                            onClick = { picker.safeLaunch(context, FilePlaces.folderUri(context) ?: booksFolder) { asking = Asking.Problem(it) } },
                        ) {
                            FlowRow(Modifier.padding(start = 40.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (books != null && (now != FilePlace.FOLDER || FilePlaces.folder(context)?.path != books.path)) {
                                    TextButton(onClick = { go(Picked(FilePlace.FOLDER, books, booksFolder)) }, enabled = !checking, modifier = Modifier.testTag("file-place-books-folder")) {
                                        Text(tr("Use my books folder"))
                                    }
                                }
                                TextButton(
                                    onClick = { picker.safeLaunch(context, FilePlaces.folderUri(context) ?: booksFolder) { asking = Asking.Problem(it) } },
                                    enabled = !checking, modifier = Modifier.testTag("file-place-choose"),
                                ) { Text(if (now == FilePlace.FOLDER) tr("Choose another folder") else tr("Choose a folder")) }
                            }
                        }
                        if (checking) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                    }
                }
            }
        }
    }

    w?.error?.let { error ->
        AlertDialog(
            onDismissRequest = { moves.dismiss() },
            text = { Text(error) },
            confirmButton = { TextButton(onClick = { moves.dismiss() }) { Text(tr("OK")) } },
        )
    }
    when (val a = asking) {
        null -> {}
        is Asking.Problem -> AlertDialog(
            onDismissRequest = { asking = null },
            text = { Text(a.text, modifier = Modifier.testTag("file-place-problem")) },
            confirmButton = { TextButton(onClick = { asking = null }) { Text(tr("OK")) } },
        )
        is Asking.Access -> AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(tr("Let KoLib use folders?")) },
            text = {
                Text(
                    if (Build.VERSION.SDK_INT >= 30) tr("To store your books in a folder you choose, KoLib needs Android's All files access. Turn it on for KoLib on the next screen, then come back here.")
                    else tr("To store your books in a folder you choose, KoLib needs to be allowed to use your storage."),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 30) {
                            if (!openAllFilesAccess(context)) asking = Asking.Problem(tr("Couldn't open Android's settings for it."))
                        } else {
                            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        }
                    },
                    modifier = Modifier.testTag("file-place-access"),
                ) { Text(if (Build.VERSION.SDK_INT >= 30) tr("Open settings") else tr("Allow")) }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(tr("Cancel")) } },
        )
        is Asking.Move -> AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(tr("Move your books?")) },
            text = {
                Text(
                    tr("KoLib will copy {0} to {1}, where there's {2} free.", bytes(a.check.size.bytes), placeLabel(context, a.picked), bytes(a.check.free)) + " " +
                        tr("Then it starts again, and clears away the old copies. You can stop it at any time before then, and nothing is changed."),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        asking = null
                        moves.start(a.check, a.picked.place, a.picked.folder, a.picked.uri)
                    },
                    modifier = Modifier.testTag("file-place-move"),
                ) { Text(tr("Move")) }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(tr("Cancel")) } },
        )
        is Asking.Switch -> AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(tr("Change where your books are stored?")) },
            text = {
                val first = if (FilePlaces.away) tr("KoLib can't reach its files where they are now, so it can't move them.") else tr("There's nothing to move yet.")
                val then = if (a.check.filesThere) tr("KoLib will use the KoLib files already in {0} from now on, and start again.", placeLabel(context, a.picked))
                else tr("KoLib will use {0} for your books from now on, and start again.", placeLabel(context, a.picked))
                Text("$first $then")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        asking = null
                        moves.switch(a.picked.place, a.picked.folder, a.picked.uri)
                    },
                    modifier = Modifier.testTag("file-place-switch"),
                ) { Text(tr("Change")) }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(tr("Cancel")) } },
        )
    }
}

/** One place for the files: chosen or not, its name, what it is, how much is free there, and [more] under it. */
@Composable
private fun PlaceRow(
    selected: Boolean,
    title: String,
    detail: String,
    free: String?,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
    more: @Composable () -> Unit = {},
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    ) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).padding(end = 16.dp, top = 4.dp, bottom = 4.dp).testTag(tag),
                verticalAlignment = Alignment.Top,
            ) {
                RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, style = MaterialTheme.typography.titleSmall)
                        if (selected) {
                            Spacer(Modifier.width(8.dp))
                            Text(tr("In use"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                    if (free != null) Text(free, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
            more()
        }
    }
}

/** The place, to say where the files would go: "the SD card", or the folder by name. */
private fun placeLabel(context: Context, p: Picked): String = when (p.place) {
    FilePlace.PHONE -> tr("the phone's own storage")
    FilePlace.SD_CARD -> tr("the SD card")
    FilePlace.FOLDER -> p.folder?.let { folderName(context, it) } ?: tr("a folder you choose")
}

/** A folder on a drive, as people know it, to go in a sentence: "the Books folder on SanDisk SD card", or just the drive. */
internal fun folderName(context: Context, folder: File): String {
    val sm = context.getSystemService(StorageManager::class.java)
    val volume = runCatching { sm?.getStorageVolume(folder) }.getOrNull()
    val drive = runCatching { volume?.getDescription(context) }.getOrNull()
    val top: File? = if (volume == null) null else if (Build.VERSION.SDK_INT >= 30) volume.directory else if (volume.isPrimary) {
        @Suppress("DEPRECATION")
        Environment.getExternalStorageDirectory()
    } else volume.uuid?.let { File("/storage/$it") }
    val inside = top?.let { runCatching { folder.relativeTo(it).invariantSeparatorsPath }.getOrNull() }?.takeIf { !it.startsWith("..") }
    return when {
        drive == null || inside == null -> folder.path
        inside.isEmpty() -> drive
        else -> tr("the {0} folder on {1}", inside, drive)
    }
}

/** Where KoLib keeps its books and files now, by name: "Main storage", "SD card", or the folder. */
internal fun filePlaceName(context: Context): String = when (FilePlaces.place(context)) {
    FilePlace.PHONE -> tr("Main storage")
    FilePlace.SD_CARD -> tr("SD card")
    FilePlace.FOLDER -> FilePlaces.folder(context)?.let { folderName(context, it).replaceFirstChar { c -> c.uppercase() } } ?: tr("A folder you choose")
}

/** Why the files can't be got at where they are, and what to do. */
internal fun awayText(context: Context): String = when (FilePlaces.place(context)) {
    FilePlace.SD_CARD -> tr("Your books are on the SD card, but KoLib can't find them there. Put the card back in, then tap Look again.")
    else -> {
        val where = FilePlaces.folder(context)?.let { folderName(context, it) } ?: ""
        if (!FilePlaces.canUseFolders(context)) tr("Your books are in {0}, but KoLib isn't allowed to use that folder now. Turn on All files access for KoLib, then tap Look again.", where)
        else tr("Your books are in {0}, but KoLib can't find them there. If they're on a drive that's been taken out, plug it back in, then tap Look again.", where)
    }
} + " " + tr("Nothing is synced with your Kobo or other devices until they're found.")

/**
 * Said as KoLib opens when its files can't be got at where they're kept ([FilePlaces.away]): the SD card's out, or the
 * folder's out of reach. Look again starts KoLib again; [onChange] opens [FilePlaceWindow].
 */
@Composable
fun FilesAwayDialog(onDismiss: () -> Unit, onChange: () -> Unit) {
    val context = LocalContext.current
    val noAccess = FilePlaces.place(context) == FilePlace.FOLDER && !FilePlaces.canUseFolders(context)
    // Back from turning All files access on: KoLib starts again to use the folder.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, noAccess) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && noAccess && FilePlaces.canUseFolders(context)) context.activity()?.let { RestartActivity.restart(it) }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Your books can't be found")) },
        text = { Text(awayText(context), modifier = Modifier.testTag("files-away")) },
        confirmButton = {
            if (noAccess) {
                TextButton(onClick = { openAllFilesAccess(context) }, modifier = Modifier.testTag("files-away-access")) { Text(tr("Turn on")) }
            } else {
                TextButton(onClick = { context.activity()?.let { RestartActivity.restart(it) } }, modifier = Modifier.testTag("files-away-again")) { Text(tr("Look again")) }
            }
        },
        dismissButton = { TextButton(onClick = onChange, modifier = Modifier.testTag("files-away-change")) { Text(tr("Change")) } },
    )
}

/** Opens Android's All files access for KoLib (Android 11 on); false if it couldn't. */
private fun openAllFilesAccess(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 30) return false
    val mine = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
    val all = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
    for (intent in listOf(mine, all)) {
        try {
            context.startActivity(intent.apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            return true
        } catch (e: ActivityNotFoundException) {
        } catch (e: SecurityException) {
        }
    }
    return false
}

/** Opens Android's folder picker, starting at [start]; [onProblem] is told if the device has none. */
private fun androidx.activity.compose.ManagedActivityResultLauncher<Uri?, Uri?>.safeLaunch(context: Context, start: Uri?, onProblem: (String) -> Unit) {
    try {
        launch(start)
    } catch (e: ActivityNotFoundException) {
        onProblem(tr("This device has no file picker."))
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is android.content.ContextWrapper -> baseContext.activity()
    else -> null
}
