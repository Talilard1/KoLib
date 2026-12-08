package dev.kolib.app.library

import dev.kolib.app.epub.ChapterOps
import dev.kolib.app.epub.EpubText
import dev.kolib.app.log.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Sections (chapters, title pages, contents pages…) copied out of books in the text editor, to put into others. Kept
 * in the app's own files, so they stay through restarts and updates until they're deleted. Each is a folder: the
 * page, the files it uses (pictures, style sheets, fonts), and what it is.
 */
class CopiedSections(private val dir: File) {

    /** A copied section as the list of them shows it. */
    data class Item(
        val id: String,
        val title: String,
        /** The book it was copied from. */
        val fromBook: String,
        val copiedAt: Long,
        val words: Int,
        val pictures: Int,
        /** It's a contents page: it can be made to list the chapters of the book it goes into. */
        val isContents: Boolean,
    )

    private val _items = MutableStateFlow<List<Item>>(emptyList())

    /** Newest first. */
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    init {
        refresh()
    }

    private fun refresh() {
        _items.value = dir.listFiles()?.filter { it.isDirectory && !it.name.endsWith(".part") }
            ?.mapNotNull { f -> runCatching { readItem(f) }.getOrNull() }
            ?.sortedByDescending { it.copiedAt }.orEmpty()
    }

    private fun readItem(folder: File): Item? {
        val o = JSONObject(File(folder, SECTION).takeIf { it.isFile }?.readText() ?: return null)
        return Item(
            id = folder.name,
            title = o.optString("title"),
            fromBook = o.optString("book"),
            copiedAt = o.optLong("copied"),
            words = o.optInt("words"),
            pictures = o.optInt("pictures"),
            isContents = o.optBoolean("contents"),
        )
    }

    /** Keeps [page], copied from the book called [fromBook]. */
    @Synchronized
    fun add(page: ChapterOps.CopiedPage, fromBook: String): Item {
        dir.mkdirs()
        val now = System.currentTimeMillis()
        var id = "s$now"
        var n = 2
        while (File(dir, id).exists()) id = "s$now-${n++}"
        val part = File(dir, "$id.part")
        part.deleteRecursively()
        part.mkdirs()
        File(part, PAGE).writeText(page.text)
        page.files.forEachIndexed { i, f -> File(part, "file-$i").writeBytes(f.bytes) }
        val o = JSONObject()
            .put("title", page.title)
            .put("book", fromBook)
            .put("path", page.path)
            .put("copied", now)
            .put("words", runCatching { EpubText.countWords(EpubText.plainText(page.text)) }.getOrDefault(0))
            .put("pictures", page.files.count { it.mediaType.startsWith("image/") })
            .put("contents", page.isContents)
            .put("files", JSONArray().apply { page.files.forEachIndexed { i, f -> put(JSONObject().put("path", f.path).put("type", f.mediaType).put("file", "file-$i")) } })
            .put("levels", JSONObject().apply { page.levels.forEach { (k, v) -> put(k, v) } })
        File(part, SECTION).writeText(o.toString())
        val folder = File(dir, id)
        if (!part.renameTo(folder)) {
            part.deleteRecursively()
            throw java.io.IOException("Couldn't keep the copied section.")
        }
        refresh()
        AppLog.i("Copied", "Copied “${page.title}” from “$fromBook”, with ${page.files.size} file(s).")
        return _items.value.first { it.id == id }
    }

    /** The section kept as [id], ready to put into a book. */
    fun load(id: String): ChapterOps.CopiedPage? = runCatching {
        val folder = File(dir, id)
        val o = JSONObject(File(folder, SECTION).readText())
        val files = o.optJSONArray("files")?.let { a ->
            List(a.length()) { i -> a.getJSONObject(i) }.map { f ->
                ChapterOps.CopiedFile(f.getString("path"), f.getString("type"), File(folder, f.getString("file")).readBytes())
            }
        }.orEmpty()
        val levels = o.optJSONObject("levels")?.let { l -> l.keys().asSequence().associateWith { l.getInt(it) } }.orEmpty()
        ChapterOps.CopiedPage(o.optString("title"), o.optString("path"), File(folder, PAGE).readText(), files, levels, o.optBoolean("contents"))
    }.onFailure { AppLog.e("Copied", "The copied section $id couldn't be read", it) }.getOrNull()

    @Synchronized
    fun delete(id: String) {
        if (!isId(id)) return
        File(dir, id).deleteRecursively()
        // Remembered, so a sync doesn't bring it back from another device, and takes it off that one too.
        saveGone(gone() + (id to System.currentTimeMillis()))
        refresh()
    }

    // ---- with the user's other devices (Sync) -------------------------------------------------------------------

    /** What's here (by id, with when it was copied), and what was deleted here or on another device (by id, with when). */
    @Synchronized
    fun summary(): JSONObject = JSONObject()
        .put("have", JSONArray().apply { _items.value.forEach { put(JSONObject().put("id", it.id).put("at", it.copiedAt)) } })
        .put("gone", JSONArray().apply { gone().forEach { (id, at) -> put(JSONObject().put("id", id).put("at", at)) } })

    /** Ones deleted on another device ([deleted]: by id, with when): they go here too. How many there were here. */
    @Synchronized
    fun forget(deleted: Map<String, Long>): Int {
        val known = gone()
        val fresh = deleted.filterKeys { isId(it) && it !in known }
        if (fresh.isEmpty()) return 0
        val here = _items.value.map { it.id }.toSet()
        var n = 0
        for (id in fresh.keys) {
            File(dir, id).deleteRecursively()
            if (id in here) n++
        }
        saveGone(known + fresh)
        refresh()
        if (n > 0) AppLog.i("Copied", "$n copied section(s) deleted on another device were deleted here too.")
        return n
    }

    /** The files of the section kept as [id] (by name), to send another device; null if it isn't here. */
    fun filesOf(id: String): List<Pair<String, ByteArray>>? {
        if (!isId(id)) return null
        val folder = File(dir, id)
        val files = folder.listFiles()?.filter { it.isFile }?.takeIf { list -> list.any { it.name == SECTION } && list.any { it.name == PAGE } } ?: return null
        return files.map { it.name to it.readBytes() }
    }

    /**
     * A section sent from another device, its files in [files], kept as [id]: unless it's here already or was deleted here.
     * Returns whether it was kept.
     */
    @Synchronized
    fun take(id: String, files: File): Boolean {
        if (!isId(id) || id in gone() || File(dir, id).exists()) return false
        val sent = files.listFiles()?.filter { it.isFile }.orEmpty()
        if (sent.none { it.name == SECTION } || sent.none { it.name == PAGE }) return false
        runCatching { JSONObject(File(files, SECTION).readText()) }.getOrNull() ?: return false
        dir.mkdirs()
        val part = File(dir, "$id.part")
        part.deleteRecursively()
        part.mkdirs()
        sent.forEach { it.copyTo(File(part, it.name), overwrite = true) }
        if (!part.renameTo(File(dir, id))) {
            part.deleteRecursively()
            return false
        }
        refresh()
        AppLog.i("Copied", "Took a copied section from another device.")
        return true
    }

    /** Deleted ones, by id, with when; kept for a year, which is plenty for every device to have synced since. */
    private fun gone(): Map<String, Long> = runCatching {
        val o = JSONObject(File(dir, GONE).readText())
        val since = System.currentTimeMillis() - 365L * 24 * 60 * 60 * 1000
        o.keys().asSequence().associateWith { o.getLong(it) }.filterValues { it > since }
    }.getOrDefault(emptyMap())

    private fun saveGone(gone: Map<String, Long>) {
        dir.mkdirs()
        File(dir, GONE).writeText(JSONObject().apply { gone.forEach { (id, at) -> put(id, at) } }.toString())
    }

    /** A name of a section's folder: one this keeps, not a way out of its folder. */
    private fun isId(id: String): Boolean =
        id.isNotEmpty() && !id.contains('/') && !id.contains('\\') && !id.contains("..") && !id.endsWith(".part") && id != GONE

    private companion object {
        const val SECTION = "section.json"
        const val PAGE = "page.xhtml"
        /** The deleted ones, beside the sections' folders. */
        const val GONE = "deleted.json"
    }
}
