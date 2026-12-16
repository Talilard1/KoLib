package dev.kolib.app.backup

import dev.kolib.app.tr
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What a full backup holds, as its first file says. */
data class BackupInfo(
    /** The KoLib that made it: its version code (to tell one too new to bring back) and its name ("3.7"). */
    val versionCode: Int,
    val versionName: String,
    /** When it was made (ms). */
    val made: Long,
    /** How much it holds, unpacked. */
    val bytes: Long,
    val books: Int,
    /** Whether the AI models are in it. */
    val models: Boolean,
) {
    fun toJson(): String = JSONObject()
        .put("kolib", "backup").put("format", FORMAT).put("versionCode", versionCode).put("versionName", versionName)
        .put("made", made).put("bytes", bytes).put("books", books).put("models", models).toString()

    companion object {
        const val FORMAT = 1

        fun parse(text: String): BackupInfo? = runCatching {
            val o = JSONObject(text)
            if (o.optString("kolib") != "backup" || o.optInt("format") != FORMAT) return null
            BackupInfo(o.getInt("versionCode"), o.optString("versionName"), o.getLong("made"), o.getLong("bytes"), o.optInt("books"), o.optBoolean("models"))
        }.getOrNull()
    }
}

/** Something that can't be backed up or brought back, said as the user is told it. */
class BackupProblem(message: String) : IOException(message)

/**
 * Everything KoLib keeps, in one .zip, and brought back from one: the books and their covers, the library's database
 * (collections, tags, reading), the settings, fonts, chats, the Kobo's copies, everything under the app's own folder
 * but what can be made again (its cache) and, unless asked for, the AI models (big, and downloaded again in a tap).
 *
 * A backup is brought back in two steps. Its files are unpacked beside the app's own ([stage]); then, the next time
 * KoLib starts and before anything is read, they take the place of the app's own ([applyPending]), all at once, so
 * nothing in use is changed under it.
 *
 * [data] is the app's own folder; [work] a folder for the database's copy; [copyDatabase] copies the library's
 * database as it stands to the file it's given (and its log, beside it as "-wal", where it has one).
 */
class FullBackup(
    private val data: File,
    private val work: File,
    private val copyDatabase: (File) -> Unit,
    private val versionCode: Int,
    private val versionName: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** One file to back up: where it goes in the .zip, and where it is now. */
    class Item(val name: String, val file: File)

    /** What a backup would hold, and how big it is. */
    class Plan(val items: List<Item>, val bytes: Long, val modelsBytes: Long)

    /** What would be backed up, with the AI models or not; the database's copy is counted at its size now. */
    fun plan(models: Boolean): Plan {
        val items = mutableListOf<Item>()
        val databases = File(data, "databases")
        databases.listFiles()?.sortedBy { it.name }?.forEach { f ->
            if (!f.isFile || f.name.startsWith(DATABASE) || f.name.endsWith("-journal") || f.name.endsWith("-shm")) return@forEach
            items += Item("databases/${f.name}", f)
        }
        File(data, "shared_prefs").listFiles()?.sortedBy { it.name }?.forEach { f ->
            if (!f.isFile || !f.name.endsWith(".xml")) return@forEach
            // Caught as it's written, Android keeps the last whole copy beside it: that's the one to take.
            val whole = File(f.path + ".bak").takeIf { it.isFile } ?: f
            items += Item("shared_prefs/${f.name}", whole)
        }
        val files = File(data, "files")
        var modelsBytes = 0L
        files.walkTopDown().onEnter { dir ->
            val inModels = dir == File(files, "models")
            if (inModels) modelsBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            !inModels || models
        }.filter { it.isFile }.forEach { f ->
            items += Item("files/" + f.relativeTo(files).invariantSeparatorsPath, f)
        }
        val db = File(databases, DATABASE)
        val dbBytes = (if (db.isFile) db.length() else 0L) + File(db.path + "-wal").let { if (it.isFile) it.length() else 0L }
        return Plan(items, items.sumOf { it.file.length() } + dbBytes, modelsBytes)
    }

    /**
     * Writes a backup to [out], with the AI models or not: [progress] is told how much is done of how much, and
     * [active] is asked between pieces (false: it stops, with a [java.util.concurrent.CancellationException]).
     * [books] is how many books are in the library, to say.
     */
    fun write(out: OutputStream, models: Boolean, books: Int, progress: (Long, Long) -> Unit, active: () -> Boolean = { true }): BackupInfo {
        work.mkdirs()
        val copy = File(work, DATABASE)
        val copyLog = File(copy.path + "-wal")
        copy.delete()
        copyLog.delete()
        try {
            // The database first: a book added while the rest is packed has its files, at worst, and nothing pointing to them.
            if (File(data, "databases/$DATABASE").isFile) copyDatabase(copy)
            val plan = plan(models)
            val items = listOfNotNull(
                copy.takeIf { it.isFile }?.let { Item("databases/$DATABASE", it) },
                copyLog.takeIf { it.isFile && it.length() > 0 }?.let { Item("databases/$DATABASE-wal", it) },
            ) + plan.items
            val total = items.sumOf { it.file.length() }
            val info = BackupInfo(versionCode, versionName, clock(), total, books, models)
            var done = 0L
            val zip = ZipOutputStream(BufferedOutputStream(out, BUFFER))
            zip.setLevel(1)
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(info.toJson().toByteArray())
            zip.closeEntry()
            for (root in ROOTS) {
                zip.putNextEntry(ZipEntry("$root/"))
                zip.closeEntry()
            }
            val buffer = ByteArray(BUFFER)
            for (item in items) {
                if (!active()) throw java.util.concurrent.CancellationException()
                val input = try {
                    FileInputStream(item.file)
                } catch (e: IOException) {
                    // Gone since it was listed (a book deleted meanwhile).
                    continue
                }
                input.use { src ->
                    // What's packed already (books, pictures, models) is only stored: packing it again gains nothing.
                    zip.setLevel(if (item.name.substringAfterLast('.').lowercase() in PACKED) 0 else 1)
                    zip.putNextEntry(ZipEntry(item.name).apply { time = item.file.lastModified() })
                    while (true) {
                        val n = src.read(buffer)
                        if (n < 0) break
                        zip.write(buffer, 0, n)
                        done += n
                        progress(done, maxOf(total, done))
                        if (!active()) throw java.util.concurrent.CancellationException()
                    }
                    zip.closeEntry()
                }
            }
            zip.finish()
            zip.flush()
            return info.copy(bytes = done)
        } finally {
            copy.delete()
            copyLog.delete()
        }
    }

    /** What the backup in [input] holds, from its first file; null if it isn't one of KoLib's backups. */
    fun read(input: InputStream): BackupInfo? = ZipInputStream(BufferedInputStream(input, BUFFER)).use { zip ->
        val first = zip.nextEntry ?: return null
        if (first.name != MANIFEST) return null
        BackupInfo.parse(zip.readBytes().decodeToString())
    }

    /** Whether [info]'s backup can be brought back here: not if a newer KoLib made it. */
    fun tooNew(info: BackupInfo): Boolean = info.versionCode > versionCode

    /**
     * Unpacks the backup in [input] beside the app's own files, ready to take their place the next time KoLib starts
     * ([applyPending]). [progress] and [active] are as for [write]. Nothing is changed if it fails or is stopped.
     */
    fun stage(input: InputStream, progress: (Long, Long) -> Unit, active: () -> Boolean = { true }): BackupInfo {
        val staging = File(data, STAGING)
        staging.deleteRecursively()
        staging.mkdirs()
        val top = staging.canonicalFile
        try {
            var info: BackupInfo? = null
            var done = 0L
            val buffer = ByteArray(BUFFER)
            ZipInputStream(BufferedInputStream(input, BUFFER)).use { zip ->
                val first = zip.nextEntry
                info = first?.takeIf { it.name == MANIFEST }?.let { BackupInfo.parse(zip.readBytes().decodeToString()) }
                val known = info ?: throw BackupProblem(tr("This isn't a KoLib backup."))
                if (tooNew(known)) throw BackupProblem(tr("This backup was made by a newer KoLib ({0}). Update KoLib, then try again.", known.versionName))
                while (true) {
                    if (!active()) throw java.util.concurrent.CancellationException()
                    val entry = zip.nextEntry ?: break
                    val target = targetFor(top, entry.name) ?: continue
                    if (entry.isDirectory) {
                        target.mkdirs()
                        continue
                    }
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { out ->
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            done += n
                            progress(done, maxOf(known.bytes, done))
                            if (!active()) throw java.util.concurrent.CancellationException()
                        }
                        // The settings and the database are on the storage itself before it's said they're ready.
                        if (!entry.name.startsWith("files/")) out.fd.sync()
                    }
                    if (entry.time > 0) target.setLastModified(entry.time)
                }
            }
            val known = info!!
            for (root in ROOTS) File(staging, root).mkdirs()
            File(staging, MANIFEST).writeText(known.toJson())
            FileOutputStream(File(staging, READY)).use { it.write("ready".toByteArray()); it.fd.sync() }
            return known
        } catch (e: Throwable) {
            staging.deleteRecursively()
            throw e
        }
    }

    /** Whether a backup is unpacked and waiting for KoLib to start again. */
    fun pending(): Boolean = File(File(data, STAGING), READY).isFile

    /** Forgets a backup that's unpacked and waiting, so KoLib starts as it is. */
    fun cancelPending() {
        File(data, STAGING).deleteRecursively()
    }

    companion object {
        const val MANIFEST = "kolib-backup.json"
        private const val DATABASE = "library.db"
        private const val STAGING = "restore-pending"
        private const val OLD = "restore-old"
        private const val READY = "READY"
        private const val APPLYING = "APPLYING"
        private const val BUFFER = 64 * 1024

        /** The app's folders a backup holds. */
        val ROOTS = listOf("files", "databases", "shared_prefs")

        /** Kinds of file that are packed already. */
        private val PACKED = setOf(
            "epub", "kepub", "cbz", "cbr", "cb7", "zip", "jpg", "jpeg", "png", "webp", "gif", "pdf", "gguf", "bin", "onnx", "tflite",
            "woff", "woff2", "mp3", "m4a", "ogg", "mp4", "7z", "rar", "gz", "xz", "zst", "traineddata", "docx", "mobi", "azw3",
        )

        /** Where a file of the backup called [name] goes under [top]; null for anything not of the app's folders. */
        internal fun targetFor(top: File, name: String): File? {
            if (name == MANIFEST || name.isEmpty() || name.contains('\\') || name.startsWith("/") || name.contains('\u0000')) return null
            val parts = name.trimEnd('/').split('/')
            if (parts.first() !in ROOTS || parts.any { it.isEmpty() || it == "." || it == ".." }) return null
            val target = File(top, parts.joinToString(File.separator)).canonicalFile
            return target.takeIf { it.path.startsWith(top.path + File.separator) }
        }

        /**
         * Puts an unpacked backup in place of the app's own files, if one is waiting: run as KoLib starts, before
         * anything reads them. Each folder is swapped whole, so it's done at once; the old ones are left to
         * [clearOld]. If KoLib is stopped midway, it carries on from where it was the next time. Returns what was
         * brought back, if anything was.
         */
        fun applyPending(data: File): BackupInfo? {
            val staging = File(data, STAGING)
            if (!staging.isDirectory) return null
            if (!File(staging, READY).isFile) {
                // Unpacking was cut short: nothing of it is used.
                staging.deleteRecursively()
                return null
            }
            val old = File(data, OLD)
            val applying = File(staging, APPLYING)
            if (!applying.isFile) {
                // A previous restore's old files not yet cleared away: they're set aside, to be cleared with these.
                if (old.exists()) old.renameTo(File(data, OLD + "-" + System.nanoTime()))
                old.mkdirs()
                applying.writeText("applying")
            }
            old.mkdirs()
            for (root in ROOTS) {
                val incoming = File(staging, root)
                if (!incoming.exists()) continue
                val live = File(data, root)
                if (live.exists() && !live.renameTo(File(old, root))) throw IOException("Couldn't set aside $root")
                if (!incoming.renameTo(live)) throw IOException("Couldn't put the backup's $root in place")
            }
            val info = File(staging, MANIFEST).takeIf { it.isFile }?.let { BackupInfo.parse(it.readText()) }
            if (info?.models != true) {
                // Backed up without the AI models: the ones here are kept.
                val models = File(data, "files/models")
                val before = File(old, "files/models")
                if (!models.exists() && before.isDirectory) before.renameTo(models)
            }
            // Covers and pages made for the books before are of other books now.
            File(data, "cache").listFiles()?.forEach { it.deleteRecursively() }
            staging.deleteRecursively()
            return info ?: BackupInfo(0, "", 0, 0, 0, false)
        }

        /** Clears away the app's files that a restore took the place of; slow with a big library, so not as KoLib starts. */
        fun clearOld(data: File) {
            if (File(data, STAGING).exists()) return
            data.listFiles { f -> f.name.startsWith(OLD) }?.forEach { it.deleteRecursively() }
        }
    }
}
