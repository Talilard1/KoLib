package dev.kolib.app.library

/**
 * Changes to a book's collections made from the Collections tab and the library: putting books in one, renaming one
 * and deleting one. Names match whatever their capitals, as everywhere else in KoLib. Each returns the book's new
 * collections, or null when the change leaves them as they are.
 */
object CollectionEdits {

    private fun key(name: String) = name.trim().lowercase()

    /**
     * How [name] is spelt: as a collection the app knows already ([known], the library's and the Kobo's), in whatever
     * capitals it has there, so the books go into that one, or as typed (trimmed) when it's a new one.
     */
    fun spelling(name: String, known: List<String>): String {
        val k = key(name)
        return known.firstOrNull { key(it) == k }?.trim() ?: name.trim()
    }

    /** [have] with [name] added at the end, or null when it's there already. */
    fun add(have: List<String>, name: String): List<String>? {
        val k = key(name)
        if (k.isEmpty() || have.any { key(it) == k }) return null
        return have + name.trim()
    }

    /**
     * [have] with the collection [old] called [new] instead, in the place it had. When the book is in [new] already
     * (two collections become one), it's there once. Null when the book isn't in [old], or the name is the same.
     */
    fun rename(have: List<String>, old: String, new: String): List<String>? {
        val oldKey = key(old)
        val newName = new.trim()
        if (newName.isEmpty() || have.none { key(it) == oldKey }) return null
        val out = ArrayList<String>(have.size)
        val seen = HashSet<String>()
        for (c in have) {
            val name = if (key(c) == oldKey) newName else c.trim()
            if (seen.add(key(name))) out += name
        }
        return out.takeIf { it != have }
    }

    /** [have] without the collections [names], or null when it's in none of them. */
    fun remove(have: List<String>, names: Collection<String>): List<String>? {
        val keys = names.mapTo(HashSet()) { key(it) }
        if (have.none { key(it) in keys }) return null
        return have.filter { key(it) !in keys }
    }

    /** The books in any of the collections [names]. */
    fun booksIn(books: List<LibraryBook>, names: Collection<String>): List<LibraryBook> {
        val keys = names.mapTo(HashSet()) { key(it) }
        return books.filter { b -> b.collections.any { key(it) in keys } }
    }

    /**
     * What's wrong with [name] as a new name for a collection, or null if it can be used. Blank names can't, nor the
     * names the Kobo keeps for itself.
     */
    fun problem(name: String): Problem? = when {
        name.isBlank() -> Problem.EMPTY
        key(name) in reserved -> Problem.KOBO_OWN
        else -> null
    }

    enum class Problem { EMPTY, KOBO_OWN }

    /** Names the Kobo keeps for itself (its wish list and shortlist), as KoboSync has them. */
    private val reserved = setOf("wishlist", "shortlist")
}
