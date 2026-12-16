package dev.kolib.app.library

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import dev.kolib.app.convert.BookFormats
import dev.kolib.app.saf.SafTree

/** A book file found in a folder, to add to the library. */
/** A book file found in a folder: [folder] is where it was inside the one chosen ("Saga/Volume 1"), if it wasn't straight in it. */
data class FoundBook(val uri: Uri, val name: String, val size: Long, val folder: String? = null)

/** Looking through a folder for books to add: while it's looked through, what was found, and adding them. */
sealed interface FolderScan {
    /** The folder's name, as people know it: "Download/Books". */
    val folder: String

    data class Looking(override val folder: String, val found: Int) : FolderScan
    data class Found(override val folder: String, val books: List<FoundBook>) : FolderScan
    data class Adding(override val folder: String, val count: Int) : FolderScan
    data class Failed(override val folder: String) : FolderScan
}

/** Finding the books in a folder chosen in Android's folder picker. */
object BookFolders {

    /** [tree]'s name as people know it: the path on the device ("Download/Books"), or the folder's own name. */
    fun nameOf(resolver: ContentResolver, tree: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull().orEmpty()
        // Android's own storage names folders "primary:Download/Books".
        val path = id.substringAfter(':', "").trim('/')
        if (path.isNotEmpty()) return path
        return runCatching { SafTree(resolver, tree).let { it.stat(it.rootDocId)?.name } }.getOrNull()
            ?: id.ifEmpty { tree.lastPathSegment.orEmpty() }
    }

    /**
     * A file in a folder of books that's a book: web pages and notes there are usually something else
     * (a Calibre library's, a download's), so only book files and plain text are taken, and not a
     * read-me or a licence.
     */
    fun looksLikeABook(name: String): Boolean {
        val lower = name.lowercase()
        val ext = lower.substringAfterLast('.', "")
        if (!BookFormats.isBook(lower) || ext in setOf("html", "htm", "xhtml", "md", "markdown")) return false
        return !Regex("""^(read ?me|licen[cs]e|copying|changelog|changes|notes?)\b""").containsMatchIn(lower)
    }

    /**
     * Every book file in [tree] and the folders inside it, apart from hidden ones; [onCount] is told how
     * many have been found so far, as it goes.
     */
    fun find(resolver: ContentResolver, tree: Uri, onCount: (Int) -> Unit = {}): List<FoundBook> {
        val saf = SafTree(resolver, tree)
        val out = ArrayList<FoundBook>()
        // Each folder to look in, how deep it is, and where it is inside the one chosen.
        val folders = ArrayDeque<Triple<String, Int, String?>>()
        folders.add(Triple(saf.rootDocId, 0, null))
        var first = true
        while (folders.isNotEmpty()) {
            val (id, depth, path) = folders.removeFirst()
            // The chosen folder must be readable; one inside it that isn't is passed over.
            val inside = if (first) saf.children(id) else runCatching { saf.children(id) }.getOrDefault(emptyList())
            first = false
            for (e in inside.sortedBy { it.name.lowercase() }) {
                when {
                    e.name.startsWith(".") -> Unit
                    // KoLib's own files, kept in a folder of the person's choosing (perhaps this one): not books to add.
                    e.isDirectory && e.name == dev.kolib.app.storage.FilePlaces.FOLDER_NAME -> Unit
                    e.isDirectory -> if (depth < 12) folders.add(Triple(e.docId, depth + 1, if (path == null) e.name else "$path/${e.name}"))
                    looksLikeABook(e.name) && e.size != 0L -> {
                        out += FoundBook(saf.uriOf(e.docId), e.name, e.size, path)
                        onCount(out.size)
                    }
                }
            }
        }
        return out
    }
}

/**
 * A book's folder names as tags and collections, for books added from a folder: one in "Fantasy/Epic" gets
 * Fantasy and Epic. Folders named after the book itself (its author, its title, Calibre's "Title (12)") aren't
 * taken, so a Calibre library's folders don't turn into tags.
 */
object FolderTags {
    private val calibreBook = Regex("""\s\(\d+\)$""")

    /** The names of the folders in [folder] ("Fantasy/Epic"), apart from ones named after the book. */
    fun names(folder: String?, title: String = "", authors: List<String> = emptyList()): List<String> {
        if (folder == null) return emptyList()
        val book = (authors + title).map(::words).filter { it.isNotEmpty() }.toSet()
        return folder.split('/').map { it.trim() }
            .filter { it.isNotEmpty() && !calibreBook.containsMatchIn(it) && words(it) !in book }
            .distinctBy { it.lowercase() }
    }

    /** [have], with those of [names] it doesn't have (in any capitals) added at the end. */
    fun add(have: List<String>, names: List<String>): List<String> {
        val known = have.mapTo(HashSet()) { it.lowercase() }
        val extra = names.filter { known.add(it.lowercase()) }
        return if (extra.isEmpty()) have else have + extra
    }

    /** A name's words in any order and capitals, so "Sanderson, Brandon" is "Brandon Sanderson". */
    private fun words(name: String): String =
        name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.sorted().joinToString(" ")
}
