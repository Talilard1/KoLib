package dev.kolib.app.dict

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.random.Random

/** The offline dictionaries' files, read the way KoLib reads them: words found by the list, entries read by their pieces. */
class StarDictTest {
    private val dir = Files.createTempDirectory("stardict").toFile()

    /**
     * Writes a dictionary into [into]: [words] in the order given, each with its entry, and [forms] pointing at the
     * word with that index. Its entries packed by dictzip in pieces of [piece] bytes, or not packed at all.
     */
    private fun write(into: File, words: List<Pair<String, String>>, forms: List<Pair<String, Int>> = emptyList(), piece: Int? = 16) {
        into.mkdirs()
        val text = ByteArrayOutputStream()
        val idx = ByteArrayOutputStream()
        DataOutputStream(idx).use { out ->
            for ((word, entry) in words) {
                val bytes = entry.toByteArray()
                out.write(word.toByteArray())
                out.write(0)
                out.writeInt(text.size())
                out.writeInt(bytes.size)
                text.write(bytes)
            }
        }
        File(into, "test.idx").writeBytes(idx.toByteArray())
        if (forms.isNotEmpty()) {
            val syn = ByteArrayOutputStream()
            DataOutputStream(syn).use { out ->
                for ((form, to) in forms) {
                    out.write(form.toByteArray())
                    out.write(0)
                    out.writeInt(to)
                }
            }
            File(into, "test.syn").writeBytes(syn.toByteArray())
        }
        File(into, "test.ifo").writeText(
            "StarDict's dict ifo file\nversion=3.0.0\nbookname=Test\nwordcount=${words.size}\nsynwordcount=${forms.size}\n" +
                "idxfilesize=${idx.size()}\nidxoffsetbits=32\nsametypesequence=h\n",
        )
        if (piece == null) File(into, "test.dict").writeBytes(text.toByteArray())
        else File(into, "test.dict.dz").writeBytes(dictzip(text.toByteArray(), piece))
    }

    /** [data] packed the way dictzip packs it: gzip, each piece flushed on its own, their packed sizes in the header. */
    private fun dictzip(data: ByteArray, piece: Int): ByteArray {
        val deflater = Deflater(9, true)
        val packed = ArrayList<ByteArray>()
        var at = 0
        while (at < data.size) {
            val n = minOf(piece, data.size - at)
            deflater.setInput(data, at, n)
            at += n
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            if (at >= data.size) {
                deflater.finish()
                while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
            } else {
                while (true) {
                    val m = deflater.deflate(buf, 0, buf.size, Deflater.FULL_FLUSH)
                    out.write(buf, 0, m)
                    if (m < buf.size) break
                }
            }
            packed += out.toByteArray()
        }
        deflater.end()
        val extra = ByteArrayOutputStream()
        fun u16(o: ByteArrayOutputStream, v: Int) {
            o.write(v and 0xff)
            o.write((v shr 8) and 0xff)
        }
        extra.write('R'.code)
        extra.write('A'.code)
        u16(extra, 6 + 2 * packed.size)
        u16(extra, 1)
        u16(extra, piece)
        u16(extra, packed.size)
        packed.forEach { u16(extra, it.size) }
        val out = ByteArrayOutputStream()
        // Gzip's header with an extra field (flag 4) and a name (flag 8), which is passed over.
        out.write(byteArrayOf(0x1f, 0x8b.toByte(), 8, (4 or 8).toByte(), 0, 0, 0, 0, 2, 3))
        u16(out, extra.size())
        out.write(extra.toByteArray())
        out.write("test.dict".toByteArray())
        out.write(0)
        packed.forEach { out.write(it) }
        val crc = CRC32().apply { update(data) }.value
        for (v in listOf(crc, data.size.toLong())) for (i in 0 until 4) out.write(((v shr (8 * i)) and 0xff).toInt())
        return out.toByteArray()
    }

    // In StarDict's order: A to Z as small letters first, then as written.
    private val sorted = listOf(
        "Apple" to "<p>A city, the Big Apple.</p>",
        "apple" to "<ol><li>A round fruit of a tree of the rose family, with red or green skin.</li></ol>",
        "apple" to "<ol><li>To grow apples.</li></ol>",
        "brood" to "<ol><li>The young of a bird, hatched together.</li><li>To sit on eggs to hatch them.</li></ol>",
        "house" to "<ol><li>A building people live in.</li></ol>",
        "zebra" to "<ol><li>A striped horse of Africa.</li></ol>",
        "Zürich" to "<ol><li>A city in Switzerland.</li></ol>",
        "über" to "<ol><li>Above all others.</li></ol>",
    )

    @Test
    fun wordsAreFoundAndTheirEntriesRead() {
        val into = File(dir, "sorted")
        write(into, sorted, forms = listOf("apples" to 1, "brooded" to 3, "houses" to 4))
        StarDict(into).use { d ->
            assertEquals("Test", d.name)
            assertEquals(8, d.size)
            // Both entries for the word as it's written, and only those.
            assertEquals(listOf(1, 2), d.find("apple"))
            assertEquals(listOf(0), d.find("Apple"))
            assertEquals("apple", d.word(2))
            assertEquals("<ol><li>To grow apples.</li></ol>", d.entry(2))
            // Each entry read whole, though it's packed across pieces of 16 bytes.
            sorted.forEachIndexed { i, (_, entry) -> assertEquals(entry, d.entry(i)) }
            assertEquals(listOf(6), d.find("Zürich"))
            assertEquals(listOf(7), d.find("über"))
            assertEquals(emptyList<Int>(), d.find("pear"))
            assertEquals(emptyList<Int>(), d.find(""))
            // A form sends it to its word.
            assertEquals(listOf(3), d.forms("brooded"))
            assertEquals(listOf(1), d.forms("apples"))
            assertEquals(emptyList<Int>(), d.forms("brood"))
        }
        // In order already: nothing more to keep beside it.
        assertFalse(File(into, "test.idx.order").exists())
        assertTrue(File(into, "test.idx.at").isFile)
    }

    @Test
    fun aDictionaryNotInOrderIsLookedUpInOrder() {
        val into = File(dir, "shuffled")
        val shuffled = sorted.shuffled(Random(7))
        val at = { word: String, entry: String -> shuffled.indexOf(word to entry) }
        write(into, shuffled, forms = listOf("houses" to at("house", sorted[4].second), "brooded" to at("brood", sorted[3].second), "Apples" to at("Apple", sorted[0].second)), piece = null)
        StarDict.prepare(into)
        assertTrue(File(into, "test.idx.order").isFile)
        StarDict(into).use { d ->
            assertEquals(setOf(at("apple", sorted[1].second), at("apple", sorted[2].second)), d.find("apple").toSet())
            assertEquals(sorted[5].second, d.entry(d.find("zebra").single()))
            assertEquals(sorted[7].second, d.entry(d.find("über").single()))
            assertEquals("brood", d.word(d.forms("brooded").single()))
            assertEquals("house", d.word(d.forms("houses").single()))
            assertEquals("Apple", d.word(d.forms("Apples").single()))
            // Every word in it is found.
            for ((word, _) in sorted) assertTrue(word, d.find(word).isNotEmpty())
        }
    }

    @Test
    fun theOrderIsWorkedOutWithoutLosingAny() {
        val random = Random(11)
        for (size in listOf(0, 1, 2, 31, 32, 33, 100, 1000, 5000)) {
            // Nearly in order, as dictionaries are, and in no order at all; with many the same.
            for (values in listOf(IntArray(size) { it / 3 + if (random.nextInt(20) == 0) random.nextInt(50) - 25 else 0 }, IntArray(size) { random.nextInt(size / 4 + 1) })) {
                val order = StarDict.sortedIndexes(values.size) { a, b -> values[a].compareTo(values[b]) }
                val expected = values.indices.sortedWith(compareBy<Int> { values[it] }.thenBy { it }).toIntArray()
                // The same as a stable sort: those that are the same stay in the order they were in.
                assertArrayEquals("size $size", expected, order)
            }
        }
    }
}
