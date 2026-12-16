package dev.kolib.app.backup

import dev.kolib.app.storage.FileMove
import dev.kolib.app.storage.FilePlaces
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
    /** As the backup's first file has it; [names], where given, are where each file in it goes back to (by its name in the backup). */
    fun toJson(names: Map<String, String>? = null): String = JSONObject()
        .put("kolib", "backup").put("format", FORMAT).put("versionCode", versionCode).put("versionName", versionName)
        .put("made", made).put("bytes", bytes).put("books", books).put("models", models)
        .apply { if (names != null) put("names", JSONObject(names as Map<*, *>)) }
        .toString()

    companion object {
        /** 2: files have names anyone can read ("Books/The Iliad - Homer/…"), and the first file says where each goes back. */
        const val FORMAT = 2

        fun parse(text: String): BackupInfo? = runCatching {
            val o = JSONObject(text)
            if (o.optString("kolib") != "backup" || o.optInt("format") !in 1..FORMAT) return null
            BackupInfo(o.getInt("versionCode"), o.optString("versionName"), o.getLong("made"), o.getLong("bytes"), o.optInt("books"), o.optBoolean("models"))
        }.getOrNull()

        /** Where each file in a backup goes back to, by its name in the backup; null where its files have the app's own names (the first 3.7's). */
        fun pathsIn(text: String): Map<String, String>? = runCatching {
            val o = JSONObject(text).optJSONObject("names") ?: return null
            o.keys().asSequence().associateWith { o.getString(it) }
        }.getOrNull()
    }
}

/**
 * A book in the library, as it's named in a backup: its title and who wrote it, whether it's a comic, and the
 * collections it's in (its folder in a backup is the first of them by name).
 */
class BookLabel(val title: String, val authors: List<String>, val comic: Boolean, val collections: List<String> = emptyList())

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
 * database as it stands to the file it's given (and its log, beside it as "-wal", where it has one). [parts] is where
 * the library, the AI models and the like are kept ([FilePlaces]): in the app's own folder, or another place; a backup
 * names them the same either way, and brings them back to where they're kept on the device it's brought back to.
 */
class FullBackup(
    private val data: File,
    private val work: File,
    private val copyDatabase: (File) -> Unit,
    private val versionCode: Int,
    private val versionName: String,
    private val clock: () -> Long = System::currentTimeMillis,
    /** The library's books by id, to name them in a backup and put them in their collections. */
    private val books: () -> Map<String, BookLabel> = { emptyMap() },
    private val parts: File = File(data, "files"),
) {
    /** The library and the like are kept apart from the app's own folder. */
    private val apart: Boolean get() = isApart(data, parts)

    /** One file to back up: where it is in the app's folder ("files/library/…"), and the file itself. */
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
            // Where the files are kept is this device's own (its SD card, its folders).
            if (!f.isFile || !f.name.endsWith(".xml") || f.name == FilePlaces.PREFS_FILE) return@forEach
            // Caught as it's written, Android keeps the last whole copy beside it: that's the one to take.
            val whole = File(f.path + ".bak").takeIf { it.isFile } ?: f
            items += Item("shared_prefs/${f.name}", whole)
        }
        val files = File(data, "files")
        val apart = apart
        var modelsBytes = 0L
        // Under "files/", wherever they're kept: those kept apart are named as if they weren't.
        fun add(dir: File, top: File) {
            dir.walkTopDown().onEnter { d ->
                // Those kept apart are gone through there; and copies on their way somewhere are left out.
                if (d.parentFile == top && (d.name == FileMove.STAGING || (apart && top == files && d.name in FilePlaces.PARTS))) return@onEnter false
                val inModels = d == File(top, "models")
                if (inModels) modelsBytes = d.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                !inModels || models
            }.filter { it.isFile }.forEach { f ->
                items += Item("files/" + f.relativeTo(top).invariantSeparatorsPath, f)
            }
        }
        add(files, files)
        if (apart) FilePlaces.PARTS.forEach { p -> File(parts, p).takeIf { it.isDirectory }?.let { add(it, parts) } }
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
            // Each file by a name anyone can read, opened without KoLib; the first file says where each goes back to.
            val names = readableNames(items.map { it.name }, books())
            var done = 0L
            val zip = ZipOutputStream(BufferedOutputStream(out, BUFFER))
            zip.setLevel(1)
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(info.toJson(names.entries.associate { (path, name) -> name to path }).toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(tr("Read me") + ".txt"))
            zip.write(readMe(info, names.values).toByteArray())
            zip.closeEntry()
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
                    zip.putNextEntry(ZipEntry(names.getValue(item.name)).apply { time = item.file.lastModified() })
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
        // The library and the like, where they're kept apart, are unpacked beside them there.
        val partsStaging = if (apart) File(parts, STAGING) else null
        partsStaging?.deleteRecursively()
        partsStaging?.mkdirs()
        val partsTop = partsStaging?.canonicalFile
        try {
            var info: BackupInfo? = null
            var done = 0L
            val buffer = ByteArray(BUFFER)
            ZipInputStream(BufferedInputStream(input, BUFFER)).use { zip ->
                val first = zip.nextEntry
                val manifest = first?.takeIf { it.name == MANIFEST }?.let { zip.readBytes().decodeToString() }
                info = manifest?.let { BackupInfo.parse(it) }
                val known = info ?: throw BackupProblem(tr("This isn't a KoLib backup."))
                // Where each file goes back to; a backup without them has the app's own names.
                val paths = manifest?.let { BackupInfo.pathsIn(it) }
                if (tooNew(known)) throw BackupProblem(tr("This backup was made by a newer KoLib ({0}). Update KoLib, then try again.", known.versionName))
                while (true) {
                    if (!active()) throw java.util.concurrent.CancellationException()
                    val entry = zip.nextEntry ?: break
                    val path = if (paths == null) entry.name else paths[entry.name] ?: continue
                    // This device's own: where its files are kept.
                    if (path == "shared_prefs/" + FilePlaces.PREFS_FILE) continue
                    val target = targetFor(if (partsTop != null && isPart(path)) partsTop else top, path) ?: continue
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
                        if (!path.startsWith("files/")) out.fd.sync()
                    }
                    if (entry.time > 0) target.setLastModified(entry.time)
                }
            }
            val known = info!!
            for (root in ROOTS) File(staging, root).mkdirs()
            // Each of those kept apart takes the place of what's there (but for the AI models, where it has none).
            if (partsStaging != null) for (p in FilePlaces.PARTS) if (p != "models" || known.models) File(partsStaging, "files/$p").mkdirs()
            File(staging, MANIFEST).writeText(known.toJson())
            FileOutputStream(File(staging, READY)).use { it.write("ready".toByteArray()); it.fd.sync() }
            return known
        } catch (e: Throwable) {
            staging.deleteRecursively()
            partsStaging?.deleteRecursively()
            throw e
        }
    }

    /** Whether a backup is unpacked and waiting for KoLib to start again. */
    fun pending(): Boolean = File(File(data, STAGING), READY).isFile

    /** Forgets a backup that's unpacked and waiting, so KoLib starts as it is. */
    fun cancelPending() {
        File(data, STAGING).deleteRecursively()
        if (apart) File(parts, STAGING).deleteRecursively()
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

        /** A collection's folder and a book's names: at most this long, so a backup unpacks anywhere. */
        private const val MOST = 80
        private val reserved = Regex("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?")

        /** [text] as a file's name: nothing a file name can't have, one line, not too long. */
        internal fun fileName(text: String): String {
            var s = text.replace(": ", " - ").replace('"', '\'')
            s = buildString {
                for (c in s) when {
                    c < ' ' || c == '\u007f' -> append(' ')
                    c == '/' || c == '\\' || c == ':' -> append('-')
                    c in "*?<>|" -> {}
                    else -> append(c)
                }
            }
            s = s.replace(Regex("\\s+"), " ").trim().trimEnd('.', ' ')
            if (s.length > MOST) s = s.take(MOST).trimEnd('.', ' ', '-', ',')
            if (reserved.matches(s)) s = "_$s"
            return s
        }

        /** A book's folder in a backup: "The Iliad - Homer", or just the title where who wrote it isn't known. */
        internal fun bookName(label: BookLabel): String {
            val title = fileName(label.title).ifEmpty { tr("Untitled") }
            val unknown = setOf("unknown", "unknown author", tr("Unknown").lowercase())
            val by = fileName(label.authors.map { it.trim() }.filter { it.isNotEmpty() && it.lowercase() !in unknown }.distinct().joinToString(" & "))
            return fileName(if (by.isNotEmpty()) "$title - $by" else title)
        }

        /** [wanted], or "wanted (2)" and so on where that's [taken] (letters' case aside, as some storage has it). */
        private fun unique(wanted: String, taken: MutableSet<String>): String {
            val dot = wanted.lastIndexOf('.').takeIf { it > wanted.lastIndexOf('/') + 1 } ?: wanted.length
            var name = wanted
            var n = 2
            while (!taken.add(name.lowercase())) name = wanted.substring(0, dot) + " ($n)" + wanted.substring(dot).also { n++ }
            return name
        }

        /** The collection a book's files go in, in a backup: the first it's in by name, so each book is there once. */
        internal fun collectionOf(label: BookLabel): String =
            label.collections.map { fileName(it) }.filter { it.isNotEmpty() }.minWithOrNull(compareBy(String.CASE_INSENSITIVE_ORDER) { it })
                ?: tr("Not in a collection")

        /**
         * The name each file of the app's ([paths], as "files/library/…") has in a backup, one anyone can read: the
         * books in "Books" (and comics in "Comics"), in a folder for each collection, each book named by its title and
         * who wrote it, beside the file it came from, with its cover in the collection's "Covers"; a book in more than
         * one collection is in the first of them by name, and one in none is in "Not in a collection". The fonts, the
         * AI's models and chats, and the Kobo's database backups each have a folder of their own; the rest, each
         * book's reader settings, the library's database and the settings with it, are in "KoLib data".
         */
        internal fun readableNames(paths: List<String>, books: Map<String, BookLabel>): Map<String, String> {
            val data = tr("KoLib data")
            val takenNames = HashSet<String>()
            val named = HashMap<String, Triple<String, String, String>>()
            // A collection's folder, spelt the first way it's met ("Classics" and "classics" are one folder on most storage).
            val spelt = HashMap<String, String>()
            val taken = HashSet<String>()
            val out = LinkedHashMap<String, String>()
            // Each book's name, the same for all its files, and never another's (so the reader settings in KoLib
            // data have a folder each); then where it goes: its collection's folder, under Books or Comics.
            fun placeOf(id: String, label: BookLabel): Triple<String, String, String> = named.getOrPut(id) {
                val top = if (label.comic) tr("Comics") else tr("Books")
                val wanted = bookName(label)
                var name = wanted
                var n = 2
                while (!takenNames.add("$top/$name".lowercase())) name = "$wanted (${n++})"
                val collection = collectionOf(label).let { spelt.getOrPut("$top/$it".lowercase()) { it } }
                Triple(top, "$top/$collection", name)
            }
            for (path in paths) {
                val parts = path.split('/')
                val rest = { from: Int -> parts.drop(from).joinToString("/") }
                val label = if (parts.size >= 4 && parts[0] == "files" && parts[1] == "library") books[parts[2]] else null
                val wanted = when {
                    label != null -> {
                        val (top, folder, name) = placeOf(parts[2], label)
                        val file = parts[3]
                        val ext = file.substringAfter('.', "")
                        when {
                            parts.size > 4 && file == "ocr" -> "$data/$top/$name/" + tr("Text from the pages") + "/" + rest(4)
                            parts.size > 4 -> "$data/$top/$name/" + rest(3)
                            file == "book.epub" -> "$folder/$name.epub"
                            file.startsWith("source.") && ext.equals("epub", true) -> "$folder/" + tr("{0} (original)", name) + ".epub"
                            file.startsWith("source.") -> "$folder/$name.$ext"
                            file == "original.epub" -> "$folder/" + tr("{0} (before your edits)", name) + ".epub"
                            file == "scan.epub" -> "$folder/" + tr("{0} (text from the pages)", name) + ".epub"
                            file == "cover.jpg" -> "$folder/" + tr("Covers") + "/$name.jpg"
                            file.startsWith("original-cover.") -> "$folder/" + tr("Covers") + "/" + tr("{0} (original)", name) + ".$ext"
                            // KoLib's own for the book (where it was left in the reader, and the like).
                            else -> "$data/$top/$name/$file"
                        }
                    }
                    parts.size >= 3 && parts[0] == "files" && parts[1] == "fonts" -> tr("Fonts") + "/" + rest(2)
                    parts.size >= 3 && parts[0] == "files" && parts[1] == "models" -> tr("AI models") + "/" + rest(2)
                    parts.size >= 4 && parts[0] == "files" && parts[1] == "ai" && parts[2] == "chats" -> tr("AI chats") + "/" + rest(3)
                    parts.size >= 3 && parts[0] == "files" && parts[1] == "backups" -> tr("Database backups") + "/" + rest(2)
                    parts.size >= 2 && parts[0] == "databases" -> "$data/" + tr("Library database") + "/" + rest(1)
                    parts.size >= 2 && parts[0] == "shared_prefs" -> "$data/" + tr("Settings") + "/" + rest(1)
                    parts.size >= 2 && parts[0] == "files" -> "$data/" + rest(1)
                    else -> "$data/$path"
                }
                out[path] = unique(wanted, taken)
            }
            return out
        }

        /** What's in a backup, and how to bring it back, for anyone who opens it: its first file but one. */
        internal fun readMe(info: BackupInfo, names: Collection<String>): String {
            val tops = names.mapTo(HashSet()) { it.substringBefore('/') }
            val lines = mutableListOf(
                tr("This is a backup of KoLib {0}, made on {1}.", info.versionName, dev.kolib.app.ui.components.Fmt.dateTime(info.made).orEmpty()),
                "",
                tr("To bring everything back, open KoLib, go to More, then Back up and restore, and tap Restore from a backup."),
                "",
                tr("You can open the books and fonts without KoLib too. What each folder holds:"),
            )
            for ((top, what) in listOf(
                tr("Books") to tr("A folder for each of your collections, with its books named by title and author, and their covers in a Covers folder. A book in more than one collection is in the first of them by name, and books in no collection are in Not in a collection. KoLib puts each book back in all its collections."),
                tr("Comics") to tr("The same, for your comics."),
                tr("Fonts") to tr("The fonts you added to the reader."),
                tr("AI models") to tr("The AI models, if you chose to include them."),
                tr("AI chats") to tr("Your chats with the AI."),
                tr("Database backups") to tr("Copies of the Kobo's library, saved before each change") + ".",
                tr("KoLib data") to tr("KoLib's own files: your collections, reading progress, notes and settings. KoLib needs them to restore this backup."),
            )) if (top in tops) lines += "- $top: $what"
            lines += ""
            lines += tr("Don't move or rename anything in here, so KoLib can restore it.")
            return lines.joinToString("\n") + "\n"
        }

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
        fun applyPending(data: File, parts: File = File(data, "files")): BackupInfo? {
            val staging = File(data, STAGING)
            val apart = isApart(data, parts)
            val partsStaging = File(parts, STAGING)
            if (!staging.isDirectory) {
                if (apart) partsStaging.deleteRecursively()
                return null
            }
            if (!File(staging, READY).isFile) {
                // Unpacking was cut short: nothing of it is used.
                staging.deleteRecursively()
                if (apart) partsStaging.deleteRecursively()
                return null
            }
            // Kept on an SD card that's been taken out: it waits for it.
            if (apart && !parts.isDirectory) return null
            val old = File(data, OLD)
            val partsOld = File(parts, OLD)
            val applying = File(staging, APPLYING)
            if (!applying.isFile) {
                // A previous restore's old files not yet cleared away: they're set aside, to be cleared with these.
                if (old.exists()) old.renameTo(File(data, OLD + "-" + System.nanoTime()))
                if (apart && partsOld.exists()) partsOld.renameTo(File(parts, OLD + "-" + System.nanoTime()))
                old.mkdirs()
                // Where this device keeps its files goes on as it is, in with the backup's settings.
                val place = File(data, "shared_prefs/" + FilePlaces.PREFS_FILE)
                if (place.isFile) place.copyTo(File(staging, "shared_prefs/" + FilePlaces.PREFS_FILE), overwrite = true)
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
            if (apart) {
                // The library and the like, where they're kept apart: each swapped there the same way.
                partsOld.mkdirs()
                for (p in FilePlaces.PARTS) {
                    val incoming = File(partsStaging, "files/$p")
                    if (!incoming.exists()) continue
                    val live = File(parts, p)
                    if (live.exists() && !live.renameTo(File(partsOld, p))) throw IOException("Couldn't set aside $p")
                    if (!incoming.renameTo(live)) throw IOException("Couldn't put the backup's $p in place")
                }
                partsStaging.deleteRecursively()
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
        fun clearOld(data: File, parts: File = File(data, "files")) {
            if (File(data, STAGING).exists()) return
            data.listFiles { f -> f.name.startsWith(OLD) }?.forEach { it.deleteRecursively() }
            if (isApart(data, parts)) parts.listFiles { f -> f.name.startsWith(OLD) }?.forEach { it.deleteRecursively() }
        }

        /** Whether the library and the like ([parts]) are kept apart from the app's own folder ([data]). */
        internal fun isApart(data: File, parts: File): Boolean =
            runCatching { parts.canonicalPath != File(data, "files").canonicalPath }.getOrDefault(parts.absolutePath != File(data, "files").absolutePath)

        /** Whether [path], a file's place in the app's folder ("files/library/…"), is of what may be kept apart. */
        internal fun isPart(path: String): Boolean = path.trimEnd('/').split('/').let { it.size >= 2 && it[0] == "files" && it[1] in FilePlaces.PARTS }
    }
}
