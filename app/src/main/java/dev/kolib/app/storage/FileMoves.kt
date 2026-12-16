package dev.kolib.app.storage

import android.content.Context
import android.net.Uri
import android.os.Process
import dev.kolib.app.KoLibApp
import dev.kolib.app.ai.AiDownload
import dev.kolib.app.ai.DownloadSpeed
import dev.kolib.app.backup.BackupService
import dev.kolib.app.log.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** KoLib's files being moved to another place, and how far it's got. */
data class MoveWork(
    val to: FilePlace,
    /** How much is copied of how much, how fast and how long it has left. */
    val progress: AiDownload,
    /** Copied, and the new place noted: KoLib starts again to use it. */
    val finished: Boolean = false,
    /** Why it didn't work, as the user is told. */
    val error: String? = null,
) {
    val running: Boolean get() = !finished && error == null
}

/** What moving KoLib's files to a place would be, worked out before it's asked ([FileMoves.check]). */
sealed interface MoveCheck {
    /** It's where they are now. */
    data object Same : MoveCheck

    /** The folder is in KoLib's own files, or they're in it. */
    data object Inside : MoveCheck

    /** KoLib can't put files there. */
    data object CantWrite : MoveCheck

    /** There are KoLib files there already, from before, and files here to move: a move won't go over them. */
    data object FilesThere : MoveCheck

    /** There isn't room there: [needs] bytes, and [free]. */
    data class NoRoom(val needs: Long, val free: Long) : MoveCheck

    /**
     * Nothing to move (there's nothing here, or KoLib can't get at where they are now): KoLib just uses the place from
     * now on, with what's there already, if anything ([filesThere]).
     */
    data class Switch(val to: File, val filesThere: Boolean) : MoveCheck

    /** They can be moved: [size] of them, with [free] there. */
    data class Move(val from: File, val to: File, val size: FileMove.Size, val free: Long) : MoveCheck
}

/**
 * Moving KoLib's files to another place ([FileMove]), with how far it's got for the window it's shown in: the
 * library is held still meanwhile, and KoLib is kept running in the background ([BackupService]). Once they're
 * copied, the new place is noted and KoLib starts again to use it; the old copies are cleared away then.
 */
class FileMoves(private val app: KoLibApp) {
    private val _work = MutableStateFlow<MoveWork?>(null)
    val work: StateFlow<MoveWork?> = _work.asStateFlow()

    private var job: Job? = null

    /** What moving the files to [place] ([folder], the folder chosen to keep them in) would be. */
    suspend fun check(place: FilePlace, folder: File?): MoveCheck = withContext(Dispatchers.IO) { check(app, place, folder) }

    /** Moves the files as [check] found they could be ([move]), to [place] ([folder], as picked: [folderUri]). */
    fun start(move: MoveCheck.Move, place: FilePlace, folder: File?, folderUri: Uri?) {
        if (job?.isActive == true) return
        _work.value = MoveWork(place, AiDownload(0, move.size.bytes, checking = true))
        BackupService.start(app)
        job = app.appScope.launch(Dispatchers.IO) {
            try {
                val speed = DownloadSpeed()
                var shown = 0L
                app.library.heldStill {
                    FileMove(move.from, move.to).copy(
                        progress = { done, total ->
                            val now = System.currentTimeMillis()
                            if (now - shown >= 200 || done >= total) {
                                shown = now
                                _work.value = MoveWork(place, AiDownload(done, total, speed = speed.add(now, done)))
                            }
                        },
                        active = { isActive },
                    )
                    FilePlaces.change(app, place, folder, folderUri, move.from)
                }
                AppLog.i("Storage", "Copied ${move.size.files} file(s), ${move.size.bytes} bytes, to ${place.name}: KoLib starts again to use them")
                _work.value = MoveWork(place, AiDownload(move.size.bytes, move.size.bytes), finished = true)
                // Out of sight, KoLib isn't started again there and then: it's stopped, and uses them the next time it opens.
                if (!app.inFront) Process.killProcess(Process.myPid())
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException || e is java.util.concurrent.CancellationException) {
                    AppLog.i("Storage", "Moving KoLib's files was stopped; nothing was changed")
                    _work.value = null
                } else {
                    AppLog.w("Storage", "Couldn't move KoLib's files; nothing was changed", e)
                    val full = generateSequence(e) { it.cause }.any { it.message?.contains("ENOSPC") == true || it.message?.contains("No space left") == true }
                    _work.value = MoveWork(
                        place, AiDownload(0, 0),
                        error = if (full) dev.kolib.app.tr("It ran out of room there. Nothing was changed.")
                        else dev.kolib.app.tr("Couldn't copy your files there. Nothing was changed."),
                    )
                }
            }
        }
    }

    /** Uses [place] from now on without moving anything (there's nothing to move, see [MoveCheck.Switch]). */
    fun switch(place: FilePlace, folder: File?, folderUri: Uri?) {
        // Made now, so that it's there to be found as KoLib starts again.
        FilePlaces.rootFor(app, place, folder).mkdirs()
        FilePlaces.change(app, place, folder, folderUri, from = null)
        AppLog.i("Storage", "KoLib uses ${place.name} for its files from now on (nothing to move)")
        _work.value = MoveWork(place, AiDownload(0, 0), finished = true)
    }

    /** Stops the move: nothing is changed. */
    fun stop() {
        job?.cancel()
        _work.value = null
    }

    /** What's been said of a move that didn't work has been seen. */
    fun dismiss() {
        if (_work.value?.error != null) _work.value = null
    }

    companion object {
        /** Room left over there, beyond the files. */
        const val MARGIN = 64L * 1024 * 1024

        fun of(context: Context): FileMoves = (context.applicationContext as KoLibApp).fileMoves

        /** As [FileMoves.check], from [context] (tests call it as it is). */
        fun check(context: Context, place: FilePlace, folder: File?): MoveCheck {
            val from = FilePlaces.root(context)
            val now = FilePlaces.place(context)
            if (place == now && (place != FilePlace.FOLDER || folder?.canonicalPath == FilePlaces.folder(context)?.canonicalPath)) return MoveCheck.Same
            if (place == FilePlace.SD_CARD && FilePlaces.sdCard(context) == null) return MoveCheck.CantWrite
            val to = FilePlaces.rootFor(context, place, folder)
            val a = from.canonicalPath
            val b = to.canonicalPath
            if (a == b) return MoveCheck.Same
            if (b.startsWith("$a/") || a.startsWith("$b/")) return MoveCheck.Inside
            if (!canWrite(to)) return MoveCheck.CantWrite
            val move = FileMove(from, to)
            val size = if (FilePlaces.away) FileMove.Size(0, 0) else move.size()
            val there = move.filesThere()
            if (size.files == 0) return MoveCheck.Switch(to, there)
            if (there) return MoveCheck.FilesThere
            val free = FilePlaces.freeAt(to)
            if (free < size.bytes + MARGIN) return MoveCheck.NoRoom(size.bytes + MARGIN, free)
            return MoveCheck.Move(from, to, size, free)
        }

        /** Whether KoLib can put files in [dir] (made if it isn't there, and taken away again if it's still empty). */
        private fun canWrite(dir: File): Boolean {
            val made = !dir.exists()
            return try {
                if (!dir.mkdirs() && !dir.isDirectory) return false
                val probe = File(dir, ".kolib-check")
                probe.writeText("ok")
                probe.delete()
            } catch (e: Exception) {
                false
            } finally {
                if (made && dir.list()?.isEmpty() == true) dir.delete()
            }
        }
    }
}
