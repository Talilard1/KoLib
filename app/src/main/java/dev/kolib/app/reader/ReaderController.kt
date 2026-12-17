package dev.kolib.app.reader

import dev.kolib.app.tr
import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.kolib.app.epub.BookFiles
import dev.kolib.app.epub.EpubFileFiles
import dev.kolib.app.epub.BookStructure
import dev.kolib.app.epub.Chapter
import dev.kolib.app.epub.ChapterOps
import dev.kolib.app.epub.ChapterOpenings
import dev.kolib.app.epub.EpubText
import dev.kolib.app.epub.FindReplace
import dev.kolib.app.epub.TocNode
import dev.kolib.app.log.AppLog
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** A footnote to show over the page. */
data class ReaderNote(val html: String, val href: String)

/** One place a search found. */
data class ReaderHit(val chapterIndex: Int, val chapter: String, val before: String, val text: String, val after: String, val target: String)

/**
 * The reader's side of a book being read: which chapter is open in the WebView, where in it the reader
 * is, and everything the reading screen can ask for. reader.js does the paging; this keeps the place.
 */
class ReaderController(
    val files: BookFiles,
    val structure: BookStructure,
    val bookTitle: String,
    private val language: String?,
    private val store: ReaderStore?,
    initialSettings: ReaderSettings,
    private val assets: android.content.res.AssetManager,
    /** For quotes shared from the book. */
    val bookAuthor: String? = null,
    /** What the book says it's about (its description, as plain words), for the chat to know. */
    val bookDescription: String? = null,
    /** The book's number in its series, if it has one: a title starting with it has it there to sort by. */
    private val bookSeriesIndex: Double? = null,
    /** The series the book is in, if it's in one: for the AI to name where a story's set when the book hasn't yet. */
    val bookSeries: String? = null,
    /**
     * How the Kobo shares this book out between its chapters, when the Kobo has a place in it: how far through
     * the book is then counted as the Kobo counts it, so the two say the same.
     */
    private val koboSpans: List<dev.kolib.app.kobo.KoboChapterSpan> = emptyList(),
    /** Counts the time this book is read for, and the pages and words read in it (see [ReadingSession]). */
    val session: ReadingSession? = null,
) {
    /** The book's language, for looking words up in the right Wikipedia. */
    val bookLanguage: String? get() = language

    val chapters = structure.chapters
    val toc: List<TocNode> = structure.toc
    private val server = BookServer(assets, files).apply {
        transform = { path, text -> joined(path, text) }
        picture = { path, bytes -> turnedPicture(path, bytes) }
    }
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var chapterIndex by mutableStateOf(0)
        private set
    var page by mutableStateOf(0)
        private set
    var pages by mutableStateOf(1)
        private set
    /**
     * The pages of text in the chapter: one a screen, or with two side by side, up to twice the screens
     * (the last can have text on its left-hand page only). Pages are numbered by these, each on its own.
     */
    var chapterPages by mutableStateOf(1)
        private set
    /** Where the pages' text sits on screen, as the page last laid it out (null until it has). */
    var frame by mutableStateOf<PageFrame?>(null)
        private set
    /** The chapter on screen is only a picture (a cover, a plate), with no headings over it. */
    var picturePage by mutableStateOf(false)
        private set
    /**
     * Two pages side by side, the blank pages on screen before the chapter's first: one when the chapter is a
     * single page (an epigraph, a dedication), which goes on the right as in a printed book.
     */
    var blankBefore by mutableStateOf(0)
        private set
    /**
     * The chapter is a page a printed book doesn't number (a dedication, an epigraph or other quote, a map or
     * plate): no headings over it, not even its number.
     */
    var displayPage by mutableStateOf(false)
        private set
    /** The camera's cutouts in the screen: what's round the page keeps clear of them. */
    var cutouts by mutableStateOf(Cutouts.NONE)
        private set
    var chapterProgress by mutableStateOf(0f)
        private set
    var loading by mutableStateOf(true)
        private set
    var controlsVisible by mutableStateOf(false)
    /** A tap in the middle of the page doesn't bring up the controls: the reading setup isn't up to them yet. */
    var menuLocked = false
    /**
     * A chapter's first page is given its heading like any other page: for the reading setup, where the
     * headings are being chosen and there's no other page to show them on.
     */
    var headsOnOpenings by mutableStateOf(false)
    var note by mutableStateOf<ReaderNote?>(null)
    var image by mutableStateOf<String?>(null)

    /** A picture held down on the page (its address), for what can be done with it: open, share or save it. */
    var heldImage by mutableStateOf<String?>(null)

    /** Pictures opened from the list of the book's pictures, to go through left and right: the list as shown, and where it opened. */
    data class Browse(val pictures: List<BookPicture>, val start: Int)

    /** The list of the book's pictures being gone through full screen, if it is. */
    var browsing by mutableStateOf<Browse?>(null)

    /** Which of [browsing]'s pictures is shown. */
    var browsedTo by mutableStateOf(0)
    var externalLink by mutableStateOf<String?>(null)
    /**
     * Where the reader was before following a link or going to a chapter from the contents (or a search's find), to go
     * back to: offered over the page for a moment, and with the controls' button as after moving with the progress
     * bar (see [barReturn]).
     */
    var jumpedFrom by mutableStateOf<ReaderPosition?>(null)
    /** Page turns since the jump (landing is the first): with the next, the way back over the page goes. */
    private var movesSinceJump = 0
    private var reportedChapter = -1

    private fun jumpedFrom(p: ReaderPosition) {
        jumpedFrom = p
        movesSinceJump = 0
        // The controls' button goes back there too, once the one over the page has gone.
        barReturn = p
        barReturnPage = bookPage?.let { layoutKey to it }
    }
    // Everything the saved state is loaded into is declared before the init block that loads it.
    var bookmarks by mutableStateOf<List<ReaderPosition>>(emptyList())
        private set
    var position by mutableStateOf<ReaderPosition?>(null)
        private set
    /** Highlights and notes in this book. */
    var annotations by mutableStateOf<List<Annotation>>(emptyList())
        private set
    /** At the very end of the book. */
    var atEnd by mutableStateOf(false)
        private set
    var settings by mutableStateOf(initialSettings)
        private set

    /** Draws Curl and Fade turns over the page, when the page is on screen. */
    var turner: PageTurner? = null
    /** Two pages side by side on screen. */
    var spread by mutableStateOf(false)
        private set
    /** The chapter on screen is laid out for scrolling (pages are then screenfuls). */
    var scrolledHere by mutableStateOf(false)
        private set
    /** Text is selected in the page (a drag then moves the selection rather than turning). */
    @Volatile
    var selecting = false
        private set

    /** Something is shown over the page, so a turn isn't animated. */
    val somethingOver: Boolean
        get() = controlsVisible || note != null || image != null || externalLink != null || atEnd ||
            openAnnotation != null || editingNote != null || lookUpText != null

    /** There's a chapter to go on to that way. */
    fun canMove(dir: Int): Boolean = nextLinear(chapterIndex, dir) != null

    /** The reader as a page turn sees it. */
    val turnPages: TurnPages = object : TurnPages {
        override val pageTurn get() = if (settings.scrolling) PageTurn.SLIDE else settings.pageTurn
        override val spread get() = this@ReaderController.spread
        override val selecting get() = this@ReaderController.selecting
        override val blocked get() = loading || somethingOver
        override val page get() = this@ReaderController.page
        override val pages get() = this@ReaderController.pages
        // As shaded on screen, for the paper drawn in a turn.
        override val paper get() = settings.theme.bg.toInt().let { c ->
            val f = 1f - settings.dim
            android.graphics.Color.rgb((android.graphics.Color.red(c) * f).toInt(), (android.graphics.Color.green(c) * f).toInt(), (android.graphics.Color.blue(c) * f).toInt())
        }
        override fun canMove(dir: Int) = this@ReaderController.canMove(dir)
        override fun turnPageNow(dir: Int, done: (Boolean) -> Unit) = this@ReaderController.turnPageNow(dir, done)
        override fun openChapter(dir: Int) = if (dir > 0) nextChapter() else previousChapter(atItsEnd = true)
        override fun askForTurn(dir: Int) = if (dir > 0) nextPage() else previousPage()
    }

    /** Moves the page on (or back) at once, without the page's own animation. */
    fun turnPageNow(dir: Int, done: (Boolean) -> Unit) {
        val v = webView
        if (v == null) {
            done(false)
            return
        }
        main.post {
            try {
                v.evaluateJavascript("KLR.turnNow($dir)") { r ->
                    // Where the page is now comes back with it: taken in at once, so the headings and the
                    // page number are this page's before a turn copies it.
                    val moved = r != null && r != "false" && r != "null"
                    if (moved && r != "true") runCatching { org.json.JSONTokener(r).nextValue() as String }.getOrNull()?.let { update(it) }
                    done(moved)
                }
            } catch (e: Exception) {
                done(false)
            }
        }
    }

    @Volatile
    private var startJson: String = "{}"
    /** What the next chapter opened is told, for tests. */
    internal val startState: String get() = startJson
    private var webView: WebView? = null
    private var saveJob: Job? = null

    /** How much text each chapter has, for working out pages not laid out yet. */
    private var weights: FloatArray = FloatArray(chapters.size) { 1f }

    /**
     * Each chapter's share of the book, for progress through it: how much text it has, or, for a book the Kobo has
     * a place in, the share the Kobo gives it (so the two show the same percentage).
     */
    private var shares: FloatArray = FloatArray(chapters.size) { 1f }
    private var shareTotal = chapters.size.toFloat()

    /** The chapters' lengths have been counted. */
    private var lengthsKnown by mutableStateOf(false)
    /**
     * How many pages each chapter came to when it was laid out, at the present text size, page size and
     * the rest ([layoutKey] says which): a chapter not laid out yet is worked out from its length.
     */
    private val laidOutPages = mutableStateMapOf<Int, Int>()
    private var layoutKey = ""

    val chapter get() = chapters.getOrNull(chapterIndex)

    val bookProgress: Float
        get() {
            if (chapters.isEmpty()) return 0f
            var before = 0f
            for (i in 0 until chapterIndex) before += shares[i]
            return ((before + shares.getOrElse(chapterIndex) { 0f } * chapterProgress) / shareTotal).coerceIn(0f, 1f)
        }

    /** Minutes left in the chapter, at the speed the reader has been reading (an ordinary one until that's known). */
    val minutesLeftInChapter: Int
        get() = (chapterWords.getOrElse(chapterIndex) { 0 } * (1f - chapterProgress) / wordsPerMinute).toInt()

    /** The speed the time left is reckoned at, in words a minute. */
    val wordsPerMinute: Float get() = session?.wordsPerMinute ?: WORDS_PER_MINUTE

    /** Words from here to the end of the chapter; null until the book's words have been counted. */
    val wordsLeftInChapter: Int?
        get() = if (!wordsCounted) null else (chapterWords.getOrElse(chapterIndex) { 0 } * (1f - chapterProgress)).toInt()

    /** Words from here to the end of the book. */
    val wordsLeftInBook: Int?
        get() = wordsLeftInChapter?.let { here -> here + (chapterIndex + 1 until chapterWords.size).sumOf { chapterWords[it] } }

    /** Words in the chapter after this one, if there is one. */
    val wordsInNextChapter: Int?
        get() = if (!wordsCounted) null else chapterWords.getOrNull(chapterIndex + 1)

    /** The name of the chapter after this one. */
    val nextChapterTitle: String? get() = if (chapterIndex + 1 < chapters.size) titleOf(chapterIndex + 1).takeIf { it.isNotBlank() } else null

    /** Where the reader last was, for the reading that's counted: the chapter, the page, and the words of the book before there. */
    private var readAt: Triple<Int, Int, Float>? = null

    /** Tells [session] of a page turned, with the words that were on it: a page or so on is reading; further is a jump, and back is going back. */
    private fun countReading() {
        val s = session ?: return
        val words = (0 until chapterIndex.coerceAtMost(chapterWords.size)).sumOf { chapterWords[it] } + chapterWords.getOrElse(chapterIndex) { 0 } * chapterProgress
        val was = readAt
        readAt = Triple(chapterIndex, page, words)
        if (was == null) return
        val on = words - was.third
        val turned = was.first != chapterIndex || was.second != page
        if (!turned && !(scrolledHere && kotlin.math.abs(on) >= 1f)) return
        val forward = wordsCounted && on > 0f && on <= MOST_WORDS_A_TURN
        s.moved(pages = if (turned && (forward || !wordsCounted)) 1 else 0, words = if (forward) on.toInt() else 0)
    }

    private var chapterWords = IntArray(chapters.size)
    /** [chapterWords] are counted (a moment before [lengthsKnown]: the openings are found from them first). */
    @Volatile
    private var wordsCounted = false

    /** The chapter's words have been counted (so the time left in it means something). */
    val chapterWordsKnown: Boolean get() = chapterWords.getOrElse(chapterIndex) { 0 } > 0

    /** Bookmarks and highlights deleted, and which have been on a Kobo: kept with the book (see ReaderState). */
    private var deletedMarks: Map<String, Long> = emptyMap()
    private var koboMarks: JSONObject? = null

    /**
     * Read past the pages before the book's chapters (its cover, title page, contents and the like), now or before:
     * only then is it being read, and shows how far.
     */
    private var readPastFront = false

    init {
        store?.load()?.let { s ->
            annotations = s.annotations
            // In the book's order (another device's or the Kobo's may have come in any order).
            bookmarks = s.bookmarks.sortedWith(compareBy({ b -> chapters.indexOfFirst { it.path == b.path }.let { if (it < 0) Int.MAX_VALUE else it } }, { it.progress }))
            position = s.position
            deletedMarks = s.deleted
            koboMarks = s.kobo
        }
        // Left past the pages before its chapters, it's being read, wherever it goes now.
        readPastFront = position?.pastFront == true
        scope.launch {
            val stamp = java.util.zip.CRC32()
            // Read and counted away from the screen: a long book's words take a moment to count.
            val (words, lengths) = withContext(Dispatchers.IO) {
                val counted = chapters.map { c ->
                    val text = runCatching { files.text(c.path) }.getOrNull()
                    stamp.update((c.path + "\u0000" + text.orEmpty()).toByteArray())
                    text?.let { runCatching { EpubText.plainText(it) }.getOrNull() }.orEmpty()
                }
                counted.map { EpubText.countWords(it) }.toIntArray() to counted.map { maxOf(1f, it.length.toFloat()) }.toFloatArray()
            }
            textStamp = stamp.value.toString(16)
            chapterWords = words
            wordsCounted = true
            weights = lengths
            val kobo = runCatching { dev.kolib.app.kobo.KoboPlaces.shares(chapters, koboSpans, weights) }.getOrNull()
            if (kobo != null) AppLog.i("Reader", "Counting how far through the book as the Kobo does, from its ${koboSpans.size} chapters.")
            else if (koboSpans.isNotEmpty()) AppLog.i("Reader", "The Kobo's chapters don't match this copy of the book; counting how far through it from its text.")
            shares = kobo ?: weights.copyOf()
            shareTotal = shares.sum().takeIf { it > 0f } ?: 1f
            findOpenings()
            lengthsKnown = true
            findSidewaysPictures()
        }
    }

    // ---- pages through the whole book -----------------------------------------------------------

    /** Pages in each chapter, and in the book. */
    class BookPages(val counts: IntArray) {
        val total: Int = counts.sum().coerceAtLeast(1)
        fun before(i: Int): Int {
            var n = 0
            for (j in 0 until i.coerceAtMost(counts.size)) n += counts[j]
            return n
        }
    }

    /**
     * Pages through the whole book at the present text size and page size: every chapter counted (see
     * [ChapterCounter]), so a page has the same number however the reader got to it. Null while they're
     * being counted (no number rather than one that changes). Without a counter (or if counting failed),
     * worked out from the chapters laid out so far.
     */
    val bookPages: BookPages?
        get() {
            if (chapters.isEmpty()) return null
            // Counted (or kept from before): there straight away, before the chapters' lengths are.
            exactPages()?.let { return BookPages(it) }
            if (!lengthsKnown) return null
            if (counter != null && !countFailed) return null
            val perPage = textPerPage() ?: return null
            return BookPages(IntArray(chapters.size) { i ->
                if (isKnownJoined(i)) 0
                else laidOutPages[i] ?: ceil(textWithOpening(i) / perPage).toInt().coerceAtLeast(1)
            })
        }

    /**
     * While the pages are being counted, about how many the book has: the chapters counted so far as they were
     * counted, the rest from how much text they have. Rounded, as it's only a guess; null with nothing to go on yet.
     */
    val pagesEstimate: Int?
        get() {
            if (!countingPages || chapters.isEmpty() || !lengthsKnown || exactPages() != null) return null
            val perPage = textPerPage() ?: return null
            val done = countedSoFar?.takeIf { it.size == chapters.size }
            val upTo = if (done != null) countedUpTo.coerceAtMost(chapters.size) else 0
            var total = 0
            for (i in chapters.indices) {
                total += when {
                    done != null && i < upTo -> done[i]
                    isKnownJoined(i) -> 0
                    else -> laidOutPages[i] ?: ceil(textWithOpening(i) / perPage).toInt().coerceAtLeast(1)
                }
            }
            return roughly(total)
        }

    /** Each chapter's pages as counted, for the layout on screen; null if they're not all counted for it. */
    private fun exactPages(): IntArray? = counted?.takeIf { countedKey == layoutKey && it.size == chapters.size }

    /** Pages on a screen: two side by side, or one. */
    val perScreen: Int get() = if (spread && !scrolledHere) 2 else 1

    /** The first page with text on screen, in the chapter (0 is its first). */
    val firstShown: Int get() = (page * perScreen - blankBefore).coerceIn(0, (chapterPages - 1).coerceAtLeast(0))

    /** The last page on screen, in the chapter: the same as [firstShown] unless two show and the right-hand one has text. */
    val lastShown: Int get() = (page * perScreen + perScreen - 1 - blankBefore).coerceIn(firstShown, (chapterPages - 1).coerceAtLeast(0))

    /** The page showing (the left-hand one, with two side by side), counted through the whole book (the first is 1). */
    val bookPage: Int?
        get() = bookPageOfShown(firstShown)

    /** The last page showing, counted through the whole book: with two side by side, the right-hand one. */
    val bookPageLast: Int?
        get() = if (lastShown == firstShown) bookPage else bookPageOfShown(lastShown)?.takeIf { n -> bookPage.let { it == null || n > it } }

    /** The chapter's page [inChapter] (0 is its first), counted through the whole book; null while they're counted. */
    private fun bookPageOfShown(inChapter: Int): Int? = bookPages?.let { bp ->
        val i = inChapter.coerceIn(0, (bp.counts.getOrElse(chapterIndex) { 1 } - 1).coerceAtLeast(0))
        (bp.before(chapterIndex) + i + 1).coerceIn(1, bp.total)
    }

    /** "Page 45", or with two pages showing, "Pages 45–46". */
    fun pagesLabel(first: Int, last: Int?): String = if (last != null && last > first) tr("Pages {0}–{1}", first, last) else tr("Page {0}", first)

    /**
     * The pages on screen as their headings show them: their numbers through the book, which side of a
     * printed book each is (two side by side are a left and a right; one alone, a left if its number is
     * even), and whether it's the first page of a chapter. None while scrolling, or over a picture.
     */
    val shownPages: List<ShownPage>
        get() {
            if (scrolledHere || settings.scrolling || picturePage || displayPage || loading) return emptyList()
            val first = bookPage
            val last = bookPageLast
            val firstOnScreen = firstShown
            val start = page * perScreen - blankBefore
            return (0 until perScreen).mapNotNull { slot ->
                val inChapter = start + slot
                if (inChapter < 0 || inChapter >= chapterPages) return@mapNotNull null
                val number = if (inChapter == firstOnScreen) first else last
                val side = when {
                    perScreen == 2 -> if (slot == 0) PageSide.LEFT else PageSide.RIGHT
                    number != null && number % 2 == 0 -> PageSide.LEFT
                    else -> PageSide.RIGHT
                }
                // A page on its own (an epigraph, a dedication) has its number but no title over it, as in print.
                val alone = blankBefore > 0 && chapterPages == 1
                ShownPage(slot, number, side, opening = !headsOnOpenings && (alone || (inChapter == 0 && startsChapter(chapterIndex))))
            }
        }

    /** The books inside this one, if it holds several (an omnibus); none if it's a single book. */
    val innerBooks: List<InnerBook> by lazy { runCatching { Omnibus.books(toc, chapters, bookTitle) }.getOrDefault(emptyList()) }

    /** The book being read, in a book that holds several; null in one that doesn't, or in the pages around its books. */
    val innerBook: InnerBook? get() = innerBooks.firstOrNull { chapterIndex in it.first..it.last }

    /** The whole book's title as the headings show it: without a number in front that's only there to sort it. */
    private val ownHeadTitle: String by lazy { HeadTitles.book(bookTitle, bookSeriesIndex, listOfNotNull(bookAuthor)) }

    /**
     * The book's title as the headings (and the margins) show it: in a book of several books, the one being
     * read, unless the whole book's is chosen.
     */
    val headBookTitle: String
        get() = (if (settings.collectionTitle == CollectionTitle.BOOK) innerBook?.title else null) ?: ownHeadTitle

    /**
     * The chapter's title as the headings show it: the contents' name for it, or for a file that only
     * carries on a chapter, the chapter it carries on; blank if the contents don't name one.
     */
    val headChapterTitle: String
        get() = HeadTitles.chapter(headChapterName())

    /** The chapter's name for [headChapterTitle], with its number if it has one in front. */
    private fun headChapterName(): String = chapterNameOf(chapterIndex)

    /**
     * The contents' name for the chapter that chapter [index] is in (its own, or the one it carries on), with its
     * number if it has one in front; blank if the contents don't name one.
     */
    fun chapterNameOf(index: Int): String {
        var i = index
        while (i >= 0) {
            val c = chapters.getOrNull(i) ?: return ""
            val fromToc = c.titleFromToc || (sectionAt(i)?.last != i && inFront(i).any { chapters[it].titleFromToc })
            if (fromToc) return titleOf(i)
            if (toc.isEmpty()) return titleOf(i).takeUnless { it == c.path.substringAfterLast('/').substringBeforeLast('.') }.orEmpty()
            i--
        }
        return ""
    }

    /** Chapter [i] starts a chapter of the contents (or the book has none), rather than carrying one on. */
    private fun startsChapter(i: Int): Boolean {
        val c = chapters.getOrNull(i) ?: return false
        return toc.isEmpty() || c.titleFromToc || inFront(i).any { chapters[it].titleFromToc }
    }

    /** Where the camera's cutouts are in the screen: the margins' rows, the bands and the text keep clear of them. */
    fun placeCutouts(cut: Cutouts) {
        if (cut == cutouts) return
        val before = settingsJs(settings)
        cutouts = cut
        val now = settingsJs(settings)
        if (now != before) {
            startJson = JSONObject(startJson.ifEmpty { "{}" }).put("settings", JSONObject(now)).toString()
            js("KLR.apply(${quote(now)})")
        }
    }

    /** The reader's settings as the page is told them. */
    private fun settingsJs(s: ReaderSettings): String = s.toJs(language, cutouts)

    // ---- counting every chapter's pages ------------------------------------------------------------

    /** Counts chapters' pages away from the screen; set by the reader's frame (none in tests of the reader alone). */
    var counter: ChapterCounter? = null

    /** Each chapter's pages, counted at [countedKey]; null until all are counted. */
    private var counted by mutableStateOf<IntArray?>(null)
    private var countedKey by mutableStateOf("")
    /** Counting couldn't be done at this layout: pages are worked out from the chapters laid out instead. */
    private var countFailed by mutableStateOf(false)
    /** Every chapter's pages are being counted. */
    var countingPages by mutableStateOf(false)
        private set
    /** While they're counted, each chapter's pages: those before [countedUpTo] are counted. */
    private var countedSoFar: IntArray? = null
    private var countedUpTo by mutableIntStateOf(0)
    private var countJob: Job? = null
    private var countToken: Any? = null
    /** A stamp of the book's text, so counts kept from before are used only for the book as it is. */
    private var textStamp = ""

    /** Makes the counter for this book, in the reader's [frame]. */
    fun createCounter(frame: ViewGroup) {
        counter?.close()
        counter = PageCounter(frame, server)
    }

    /**
     * Has every chapter's pages counted at the layout [key] (the reader's, as it reported it), unless they
     * already are or are being: kept from an earlier visit if the book and the layout are the same, or
     * counted one chapter after another, away from the screen.
     */
    private fun countPagesFor(key: String, rawLayout: String) {
        if (key == countedKey && (counted != null || countingPages || countFailed)) return
        countJob?.cancel()
        countedKey = key
        counted = null
        countFailed = false
        countedSoFar = null
        countedUpTo = 0
        val c = counter ?: return
        countingPages = true
        // This count, as against one given up on for a new layout (which mustn't undo this one as it ends).
        val token = Any()
        countToken = token
        countJob = scope.launch {
            try {
                // Counts kept from before, for the book as it is, laid out as it is now, by the same rules:
                // looked for straight away, from the book file's own checksums where it has them.
                val stamp = withContext(Dispatchers.IO) { runCatching { (files as? EpubFileFiles)?.epub?.stamp() }.getOrNull() }
                    ?: run { while (!lengthsKnown) delay(50); textStamp }
                val stored = "$key|$stamp|${PageCounter.fingerprint(assets)}"
                val kept = withContext(Dispatchers.IO) { store?.pageCounts(stored) }
                if (kept != null && kept.size == chapters.size) {
                    counted = kept
                    return@launch
                }
                // The chapters' lengths and openings first (the openings are counted with their chapters).
                while (!lengthsKnown) delay(50)
                // Let the chapter being opened settle before counting the rest.
                delay(400)
                val result = IntArray(chapters.size)
                countedSoFar = result
                for (i in chapters.indices) {
                    if (withContext(Dispatchers.IO) { isOpening(i) || isPairedLeft(i) || isPiece(i) }) {
                        countedUpTo = i + 1
                        continue
                    }
                    // As the reader opens it (where a page of its own kind goes changes how it's laid out).
                    val start = JSONObject()
                        .put("settings", JSONObject(settingsJs(settings)))
                        .put("chapters", aroundJs(i))
                        .put("words", wordsJs())
                        .put("opening", startsChapter(i))
                        .put("turns", turnsJs())
                        .apply { runCatching { pageKind(i).place }.getOrNull()?.let { put("place", it) } }
                        .toString()
                    val got = withTimeoutOrNull(20_000) {
                        try {
                            c.count(chapters[i].path, start)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLog.w("Reader", "Counting pages went wrong", e)
                            null
                        }
                    }
                    if (got == null || got.layout != rawLayout) {
                        AppLog.w("Reader", if (got == null) "Couldn't count the pages of ${chapters[i].path}" else "Pages counted at a different layout (${got.layout}, not $rawLayout)")
                        countFailed = true
                        return@launch
                    }
                    result[i] = got.columns
                    countedUpTo = i + 1
                }
                counted = result
                withContext(Dispatchers.IO) { store?.savePageCounts(stored, result) }
                AppLog.i("Reader", "Counted the pages of ${chapters.size} chapters: ${result.sum()} in all")
            } finally {
                if (countToken === token) {
                    countingPages = false
                    countedSoFar = null
                    countedUpTo = 0
                    c.close()
                }
            }
        }
    }

    /** The page the progress bar at [f] goes to, counted through the whole book. */
    fun bookPageAt(f: Float): Int? {
        val bp = bookPages ?: return null
        val (i, p) = chapterAtBookProgress(f) ?: return null
        return (bp.before(i) + ((bp.counts[i] - 1).coerceAtLeast(0) * p).roundToInt() + 1).coerceIn(1, bp.total)
    }

    /** The chapter the progress bar at [f] goes to, by its title. */
    fun chapterTitleAt(f: Float): String = chapterAtBookProgress(f)?.let { (i, _) -> titleOf(if (isKnownOpening(i)) i + 1 else i) }.orEmpty()

    /** The page [p] is on, counted through the whole book. */
    fun bookPageOf(p: ReaderPosition): Int? {
        val bp = bookPages ?: return null
        val i = chapters.indexOfFirst { it.path == p.path }.takeIf { it >= 0 } ?: return null
        return (bp.before(i) + ((bp.counts[i] - 1).coerceAtLeast(0) * p.progress.coerceIn(0f, 1f)).roundToInt() + 1).coerceIn(1, bp.total)
    }

    /** Where the progress bar at [f] goes: the chapter, and how far through it. */
    private fun chapterAtBookProgress(f: Float): Pair<Int, Float>? {
        if (chapters.isEmpty()) return null
        val wanted = f.coerceIn(0f, 1f) * shareTotal
        var acc = 0f
        for (i in chapters.indices) {
            val w = shares[i]
            // (A chapter the Kobo doesn't count has no share: the bar never stops in it.)
            if ((w > 0f && acc + w >= wanted) || i == chapters.size - 1) return i to (if (w > 0f) ((wanted - acc) / w).coerceIn(0f, 1f) else 0f)
            acc += w
        }
        return null
    }

    private fun isKnownOpening(i: Int) = openings[i] == true

    /** Chapter [i] is known to be shown in front of the next: an opening, a short page beside it, or a piece of its page. */
    private fun isKnownJoined(i: Int) = openings[i] == true || pairs[i] == true || pieces[i] == true

    /** The chapters known to be shown in front of chapter [i] on its page: its opening, or the pieces of its page before it. */
    private fun inFront(i: Int): List<Int> {
        sectionAt(i)?.takeIf { it.last == i }?.let { s -> return (s.first until i).filter { chapters[it].linear } }
        if (i > 0 && openings[i - 1] == true) return listOf(i - 1)
        var j = i
        while (j > 0 && pieces[j - 1] == true) j--
        return (j until i).toList()
    }

    /** A chapter's text, with its opening's (or the short page beside it) when that's shown in front of it. */
    private fun textWithOpening(i: Int): Float =
        weights.getOrElse(i) { 0f } + if (i > 0 && isKnownJoined(i - 1)) weights.getOrElse(i - 1) { 0f } else 0f

    /** How much text a page holds at the present size, from the chapters laid out so far. */
    private fun textPerPage(): Float? {
        var text = 0f
        var pages = 0f
        // Chapters of two pages or more (the last page of each only part full).
        for ((i, n) in laidOutPages) {
            if (n >= 2 && !isKnownJoined(i)) {
                text += textWithOpening(i)
                pages += n - 0.5f
            }
        }
        if (pages > 0f && text > 0f) return text / pages
        // Only short chapters so far: the one showing, as it is.
        val n = laidOutPages[chapterIndex] ?: return null
        return (textWithOpening(chapterIndex) / n).takeIf { it > 0f }
    }

    /** Which chapters are openings shown with the chapter after (for counting pages), worked out away from the screen. */
    private suspend fun findOpenings() {
        withContext(Dispatchers.IO) {
            for (i in chapters.indices) {
                if (settings.joinOpenings) runCatching { isOpening(i) }
                if (settings.joinOpenings) runCatching { isPiece(i) }
                runCatching { isPairedLeft(i) }
            }
        }
    }

    // ---- the WebView ----------------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    fun createView(context: Context): WebView = ReaderWebView(context).apply {
        onSelectionAction = { action, mode -> selectionAction(action) { mode.finish() } }
        setUpForReading()
        setBackgroundColor(this@ReaderController.settings.theme.bg.toInt())
        keepScreenOn = this@ReaderController.settings.keepScreenOn || autoscroll
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                server.respond(request.url.toString())

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url.startsWith(BookServer.BOOK)) {
                    // Only the app moves between chapters; anything else is a link that got through.
                    if (url.substringBefore('#') != view.url?.substringBefore('#')) followBookLink(url)
                    return true
                }
                if (!url.startsWith(BookServer.ORIGIN)) externalLink = url
                return true
            }
        }
        // A picture held down: what can be done with it, as for a comic's page. Anything else held is left to select words.
        setOnLongClickListener { v ->
            val hit = (v as WebView).hitTestResult
            val src = hit.extra
            val picture = (hit.type == WebView.HitTestResult.IMAGE_TYPE || hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) &&
                src != null && BookServer.pathOf(src)?.first?.let { BookServer.mediaType(it).startsWith("image/") } == true
            if (picture) heldImage = src
            picture
        }
        addJavascriptInterface(Bridge(), "KL")
        webView = this
    }

    fun release() {
        saveNow()
        turner?.release()
        turner = null
        countJob?.cancel()
        counter?.close()
        counter = null
        scope.cancel()
        webView?.let { v ->
            v.stopLoading()
            v.removeJavascriptInterface("KL")
            v.destroy()
        }
        webView = null
    }

    private fun js(code: String) {
        main.post { webView?.evaluateJavascript(code, null) }
    }

    private fun quote(s: String) = JSONObject.quote(s)

    // ---- for the reading companion (summaries, questions about the book) ---------------------------

    private val paragraphCache = java.util.concurrent.ConcurrentHashMap<Int, List<String>>()

    /** Chapter [i]'s paragraphs, as plain text. */
    fun paragraphsOf(i: Int): List<String> = paragraphCache.getOrPut(i) {
        chapters.getOrNull(i)?.let { c -> files.text(c.path) }?.let { dev.kolib.app.ai.BookText.paragraphs(it) } ?: emptyList()
    }

    /**
     * What's been read with the reader in chapter [index], [progress] of the way through it: the chapters
     * before it, and it up to there; each with its place in the book and its name.
     */
    fun readSoFar(index: Int = chapterIndex, progress: Float = chapterProgress, screen: String? = null, toScreenStart: Boolean = false): List<Triple<Int, String, List<String>>> =
        (0..index.coerceIn(0, chapters.size - 1)).filter { chapters[it].linear }.map { i ->
            val paragraphs = paragraphsOf(i)
            Triple(i, titleOf(i), if (i == index) readOf(paragraphs, progress, screen, toScreenStart) else paragraphs)
        }

    /**
     * What's been read of the chapter the reader is in: up to the end of what's on the screen (the page being read
     * counts as read), or to its start; as far as [progress] says where the screen's text isn't known or found.
     */
    private fun readOf(paragraphs: List<String>, progress: Float, screen: String?, toScreenStart: Boolean): List<String> =
        screen?.takeIf { it.isNotBlank() }?.let { dev.kolib.app.ai.BookText.upToScreen(paragraphs, it, progress, atEnd = !toScreenStart) }
            ?: dev.kolib.app.ai.BookText.upTo(paragraphs, progress)

    /** What's on the screen, for the AI: the text showing (a line to a paragraph) and any words selected. */
    class OnScreen(val text: String, val selected: String)

    /** For pictures and tests, where there's no page to ask: what's taken to be on the screen. */
    internal var screenForPreview: OnScreen? = null

    /** What's on the screen now; null where the page can't say (it isn't laid out yet). On the main thread. */
    suspend fun onScreen(): OnScreen? {
        screenForPreview?.let { return it }
        val v = webView ?: return null
        if (loading) return null
        return withTimeoutOrNull(1_500) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                v.evaluateJavascript("KLR.screen()") { r ->
                    val json = runCatching { org.json.JSONTokener(r).nextValue() as? String }.getOrNull()
                    val o = json?.takeIf { it.isNotEmpty() }?.let { runCatching { JSONObject(it) }.getOrNull() }
                    if (cont.isActive) cont.resumeWith(Result.success(o?.let { OnScreen(it.optString("text"), it.optString("selected")) }))
                }
            }
        }
    }

    /** Words picked out on the page to ask the AI about ("Ask AI" on the selection toolbar), until the chat takes them. */
    var askRequest by mutableStateOf<String?>(null)

    /** Where this book's notes for the AI are kept, when it's a book of the library's. */
    val notesFile: java.io.File? get() = store?.notesFile

    /** The user's fonts changed: the page reads their list again, so one just added shows without the chapter being opened again. */
    fun userFontsChanged() {
        js("KLR.userFonts()")
        js("KLR.apply(${quote(settingsJs(settings))})")
    }

    // ---- moving around --------------------------------------------------------------------------

    /** A chapter to open at instead of where the book was left (reading from the editor). */
    var initialPath: String? = null

    /** Opens where the book was left, or at its start. */
    fun start() {
        initialPath?.let { p ->
            val i = chapters.indexOfFirst { it.path == p }
            if (i >= 0) {
                open(i, target("start"))
                return
            }
        }
        val pos = position
        val index = pos?.let { p -> chapters.indexOfFirst { it.path == p.path } }?.takeIf { it >= 0 }
        if (pos != null && index != null) {
            open(index, target("anchor", pos.anchor, pos.progress))
        } else {
            // Not read before: if it's left where it opens (or taken back there), it's still not started. It opens at
            // the page chosen with Open the book here in the editor, or else its first page, its cover if it has one,
            // as a printed book does: not at the chapter the book itself says its text starts at, which skips the
            // cover and the pages before the first chapter.
            openedFresh = true
            val chosen = runCatching { ChapterOps.opensAt(structure) }.getOrNull()?.let { p -> chapters.indexOfFirst { it.path == p } }
            open(chosen?.takeIf { it >= 0 } ?: firstLinear, target("start"))
        }
    }

    private fun target(type: String, value: Any? = null, progress: Float? = null, extra: Map<String, Any?> = emptyMap()) =
        JSONObject().apply {
            put("type", type)
            value?.let { put("value", it) }
            progress?.let { put("progress", it.toDouble()) }
            extra.forEach { (k, v) -> if (v != null) put(k, v) }
        }

    fun open(index: Int, target: JSONObject, again: Boolean = false) {
        // Scrolling, the pages before the book's chapters are one section, and those after them another: shown as the
        // last page of the section, with the rest in front of it. A page of it opens there (its first, at the top), at
        // a place kept in it (as in its own page) if there's one.
        sectionAt(index)?.takeIf { index != it.last }?.let { s ->
            val place = target.optString("value").takeIf { target.optString("type") == "anchor" && it.isNotEmpty() && !it.startsWith("@") && !it.startsWith("chars=") }
            val t = when {
                target.optString("type") in setOf("fragment", "picture") -> target
                place != null -> target("anchor", "@" + ChapterOpenings.SECTION_PART + index + (if (place.startsWith(":")) "" else "/") + place)
                index == s.first -> target("start")
                else -> target("fragment", ChapterOpenings.SECTION_PART + index)
            }
            open(s.last, t, again)
            return
        }
        // A chapter's opening page is shown with the chapter's text, so it's never opened alone: its
        // text opens instead, at its start (a link into the opening still finds its place). The same
        // for a short page shown beside the next.
        if (isOpening(index) || isPairedLeft(index) || isPiece(index)) {
            open(index + 1, if (target.optString("type") in setOf("fragment", "picture")) target else target("start"), again)
            return
        }
        val c = chapters.getOrNull(index) ?: return
        atEnd = false
        scrollPart = -1
        startJson = JSONObject()
            .put("settings", JSONObject(settingsJs(settings)))
            .put("target", target)
            .put("annotations", annotationsJs(c.path))
            .put("chapters", aroundJs(index))
            .put("words", wordsJs())
            .apply { if (autoscroll) put("auto", autoJs().put("startDelay", 1500)) }
            // It starts a chapter: its first page can go on the right, its first letter dropped (see reader.js).
            .put("opening", startsChapter(index))
            .put("turns", turnsJs())
            .apply { runCatching { pageKind(index).place }.getOrNull()?.let { put("place", it) } }
            .toString()
        if (!again && index == chapterIndex && !loading && webView?.url?.let { BookServer.pathOf(it)?.first } == c.path) {
            js("KLR.go(${quote(target.toString())}, false)")
            return
        }
        chapterIndex = index
        loading = true
        main.post { webView?.loadUrl(server.urlFor(c.path)) }
    }

    /** The words the reader's script shows itself (at the end of a scrolled chapter), in KoLib's language. */
    private fun wordsJs(): JSONObject = JSONObject()
        .put("endOfBook", tr("End of book"))
        .put("endOfChapter", tr("End of chapter"))
        .put("pullNext", tr("Pull up for the next chapter"))

    fun nextPage() = js("KLR.next()")
    fun previousPage() = js("KLR.prev()")

    /** Moving somewhere else in the book stops a turn that's under way. */
    private fun stopTurn() = turner?.cancel()

    private fun nextLinear(from: Int, step: Int): Int? {
        var i = from + step
        while (i in chapters.indices) {
            // Onto a section of pages shown as one (scrolling): forward, it opens; back, it's opened as a whole.
            val section = sectionAt(i)
            if (section != null && i != section.last) {
                if (step > 0) return section.last
                i = section.first - 1
                continue
            }
            if (chapters[i].linear) {
                // Forward onto an opening: its chapter, which shows it. Back onto one: it's the opening of the
                // chapter being left, already shown, so on to the chapter before. (A short page shown
                // beside the next, the same.)
                if (isOpening(i) || isPairedLeft(i) || isPiece(i)) {
                    if (step > 0) return i + 1
                    i += step
                    continue
                }
                return i
            }
            i += step
        }
        return null
    }

    // ---- chapter openings ----------------------------------------------------------------------------

    /** Whether each chapter is an opening shown with the chapter after it, as found so far. */
    private val openings = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    /**
     * Chapter [i] is a chapter's opening (its number, an ornament) in a file of its own, shown in front
     * of the chapter after it rather than on a page by itself.
     */
    fun isOpening(i: Int): Boolean {
        if (!settings.joinOpenings) return false
        return openings.getOrPut(i) {
            val a = chapters.getOrNull(i)
            val b = chapters.getOrNull(i + 1)
            // Too long to be an opening, or followed by too little to be its chapter, as the words counted
            // already say: not read through again (in a long book, most chapters are one or the other).
            val plainlyNot = wordsCounted && i + 1 < chapterWords.size &&
                (chapterWords[i] > ChapterOpenings.MOST_WORDS || chapterWords[i + 1] < ChapterOpenings.LEAST_WORDS)
            !plainlyNot && a != null && b != null && (
                runCatching { ChapterOpenings.joins(a, files.text(a.path).orEmpty(), b, files.text(b.path).orEmpty()) }.getOrDefault(false) ||
                    runCatching { headpiece(i, a, b) }.getOrDefault(false)
                )
        }
    }

    /**
     * Chapter [i] is a chapter's headpiece: an ornament alone in its file, with the chapter of text right after
     * it (some books keep the decoration over each chapter's name in a file of its own). Not an ornament that
     * goes with a little page before it (a part's title with a divider under it).
     */
    private fun headpiece(i: Int, a: Chapter, b: Chapter): Boolean {
        if (pageKind(i) != PageKind.ORNAMENT) return false
        val words = chapterWords.getOrNull(i + 1)?.takeIf { wordsCounted }
            ?: EpubText.countWords(EpubText.plainText(files.text(b.path).orEmpty()))
        if (!ChapterOpenings.joinsOrnament(a, b, words)) return false
        val before = chapters.getOrNull(i - 1)
        return !(before != null && before.linear && little(i - 1, pageKind(i - 1)))
    }

    /** The chapter at [path] with its opening in front of it, if it has one; or the short page shown beside it. */
    private fun joined(path: String, text: String): String? {
        val i = chapters.indexOfFirst { it.path == path }
        if (i <= 0) return null
        sectionAt(i)?.takeIf { it.last == i }?.let { s ->
            val pieces = (s.first until i).filter { chapters[it].linear }.map { k ->
                ChapterOpenings.Piece(files.text(chapters[k].path) ?: return null, chapters[k].path, ChapterOpenings.SECTION_PART + k, cover = pageKind(k) == PageKind.COVER)
            }
            return ChapterOpenings.joinSection(text, path, pieces)
        }
        val before = chapters[i - 1]
        if (isOpening(i - 1)) return ChapterOpenings.join(text, path, files.text(before.path) ?: return null, before.path)
        if (isPiece(i - 1)) {
            var j = i - 1
            while (j > 0 && isPiece(j - 1)) j--
            val pieces = (j until i).map { k -> (files.text(chapters[k].path) ?: return null) to chapters[k].path }
            return ChapterOpenings.joinAll(text, path, pieces)
        }
        if (isPairedLeft(i - 1)) return ChapterOpenings.join(text, path, files.text(before.path) ?: return null, before.path, ChapterOpenings.PAIR_BOX)
        return null
    }

    // ---- scrolling: the pages round the book's chapters, as a section each -------------------------------

    /**
     * Scrolling, the pages before the book's first chapter (its cover, title page, copyright, dedication, contents) are
     * read as one section, and the pages after its last chapter (acknowledgements, about the author, other books) as
     * another: a section of two pages or more, with chapters in the book between them. Null for chapter [i] otherwise.
     */
    private fun sectionAt(i: Int): IntRange? {
        if (!settings.scrolling) return null
        return scrollSections.firstOrNull { i in it }
    }

    private val scrollSections: List<IntRange> by lazy {
        runCatching {
            val linear = chapters.indices.filter { chapters[it].linear }
            if (linear.size < 3) return@runCatching emptyList<IntRange>()
            val front = linear.takeWhile { isMatter(it) }
            val back = linear.drop(front.size).reversed().takeWhile { isMatter(it) }.reversed()
            listOfNotNull(
                front.takeIf { it.size >= 2 && front.size < linear.size }?.let { it.first()..it.last() },
                back.takeIf { it.size >= 2 && front.size + back.size < linear.size }?.let { it.first()..it.last() },
            )
        }.onFailure { AppLog.w("Reader", "The pages round the book's chapters couldn't be told apart", it) }.getOrDefault(emptyList())
    }

    /** Chapter [i] is one of the pages round the book, not one of its chapters: by its name, or as a page of its own kind. */
    private fun isMatter(i: Int): Boolean {
        val title = chapters[i].title.trim()
        if (CONTENT_TITLE.matches(title)) return false
        if (MATTER_TITLE.matches(title)) return true
        return pageKind(i) != PageKind.TEXT
    }

    // ---- pieces of one page --------------------------------------------------------------------------

    /** Whether each chapter is a piece of the page after it, as found so far. */
    private val pieces = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    /**
     * Chapter [i] is a piece of the page after it: some books split a page into little files, a piece in each (a
     * part's title, an ornament under it, its name), where a printed book has them on one page. Two little pages
     * next to each other, one of them an ornament, go on one page; four pieces at most. Not where either is an
     * opening, or a book's cover or title page.
     */
    fun isPiece(i: Int): Boolean {
        if (!settings.joinOpenings) return false
        pieces[i]?.let { return it }
        val a = chapters.getOrNull(i)
        val b = chapters.getOrNull(i + 1)
        val piece = a != null && b != null && a.linear && b.linear && runCatching {
            val ka = pageKind(i)
            val kb = pageKind(i + 1)
            little(i, ka) && little(i + 1, kb) && (ka == PageKind.ORNAMENT || kb == PageKind.ORNAMENT) &&
                !isOpening(i) && !isOpening(i + 1) &&
                // At most four pieces to a page.
                !(i >= 3 && (1..3).all { pieces[i - it] == true }) &&
                ChapterOpenings.joinAll(files.text(b.path)!!, b.path, listOf(files.text(a.path)!! to a.path)) != null
        }.getOrDefault(false)
        pieces[i] = piece
        return piece
    }

    /** Chapter [i], of [kind], is a little page: an ornament, or a few words (a part's title, its name) with no picture. */
    private fun little(i: Int, kind: PageKind): Boolean {
        if (kind == PageKind.ORNAMENT) return true
        if (kind != PageKind.SHORT && kind != PageKind.TEXT) return false
        val text = files.text(chapters[i].path) ?: return false
        val words = chapterWords.getOrNull(i) ?: EpubText.countWords(EpubText.plainText(text))
        return words in 1..12 && !Regex("""<(img|image)\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)
    }

    // ---- short pages, two pages side by side --------------------------------------------------------

    /** What each chapter is, if it's a page of its own kind, as found so far. */
    private val kinds = java.util.concurrent.ConcurrentHashMap<Int, PageKind>()

    /** Whether each chapter is a short page shown on the left beside the next, as found so far. */
    private val pairs = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    /** The first chapter in the reading order: where the book's cover is. */
    private val firstLinear: Int by lazy { chapters.indexOfFirst { it.linear }.coerceAtLeast(0) }

    /** What chapter [i] is: a cover, a title page, a dedication, a quote, a short page, or a chapter of text. */
    fun pageKind(i: Int): PageKind = kinds[i] ?: run {
        val c = chapters.getOrNull(i) ?: return PageKind.TEXT
        // Words counted already (when the book opened): more than a short page has, it's a chapter of text.
        val counted = chapterWords.getOrNull(i)
        val kind = if (!c.linear || (counted != null && counted > PagePlacement.SHORT_WORDS)) PageKind.TEXT else {
            val f = PagePlacement.facts(files.text(c.path).orEmpty(), c.path, c.title) { p ->
                files.bytes(p)?.let { ImageSize.of(it) }?.let { (w, h) -> PictureTurns.size(w, h, turns[p] ?: 0) }
            }
            val bookStart = i == firstLinear || innerBooks.any { it.first == i }
            // A book inside this one starts with its cover, or its title page: the title page, after a cover if it has
            // one. The book's own title page, among its opening pages, is shown the same way.
            val titlePlace = innerBooks.any { it.first == i || (it.first == i - 1 && pageKind(i - 1) == PageKind.COVER) } ||
                isOwnTitlePage(i, f)
            PagePlacement.kind(f, coverPlace = bookStart, titlePlace = titlePlace)
        }
        kinds[i] = kind
        kind
    }

    /**
     * Chapter [i], with [f] on its page, is the book's own title page: one of its first few pages, before any
     * chapter of text and before any book inside it starts, that's named or marked as a title page (or starts
     * with the book's title).
     */
    private fun isOwnTitlePage(i: Int, f: PagePlacement.Facts): Boolean {
        val firstInner = innerBooks.minOfOrNull { it.first } ?: Int.MAX_VALUE
        if (i >= firstInner || !chapters[i].linear) return false
        val opening = (0 until i).filter { chapters[it].linear }
        if (opening.size >= 6) return false
        // Not after a chapter of text.
        for (j in opening) {
            val words = chapterWords.getOrNull(j)?.takeIf { wordsCounted }
                ?: files.text(chapters[j].path)?.let { EpubText.countWords(EpubText.plainText(it)) } ?: 0
            if (words > PagePlacement.SHORT_WORDS) return false
        }
        return PagePlacement.isTitlePage(f, chapters[i].path, bookTitle)
    }

    /**
     * Chapter [i] is a short page (a title page, a notice, a dedication) shown on the left beside the
     * chapter after it, another short page (a notice, a quote), rather than each alone on a screen. In one
     * page for the reader: the left one in a box in front of the right one, with a page break between.
     */
    fun isPairedLeft(i: Int): Boolean = pairs[i] ?: run {
        val a = chapters.getOrNull(i)
        val b = chapters.getOrNull(i + 1)
        val paired = a != null && b != null && a.linear && b.linear &&
            ((pageKind(i).canBeLeft && pageKind(i + 1).canBeRight) || (pageKind(i) == PageKind.PICTURE && pageKind(i + 1) == PageKind.PICTURE)) &&
            !isOpening(i) && !isOpening(i + 1) && (i == 0 || !isPairedLeft(i - 1)) &&
            !isPiece(i) && !isPiece(i + 1) && (i == 0 || !isPiece(i - 1)) &&
            runCatching {
                ChapterOpenings.join(files.text(b.path)!!, b.path, files.text(a.path)!!, a.path, ChapterOpenings.PAIR_BOX) != null
            }.getOrDefault(false)
        pairs[i] = paired
        paired
    }

    // ---- pictures turned -----------------------------------------------------------------------------

    /**
     * Pictures turned in this book (printed on their side to fit a page): each one's path, and its quarter turns
     * clockwise. Watched, so a picture shown redraws when it's turned (and safe to read from any thread).
     */
    var turns by mutableStateOf<Map<String, Int>>(store?.turns().orEmpty())
        private set

    /** Turned pictures as handed over, kept a while so turning pages back and forth doesn't turn them again. */
    private val turnedPictures = object : android.util.LruCache<String, ByteArray>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }

    /** The picture at [path] as the reader shows it: turned, if it's been turned. */
    fun pictureBytes(path: String): ByteArray? = files.bytes(path)?.let { turnedPicture(path, it) ?: it }

    private fun turnedPicture(path: String, bytes: ByteArray): ByteArray? {
        val q = turns[path] ?: return null
        val key = "$q|$path"
        turnedPictures.get(key)?.let { return it }
        return PictureTurns.turn(bytes, q)?.also { turnedPictures.put(key, it) }
    }

    /** Pictures looked at already to see whether they're on their side, or turned by the reader: not looked at again. */
    private val checkedPictures: MutableSet<String> = java.util.Collections.synchronizedSet((store?.checkedPictures().orEmpty()).toMutableSet())

    /**
     * Makes a check for pictures printed on their side, from the words in them (see SidewaysPictures), or null if it
     * can't be made (the text recognition's data for the book's language isn't on the device). Set by the screen.
     */
    var sidewaysCheck: (() -> dev.kolib.app.ocr.SidewaysPictures?)? = null

    /** The book's plates looked at, once, to find any printed on their side, which are then turned the right way up. */
    private fun findSidewaysPictures() {
        scope.launch(Dispatchers.Default) {
            // The book opened first; a book of nothing but pictures (a comic) isn't looked through.
            delay(1500)
            val make = sidewaysCheck ?: return@launch
            val plates = chapters.indices.filter { runCatching { pageKind(it) }.getOrNull() == PageKind.PICTURE }
            if (plates.isEmpty() || plates.size > 60) return@launch
            val todo = plates.mapNotNull { i ->
                runCatching { PagePlacement.pictures(files.text(chapters[i].path).orEmpty(), chapters[i].path).firstOrNull() }.getOrNull()?.let { i to it }
            }.filter { (_, p) -> p !in checkedPictures && p !in turns }
            if (todo.isEmpty()) return@launch
            val check = runCatching { make() }.getOrNull() ?: return@launch
            try {
                for ((i, picture) in todo) {
                    if (!kotlinx.coroutines.currentCoroutineContext().isActive) break
                    val q = runCatching { files.bytes(picture)?.let { check.turnsFor(it) } }.getOrNull()
                    checkedPictures += picture
                    if (q == 1 || q == 3) {
                        AppLog.i("Reader", "The picture $picture is on its side: turned the right way up.")
                        turns = turns + (picture to q)
                        withContext(Dispatchers.Main) { swapShape(picture) }
                        kinds.clear()
                        pairs.clear()
                        withContext(Dispatchers.Main) {
                            laidOutPages.clear()
                            // The page on screen is it, or beside it: shown again, turned.
                            if (i in (chapterIndex - 1)..(chapterIndex + 1) && !loading) {
                                stopTurn()
                                loading = true
                                open(i, target("start"))
                            }
                        }
                    }
                    store?.saveTurns(turns, checkedPictures.toSet())
                }
            } finally {
                runCatching { check.close() }
            }
        }
    }

    // ---- the book's pictures, for the list of them ----------------------------------------------------

    /** A picture in the book: where it is, the chapter it first comes in, and its size (as turned). */
    data class BookPicture(val path: String, val chapter: Int, val width: Int, val height: Int)

    /** Every picture in the book, each once where it first comes (not the tiny ones), in reading order; null until found. */
    var pictures by mutableStateOf<List<BookPicture>?>(null)
        private set

    @Volatile
    private var findingPictures = false

    /** The list of the book's pictures shows only the large ones (not chapters' little marks). */
    var largePicturesOnly by mutableStateOf(false)

    /** Finds the book's pictures, once, away from the screen. */
    fun findPictures() {
        if (pictures != null || findingPictures) return
        findingPictures = true
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching {
                    BookPictures.find(
                        chapters.map { it.path },
                        text = { runCatching { files.text(it) }.getOrNull() },
                        sizeOf = { p -> runCatching { files.bytes(p)?.let { ImageSize.of(it) } }.getOrNull() },
                    )
                }.getOrDefault(emptyList())
            }
            pictures = found.map { f ->
                val (w, h) = PictureTurns.size(f.width, f.height, turns[f.path] ?: 0)
                BookPicture(f.path, f.chapter, w, h)
            }
            findingPictures = false
        }
    }

    /** In a book of several, the title of the one that chapter [i] is in; otherwise null. */
    fun innerBookOf(i: Int): String? = innerBooks.takeIf { it.size > 1 }?.firstOrNull { i in it.first..it.last }?.title

    /** Shows the book's page with the picture at [path] on it, in chapter [i]. */
    fun goToPicture(i: Int, path: String) {
        open(i, target("picture", pictureUrl(path)))
    }

    /** A picture turned a quarter: in the list of pictures, its shape turns too. */
    private fun swapShape(path: String) {
        pictures = pictures?.map { if (it.path == path) it.copy(width = it.height, height = it.width) else it }
    }

    /** The address the page and the picture viewer have for the picture at [path]. */
    fun pictureUrl(path: String): String = server.urlFor(path)

    /** Small pictures for the list, kept a while. */
    private val thumbnails = object : android.util.LruCache<String, android.graphics.Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }

    /** The picture at [path] made small (about [side] pixels each way), turned as the reader turned it; null if it can't be read. */
    fun thumbnail(path: String, side: Int): android.graphics.Bitmap? {
        val q = turns[path] ?: 0
        val key = "$q|$side|$path"
        thumbnails.get(key)?.let { return it }
        val bytes = files.bytes(path) ?: return null
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2
        var bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        if (Math.floorMod(q, 4) != 0) {
            val turned = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(90f * q) }, true)
            if (turned !== bmp) bmp.recycle()
            bmp = turned
        }
        thumbnails.put(key, bmp)
        return bmp
    }

    /** The turns as the page is told them: each turned picture's path and its quarter turns. */
    private fun turnsJs(): JSONObject = JSONObject().apply { turns.forEach { (p, q) -> put(p, q) } }

    /** Turned pictures change what pages there are: part of the layout's key, so pages are counted again. */
    private fun turnsKey(): String = if (turns.isEmpty()) "" else turns.toSortedMap().entries.joinToString(",") { "${it.key}=${it.value}" }.hashCode().toString(16)

    /**
     * Turns the picture at [path] a quarter turn clockwise ([quarters] 1) or back (-1), and opens its page again: a
     * picture printed on its side to fit a page, turned the right way up, goes across both pages.
     */
    fun turnPicture(path: String, quarters: Int) {
        val q = Math.floorMod((turns[path] ?: 0) + quarters, 4)
        turns = if (q == 0) turns - path else turns + (path to q)
        // The reader's own turn stands: never looked at again to be turned for them.
        checkedPictures += path
        swapShape(path)
        store?.let { s -> scope.launch(Dispatchers.IO) { s.saveTurns(turns, checkedPictures.toSet()) } }
        // Which pages are plates, wide or side by side, may have changed.
        kinds.clear()
        pairs.clear()
        laidOutPages.clear()
        stopTurn()
        // The page the picture is on: this chapter, or the page shown beside it.
        val name = path.substringAfterLast('/')
        val home = listOf(chapterIndex - 1, chapterIndex).firstOrNull { i ->
            i >= 0 && chapters.getOrNull(i)?.let { runCatching { files.text(it.path) }.getOrNull()?.contains(name) } == true
        }
        if (home == null) {
            // A picture elsewhere in the book (turned from the list of its pictures): the page on screen stays where
            // it is, laid out again with the turn.
            val p = position
            if (!loading && p != null && p.path == chapter?.path) {
                loading = true
                startJson = JSONObject(startJson.ifEmpty { "{}" }).put("turns", turnsJs())
                    .put("target", target("anchor", p.anchor, p.progress)).toString()
                main.post { webView?.loadUrl(server.urlFor(p.path)) }
            }
            return
        }
        loading = true
        open(home, target("start"))
    }

    fun titleOf(index: Int): String {
        if (index > 0 && isOpening(index - 1)) return chapters[index - 1].title
        // A page put together from pieces: the contents' name for it (a part's), as its first piece has it. (Not the
        // last page of a section of pages shown as one, scrolling: each of them keeps its own.)
        if (sectionAt(index)?.last != index) inFront(index).firstOrNull { chapters[it].titleFromToc }?.let { return chapters[it].title }
        return chapters.getOrNull(index)?.title.orEmpty()
    }

    /** The chapter's title as the reader shows it: its opening's, if it has one ("1 The Hook" rather than "The Hook"). */
    val chapterTitle: String get() = titleOf(chapterIndex)

    /** Where the contents point for the chapter on screen: its own file, and its opening's. */
    val contentsPaths: List<String>
        get() = listOfNotNull(
            chapter?.path,
            chapters.getOrNull(chapterIndex - 1)?.takeIf { chapterIndex > 0 && (isOpening(chapterIndex - 1) || isPairedLeft(chapterIndex - 1)) }?.path,
        ) + inFront(chapterIndex).filter { pieces[it] == true }.map { chapters[it].path }

    fun nextChapter() {
        val i = nextLinear(chapterIndex, 1)
        if (i == null) {
            atEnd = true
            stopAutoscroll()
        } else open(i, target("start"))
    }

    /** Scrolling: there's a chapter after this one ([direction] 1), or before it (-1), to pull on into. */
    fun hasChapter(direction: Int): Boolean = nextLinear(chapterIndex, direction) != null

    /** A pull on past the end of a scrolled chapter (or back past its start) let go full: on into the next (or back). */
    fun pullOn(direction: Int) {
        if (turner?.edge(direction) == true) return
        if (direction > 0) nextChapter() else previousChapter(atItsEnd = true)
    }

    /** For the end of a scrolled chapter: the next chapter's title, and whether there are chapters either side. */
    private fun aroundJs(index: Int): JSONObject = JSONObject().apply {
        val next = nextLinear(index, 1)
        put("hasNext", next != null)
        put("hasPrev", nextLinear(index, -1) != null)
        next?.let { n -> titleOf(n).takeIf { it.isNotBlank() }?.let { put("next", it) } }
    }

    // ---- autoscroll ----------------------------------------------------------------------------------

    /**
     * Moving on by itself at the reading speed chosen: scrolling steadily, or turning each page when
     * there's been time to read it. It carries on into the next chapter.
     */
    var autoscroll by mutableStateOf(false)
        private set

    private fun autoJs(on: Boolean = autoscroll): JSONObject = JSONObject()
        .put("on", on)
        .put("wpm", settings.autoWpm)
        .put("endPause", settings.autoEnd.seconds)
        .put("resume", settings.autoResume.seconds)

    fun startAutoscroll() {
        if (autoscroll) return
        autoscroll = true
        tellAuto()
    }

    fun stopAutoscroll() {
        if (!autoscroll) return
        autoscroll = false
        tellAuto()
    }

    fun toggleAutoscroll() = if (autoscroll) stopAutoscroll() else startAutoscroll()

    private fun tellAuto() {
        // A chapter opened from here on carries it on.
        startJson = runCatching {
            JSONObject(startJson).apply { if (autoscroll) put("auto", autoJs().put("startDelay", 1500)) else remove("auto") }.toString()
        }.getOrDefault(startJson)
        js("KLR.auto(${quote(autoJs().toString())})")
        main.post { webView?.keepScreenOn = settings.keepScreenOn || autoscroll }
    }

    /** Something is shown over the page (a panel, a note...): autoscroll waits till it's gone. */
    fun holdAutoscroll(held: Boolean) = js("KLR.autoHold($held)")

    fun previousChapter(atItsEnd: Boolean = false) {
        val i = nextLinear(chapterIndex, -1) ?: return
        open(i, target(if (atItsEnd) "end" else "start"))
    }

    fun goTo(node: TocNode) {
        val i = chapters.indexOfFirst { it.path == node.path }.takeIf { it >= 0 } ?: return
        stopTurn()
        remember()
        open(i, if (node.fragment != null) target("fragment", node.fragment) else target("start"))
    }

    fun goTo(p: ReaderPosition) {
        val i = chapters.indexOfFirst { it.path == p.path }.takeIf { it >= 0 } ?: return
        stopTurn()
        open(i, target("anchor", p.anchor, p.progress))
    }

    /** Somewhere in the book by how far through it (the progress slider). */
    fun goToBookProgress(f: Float) {
        stopTurn()
        val (i, p) = chapterAtBookProgress(f) ?: return
        val exact = exactPages()
        if (exact != null && exact[i] > 0) {
            // With every chapter counted: the very page the bar named while it was dragged (on the screen
            // it's on, when two pages show side by side).
            open(i, target("page", ((exact[i] - 1) * p).roundToInt() / perScreen))
        } else {
            open(i, target("progress", p.toDouble()))
        }
    }

    /** Back to the start of the book's first chapter: the reading setup's example, between its steps. */
    fun goToStart() {
        stopTurn()
        open(chapters.indexOfFirst { it.linear }.coerceAtLeast(0), target("start"))
    }

    fun goToHit(hit: ReaderHit) {
        stopTurn()
        remember()
        open(hit.chapterIndex, JSONObject(hit.target))
    }

    /**
     * Where the reader was before last moving with the progress bar: a button with the controls
     * goes back there, and then back again, to and fro between the two. Kept only while the book is open.
     */
    var barReturn by mutableStateOf<ReaderPosition?>(null)
        private set
    /** The page [barReturn] was on as numbered there, and the layout it was numbered at. */
    private var barReturnPage by mutableStateOf<Pair<String, Int>?>(null)

    /** The page the button with the controls goes back to, counted through the whole book. */
    val barReturnBookPage: Int?
        get() {
            val back = barReturn ?: return null
            barReturnPage?.let { (key, n) -> if (key == layoutKey && exactPages() != null) return n }
            return bookPageOf(back)
        }

    /** The progress bar let go at [f]: there, remembering where the reader was. */
    fun goToBookProgressFromBar(f: Float) {
        val here = position
        // Let go where it already was: not a move.
        if (here != null && abs(f - bookProgress) >= 0.002f) {
            barReturn = here
            barReturnPage = bookPage?.let { layoutKey to it }
        }
        goToBookProgress(f)
    }

    /** To the place remembered from the progress bar, remembering this one to come back to. */
    fun swapWithBarReturn() {
        val there = barReturn ?: return
        val herePage = bookPage
        barReturn = position
        barReturnPage = herePage?.let { layoutKey to it }
        goTo(there)
    }

    /** For pictures of the reading screen in tests. */
    internal fun showBarReturnForPreview(p: ReaderPosition) {
        barReturn = p
    }

    /** Goes back to where the reader was before following a link (and the controls' button offers to come back again). */
    fun goBack() {
        val p = jumpedFrom ?: return
        jumpedFrom = null
        if (barReturn == p) swapWithBarReturn() else goTo(p)
    }

    private fun remember() {
        position?.let { jumpedFrom(it) }
    }

    private fun followBookLink(url: String) {
        val (path, fragment) = BookServer.pathOf(url) ?: return
        val i = chapters.indexOfFirst { it.path == path }
        if (i < 0) {
            if (BookServer.mediaType(path).startsWith("image/")) image = url
            return
        }
        open(i, if (fragment != null) target("fragment", fragment, extra = mapOf("flash" to true)) else target("start"))
    }

    // ---- settings and bookmarks -----------------------------------------------------------------

    fun applySettings(s: ReaderSettings) {
        val old = settings
        settings = s
        if (s.joinOpenings != old.joinOpenings) {
            // The chapter is served differently now: open it again where it was.
            openings.clear()
            pairs.clear()
            pieces.clear()
            laidOutPages.clear()
            scope.launch { findOpenings() }
            stopTurn()
            val p = position
            if (!loading && p != null && p.path == chapter?.path) {
                loading = true
                startJson = JSONObject(startJson.ifEmpty { "{}" }).put("settings", JSONObject(settingsJs(s)))
                    .put("target", target("anchor", p.anchor, p.progress)).toString()
                main.post { webView?.loadUrl(server.urlFor(p.path)) }
                return
            }
        }
        if (s.scrolling != old.scrolling && !loading) {
            // Scrolling, the pages round the book's chapters are shown as one section each; turning pages, each on its
            // own. In them, the place is opened again (with the new settings), so they're shown the new way.
            val p = position
            val at = p?.let { chapters.indexOfFirst { c -> c.path == it.path } }?.takeIf { it >= 0 } ?: chapterIndex
            if (scrollSections.any { at in it || chapterIndex in it }) {
                stopTurn()
                startJson = JSONObject(startJson.ifEmpty { "{}" }).put("settings", JSONObject(settingsJs(s))).toString()
                open(at, if (p != null) target("anchor", p.anchor, p.progress) else target("start"), again = true)
                return
            }
        }
        // What the page shows, or the room kept round it for the margins, changed: laid out again.
        val pageChanged = s.pageOnly() != old.pageOnly() || s.marginRoom(cutouts) != old.marginRoom(cutouts) || s.bandTop(cutouts) != old.bandTop(cutouts) || s.bandBottom(cutouts) != old.bandBottom(cutouts)
        if (pageChanged) stopTurn()
        startJson = JSONObject(startJson.ifEmpty { "{}" }).put("settings", JSONObject(settingsJs(s))).toString()
        main.post {
            webView?.setBackgroundColor(s.theme.bg.toInt())
            webView?.keepScreenOn = s.keepScreenOn || autoscroll
        }
        if (pageChanged) {
            js("KLR.apply(${quote(settingsJs(s))})")
        }
        if (autoscroll && (s.autoWpm != old.autoWpm || s.autoEnd != old.autoEnd || s.autoResume != old.autoResume)) tellAuto()
    }

    val currentBookmark: ReaderPosition?
        get() {
            val p = position ?: return null
            val half = if (pages > 1) 0.5f / (pages - 1) else 1f
            return bookmarks.firstOrNull { b ->
                b.path == p.path && (b.anchor == p.anchor || kotlin.math.abs(b.progress - p.progress) < half)
            }
        }

    fun toggleBookmark() {
        val existing = currentBookmark
        bookmarks = if (existing != null) {
            forget(existing.markId)
            bookmarks - existing
        } else {
            val p = position ?: return
            val mark = p.copy(at = System.currentTimeMillis(), id = java.util.UUID.randomUUID().toString())
            (bookmarks + mark).sortedWith(compareBy({ b -> chapters.indexOfFirst { it.path == b.path } }, { it.progress }))
        }
        saveSoon()
    }

    fun removeBookmark(b: ReaderPosition) {
        forget(b.markId)
        bookmarks = bookmarks - b
        saveSoon()
    }

    /** A bookmark or highlight deleted: it goes from the book's other devices and the Kobo too, when they're next synced. */
    private fun forget(id: String) {
        deletedMarks = deletedMarks + (id to System.currentTimeMillis())
    }

    // ---- highlights and notes ------------------------------------------------------------------------

    /** A highlight that was tapped, shown over the page with what can be done to it. [rect] is in page pixels. */
    data class OpenAnnotation(val id: String, val rect: android.graphics.RectF)

    var openAnnotation by mutableStateOf<OpenAnnotation?>(null)
    /** The highlight whose note is being written. */
    var editingNote by mutableStateOf<Annotation?>(null)
    /** Words to look up (the look-up sheet is showing). */
    var lookUpText by mutableStateOf<String?>(null)

    /** The words are looked up as lore: what they are in the story so far, rather than what they mean (see LoreCard). */
    var lookUpLore by mutableStateOf(false)

    /** The paragraph the words being looked up are in, to tell how they're used there. */
    var lookUpParagraph: String = ""
        private set

    /** Where on the page the words being looked up are, for what's found to be shown beside them. */
    var lookUpRect: android.graphics.RectF? = null
        private set

    /** The same a line at a time, to mark the words while they're being looked up. */
    var lookUpLines: List<android.graphics.RectF> = emptyList()
        private set
    /** Words to search the book for (the search panel opens with them). */
    var searchRequest by mutableStateOf<String?>(null)

    fun annotation(id: String): Annotation? = annotations.firstOrNull { it.id == id }

    /** Shown for a moment while a swipe down the left edge changes the brightness. */
    var levelHint by mutableStateOf<Float?>(null)

    /** Where each chapter starts, as a share of the book, for marks on the progress bar. */
    val chapterMarks: List<Float>
        get() {
            if (chapters.size < 2) return emptyList()
            val out = ArrayList<Float>()
            var acc = 0f
            for (i in chapters.indices) {
                if (i > 0 && chapters[i].linear && !isKnownJoined(i - 1)) out += acc / shareTotal
                acc += shares.getOrElse(i) { 0f }
            }
            return out
        }

    /** The contents panel's tab (contents, bookmarks, highlights), kept while the book is open. */
    var contentsTab by mutableStateOf(0)

    /**
     * The group of reading settings open (text, screen, layout, turning pages, autoscroll, by number), or -1 for the
     * settings' first page. Back to the first page each time the settings close.
     */
    var lookTab by mutableStateOf(-1)

    /** For pictures of the reading screen in tests. */
    internal fun showAnnotationsForPreview(list: List<Annotation>) {
        annotations = list
    }

    private fun annotationsJs(path: String) = org.json.JSONArray().apply {
        annotations.filter { it.path == path }.forEach { put(it.toJs()) }
    }

    private fun pushAnnotations() {
        val c = chapter ?: return
        js("KLR.setAnnotations(${quote(JSONObject().put("list", annotationsJs(c.path)).toString())})")
    }

    private fun changeAnnotations(list: List<Annotation>) {
        annotations = list
        // The next chapter opened carries them; this one is told now.
        startJson = runCatching { JSONObject(startJson).put("annotations", annotationsJs(chapter?.path.orEmpty())).toString() }.getOrDefault(startJson)
        pushAnnotations()
        saveSoon()
    }

    /** Where the chapter order puts a chapter file, for sorting highlights. */
    fun chapterOrder(path: String): Int = chapters.indexOfFirst { it.path == path }.let { if (it < 0) Int.MAX_VALUE else it }

    /** What's selected in the page, or null. */
    private fun withSelection(then: (JSONObject?) -> Unit) {
        val v = webView ?: return then(null)
        v.evaluateJavascript("KLR.selection()") { r ->
            val text = runCatching { org.json.JSONTokener(r).nextValue() as? String }.getOrNull()
            then(text?.takeIf { it.isNotEmpty() }?.let { runCatching { JSONObject(it) }.getOrNull() })
        }
    }

    /** One of the reader's items on the selection toolbar; [done] closes the toolbar. */
    fun selectionAction(action: SelectionAction, done: () -> Unit) {
        withSelection { sel ->
            if (sel == null) {
                done()
                return@withSelection
            }
            when (action) {
                SelectionAction.HIGHLIGHT -> addAnnotation(sel)
                SelectionAction.NOTE -> addAnnotation(sel)?.let { editingNote = it }
                SelectionAction.LOOK_UP, SelectionAction.LORE -> {
                    lookUpParagraph = sel.optString("para")
                    fun box(r: JSONObject): android.graphics.RectF {
                        val x = r.optDouble("x", 0.0).toFloat()
                        val y = r.optDouble("y", 0.0).toFloat()
                        return android.graphics.RectF(x, y, x + r.optDouble("w", 0.0).toFloat(), y + r.optDouble("h", 0.0).toFloat())
                    }
                    lookUpRect = sel.optJSONObject("rect")?.let { box(it) }
                    lookUpLines = sel.optJSONArray("lines")?.let { all -> (0 until all.length()).mapNotNull { i -> all.optJSONObject(i)?.let { box(it) } } }.orEmpty()
                    lookUpLore = action == SelectionAction.LORE
                    lookUpText = sel.optString("text").trim()
                }
                SelectionAction.SEARCH -> searchRequest = sel.optString("text").replace(Regex("\\s+"), " ").trim()
                SelectionAction.ASK -> askRequest = sel.optString("text").replace(Regex("[ \\t]+"), " ").trim()
            }
            js("KLR.clearSelection()")
            done()
        }
    }

    private fun addAnnotation(sel: JSONObject): Annotation? {
        val c = chapter ?: return null
        // The same passage again: it's already highlighted.
        annotations.firstOrNull { it.path == c.path && it.start == sel.optString("start") && it.end == sel.optString("end") }?.let { return it }
        val chapterAt = sel.optDouble("progress", 0.0).toFloat()
        var before = 0f
        for (i in 0 until chapterIndex) before += shares.getOrElse(i) { 0f }
        val book = ((before + shares.getOrElse(chapterIndex) { 0f } * chapterAt) / shareTotal).coerceIn(0f, 1f)
        val a = Annotation(
            path = c.path,
            start = sel.optString("start"),
            end = sel.optString("end"),
            text = sel.optString("text"),
            occurrence = sel.optInt("occurrence", 0),
            color = settings.highlightColor,
            style = settings.highlightStyle,
            chapterTitle = chapterTitle,
            bookProgress = book,
        )
        changeAnnotations(annotations + a)
        return a
    }

    fun updateAnnotation(a: Annotation) {
        changeAnnotations(annotations.map { if (it.id == a.id) a.copy(modified = System.currentTimeMillis()) else it })
    }

    fun removeAnnotation(id: String) {
        if (openAnnotation?.id == id) openAnnotation = null
        forget(id)
        changeAnnotations(annotations.filterNot { it.id == id })
    }

    /** Goes to a highlight, wherever it is in the book, and flashes it. */
    fun goTo(a: Annotation) {
        val i = chapters.indexOfFirst { it.path == a.path }.takeIf { it >= 0 } ?: return
        stopTurn()
        open(i, target("range", extra = mapOf("start" to a.start, "end" to a.end, "text" to a.text, "occurrence" to a.occurrence, "flash" to true)))
    }

    fun dismissEnd() {
        atEnd = false
    }

    /** Goes to the footnote itself, remembering the page to come back to. */
    fun followNote(href: String) {
        remember()
        followBookLink(href)
    }

    // ---- search ---------------------------------------------------------------------------------

    /** The last search, so it's still there when the search panel opens again. */
    var lastSearch: String = ""
    var lastHits: List<ReaderHit> = emptyList()

    suspend fun search(query: String): List<ReaderHit> = withContext(Dispatchers.Default) {
        if (query.isBlank()) return@withContext emptyList()
        val matches = runCatching { FindReplace.search(files, structure, FindReplace.Options(query.trim()), limit = 2000) }.getOrDefault(emptyList())
        val seen = HashMap<String, Int>()
        matches.map { m ->
            val k = seen.merge(m.path, 1, Int::plus)!! - 1
            val index = chapters.indexOfFirst { it.path == m.path }
            ReaderHit(
                chapterIndex = index,
                chapter = m.chapter,
                before = m.before,
                text = m.text,
                after = m.after,
                target = target("search", extra = mapOf("text" to m.text, "occurrence" to k, "segment" to m.segment, "offset" to m.start)).toString(),
            )
        }.filter { it.chapterIndex >= 0 }
    }

    fun clearSearch() = js("KLR.clear()")

    // ---- keeping the place ----------------------------------------------------------------------

    private fun saveSoon() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(600)
            val s = store ?: return@launch
            // The place as it is now, written away from the screen, so the next turn of the page never waits on it.
            val (n, state) = nextSave()
            withContext(Dispatchers.IO) { write(s, n, state) }
        }
    }

    fun saveNow() {
        val s = store ?: return
        val (n, state) = nextSave()
        write(s, n, state)
    }

    /** Counts the saves asked for (on the main thread), so one written late never overwrites a newer one. */
    private var savesAsked = 0L
    private var savedUpTo = 0L
    private val saving = Any()

    private fun nextSave(): Pair<Long, ReaderState> =
        // Not started, it's kept with no place: not read yet (or still finished, if it was). Kept, it's been begun.
        ++savesAsked to ReaderState(position.takeUnless { notStarted }?.copy(begun = true), bookmarks, annotations, deletedMarks, koboMarks)

    private fun write(s: ReaderStore, n: Long, state: ReaderState) = synchronized(saving) {
        if (n > savedUpTo) {
            s.save(state)
            savedUpTo = n
        }
    }

    /**
     * The last of the pages before the book's chapters: the cover, title page, contents and the like, one after
     * another from its start, or its contents page, if that's among its first pages (-1 if it has none of them).
     */
    private val frontEnd: Int by lazy {
        runCatching {
            val linear = chapters.indices.filter { chapters[it].linear }
            val firstPages = linear.take(FRONT_PAGES_AT_MOST)
            val run = firstPages.takeWhile { isMatter(it) }
            // Every one of its first pages like that (a book of pictures, say): none of them count as before its chapters.
            val runEnd = if (run.size == firstPages.size) -1 else run.lastOrNull() ?: -1
            val contents = firstPages.lastOrNull { CONTENTS_TITLE.matches(chapters[it].title.trim()) } ?: -1
            maxOf(runEnd, contents).takeIf { it < (linear.lastOrNull() ?: -1) } ?: -1
        }.getOrDefault(-1)
    }

    /** It hadn't been read when it was opened, and opened at its start. */
    private var openedFresh = false
    /** Where it opened then: the first place the page told. */
    private var freshPlace: ReaderPosition? = null

    /**
     * Not started: on the book's first page (its cover, say), or still where it opened when it hadn't been read (or
     * taken back there). Then it isn't being read: it's kept as not read yet.
     */
    val notStarted: Boolean
        get() {
            // Judged by the place itself (not what's on screen, which may not be there yet): its chapter, how far into it
            // and how far into the book.
            val p = position ?: return true
            val first = chapters.indexOfFirst { it.linear }.takeIf { it >= 0 } ?: 0
            val i = chapters.indexOfFirst { it.path == p.path }
            if (i in 0..first && p.progress <= 0.001f && p.bookProgress <= 0.0005f) return true
            // Not read past the pages before its chapters yet: still not started, scrolled through or not.
            if (!readPastFront && i in 0..frontEnd) return true
            val f = freshPlace ?: return false
            return f.path == p.path && f.anchor == p.anchor && abs(f.progress - p.progress) < 0.001f
        }

    private inner class Bridge {
        @JavascriptInterface
        fun start(): String = startJson

        @JavascriptInterface
        fun ready(json: String) = main.post {
            loading = false
            update(json)
            turner?.chapterReady()
        }

        @JavascriptInterface
        fun position(json: String) = main.post { update(json) }

        @JavascriptInterface
        fun edge(direction: Int) = main.post {
            if (turner?.edge(direction) != true) {
                if (direction > 0) nextChapter() else previousChapter(atItsEnd = true)
            }
        }

        /** A page turn the app is to draw (Curl, Fade); [y] is where on the page it was asked for, 0 to 1. */
        @JavascriptInterface
        fun turn(direction: Int, y: Double) = main.post {
            if (turner?.turn(direction, y.toFloat()) != true) js("KLR.turnNow($direction)")
        }

        @JavascriptInterface
        fun selecting(on: Boolean) {
            selecting = on
        }

        /** A highlight was tapped. */
        @JavascriptInterface
        fun annotation(json: String) = main.post {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return@post
            val r = o.optJSONObject("rect") ?: JSONObject()
            val x = r.optDouble("x", 0.0).toFloat()
            val y = r.optDouble("y", 0.0).toFloat()
            openAnnotation = OpenAnnotation(o.optString("id"), android.graphics.RectF(x, y, x + r.optDouble("w", 0.0).toFloat(), y + r.optDouble("h", 0.0).toFloat()))
        }

        @JavascriptInterface
        fun tap(zone: String) = main.post { if (zone == "center" && !menuLocked) controlsVisible = !controlsVisible }

        @JavascriptInterface
        fun link(json: String) = main.post {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return@post
            positionFrom(o.optString("from"))?.let { jumpedFrom(it) }
            followBookLink(o.optString("href"))
        }

        @JavascriptInterface
        fun jumped(json: String) = main.post { positionFrom(json)?.let { jumpedFrom(it) } }

        @JavascriptInterface
        fun note(json: String) = main.post {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return@post
            note = ReaderNote(o.optString("html"), o.optString("href"))
        }

        @JavascriptInterface
        fun image(src: String) = main.post { image = src }

        @JavascriptInterface
        fun external(url: String) = main.post { externalLink = url }

        /** Autoscroll stopped in the page (a touch, the end of a chapter), as it was set to. */
        @JavascriptInterface
        fun auto(json: String) = main.post {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return@post
            if (!o.optBoolean("on")) {
                autoscroll = false
                startJson = runCatching { JSONObject(startJson).apply { remove("auto") }.toString() }.getOrDefault(startJson)
                webView?.keepScreenOn = settings.keepScreenOn
            }
        }

        @JavascriptInterface
        fun log(message: String) = AppLog.d("Reader", message)
    }

    private fun positionFrom(json: String): ReaderPosition? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val c = chapter ?: return null
        return ReaderPosition(c.path, o.optString("anchor").takeIf { it.isNotEmpty() && it != "null" }, o.optDouble("progress", 0.0).toFloat(),
            bookProgress, o.optString("snippet"), c.title)
    }

    private fun update(json: String) {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        pages = o.optInt("pages", 1).coerceAtLeast(1)
        if (o.has("spread")) spread = o.optBoolean("spread")
        if (o.has("scrolled")) scrolledHere = o.optBoolean("scrolled")
        chapterPages = o.optInt("columns", pages * perScreen).coerceIn(1, pages * perScreen)
        o.optJSONObject("frame")?.let { f ->
            frame = PageFrame(
                width = f.optDouble("w", 0.0).toFloat(),
                height = f.optDouble("h", 0.0).toFloat(),
                perScreen = f.optInt("perScreen", 1).coerceIn(1, 2),
                padX = f.optDouble("padX", 0.0).toFloat(),
                col = f.optDouble("col", 0.0).toFloat(),
                padTop = f.optDouble("padTop", 0.0).toFloat(),
                padBottom = f.optDouble("padBottom", 0.0).toFloat(),
            ).takeIf { it.width > 0f && it.col > 0f }
        }
        if (o.has("picture")) picturePage = o.optBoolean("picture")
        if (o.has("blank")) blankBefore = if (perScreen == 2) o.optInt("blank", 0).coerceIn(0, 1) else 0
        else if (perScreen != 2) blankBefore = 0
        if (o.has("display")) displayPage = o.optBoolean("display")
        val newPage = o.optInt("page", 0)
        if (jumpedFrom != null && (newPage != page || chapterIndex != reportedChapter)) {
            // Landing is one move; a page on from there, the way back over the page goes (the controls' stays).
            if (++movesSinceJump > 1) jumpedFrom = null
        }
        reportedChapter = chapterIndex
        page = newPage
        // The chapter's pages at this text size and page size, for counting pages through the book. Laid
        // out differently, the pages counted so far no longer hold.
        if (o.has("layout")) {
            val raw = o.optString("layout")
            val key = raw + "|" + settings.joinOpenings + turnsKey().let { if (it.isEmpty()) "" else "|$it" }
            if (key != layoutKey) {
                layoutKey = key
                laidOutPages.clear()
            }
            if (laidOutPages[chapterIndex] != chapterPages) laidOutPages[chapterIndex] = chapterPages
            // Every chapter counted at this layout, so pages keep their numbers wherever the reader goes.
            countPagesFor(key, raw)
            exactPages()?.getOrNull(chapterIndex)?.let { n ->
                if (n != chapterPages && n > 0) AppLog.d("Reader", "Chapter $chapterIndex laid out at $chapterPages pages; counted at $n")
            }
        }
        // Scrolling says how far down the chapter it is; pages are counted.
        chapterProgress = if (o.has("progress")) o.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f)
        else if (pages > 1) page.toFloat() / (pages - 1) else 0f
        countReading()
        scrollPart = if (settings.scrolling) o.optInt("part", -1) else -1
        val c = chapter ?: return
        if (o.has("anchor") || o.has("snippet")) {
            val anchor = o.optString("anchor").takeIf { it.isNotEmpty() && it != "null" }
            // Scrolling a section of pages shown as one, a place in one of them is kept as a place in that page, so
            // it's found turning pages too (and where the section's put together differently).
            val inPart = anchor?.let { PART_PLACE.matchEntire(it) }?.let { m -> m.groupValues[1].toIntOrNull()?.takeIf { it in chapters.indices }?.let { it to m.groupValues[2] } }
            position = if (inPart != null) ReaderPosition(
                path = chapters[inPart.first].path,
                anchor = inPart.second.removePrefix("/"),
                progress = 0f,
                bookProgress = bookProgress,
                snippet = o.optString("snippet"),
                chapterTitle = titleOf(inPart.first),
            ) else ReaderPosition(
                path = c.path,
                anchor = anchor,
                progress = chapterProgress,
                bookProgress = bookProgress,
                snippet = o.optString("snippet"),
                chapterTitle = chapterTitle,
            )
            if (openedFresh && freshPlace == null) freshPlace = position
            // Into the book's chapters: it's being read from here on, even going back to its contents.
            if (!readPastFront && chapters.indexOfFirst { it.path == position?.path } > frontEnd) readPastFront = true
            saveSoon()
        }
    }

    /**
     * Scrolling a section of pages shown as one: the one of them at the top of the screen, by its chapter's number;
     * -1 elsewhere.
     */
    var scrollPart by mutableStateOf(-1)
        private set

    /** Scrolling: the chapter whose heading goes over what's at the top of the screen (in a section, its page at the top). */
    val scrollHeadIndex: Int get() = scrollPart.takeIf { it >= 0 && settings.scrolling } ?: chapterIndex

    /**
     * Scrolling: whether what's at the top of the screen has a heading over it. Not a cover, a title page, a copyright
     * page or another of the pages a printed book has no headings on (pictures, dedications, epigraphs); the
     * contents, the chapters, a foreword and the rest have.
     */
    val scrollHeaded: Boolean get() = headed(scrollHeadIndex)

    private fun headed(i: Int): Boolean {
        val c = chapters.getOrNull(i) ?: return true
        if (NO_HEAD_TITLE.matches(c.title.trim())) return false
        val kind = kinds[i] ?: if (sectionAt(i) != null) runCatching { pageKind(i) }.getOrNull() else null
        if (kind != null && kind != PageKind.TEXT && kind != PageKind.SHORT) return false
        // The pages before the book's chapters have headings from its contents on.
        val section = sectionAt(i)
        if (section != null && section.first == firstLinear) {
            val contents = section.firstOrNull { CONTENTS_TITLE.matches(chapters[it].title.trim()) } ?: return false
            return i >= contents
        }
        return true
    }

    /** Scrolling: the heading's chapter title for what's at the top of the screen (see [headChapterTitle]). */
    val scrollHeadTitle: String get() = HeadTitles.chapter(chapterNameOf(scrollHeadIndex))

    /** For tests: the chapter at [path] as the reader is given it (with what's shown in front of it). */
    internal fun servedText(path: String): String? = files.text(path)?.let { joined(path, it) ?: it }

    /** For tests: as if the page reported [json] (where it is, and how it's laid out). */
    internal fun reported(json: String) = update(json)

    /** For tests: as if the chapter had finished laying out, at [json]. */
    internal fun readied(json: String) {
        loading = false
        update(json)
    }

    /** For tests: the chapters' lengths have been counted. */
    internal val lengthsCounted: Boolean get() = lengthsKnown

    /** For pictures of the reader: the time its margins show, in place of the time now. */
    internal var timeForPreview: Long? = null

    /** For pictures of the reading screen in tests, where there's no WebView to report pages. */
    /** For pictures of the reader made without a WebView: what the page is told as chapter [index] opens at its start. */
    internal fun startForPreview(index: Int): String {
        open(index, target("start"))
        return startJson
    }

    /** For pictures of the reader in tests: the words in each chapter, as if they'd been counted. */
    internal fun wordsForPreview(words: IntArray) {
        chapterWords = words
        wordsCounted = true
    }

    /** For pictures and tests: [text] being looked up, from [paragraph]. */
    internal fun lookUpForPreview(text: String, paragraph: String, rect: android.graphics.RectF? = null, lore: Boolean = false) {
        lookUpParagraph = paragraph
        lookUpRect = rect
        lookUpLines = listOfNotNull(rect)
        lookUpLore = lore
        lookUpText = text
    }

    /** Looks up the words of a highlight ([text], shown at [rect]): there's no sentence to go with them. */
    fun lookUpHighlight(text: String, rect: android.graphics.RectF?) {
        lookUpParagraph = ""
        lookUpRect = rect
        lookUpLines = emptyList()
        lookUpLore = false
        lookUpText = text
    }

    internal fun showForPreview(chapter: Int, page: Int, pages: Int, columns: Int = pages, twoUp: Boolean = false, blank: Int = 0, display: Boolean = false) {
        chapterIndex = chapter
        this.page = page
        this.pages = pages
        spread = twoUp
        blankBefore = if (twoUp) blank else 0
        displayPage = display
        chapterPages = columns
        chapterProgress = if (pages > 1) page.toFloat() / (pages - 1) else 0f
        loading = false
        laidOutPages[chapter] = columns
    }

    companion object {
        const val WORDS_PER_MINUTE = 250f
        /** The most words one turn of the page reads: two full pages side by side, and some. */
        const val MOST_WORDS_A_TURN = 1800f

        /** [pages] as a guess is given: exact under 100, to the nearest 10 under 1,000, then to the nearest 100. */
        internal fun roughly(pages: Int): Int = when {
            pages < 100 -> pages
            pages < 1000 -> (pages + 5) / 10 * 10
            else -> (pages + 50) / 100 * 100
        }

        /** The names of a book's chapters, and of what's read like one (a prologue, a foreword): never pages round it. */
        internal val CONTENT_TITLE = Regex(
            "(?i)^\\W*(chapter|chap\\.?|part|book|section|prologue|epilogue|foreword|introduction|preface|afterword|interlude|letter|" +
                "\\d+|[ivxlcdm]+)\\b.*$"
        )

        /** A place in a page of a section shown as one (see reader.js): its page's box, then the place in that page. */
        internal val PART_PLACE = Regex("^@" + ChapterOpenings.SECTION_PART + "(\\d+)(/?.*)$")

        /** The name of a book's contents page. */
        internal val CONTENTS_TITLE = Regex("(?i)^\\W*(table of )?contents\\W*$")

        /** How far into the book its contents page may be and still count as one of the pages before its chapters. */
        private const val FRONT_PAGES_AT_MOST = 12

        /** The names of the pages a printed book has no headings on: its cover, title page, copyright page and the like. */
        internal val NO_HEAD_TITLE = Regex(
            "(?i)^\\W*(cover|title(\\s*page)?|half[- ]?title|copyright( page)?|dedication|epigraph|frontispiece|imprint|" +
                "also by.*|books by.*|other (books|titles) by.*|by the same author.*|praise( for.*)?)\\W*$"
        )

        /** The names of the pages round a book: before its chapters, and after them. */
        internal val MATTER_TITLE = Regex(
            "(?i)^\\W*(cover|title(\\s*page)?|half[- ]?title|copyright( page)?|dedication|epigraph|(table of )?contents|also by.*|" +
                "books by.*|other (books|titles) by.*|by the same author.*|praise( for.*)?|imprint|frontispiece|landmarks|" +
                "about the (author|publisher|illustrator|translator|book)s?|acknowledge?ments?|credits|colophon|newsletter.*|" +
                "sign up.*|thank you( for reading)?.*|reading group guide|discussion questions|questions for discussion|" +
                "(an )?excerpt.*|preview.*|sneak peek.*|coming soon.*|more from.*)\\W*$"
        )
    }
}
