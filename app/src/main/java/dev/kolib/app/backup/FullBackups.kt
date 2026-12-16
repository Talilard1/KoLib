package dev.kolib.app.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import dev.kolib.app.BuildConfig
import dev.kolib.app.KoLibApp
import dev.kolib.app.ai.AiDownload
import dev.kolib.app.ai.DownloadSpeed
import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import dev.kolib.app.ui.components.Fmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** A backup being made or brought back, and how far it's got. */
data class BackupWork(
    /** Bringing one back, rather than making one. */
    val restoring: Boolean,
    /** The backup's file, by name. */
    val name: String,
    /** How much is done of how much, how fast and how long it has left; [AiDownload.checking] while it's starting. */
    val progress: AiDownload,
    /** Done: saved, or (bringing one back) unpacked and waiting for KoLib to restart. */
    val finished: Boolean = false,
    /** Why it didn't work, as the user is told. */
    val error: String? = null,
) {
    val running: Boolean get() = !finished && error == null
}

/**
 * Making a full backup of KoLib, and bringing one back ([FullBackup]), with how far it's got for the window and the
 * bar at the top of the library: it goes on whatever is on the screen, and with KoLib out of sight ([BackupService]).
 */
class FullBackups(private val app: KoLibApp) {
    val engine = FullBackup(
        data = app.dataDir,
        work = File(app.cacheDir, "full-backup"),
        copyDatabase = { app.library.copyDatabase(it) },
        versionCode = BuildConfig.VERSION_CODE,
        versionName = BuildConfig.VERSION_NAME,
        books = {
            // A backup started before the library has been read still names each book, and puts it in its collection.
            if (!app.library.loaded) kotlinx.coroutines.runBlocking { app.library.load() }
            app.library.books.value.associate { it.id to BookLabel(it.title, it.meta.authors, it.isComic, it.collections) }
        },
        parts = dev.kolib.app.storage.FilePlaces.root(app),
    )

    private val _work = MutableStateFlow<BackupWork?>(if (engine.pending()) BackupWork(true, "", AiDownload(1, 1), finished = true) else null)
    val work: StateFlow<BackupWork?> = _work.asStateFlow()

    /** The backup window is showing (it's hidden while the work goes on, and shown again from the bar). */
    val windowOpen = MutableStateFlow(false)

    /** It shows as a popup over the library, as Send to Kobo does, rather than as a screen of its own (from More). */
    val popup = MutableStateFlow(false)

    /** Shows the backup window: as a popup when it's opened from the library, or as a screen of its own. */
    fun openWindow(popup: Boolean) {
        this.popup.value = popup
        windowOpen.value = true
    }

    /** The backup brought back as KoLib started, to say so; null once said. */
    val restored = MutableStateFlow<BackupInfo?>(null)

    private var job: Job? = null

    /** What a backup would hold now, with the AI models or not. */
    suspend fun plan(models: Boolean): FullBackup.Plan = withContext(Dispatchers.IO) { engine.plan(models) }

    /** What's in the backup at [uri]; null if it isn't one of KoLib's. */
    suspend fun read(uri: Uri): BackupInfo? = withContext(Dispatchers.IO) {
        runCatching { app.contentResolver.openInputStream(uri)?.use { engine.read(it) } }.getOrNull()
    }

    /** Room on the device for a backup of [bytes] to be unpacked, beside what's there now. */
    fun roomToRestore(bytes: Long): Boolean {
        val parts = dev.kolib.app.storage.FilePlaces.root(app)
        // Kept apart, the books and the like go there, and the rest (records, settings: far smaller) here.
        if (FullBackup.isApart(app.dataDir, parts)) return parts.usableSpace >= bytes + MARGIN && app.dataDir.usableSpace >= 2 * MARGIN
        return app.dataDir.usableSpace >= bytes + MARGIN
    }

    /** Free room where a backup's books would go. */
    fun freeHere(): Long = dev.kolib.app.storage.FilePlaces.root(app).usableSpace

    /** Makes a backup at [uri] (a file just made for it), with the AI models or not. */
    fun backUp(uri: Uri, models: Boolean) {
        if (job?.isActive == true) return
        val name = displayName(uri)
        _work.value = BackupWork(false, name, AiDownload(0, 0, checking = true))
        BackupService.start(app)
        job = app.appScope.launch(Dispatchers.IO) {
            var kept = false
            try {
                val plan = engine.plan(models)
                val pfd = runCatching { app.contentResolver.openFileDescriptor(uri, "wt") }.getOrNull()
                    ?: app.contentResolver.openFileDescriptor(uri, "w") ?: throw IOException("Couldn't open the file")
                pfd.use { fd ->
                    // How much room there is where it's going, where that can be told (not of every place files go).
                    val free = runCatching { Os.fstatvfs(fd.fileDescriptor).let { it.f_bavail * it.f_frsize } }.getOrNull()?.takeIf { it > 0 }
                    if (free != null && free < plan.bytes + MARGIN) {
                        val needs = Fmt.bytes(app, plan.bytes).orEmpty()
                        val has = Fmt.bytes(app, free).orEmpty()
                        throw BackupProblem(tr("There isn't room for it there. It needs about {0}, and there's {1} free. Choose another place, or make room.", needs, has))
                    }
                    val progress = Progress(false, name)
                    val info = FileOutputStream(fd.fileDescriptor).use { out ->
                        engine.write(out, models, app.library.books.value.size, progress::update, active = { isActive }).also { out.flush() }
                    }
                    kept = true
                    AppLog.i("Backup", "Backed up ${info.books} book(s), ${info.bytes} bytes${if (models) ", with the AI models" else ""}")
                    _work.value = BackupWork(false, name, AiDownload(info.bytes, info.bytes), finished = true)
                }
            } catch (e: Throwable) {
                failed(false, name, e)
            } finally {
                if (!kept) runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }
            }
        }
    }

    /** Unpacks the backup at [uri] ([info] says what's in it), to take the place of everything here when KoLib restarts. */
    fun restore(uri: Uri, info: BackupInfo) {
        if (job?.isActive == true) return
        val name = displayName(uri)
        _work.value = BackupWork(true, name, AiDownload(0, info.bytes, checking = true))
        BackupService.start(app)
        job = app.appScope.launch(Dispatchers.IO) {
            try {
                if (!roomToRestore(info.bytes)) throw BackupProblem(notRoomToRestore(info.bytes))
                val progress = Progress(true, name)
                val input = app.contentResolver.openInputStream(uri) ?: throw IOException("Couldn't open the file")
                val got = input.use { engine.stage(it, progress::update, active = { isActive }) }
                AppLog.i("Backup", "Unpacked a backup of ${got.books} book(s), ${got.bytes} bytes, made by ${got.versionName}: it's put in place at the next start")
                _work.value = BackupWork(true, name, AiDownload(got.bytes, got.bytes), finished = true)
            } catch (e: Throwable) {
                failed(true, name, e)
            }
        }
    }

    fun notRoomToRestore(bytes: Long): String {
        val needs = Fmt.bytes(app, bytes + MARGIN).orEmpty()
        val has = Fmt.bytes(app, freeHere()).orEmpty()
        return tr("There isn't room on this device. It needs about {0}, and there's {1} free.", needs, has)
    }

    private fun failed(restoring: Boolean, name: String, e: Throwable) {
        if (e is kotlinx.coroutines.CancellationException || e is java.util.concurrent.CancellationException) {
            AppLog.i("Backup", if (restoring) "Restoring a backup was stopped" else "Backing up was stopped")
            _work.value = null
            return
        }
        AppLog.w("Backup", if (restoring) "Couldn't restore the backup" else "Couldn't back up", e)
        val full = generateSequence(e) { it.cause }.any { (it as? ErrnoException)?.errno == OsConstants.ENOSPC || it.message?.contains("ENOSPC") == true || it.message?.contains("No space left") == true }
        val message = when {
            e is BackupProblem -> e.message
            full && restoring -> tr("This device ran out of room. Nothing was changed.")
            full -> tr("There wasn't room for it there. Choose another place, or make room.")
            restoring -> tr("Couldn't read the backup. Nothing was changed.")
            else -> tr("Couldn't save the backup there.")
        }
        _work.value = BackupWork(restoring, name, AiDownload(0, 0), error = message)
    }

    /** Stops what's being done: nothing of it is kept. */
    fun stop() {
        job?.cancel()
        if (_work.value?.restoring == true && _work.value?.finished == true) engine.cancelPending()
        _work.value = null
    }

    /** What's been said of the last backup (saved, or what went wrong) has been seen. */
    fun dismiss() {
        val w = _work.value ?: return
        if (!w.running && !(w.restoring && w.finished)) _work.value = null
    }

    private fun displayName(uri: Uri): String =
        runCatching { dev.kolib.app.ui.ai.displayName(app, uri) }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "backup.zip"

    /** Passes how far it's got on, a few times a second, with its speed. */
    private inner class Progress(private val restoring: Boolean, private val name: String) {
        private val speed = DownloadSpeed()
        private var shown = 0L

        fun update(done: Long, total: Long) {
            val now = System.currentTimeMillis()
            if (now - shown < 200 && done < total) return
            shown = now
            _work.value = BackupWork(restoring, name, AiDownload(done, total, speed = speed.add(now, done)))
        }
    }

    companion object {
        /** Room kept spare, besides the backup itself. */
        const val MARGIN = 64L * 1024 * 1024

        /** The file name a new backup is offered under: "KoLib backup 2026-12-16.zip". */
        fun suggestedName(): String = "KoLib backup ${java.time.LocalDate.now()}.zip"

        fun of(context: Context): FullBackups = (context.applicationContext as KoLibApp).fullBackups
    }
}
