package dev.kolib.app.ui.edit

import dev.kolib.app.ai.DetailField
import dev.kolib.app.ai.DetailsAi
import dev.kolib.app.epub.BookMetadata
import dev.kolib.app.epub.Names
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.library.SeriesNumbers
import dev.kolib.app.library.TitleFormat

/**
 * Editing the details of many books at once: what's to change in all of them (a [Plan]), and each book as it will be
 * once it has. Nothing here writes anything: the screen shows the books as they'll be, and saves the ones kept.
 */
object MassEdit {

    /** How a detail changes in every book: left as it is, set to the same thing, added to, taken from, or emptied. */
    enum class Way { LEAVE, SET, ADD, REMOVE, CLEAR }

    /** Where each book's number in its series comes from. */
    enum class Numbering {
        /** The numbers the books have now. */
        LEAVE,
        /** The numbers in their titles ("The Fall (Dust #3)", "03 - The Fall"), where they have one. */
        FROM_TITLES,
        /** 1, 2, 3… in the order they're shown. */
        IN_ORDER,
        /** 1, 2, 3… from the first published; books with no date come last, in the order they're shown. */
        BY_DATE,
        /** As the AI gives them. */
        AI,
    }

    data class Plan(
        val authors: Way = Way.LEAVE,
        val authorNames: List<String> = emptyList(),
        val series: Way = Way.LEAVE,
        val seriesName: String = "",
        val numbering: Numbering = Numbering.LEAVE,
        val firstNumber: Int = 1,
        /** How titles are to look, with the book's number and series in them; null leaves them as they are. */
        val format: TitleFormat? = null,
        /** Numbers already in titles come out of them ("The Fall (Dust #3)" as "The Fall"). */
        val stripNumbers: Boolean = false,
        val tags: Way = Way.LEAVE,
        val tagNames: List<String> = emptyList(),
        val collections: Way = Way.LEAVE,
        val collectionNames: List<String> = emptyList(),
        val publisher: Way = Way.LEAVE,
        val publisherName: String = "",
        val language: Way = Way.LEAVE,
        val languageCode: String = "",
    )

    /** One book as it will be: [meta] and [collections], and whether that's any different from now. */
    data class Result(val book: LibraryBook, val meta: BookMetadata, val collections: List<String>) {
        val changed: Boolean get() = meta != book.meta || collections != book.collections
        val titleChanged: Boolean get() = meta.title != book.meta.title
        val seriesChanged: Boolean get() = meta.series != book.meta.series || meta.seriesIndex != book.meta.seriesIndex
        val authorsChanged: Boolean get() = meta.authors != book.meta.authors
        val tagsAdded: List<String> get() = meta.tags.filter { t -> book.meta.tags.none { it.equals(t, ignoreCase = true) } }
        val tagsTaken: List<String> get() = book.meta.tags.filter { t -> meta.tags.none { it.equals(t, ignoreCase = true) } }
        val collectionsChanged: Boolean get() = collections != book.collections
        /** Publisher, date, language or ISBN. */
        val moreChanged: Boolean get() = meta.publisher != book.meta.publisher || meta.published != book.meta.published ||
            meta.language != book.meta.language || meta.isbn != book.meta.isbn
    }

    /** The series [book] will be in, under [plan]. */
    fun seriesOf(book: LibraryBook, plan: Plan, found: Map<DetailField, DetailsAi.Suggestion>? = null): String? = when (plan.series) {
        // Set with no name yet leaves the series as it is: Remove (CLEAR) is how it's taken away.
        Way.SET -> Names.normalizeSpace(plan.seriesName).ifEmpty { null } ?: book.meta.series?.takeIf { it.isNotBlank() }
        Way.CLEAR -> null
        else -> book.meta.series?.takeIf { it.isNotBlank() }
            ?: found?.get(DetailField.SERIES)?.text?.takeIf { it.isNotBlank() }
    }

    /**
     * Each book's number in its series under [plan], by id. [books]: in the order they're shown. [asked]: the numbers
     * the AI gave. [typed]: numbers typed for particular books, which count over the rest (null: none).
     */
    fun numbers(
        books: List<LibraryBook>, plan: Plan, asked: Map<String, Double> = emptyMap(), typed: Map<String, Double?> = emptyMap(),
        found: Map<String, Map<DetailField, DetailsAi.Suggestion>> = emptyMap(),
    ): Map<String, Double?> {
        fun now(b: LibraryBook): Double? = b.meta.seriesIndex ?: found[b.id]?.get(DetailField.SERIES)?.number
        val first = plan.firstNumber.toDouble()
        // 1, 2, 3… counts the books of each series on their own, and skips books in none (they get no number).
        fun counted(order: (List<IndexedValue<LibraryBook>>) -> List<IndexedValue<LibraryBook>>): Map<String, Double?> {
            val out = HashMap<String, Double?>()
            books.withIndex().groupBy { (_, b) -> seriesOf(b, plan, found[b.id])?.lowercase() }.forEach { (series, list) ->
                if (series == null) list.forEach { (_, b) -> out[b.id] = now(b) }
                else order(list).forEachIndexed { n, (_, b) -> out[b.id] = first + n }
            }
            return out
        }
        val base: Map<String, Double?> = when (plan.numbering) {
            Numbering.LEAVE -> books.associate { it.id to now(it) }
            Numbering.FROM_TITLES -> books.associate { b -> b.id to (SeriesNumbers.inTitle(b.meta.title, b.meta.series ?: seriesOf(b, plan, found[b.id])) ?: now(b)) }
            Numbering.IN_ORDER -> counted { it }
            Numbering.BY_DATE -> counted { list ->
                list.sortedWith(compareBy<IndexedValue<LibraryBook>, String?>(nullsLast()) { it.value.meta.published?.takeIf { p -> p.isNotBlank() } }.thenBy { it.index })
            }
            Numbering.AI -> books.associate { it.id to (asked[it.id] ?: now(it)) }
        }
        return base + typed
    }

    /**
     * [book] as it will be under [plan], numbered [number] in its series; [found]: what the AI found for it, which fills
     * in only what the book (after the plan) has nothing for, and adds to its tags.
     */
    fun apply(book: LibraryBook, plan: Plan, number: Double?, found: Map<DetailField, DetailsAi.Suggestion>? = null): Result {
        val m = book.meta
        val series = seriesOf(book, plan, found)
        val index = if (series == null) null else number
        // A title this format already gave the book ("3 The Fall", "Dust - The Fall") is read back to its own title
        // first, so applying the same format again doesn't put its number or series in twice.
        val own = plan.format?.titleIn(m.title, m.series, m.seriesIndex) ?: m.title
        // A format with a number in it takes the old number out first, so it isn't there twice ("01 03 - The Fall");
        // but only when it puts one back: a book that ends up with no number keeps the one its title has.
        val bare = if (plan.stripNumbers || (plan.format?.hasNumber == true && index != null)) SeriesNumbers.strip(own, m.series ?: series) else own
        val title = Names.normalizeSpace(plan.format?.apply(bare, series, index) ?: bare).ifEmpty { m.title }
        // What the AI found fills in only what's empty, and never what the plan empties on purpose.
        var authors = change(m.authors, plan.authors, plan.authorNames)
        if (authors.isEmpty() && plan.authors != Way.CLEAR) found?.get(DetailField.AUTHORS)?.list?.let { authors = it }
        var tags = change(m.tags, plan.tags, plan.tagNames)
        if (plan.tags == Way.LEAVE || plan.tags == Way.ADD) found?.get(DetailField.TAGS)?.list?.let { tags = change(tags, Way.ADD, it) }
        // Set with nothing typed or picked yet leaves the detail as it is, like Leave: Remove is how it's emptied.
        val publisher = when (plan.publisher) {
            Way.SET -> Names.normalizeSpace(plan.publisherName).ifEmpty { null } ?: m.publisher
            Way.CLEAR -> null
            else -> m.publisher
        }?.takeIf { it.isNotBlank() } ?: found?.get(DetailField.PUBLISHER)?.text?.takeIf { it.isNotBlank() && plan.publisher != Way.CLEAR }
        val language = when (plan.language) {
            Way.SET -> plan.languageCode.trim().ifEmpty { null } ?: m.language
            Way.CLEAR -> null
            else -> m.language
        }?.takeIf { it.isNotBlank() } ?: found?.get(DetailField.LANGUAGE)?.text?.takeIf { it.isNotBlank() && plan.language != Way.CLEAR }
        val meta = m.copy(
            title = title,
            // A title sorted by hand keeps its sort only while the title stays as it was.
            titleSort = if (title == m.title) m.titleSort else null,
            authors = authors,
            authorSorts = m.authorSorts.filterKeys { it in authors },
            series = series,
            seriesIndex = index,
            tags = tags,
            publisher = publisher,
            published = m.published?.takeIf { it.isNotBlank() } ?: found?.get(DetailField.PUBLISHED)?.text?.takeIf { it.isNotBlank() },
            language = language,
            isbn = m.isbn?.takeIf { it.isNotBlank() } ?: found?.get(DetailField.ISBN)?.text?.takeIf { it.isNotBlank() },
        )
        return Result(book, meta, change(book.collections, plan.collections, plan.collectionNames))
    }

    /**
     * [now] changed [way] by [names]; names are matched whatever their capitals, and none is there twice. Set with no
     * names leaves [now] as it is: Remove all (CLEAR) is how a list is emptied.
     */
    fun change(now: List<String>, way: Way, names: List<String>): List<String> {
        val clean = names.map { Names.normalizeSpace(it) }.filter { it.isNotEmpty() }
        return when (way) {
            Way.LEAVE -> now
            Way.SET -> if (clean.isEmpty()) now else clean.distinctBy { it.lowercase() }
            Way.ADD -> (now + clean).distinctBy { it.lowercase() }
            Way.REMOVE -> now.filter { n -> clean.none { it.equals(n, ignoreCase = true) } }
            Way.CLEAR -> emptyList()
        }
    }

    /** The series most of [books] are in, to offer first; null where none is. */
    fun commonSeries(books: List<LibraryBook>): String? =
        books.mapNotNull { it.meta.series?.takeIf { s -> s.isNotBlank() } }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

    /** The books in each series they'll be in under [plan], to ask the AI their numbers: series name to its books. */
    fun bySeries(books: List<LibraryBook>, plan: Plan, found: Map<String, Map<DetailField, DetailsAi.Suggestion>> = emptyMap()): Map<String, List<LibraryBook>> =
        books.groupBy { seriesOf(it, plan, found[it.id]) }.filterKeys { it != null }.mapKeys { it.key!! }
}
