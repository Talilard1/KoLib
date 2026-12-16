package dev.kolib.app.dict

import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.IntBuffer
import java.nio.channels.FileChannel
import java.util.zip.Inflater

/**
 * A dictionary in StarDict's form, as the Wiktionary dictionaries KoLib downloads come (see Dictionaries): its words
 * in order in the .idx file, the other forms of words that point at them in the .syn (“brooded” at “brood”), and
 * what each word's entry says in the .dict.dz. That one is packed in pieces that are each unpacked by themselves, so
 * an entry is read without unpacking the rest of it: a dictionary of a gigabyte takes a few pieces of 60 KB to read.
 *
 * The files are read where they are, not into memory, but for where each word starts in them: that's worked out once,
 * as the dictionary is set up ([prepare]), and kept in files of its own beside them.
 */
class StarDict(val dir: File) : Closeable {
    /** What the .ifo says of the dictionary: its name ("bookname"), how many words it has ("wordcount")… */
    val info: Map<String, String>
    private val base: String
    private val wide: Boolean
    private val idx: ByteBuffer
    private val idxAt: IntBuffer
    /** The words in the order they're looked for in, where that isn't the order the .idx has them in. */
    private val idxOrder: IntBuffer?
    private val syn: ByteBuffer?
    private val synAt: IntBuffer?
    private val synOrder: IntBuffer?
    private val text: Entries

    init {
        val ifo = dir.listFiles { f -> f.name.endsWith(".ifo") }?.firstOrNull() ?: throw IOException("No dictionary in ${dir.name}")
        base = ifo.name.removeSuffix(".ifo")
        info = readInfo(ifo)
        wide = info["idxoffsetbits"] == "64"
        if (!File(dir, "$base.idx.at").isFile) prepare(dir)
        idx = map(File(dir, "$base.idx"))
        idxAt = map(File(dir, "$base.idx.at")).asIntBuffer()
        idxOrder = File(dir, "$base.idx.order").takeIf { it.isFile }?.let { map(it).asIntBuffer() }
        val synFile = File(dir, "$base.syn")
        syn = synFile.takeIf { it.isFile && it.length() > 0 }?.let { map(it) }
        synAt = syn?.let { map(File(dir, "$base.syn.at")).asIntBuffer() }
        synOrder = File(dir, "$base.syn.order").takeIf { syn != null && it.isFile }?.let { map(it).asIntBuffer() }
        val dz = File(dir, "$base.dict.dz")
        text = if (dz.isFile) Dictzip(dz) else Plain(File(dir, "$base.dict"))
    }

    /** The dictionary's name, as it calls itself. */
    val name: String get() = info["bookname"].orEmpty()

    /** How many entries it has (a word with two kinds, a noun and a verb, can have two). */
    val size: Int get() = idxAt.limit()

    /** The entries for [word] as it's written, in the dictionary's order: where to read each with [entry]. */
    fun find(word: String): List<Int> {
        val key = word.toByteArray(Charsets.UTF_8)
        if (key.isEmpty() || key.contains(0)) return emptyList()
        return matches(key, idxAt.limit(), { idxAt.get(idxOrder?.get(it) ?: it) }, idx).map { idxOrder?.get(it) ?: it }
    }

    /** The entries the dictionary sends [word] to as another form of their words ("brooded" → "brood", as a verb). */
    fun forms(word: String): List<Int> {
        val syn = syn ?: return emptyList()
        val at = synAt ?: return emptyList()
        val key = word.toByteArray(Charsets.UTF_8)
        if (key.isEmpty() || key.contains(0)) return emptyList()
        return matches(key, at.limit(), { at.get(synOrder?.get(it) ?: it) }, syn).map { n ->
            val p = at.get(synOrder?.get(n) ?: n)
            syn.getInt(end(syn, p) + 1)
        }.filter { it in 0 until size }.distinct()
    }

    /** The word entry [i] is for. */
    fun word(i: Int): String {
        val p = idxAt.get(i)
        return string(idx, p, end(idx, p))
    }

    /** What entry [i] says (for Wiktionary's, a piece of HTML). */
    fun entry(i: Int): String {
        val p = idxAt.get(i)
        val e = end(idx, p) + 1
        val offset = if (wide) idx.getLong(e) else idx.getInt(e).toLong() and 0xffffffffL
        val length = idx.getInt(e + if (wide) 8 else 4)
        if (length < 0 || length > MOST_ENTRY) return ""
        return String(text.read(offset, length), Charsets.UTF_8)
    }

    override fun close() = text.close()

    /** Where the words equal to [key] are, between 0 and [count] in order, each word starting at [start] in [buf]. */
    private fun matches(key: ByteArray, count: Int, start: (Int) -> Int, buf: ByteBuffer): List<Int> {
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compare(buf, start(mid), key) < 0) lo = mid + 1 else hi = mid
        }
        val out = ArrayList<Int>(2)
        while (lo < count && compare(buf, start(lo), key) == 0) out += lo++
        return out
    }

    /** One of the dictionary's entries packed away, read back by where it is and how long it is. */
    private interface Entries : Closeable {
        fun read(offset: Long, length: Int): ByteArray
    }

    private class Plain(file: File) : Entries {
        private val file = RandomAccessFile(file, "r")
        override fun read(offset: Long, length: Int): ByteArray = synchronized(this) {
            val out = ByteArray(length)
            file.seek(offset)
            file.readFully(out)
            out
        }
        override fun close() = file.close()
    }

    /**
     * A .dict.dz: gzip, with a list at its start of how big each piece is packed ("RA", dictzip's), every piece
     * unpacking to the same length but the last. The last few pieces read are kept, as entries next to each other are
     * often read together.
     */
    private class Dictzip(file: File) : Entries {
        private val file = RandomAccessFile(file, "r")
        private val piece: Int
        private val starts: LongArray
        private val kept = object : LinkedHashMap<Int, ByteArray>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>?) = size > 6
        }

        init {
            val head = ByteArray(12)
            this.file.readFully(head)
            if (head[0] != 0x1f.toByte() || head[1] != 0x8b.toByte() || head[2] != 8.toByte()) throw IOException("not a dictzip file")
            val flags = head[3].toInt()
            if ((flags and 4) == 0) throw IOException("not a dictzip file")
            val extraLength = (head[10].toInt() and 0xff) or ((head[11].toInt() and 0xff) shl 8)
            val extra = ByteArray(extraLength)
            this.file.readFully(extra)
            var piece = 0
            var sizes = IntArray(0)
            var k = 0
            while (k + 4 <= extraLength) {
                val length = u16(extra, k + 2)
                if (extra[k] == 'R'.code.toByte() && extra[k + 1] == 'A'.code.toByte() && length >= 6) {
                    piece = u16(extra, k + 6)
                    val count = u16(extra, k + 8)
                    sizes = IntArray(count) { u16(extra, k + 10 + 2 * it) }
                }
                k += 4 + length
            }
            if (piece <= 0 || sizes.isEmpty()) throw IOException("not a dictzip file")
            var at = 12L + extraLength
            if ((flags and 8) != 0) at = after(at)
            if ((flags and 16) != 0) at = after(at)
            if ((flags and 2) != 0) at += 2
            this.piece = piece
            starts = LongArray(sizes.size + 1)
            starts[0] = at
            for (i in sizes.indices) starts[i + 1] = starts[i] + sizes[i]
        }

        /** Where the zero after the text at [at] (a name or a note in the header) is, and one on. */
        private fun after(at: Long): Long {
            file.seek(at)
            var p = at
            while (file.read().also { p++ } > 0) Unit
            return p
        }

        override fun read(offset: Long, length: Int): ByteArray = synchronized(this) {
            val out = ByteArray(length)
            var done = 0
            var n = (offset / piece).toInt()
            var from = (offset - n.toLong() * piece).toInt()
            while (done < length) {
                if (n >= starts.size - 1) throw IOException("past the end of the dictionary")
                val bytes = unpacked(n)
                val take = minOf(length - done, bytes.size - from)
                if (take <= 0) throw IOException("past the end of the dictionary")
                System.arraycopy(bytes, from, out, done, take)
                done += take
                from = 0
                n++
            }
            out
        }

        private fun unpacked(n: Int): ByteArray {
            kept[n]?.let { return it }
            val packed = ByteArray((starts[n + 1] - starts[n]).toInt() + 1)
            file.seek(starts[n])
            file.readFully(packed, 0, packed.size - 1)
            val inflater = Inflater(true)
            try {
                inflater.setInput(packed)
                val out = ByteArray(piece)
                var got = 0
                while (got < piece && !inflater.finished()) {
                    val m = inflater.inflate(out, got, piece - got)
                    if (m == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                    got += m
                }
                val bytes = if (got == piece) out else out.copyOf(got)
                kept[n] = bytes
                return bytes
            } finally {
                inflater.end()
            }
        }

        override fun close() = file.close()

        private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8)
    }

    companion object {
        /** No entry is read that's longer than this (Wiktionary's longest is about 140 KB). */
        private const val MOST_ENTRY = 4 shl 20

        /**
         * Works out where each word starts in the .idx and .syn in [dir], and keeps that in files beside them
         * (.idx.at, .syn.at), with the order to look words up in where the files don't have them in it (.order).
         * Done once, as the dictionary is set up; [stillWanted] can stop it.
         */
        fun prepare(dir: File, stillWanted: () -> Boolean = { true }) {
            val ifo = dir.listFiles { f -> f.name.endsWith(".ifo") }?.firstOrNull() ?: throw IOException("No dictionary in ${dir.name}")
            val base = ifo.name.removeSuffix(".ifo")
            val info = readInfo(ifo)
            val idx = File(dir, "$base.idx")
            if (!idx.isFile) throw IOException("The dictionary has no list of words")
            val step = if (info["idxoffsetbits"] == "64") 13 else 9
            prepare(idx, File(dir, "$base.idx.at"), File(dir, "$base.idx.order"), step, stillWanted)
            val syn = File(dir, "$base.syn")
            if (syn.isFile && syn.length() > 0) prepare(syn, File(dir, "$base.syn.at"), File(dir, "$base.syn.order"), 5, stillWanted)
        }

        /** Where each word starts in [list], each word followed by its zero and [step] - 1 bytes more. */
        private fun prepare(list: File, at: File, order: File, step: Int, stillWanted: () -> Boolean) {
            val buf = map(list)
            val starts = IntArrayList()
            var p = 0
            val limit = buf.limit()
            while (p < limit) {
                starts += p
                val e = end(buf, p)
                p = e + step
                if ((starts.size and 0xffff) == 0 && !stillWanted()) throw IOException("stopped")
            }
            if (p != limit) throw IOException("The dictionary's list of words is broken")
            write(at, starts.size) { starts[it] }
            var sorted = true
            for (i in 1 until starts.size) if (compare(buf, starts[i - 1], buf, starts[i]) > 0) { sorted = false; break }
            order.delete()
            if (!sorted) {
                val byOrder = sortedIndexes(starts.size, stillWanted) { a, b -> compare(buf, starts[a], buf, starts[b]) }
                write(order, byOrder.size) { byOrder[it] }
            }
        }

        /**
         * 0 until [count] in the order [compare] puts them in, without boxing each one (a dictionary can have a few
         * million words): runs already in order are found first, then merged two by two, so a list that's nearly in
         * order, as these are, is sorted in a few passes.
         */
        internal fun sortedIndexes(count: Int, stillWanted: () -> Boolean = { true }, compare: (Int, Int) -> Int): IntArray {
            var a = IntArray(count) { it }
            if (count < 2) return a
            var b = IntArray(count)
            // Where each run starts, and the end.
            val runs = IntArrayList()
            var i = 0
            while (i < count) {
                runs += i
                var j = i + 1
                while (j < count && compare(a[j - 1], a[j]) <= 0) j++
                // A short run is made longer by putting the next few in their places, so there are fewer to merge.
                val want = minOf(count, i + 32)
                while (j < want) {
                    val v = a[j]
                    var k = j - 1
                    while (k >= i && compare(a[k], v) > 0) {
                        a[k + 1] = a[k]
                        k--
                    }
                    a[k + 1] = v
                    j++
                }
                i = j
            }
            runs += count
            var starts = IntArray(runs.size) { runs[it] }
            while (starts.size > 2) {
                if (!stillWanted()) throw IOException("stopped")
                val next = IntArrayList()
                var r = 0
                while (r + 1 < starts.size) {
                    val lo = starts[r]
                    next += lo
                    if (r + 2 >= starts.size) {
                        System.arraycopy(a, lo, b, lo, starts[r + 1] - lo)
                        r += 1
                        continue
                    }
                    val mid = starts[r + 1]
                    val hi = starts[r + 2]
                    var x = lo
                    var y = mid
                    var o = lo
                    while (x < mid && y < hi) b[o++] = if (compare(a[x], a[y]) <= 0) a[x++] else a[y++]
                    while (x < mid) b[o++] = a[x++]
                    while (y < hi) b[o++] = a[y++]
                    r += 2
                }
                next += count
                starts = IntArray(next.size) { next[it] }
                val t = a
                a = b
                b = t
            }
            return a
        }

        private fun write(file: File, count: Int, value: (Int) -> Int) {
            val part = File(file.path + ".part")
            DataOutputStream(part.outputStream().buffered(1 shl 16)).use { out -> for (i in 0 until count) out.writeInt(value(i)) }
            if (!part.renameTo(file)) throw IOException("Couldn't save the dictionary")
        }

        private fun readInfo(ifo: File): Map<String, String> =
            ifo.readLines(Charsets.UTF_8).drop(1).mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it).trim() to l.substring(it + 1).trim() } }.toMap()

        private fun map(file: File): ByteBuffer = RandomAccessFile(file, "r").use { f ->
            f.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length())
        }

        /** Where the zero ending the word at [p] in [buf] is. */
        private fun end(buf: ByteBuffer, p: Int): Int {
            var e = p
            val limit = buf.limit()
            while (e < limit && buf.get(e) != 0.toByte()) e++
            return e
        }

        private fun string(buf: ByteBuffer, from: Int, to: Int): String {
            val bytes = ByteArray(to - from)
            for (i in bytes.indices) bytes[i] = buf.get(from + i)
            return String(bytes, Charsets.UTF_8)
        }

        private fun fold(c: Int) = if (c in 65..90) c + 32 else c

        /**
         * StarDict's order: as the words are written with A to Z as small letters, byte by byte; and where that's
         * the same ("House", "house"), as they're written.
         */
        private fun compare(buf: ByteBuffer, at: Int, key: ByteArray): Int {
            var i = 0
            var tie = 0
            val limit = buf.limit()
            while (true) {
                val a = if (at + i < limit) buf.get(at + i).toInt() and 0xff else 0
                val b = if (i < key.size) key[i].toInt() and 0xff else 0
                if (a == 0 && b == 0) return tie
                if (a == 0) return -1
                if (b == 0) return 1
                val fa = fold(a)
                val fb = fold(b)
                if (fa != fb) return fa - fb
                if (tie == 0 && a != b) tie = a - b
                i++
            }
        }

        private fun compare(x: ByteBuffer, at: Int, y: ByteBuffer, bt: Int): Int {
            var i = 0
            var tie = 0
            while (true) {
                val a = x.get(at + i).toInt() and 0xff
                val b = y.get(bt + i).toInt() and 0xff
                if (a == 0 && b == 0) return tie
                if (a == 0) return -1
                if (b == 0) return 1
                val fa = fold(a)
                val fb = fold(b)
                if (fa != fb) return fa - fb
                if (tie == 0 && a != b) tie = a - b
                i++
            }
        }
    }
}

/** A growing list of ints, without boxing each one. */
internal class IntArrayList {
    private var items = IntArray(1024)
    var size = 0
        private set

    operator fun plusAssign(value: Int) {
        if (size == items.size) items = items.copyOf(size * 2)
        items[size++] = value
    }

    operator fun get(i: Int): Int = items[i]
}
