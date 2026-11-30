package dev.kolib.app.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * Works through a book by meaning as it's read, a chapter at a time, in the background (see [Meaning]): only while
 * that's turned on and its model is here, and making way for anything asked of the AI.
 */
class MeaningIndexer(
    private val hub: AiHub,
    /** Where the book's passages by meaning are kept. */
    val store: MeaningStore,
    /** A chapter's name, by its place in the book. */
    private val title: (Int) -> String,
    /** A chapter's paragraphs, by its place in the book. */
    private val paragraphs: (Int) -> List<String>,
) {
    private val now = MutableStateFlow<Pair<Int, Int>?>(null)
    /** How far it's got while it's at work: the chapters done, of those read. Null when it isn't. */
    val progress: StateFlow<Pair<Int, Int>?> = now

    /** Works through those of [chapters] (by their place in the book) it hasn't yet. Returns when it has, or can't go on. */
    suspend fun run(chapters: List<Int>) {
        if (!hub.meaningReady()) return
        // The chapters nearest where the reader is first: what's asked about is most often what's just been read.
        val todo = chapters.filter { it !in store.indexed() }.sortedDescending()
        if (todo.isEmpty()) return
        var done = chapters.size - todo.size
        now.value = done to chapters.size
        try {
            for (c in todo) {
                val ps = withContext(Dispatchers.Default) { paragraphs(c) }
                val ranges = Meaning.passages(ps)
                val name = title(c)
                val vectors = ArrayList<FloatArray>()
                for (batch in ranges.chunked(BATCH)) {
                    val texts = batch.map { r -> Meaning.document(name, ps.subList(r.first, r.last + 1).joinToString("\n")) }
                    while (true) {
                        if (!hub.meaningReady()) return
                        when (val got = hub.embedInBackground(texts)) {
                            is AiHub.Embedded.Done -> {
                                vectors += got.vectors
                                // A moment's rest between steps, so reading stays smooth while it works.
                                delay(REST_MS)
                                break
                            }
                            // Something was asked of the AI: it waits its turn.
                            AiHub.Embedded.Busy -> delay(3_000)
                            AiHub.Embedded.Failed -> return
                        }
                    }
                }
                withContext(Dispatchers.IO) { store.add(c, ranges.zip(vectors) { r, v -> Meaning.Chunk(c, r.first, r.last, v) }) }
                done++
                now.value = done to chapters.size
            }
        } finally {
            now.value = null
        }
    }

    /**
     * The passages of what's been [read] (each chapter's place, name and paragraphs, the last up to where the reader is)
     * nearest in meaning to [question], at most [most] of them: on the AI's own thread (in AiHub.use). None where
     * finding them by meaning isn't ready.
     */
    fun nearest(question: String, read: List<Triple<Int, String, List<String>>>, most: Int = 6): List<BookText.Passage> {
        val v = hub.embedHere(listOf(Meaning.query(question)))?.firstOrNull() ?: return emptyList()
        val byChapter = read.associate { it.first to it.third }
        return store.nearest(v, read, most).flatMap { (c, _) ->
            val ps = byChapter[c.chapter].orEmpty()
            (c.from..c.to).mapNotNull { i -> ps.getOrNull(i)?.let { BookText.Passage(c.chapter, i, it) } }
        }
    }

    companion object {
        /** Passages worked out at a time: as many as the meaning model takes at once. */
        const val BATCH = 4
        private const val REST_MS = 150L
    }
}
