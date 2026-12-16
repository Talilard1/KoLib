package dev.kolib.app.ai

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * What a model's GGUF file says of itself at its start (its "header"): what kind of model it is, its sizes, and where
 * each of its tensors (its blocks of weights) lies in the file. The lists in it (the model's words, mostly) are read
 * past, not kept.
 */
class GgufHeader(
    val values: Map<String, Any>,
    val tensors: List<Tensor>,
    /** Where the tensors' data starts in the file: their offsets count from here. */
    val dataStart: Long,
) {
    class Tensor(val name: String, val dims: LongArray, val type: Int, val offset: Long) {
        /** How many bytes it takes; -1 for a kind not known here. */
        val bytes: Long get() {
            val (block, size) = BLOCKS[type] ?: return -1
            return dims.fold(1L) { a, d -> a * d } / block * size
        }
    }

    val arch: String get() = values["general.architecture"] as? String ?: ""

    fun number(key: String): Long? = (values[key] as? Number)?.toLong()

    /** Its layers, counting any it was trained with to guess with. */
    val layers: Long get() = number("$arch.block_count") ?: 0L

    /** The layers it was trained with to guess its next words with ("next-token prediction" layers). */
    val guessLayers: Long get() = number("$arch.nextn_predict_layers") ?: 0L

    /** How wide its layers are. */
    val width: Long get() = number("$arch.embedding_length") ?: 0L

    /** The layers it works through itself, without the one it guesses with. */
    val ownLayers: Long get() = layers - guessLayers

    /** Whether its file has its guessing layer in it (some say they have one but were made without it). */
    val hasGuesser: Boolean get() = guessLayers == 1L && tensors.any { it.name == "blk.$ownLayers.nextn.eh_proj.weight" }

    companion object {
        /** Each kind of tensor's block: how many numbers, in how many bytes. */
        val BLOCKS = mapOf(
            0 to (1 to 4), 1 to (1 to 2), 2 to (32 to 18), 3 to (32 to 20), 6 to (32 to 22), 7 to (32 to 24),
            8 to (32 to 34), 9 to (32 to 36), 10 to (256 to 84), 11 to (256 to 110), 12 to (256 to 144),
            13 to (256 to 176), 14 to (256 to 210), 15 to (256 to 292), 24 to (1 to 1), 25 to (1 to 2), 26 to (1 to 4),
            27 to (1 to 8), 28 to (1 to 8), 30 to (1 to 2),
        )
        private const val ALIGN = 32L

        fun read(file: File): GgufHeader = file.inputStream().buffered(1 shl 16).use { read(it) }

        /** Reads a header from the start of [input] (and no further). */
        fun read(input: InputStream): GgufHeader {
            val r = Reader(input)
            if (String(r.bytes(4), Charsets.ISO_8859_1) != "GGUF") throw IOException("not a GGUF file")
            r.u32()
            val nTensors = r.u64()
            val nValues = r.u64()
            if (nTensors !in 0..1_000_000 || nValues !in 0..100_000) throw IOException("not a GGUF file")
            val values = HashMap<String, Any>()
            repeat(nValues.toInt()) {
                val key = r.string()
                r.value(r.u32())?.let { values[key] = it }
            }
            val tensors = ArrayList<Tensor>(nTensors.toInt())
            repeat(nTensors.toInt()) {
                val name = r.string()
                val n = r.u32()
                if (n !in 1..4) throw IOException("not a GGUF file")
                val dims = LongArray(n) { r.u64() }
                tensors += Tensor(name, dims, r.u32(), r.u64())
            }
            val align = (values["general.alignment"] as? Number)?.toLong()?.takeIf { it > 0 } ?: ALIGN
            return GgufHeader(values, tensors, (r.read + align - 1) / align * align)
        }
    }

    private class Reader(val input: InputStream) {
        var read = 0L
        private val eight = ByteArray(8)

        fun bytes(n: Int): ByteArray {
            val out = ByteArray(n)
            var at = 0
            while (at < n) {
                val got = input.read(out, at, n - at)
                if (got < 0) throw EOFException()
                at += got
            }
            read += n
            return out
        }

        private fun skip(n: Long) {
            var left = n
            while (left > 0) {
                val got = input.skip(left)
                if (got <= 0) {
                    if (input.read() < 0) throw EOFException()
                    left--
                } else left -= got
            }
            read += n
        }

        private fun le(n: Int): Long {
            var at = 0
            while (at < n) {
                val got = input.read(eight, at, n - at)
                if (got < 0) throw EOFException()
                at += got
            }
            read += n
            var v = 0L
            for (i in n - 1 downTo 0) v = (v shl 8) or (eight[i].toLong() and 0xff)
            return v
        }

        fun u32(): Int = le(4).toInt()
        fun u64(): Long = le(8)

        fun string(): String {
            val n = u64()
            if (n !in 0..(1 shl 20)) throw IOException("not a GGUF file")
            return String(bytes(n.toInt()), Charsets.UTF_8)
        }

        private fun skipString() {
            val n = u64()
            if (n < 0) throw IOException("not a GGUF file")
            skip(n)
        }

        /** A value of kind [type]: numbers, true or false and text are kept; lists are read past (null). */
        fun value(type: Int): Any? = when (type) {
            0 -> le(1).toInt() and 0xff
            1 -> le(1).toByte().toInt()
            2 -> le(2).toInt() and 0xffff
            3 -> le(2).toShort().toInt()
            4 -> le(4) and 0xffffffffL
            5 -> le(4).toInt()
            6 -> Float.fromBits(le(4).toInt())
            7 -> le(1) != 0L
            8 -> string()
            9 -> {
                val inner = u32()
                val n = u64()
                val each = SIZES[inner]
                when {
                    each != null -> skip(n * each)
                    inner == 8 -> repeat(n.toInt()) { skipString() }
                    else -> throw IOException("not a GGUF file")
                }
                null
            }
            10 -> le(8)
            11 -> le(8)
            12 -> Double.fromBits(le(8))
            else -> throw IOException("not a GGUF file")
        }

        companion object {
            private val SIZES = mapOf(0 to 1L, 1 to 1L, 2 to 2L, 3 to 2L, 4 to 4L, 5 to 4L, 6 to 4L, 7 to 1L, 10 to 8L, 11 to 8L, 12 to 8L)
        }
    }
}

/**
 * The small file KoLib makes of a model's guessing layer (see AiModels.guessers): the one layer a model was trained
 * with to guess its next words, taken out of a file made with it (on Hugging Face), without the rest of that file.
 * llama.cpp reads it beside the model, as if it were part of it. The same as tools/llama/guesser-part.py makes, byte
 * for byte, so it can be checked against what that made.
 */
class GuesserPart(source: GgufHeader) {
    /** One of the layer's tensors: where it is in the file it's taken from, and where it goes in the small file. */
    class Piece(val tensor: GgufHeader.Tensor, val from: Long, val to: Long, val bytes: Long)

    val pieces: List<Piece>
    /** The small file's header, padded to where its tensors start. */
    val header: ByteArray
    /** How big the small file is. */
    val size: Long

    init {
        val layer = source.ownLayers
        if (!source.hasGuesser) throw IOException("no guessing layer")
        val prefix = "blk.$layer."
        val taken = source.tensors
            .filter { it.name.startsWith(prefix) && LEFT_OUT.none { x -> it.name.substring(prefix.length).startsWith(x) } }
            .sortedBy { it.offset }
        if (taken.any { it.bytes < 0 }) throw IOException("a kind of tensor not known here")
        val head = Writer()
        head.raw("GGUF".toByteArray(Charsets.ISO_8859_1))
        head.u32(3)
        head.u64(taken.size.toLong())
        head.u64(6)
        head.string("general.architecture"); head.u32(8); head.string(source.arch)
        head.string("general.name"); head.u32(8); head.string("KoLib guesser part")
        head.string("${source.arch}.block_count"); head.u32(4); head.u32((layer + 1).toInt())
        head.string("${source.arch}.nextn_predict_layers"); head.u32(4); head.u32(1)
        head.string("${source.arch}.embedding_length"); head.u32(4); head.u32(source.width.toInt())
        head.string("general.alignment"); head.u32(4); head.u32(ALIGN.toInt())
        var at = 0L
        val placed = ArrayList<Pair<GgufHeader.Tensor, Long>>()
        for (t in taken) {
            head.string(t.name)
            head.u32(t.dims.size)
            t.dims.forEach { head.u64(it) }
            head.u32(t.type)
            head.u64(at)
            placed += t to at
            at = pad(at + t.bytes)
        }
        head.raw(ByteArray((pad(head.size) - head.size).toInt()))
        header = head.bytes()
        pieces = placed.map { (t, a) -> Piece(t, source.dataStart + t.offset, header.size + a, t.bytes) }
        size = header.size + at
    }

    private class Writer {
        private val out = ByteArrayOutputStream()
        val size: Long get() = out.size().toLong()
        fun raw(b: ByteArray) = out.write(b)
        fun u32(v: Int) = le(v.toLong(), 4)
        fun u64(v: Long) = le(v, 8)
        private fun le(v: Long, n: Int) {
            for (i in 0 until n) out.write(((v ushr (8 * i)) and 0xff).toInt())
        }
        fun string(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            u64(b.size.toLong())
            raw(b)
        }
        fun bytes(): ByteArray = out.toByteArray()
    }

    companion object {
        private const val ALIGN = 32L
        fun pad(n: Long) = (n + ALIGN - 1) / ALIGN * ALIGN

        /** The layer's own copies of the words' table and of the last step to words: as big as the model's own, which it uses instead. */
        private val LEFT_OUT = listOf("nextn.embed_tokens.", "nextn.shared_head_head.")
    }
}
