package dev.kolib.app.ai

import dev.kolib.app.log.AppLog
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.sqrt

/**
 * Finding the parts of a book by what they mean, and not only by the words they share with a question: each passage
 * turned into a list of numbers by a small model of its own (see [AiModels.meaning]), kept beside the book, and
 * compared with the question's. Only what's been read is ever looked through.
 */
object Meaning {
    /** How many of each list's numbers are kept: its model's lists can be cut to this and still work well. */
    const val DIMS = 256

    /** How a book's passages are made: when this changes, books are indexed again. */
    const val FORMAT = 1

    /** A passage of a chapter (its paragraphs [from] to [to]) and its list of numbers. */
    class Chunk(val chapter: Int, val from: Int, val to: Int, val vector: FloatArray)

    /** A chapter's [paragraphs] gathered into passages of about [words] words each: their first and last paragraphs. */
    fun passages(paragraphs: List<String>, words: Int = 110): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = 0
        var count = 0
        for ((i, p) in paragraphs.withIndex()) {
            val n = p.split(Regex("\\s+")).count { it.isNotEmpty() }
            if (count > 0 && count + n > words) {
                out += start until i
                start = i
                count = 0
            }
            count += n
        }
        if (start < paragraphs.size && count > 0) out += start until paragraphs.size
        return out
    }

    /** What the model is given of a passage: its chapter's name and its words, as the model was taught. */
    fun document(chapter: String, text: String): String = "title: ${chapter.ifBlank { "none" }} | text: $text"

    /** What it's given of a question. */
    fun query(question: String): String = "task: question answering | query: $question"

    /** [v]'s first [DIMS] numbers, made a unit's length again. */
    fun cut(v: FloatArray): FloatArray {
        val out = v.copyOf(minOf(DIMS, v.size))
        var sum = 0.0
        for (x in out) sum += x * x
        val scale = if (sum > 0) (1.0 / sqrt(sum)).toFloat() else 0f
        for (i in out.indices) out[i] *= scale
        return out
    }

    fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in 0 until minOf(a.size, b.size)) s += a[i] * b[i]
        return s
    }
}

/** A book's passages by meaning, in [file] beside it. Safe to use from more than one thread. */
class MeaningStore(private val file: File) {
    private var chunks: List<Meaning.Chunk> = emptyList()
    private var done: Set<Int> = emptySet()
    private var loaded = false

    @Synchronized
    private fun load() {
        if (loaded) return
        loaded = true
        if (!file.isFile) return
        runCatching {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != Meaning.FORMAT) return
                val dims = input.readInt()
                val chapters = (0 until input.readInt()).map { input.readInt() }.toSet()
                val n = input.readInt()
                val list = ArrayList<Meaning.Chunk>(n)
                repeat(n) {
                    val chapter = input.readInt()
                    val from = input.readInt()
                    val to = input.readInt()
                    list += Meaning.Chunk(chapter, from, to, FloatArray(dims) { input.readFloat() })
                }
                chunks = list
                done = chapters
            }
        }.onFailure {
            AppLog.w("AI", "A book's meaning index couldn't be read: it's made again", it)
            chunks = emptyList()
            done = emptySet()
        }
    }

    /** The chapters (by their place in the book) indexed so far. */
    @Synchronized
    fun indexed(): Set<Int> {
        load()
        return done
    }

    /** Adds [chapter]'s passages, and keeps the index. */
    @Synchronized
    fun add(chapter: Int, passages: List<Meaning.Chunk>) {
        load()
        chunks = chunks.filter { it.chapter != chapter } + passages
        done = done + chapter
        runCatching {
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            DataOutputStream(part.outputStream().buffered()).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(Meaning.FORMAT)
                out.writeInt(Meaning.DIMS)
                out.writeInt(done.size)
                done.forEach { out.writeInt(it) }
                out.writeInt(chunks.size)
                for (c in chunks) {
                    out.writeInt(c.chapter)
                    out.writeInt(c.from)
                    out.writeInt(c.to)
                    for (i in 0 until Meaning.DIMS) out.writeFloat(c.vector.getOrElse(i) { 0f })
                }
            }
            if (!part.renameTo(file)) {
                file.delete()
                part.renameTo(file)
            }
        }.onFailure { AppLog.w("AI", "A book's meaning index couldn't be kept", it) }
    }

    /**
     * The passages nearest in meaning to [query] (a question's numbers), best first, at most [most]: only from what's
     * been [read] (each chapter's place in the book and its paragraphs, the last up to where the reader is), and only
     * those near enough to be worth reading.
     */
    @Synchronized
    fun nearest(query: FloatArray, read: List<Triple<Int, String, List<String>>>, most: Int, least: Float = 0.3f): List<Pair<Meaning.Chunk, Float>> {
        load()
        val readTo = read.associate { it.first to it.third.size }
        return chunks.asSequence()
            .filter { c -> readTo[c.chapter]?.let { c.to < it } == true }
            .map { it to Meaning.dot(it.vector, query) }
            .filter { it.second >= least }
            .sortedByDescending { it.second }
            .take(most)
            .toList()
    }

    companion object {
        private const val MAGIC = 0x4B4C4D49 // "KLMI"
    }
}
