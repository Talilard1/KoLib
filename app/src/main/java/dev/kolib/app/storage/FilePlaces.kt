package dev.kolib.app.storage

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.io.File

/** Where KoLib keeps its books and their files. */
enum class FilePlace {
    /** The phone's own storage, where only KoLib can get at them (as it always has). */
    PHONE,

    /** KoLib's own space on the SD card. */
    SD_CARD,

    /** A folder of the person's choosing, on any drive: in a folder of KoLib's inside it. */
    FOLDER,
}

/**
 * Where KoLib's files go: the library (books, comics, their covers), the AI models and dictionaries, fonts, text
 * recognition's languages and the database backups ([PARTS]). The rest (the library's records, the settings, chats,
 * the log) stays in the phone's own storage, which is always there, even with the SD card taken out.
 *
 * The place is read once, as KoLib starts; it's changed by moving the files ([FileMove]) and starting KoLib again.
 */
object FilePlaces {
    /** The folders of KoLib's that go where it's told, by their names in its own storage. */
    val PARTS = listOf("library", "models", "dictionaries", "fonts", "ocr", "backups")

    /** KoLib's folder in a folder of the person's choosing. */
    const val FOLDER_NAME = "KoLib files"

    /** Keeps the covers in [FOLDER_NAME] out of the phone's gallery. */
    const val NO_MEDIA = ".nomedia"

    private const val PREFS = "file_place"
    private const val PLACE = "place"
    private const val FOLDER = "folder"
    private const val FOLDER_URI = "folder_uri"
    private const val MOVED_FROM = "moved_from"
    private const val CARD = "card"

    /** Where the files are, as KoLib started (by the app's own folder, which tests change). */
    @Volatile
    private var started: Pair<String, File>? = null

    /**
     * Set as KoLib starts: the files can't be got at where they are (the SD card is out, or KoLib may no longer use
     * the folder). Nothing is synced then, so nothing is taken for gone.
     */
    @Volatile
    var away: Boolean = false

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The settings file the place is kept in: a backup leaves it out, and bringing one back keeps this device's. */
    const val PREFS_FILE = "$PREFS.xml"

    fun place(context: Context): FilePlace =
        prefs(context).getString(PLACE, null)?.let { runCatching { FilePlace.valueOf(it) }.getOrNull() } ?: FilePlace.PHONE

    /** The folder chosen to keep the files in (the one [FOLDER_NAME] is in), when that's where they are. */
    fun folder(context: Context): File? = prefs(context).getString(FOLDER, null)?.let(::File)

    /** The folder as Android's folder picker gave it, to start the picker there the next time. */
    fun folderUri(context: Context): Uri? = prefs(context).getString(FOLDER_URI, null)?.let(Uri::parse)

    /** Where KoLib's files are, as it was when KoLib started. */
    fun root(context: Context): File {
        val key = context.filesDir.path
        started?.let { (k, r) -> if (k == key) return r }
        return rootFor(context, place(context), folder(context)).also { started = key to it }
    }

    /** Where the files would be, in [place] ([folder], for a folder of the person's choosing). */
    fun rootFor(context: Context, place: FilePlace, folder: File?): File = when (place) {
        FilePlace.PHONE -> context.filesDir
        // The card they were moved to, even with another card in its place (or none): then there's nothing there, and KoLib says so.
        FilePlace.SD_CARD -> prefs(context).getString(CARD, null)?.let(::File) ?: sdCard(context) ?: context.filesDir
        FilePlace.FOLDER -> folder?.let { File(it, FOLDER_NAME) } ?: context.filesDir
    }

    /** Forgets where the files were found, so it's worked out again (after a move; tests). */
    fun forget() {
        started = null
        away = false
    }

    /** KoLib's own space on the SD card, if there's one in the device. */
    fun sdCard(context: Context): File? =
        runCatching { context.getExternalFilesDirs(null).toList() }.getOrDefault(emptyList()).drop(1).firstOrNull { f ->
            f != null && runCatching {
                Environment.isExternalStorageRemovable(f) && Environment.getExternalStorageState(f) == Environment.MEDIA_MOUNTED
            }.getOrDefault(false)
        }

    /** Whether the files can be got at where they are: not with the SD card taken out, or the folder out of reach. */
    fun reachable(context: Context): Boolean {
        if (place(context) == FilePlace.PHONE) return true
        val r = root(context)
        return r.isDirectory && r.canWrite() && (place(context) != FilePlace.FOLDER || canUseFolders(context))
    }

    /** The free space where [dir] is, or would be: a folder not made yet counts the space of the nearest one above it. */
    fun freeAt(dir: File): Long {
        var d: File? = dir
        while (d != null && !d.exists()) d = d.parentFile
        return d?.usableSpace ?: 0L
    }

    /** Set only by tests, in place of asking Android whether KoLib has All files access. */
    internal var foldersAllowed: Boolean? = null

    /** Whether KoLib may keep files in a folder of the person's choosing: Android's "All files access" (before Android 11, storage). */
    fun canUseFolders(context: Context): Boolean =
        foldersAllowed ?: if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /**
     * The folder on the device that [tree], a folder chosen in Android's folder picker, is: on the phone's own
     * storage ("primary:Books") or a card or drive ("1234-ABCD:Books"); null for anything that isn't a folder on a
     * drive (a cloud's, say).
     */
    fun pathOf(context: Context, tree: Uri): File? {
        if (tree.authority != "com.android.externalstorage.documents") return null
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return null
        val volume = id.substringBefore(':', "")
        val path = id.substringAfter(':', "").trim('/')
        val top = if (volume.equals("primary", ignoreCase = true)) {
            @Suppress("DEPRECATION")
            Environment.getExternalStorageDirectory()
        } else {
            volumeDir(context, volume) ?: File("/storage/$volume")
        }
        return if (path.isEmpty()) top else File(top, path)
    }

    private fun volumeDir(context: Context, uuid: String): File? {
        if (Build.VERSION.SDK_INT < 30) return null
        val sm = context.getSystemService(StorageManager::class.java) ?: return null
        return sm.storageVolumes.firstOrNull { it.uuid.equals(uuid, ignoreCase = true) }?.directory
    }

    /**
     * Notes the new place, once the files have been copied there ([FileMove.copy]): KoLib uses it from its next start
     * ([settle]). Where they were ([from]) is noted too, so what's left there is cleared away then; null when nothing
     * was moved (there was nothing to move, or the files there are used as they are).
     */
    fun change(context: Context, place: FilePlace, folder: File?, folderUri: Uri?, from: File?) {
        val e = prefs(context).edit().putString(PLACE, place.name)
        if (from != null) e.putString(MOVED_FROM, from.path) else e.remove(MOVED_FROM)
        if (place == FilePlace.FOLDER && folder != null) e.putString(FOLDER, folder.path).putString(FOLDER_URI, folderUri?.toString())
        else e.remove(FOLDER).remove(FOLDER_URI)
        if (place == FilePlace.SD_CARD) e.putString(CARD, sdCard(context)?.path) else e.remove(CARD)
        e.commit()
        started = null
    }

    /**
     * As KoLib starts, before anything reads its files: copies waiting where they were moved to are put in place
     * ([FileMove.settle]), and [away] is worked out. Returns the place they were moved from, if what's left there is
     * to be cleared away ([clearMovedFrom]); never while anything's in doubt.
     */
    fun settle(context: Context): File? {
        started = null
        val here = root(context)
        away = !reachable(context)
        if (away) return null
        FileMove.settle(here)
        if (place(context) == FilePlace.FOLDER) runCatching { File(here, NO_MEDIA).createNewFile() }
        val from = prefs(context).getString(MOVED_FROM, null)?.let(::File) ?: return null
        if (from.canonicalPath == here.canonicalPath) return null
        // The library came over, or there was none to come.
        val library = File(here, "library")
        if (!library.isDirectory && File(from, "library").walkTopDown().any { it.isFile }) return null
        return from
    }

    /** Clears away what's left where the files were moved from, out of the way of starting. */
    fun clearMovedFrom(context: Context, from: File) {
        FileMove.clear(from)
        prefs(context).edit().remove(MOVED_FROM).apply()
    }
}
