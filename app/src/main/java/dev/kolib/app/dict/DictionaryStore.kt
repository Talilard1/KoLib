package dev.kolib.app.dict

import dev.kolib.app.ai.ModelStore
import dev.kolib.app.ai.Prompts
import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * The offline dictionaries downloaded (see Dictionaries), each in a folder of its own under [dir]. One is downloaded as
 * a packed file, which is checked, unpacked and set up (see StarDict.prepare), then let go of: only the dictionary's
 * own files are kept.
 */
class DictionaryStore(
    val dir: File,
    /** Unpacks a .tar.zst's stream to the .tar's. (Tests put their own in.) */
    private val unzstd: (InputStream) -> InputStream = { com.github.luben.zstd.ZstdInputStream(it) },
) {
    private val open = HashMap<String, StarDict>()

    private fun folder(pack: DictionaryPack) = File(dir, pack.id)
    private fun archive(pack: DictionaryPack) = File(dir, "${pack.id}.tar.zst")
    private fun part(pack: DictionaryPack) = File(dir, "${pack.id}.tar.zst.part")
    private fun unpacking(pack: DictionaryPack) = File(dir, "${pack.id}.new")

    /** Whether [pack] is downloaded and set up. */
    fun installed(pack: DictionaryPack): Boolean = File(folder(pack), READY).isFile

    /** The ones downloaded and set up. */
    fun installed(): List<DictionaryPack> = Dictionaries.all.filter { installed(it) }

    /** How much of [pack]'s download is here, to carry on from. */
    fun partBytes(pack: DictionaryPack): Long = part(pack).takeIf { it.isFile }?.length() ?: archive(pack).takeIf { it.isFile }?.length() ?: 0L

    /** How much room [pack] takes on the device. */
    fun bytesOnDevice(pack: DictionaryPack): Long = folder(pack).listFiles()?.sumOf { it.length() } ?: 0L

    private fun freeBytes(): Long = (dir.takeIf { it.exists() } ?: dir.parentFile ?: dir).usableSpace

    /**
     * Downloads [pack] and sets it up: carries on from where an earlier download stopped, checks the file is the one
     * it should be, then unpacks it. [progress] hears how many bytes are here, then ([settingUp]) how far the setting
     * up has got, out of the download's size.
     */
    fun download(
        pack: DictionaryPack,
        open: (String, Long) -> ModelStore.Answer = ModelStore.Companion::fetch,
        stillWanted: () -> Boolean = { true },
        progress: (bytes: Long, settingUp: Boolean) -> Unit = { _, _ -> },
    ) {
        if (installed(pack)) return
        dir.mkdirs()
        val archive = archive(pack)
        if (!archive.isFile || archive.length() != pack.bytes) {
            archive.delete()
            fetch(pack, open, stillWanted) { progress(it, false) }
        }
        val into = unpacking(pack)
        try {
            into.deleteRecursively()
            into.mkdirs()
            progress(0, true)
            // Unpacked, it takes up about twice what was downloaded.
            if (freeBytes() < pack.bytes * 2 + SPARE) throw IOException(tr("There isn't enough free storage for this dictionary."))
            unpack(archive, into, stillWanted) { progress(it * 9 / 10, true) }
            StarDict.prepare(into, stillWanted)
            File(into, READY).writeText(pack.sha256)
            progress(pack.bytes, true)
            val folder = folder(pack)
            close(pack)
            folder.deleteRecursively()
            if (!into.renameTo(folder)) throw IOException(tr("Couldn't save the dictionary."))
            archive.delete()
        } catch (e: Exception) {
            into.deleteRecursively()
            // What was downloaded is kept unless it was stopped: setting it up again needs no new download.
            if (e is ModelStore.StoppedException) archive.delete()
            throw e
        }
    }

    private fun fetch(pack: DictionaryPack, open: (String, Long) -> ModelStore.Answer, stillWanted: () -> Boolean, progress: (Long) -> Unit) {
        val part = part(pack)
        var have = part.takeIf { it.isFile }?.length() ?: 0L
        if (have > pack.bytes) {
            part.delete()
            have = 0
        }
        if (freeBytes() < pack.bytes - have + pack.bytes * 2 + SPARE) throw IOException(tr("There isn't enough free storage for this dictionary."))
        if (have < pack.bytes) {
            val answer = open(pack.url, have)
            try {
                // The whole file again, though only the rest was asked for: start over.
                if (answer.code == 200 && have > 0) have = 0
                else if (answer.code != 200 && answer.code != 206) throw IOException(tr("The download failed (error {0}).", answer.code))
                RandomAccessFile(part, "rw").use { out ->
                    out.setLength(have)
                    out.seek(have)
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        if (!stillWanted()) throw ModelStore.StoppedException()
                        val n = answer.body.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        have += n
                        progress(have)
                        if (have > pack.bytes) break
                    }
                }
            } finally {
                runCatching { answer.close() }
            }
        }
        if (have < pack.bytes) throw IOException(tr("The download stopped part-way. Try again to carry on from there."))
        val digest = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                if (!stillWanted()) throw ModelStore.StoppedException()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val sum = digest.digest().joinToString("") { "%02x".format(it) }
        if (have != pack.bytes || !sum.equals(pack.sha256, ignoreCase = true)) {
            part.delete()
            throw IOException(tr("The download didn't come through whole. Try again."))
        }
        val archive = archive(pack)
        archive.delete()
        if (!part.renameTo(archive)) throw IOException(tr("Couldn't save the dictionary."))
    }

    /** Takes the dictionary's own files out of [archive] into [into]; [progress] hears how much of it has been read. */
    private fun unpack(archive: File, into: File, stillWanted: () -> Boolean, progress: (Long) -> Unit) {
        val counted = Counting(archive.inputStream().buffered(1 shl 16))
        unzstd(counted).use { tar ->
            var last = 0L
            TarReader(tar).forEach { name, size, body ->
                if (!stillWanted()) throw ModelStore.StoppedException()
                val file = name.substringAfterLast('/')
                if (KEEP.none { file.endsWith(it) } || file.startsWith(".")) return@forEach
                val out = File(into, file)
                out.outputStream().buffered(1 shl 16).use { o ->
                    val buffer = ByteArray(1 shl 16)
                    var left = size
                    while (left > 0) {
                        if (!stillWanted()) throw ModelStore.StoppedException()
                        val n = body.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        if (n < 0) throw IOException(tr("The dictionary's download is broken."))
                        o.write(buffer, 0, n)
                        left -= n
                        if (counted.read - last > (1 shl 20)) {
                            last = counted.read
                            progress(last)
                        }
                    }
                }
            }
        }
        if (into.listFiles { f -> f.name.endsWith(".ifo") }.isNullOrEmpty()) throw IOException(tr("The dictionary's download is broken."))
    }

    /** Stops any download of [pack] having left anything, and lets go of the dictionary itself. */
    fun delete(pack: DictionaryPack) {
        close(pack)
        folder(pack).deleteRecursively()
        unpacking(pack).deleteRecursively()
        archive(pack).delete()
        part(pack).delete()
    }

    /** Lets go of what a download of [pack] that's no longer going left: its part, and anything half set up. */
    fun dropPart(pack: DictionaryPack) {
        part(pack).delete()
        archive(pack).delete()
        unpacking(pack).deleteRecursively()
    }

    @Synchronized
    private fun close(pack: DictionaryPack) {
        open.remove(pack.id)?.let { runCatching { it.close() } }
    }

    @Synchronized
    private fun opened(pack: DictionaryPack): StarDict? {
        open[pack.id]?.let { return it }
        if (!installed(pack)) return null
        return try {
            StarDict(folder(pack)).also { open[pack.id] = it }
        } catch (e: Exception) {
            AppLog.w("Dictionary", "Couldn't open ${pack.id}", e)
            null
        }
    }

    /** The ones downloaded to look a word of [bookLanguage] up in, explained in [explainIn], the best first. */
    fun usable(bookLanguage: String?, explainIn: String): List<DictionaryPack> {
        val here = installed()
        if (here.isEmpty()) return emptyList()
        val explain = Dictionaries.code(explainIn)
        val words = if (bookLanguage.isNullOrBlank()) listOf("en", explain) else listOf(Dictionaries.code(bookLanguage))
        return words.distinct().flatMap { w ->
            here.filter { it.words == w }.sortedBy { if (it.explainedIn == explain) 0 else if (it.explainedIn == "en") 1 else 2 }
        }
    }

    /** Whether there's a dictionary here for words in [bookLanguage] (any, when it's not known). */
    fun covers(bookLanguage: String?): Boolean {
        val here = installed()
        return if (bookLanguage.isNullOrBlank()) here.isNotEmpty() else here.any { it.words == Dictionaries.code(bookLanguage) }
    }

    /** Looks [text] up in the dictionaries here for [bookLanguage]'s words, explained in [explainIn] where there's one. */
    fun lookUp(text: String, bookLanguage: String?, explainIn: String): DictResult? {
        for (pack in usable(bookLanguage, explainIn)) {
            val dict = opened(pack) ?: continue
            lookUp(dict, text, pack)?.let { return it }
        }
        return null
    }

    companion object {
        private const val READY = "ready"
        /** Storage left free after a dictionary is set up. */
        private const val SPARE = 100L * 1024 * 1024
        private const val MOST_ENTRIES = 4
        private val KEEP = listOf(".ifo", ".idx", ".syn", ".dict.dz", ".dict")

        /**
         * Looks [text] up in [dict]: under the word, or the word it's a form of ("brooded" → "brood") where it's only
         * that, or the dictionary has no entry of its own for it.
         */
        fun lookUp(dict: StarDict, text: String, pack: DictionaryPack): DictResult? {
            for (word in Wiktionary.candidates(text)) {
                val own = dict.find(word)
                val forms = dict.forms(word).filter { it !in own }
                if (own.isEmpty() && forms.isEmpty()) continue
                val ownRead = own.mapNotNull { WiktionaryEntry.read(dict.entry(it)) }
                val sizes = HashMap<String, Int>()
                // A word is a form of a word in its own script: "집" isn't a form of the hanja "執" that's read "집".
                val script = script(word)
                val formsRead = forms.filter { i -> script(dict.word(i)).let { it == null || script == null || it == script } }.mapNotNull { i ->
                    val html = dict.entry(i)
                    WiktionaryEntry.read(html)?.let { read -> dict.word(i).also { w -> sizes[w] = (sizes[w] ?: 0) + html.length } to read }
                }
                // Its own entries that only say what it's a form of ("plural of house"), and the word they say.
                val onlyForms = ownRead.isNotEmpty() && ownRead.all { it.formOf != null }
                val namedLemma = ownRead.firstNotNullOfOrNull { it.formOf }
                // The words it's a form of, the likeliest first: one whose entry lists it among its forms, then the
                // commonest, as the one Wiktionary says most about ("went": "go" before the old "wend"), then the one
                // most like it, then the one most often pointed to.
                val byWord = formsRead.groupBy { it.first }
                val ranked = byWord.entries.sortedWith(
                    compareByDescending<Map.Entry<String, List<Pair<String, WiktionaryEntry.Read>>>> { e -> e.value.any { word in it.second.forms } }
                        .thenByDescending { e -> sizes[e.key] ?: 0 }
                        .thenByDescending { e -> sameStart(e.key, word) }
                        .thenByDescending { e -> forms.count { dict.word(it) == e.key } }
                        .thenBy { e -> e.key.length },
                )
                // With entries of its own, only those that list it are what it's a form of ("brooded" → "brood"):
                // the others only point at it ("houss", an old way of writing "house").
                val lemmas = (if (ownRead.isEmpty() || onlyForms) ranked else ranked.filter { e -> e.value.any { word in it.second.forms } })
                    .map { it.key to it.value.map { (_, r) -> r } }.toMutableList()
                if (onlyForms && lemmas.isEmpty() && namedLemma != null) {
                    val named = dict.find(namedLemma).mapNotNull { WiktionaryEntry.read(dict.entry(it)) }
                    if (named.isNotEmpty()) lemmas += namedLemma to named
                }
                val lemma = lemmas.firstOrNull()?.first?.takeIf { it != word }
                val language = Prompts.languageName(pack.words)
                if (lemma == null) {
                    if (ownRead.isEmpty()) continue
                    return DictResult(word, language, ownRead.take(MOST_ENTRIES).map { it.entry }, edition = pack.explainedIn)
                }
                val form = ownRead.firstOrNull { it.formOf != null }?.entry?.senses?.firstOrNull() ?: tr("A form of “{0}”", lemma)
                // The kind of word it's a form of first; then its own meanings, if it has any besides being a form.
                val entries = lemmas.flatMap { (_, reads) -> reads.sortedByDescending { word in it.forms }.map { it.entry } } +
                    ownRead.filter { it.formOf == null }.take(1).map { it.entry }
                return DictResult(word, language, entries.distinct().take(MOST_ENTRIES), formOf = lemma, form = form, edition = pack.explainedIn)
            }
            return null
        }
    }

    private class Counting(input: InputStream) : FilterInputStream(input) {
        var read = 0L
            private set

        override fun read(): Int = super.read().also { if (it >= 0) read++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) read += it }

        override fun skip(n: Long): Long = super.skip(n).also { read += it }
    }
}

/** The script [word]'s first letter is written in (Latin, Cyrillic, Han, Hangul…). */
private fun script(word: String): Character.UnicodeScript? {
    val c = word.codePoints().filter { Character.isLetter(it) }.findFirst()
    return if (c.isPresent) Character.UnicodeScript.of(c.asInt) else null
}

/** How many letters [a] and [b] start with alike ("comer", "comió": 3), small and capital letters alike. */
private fun sameStart(a: String, b: String): Int {
    val x = a.lowercase()
    val y = b.lowercase()
    var n = 0
    while (n < x.length && n < y.length && x[n] == y[n]) n++
    return n
}

/**
 * Reads a .tar, one file after another: its name, its size, and its contents to read before the next. Folders, links
 * and the like are passed over.
 */
internal class TarReader(private val input: InputStream) {
    fun forEach(each: (name: String, size: Long, body: InputStream) -> Unit) {
        val header = ByteArray(512)
        var longName: String? = null
        var paxPath: String? = null
        while (true) {
            if (!readFully(header)) return
            if (header.all { it == 0.toByte() }) return
            val size = size(header)
            val type = header[156].toInt().toChar()
            val prefix = text(header, 345, 155)
            var name = text(header, 0, 100).let { if (prefix.isNotEmpty() && header.copyOfRange(257, 262).contentEquals("ustar".toByteArray())) "$prefix/$it" else it }
            longName?.let { name = it }
            paxPath?.let { name = it }
            when (type) {
                'L' -> {
                    longName = String(readBody(size), Charsets.UTF_8).trimEnd('\u0000')
                    continue
                }
                'x' -> {
                    paxPath = pax(String(readBody(size), Charsets.UTF_8))["path"]
                    continue
                }
                'g' -> {
                    skipBody(size)
                    continue
                }
            }
            longName = null
            paxPath = null
            if (type == '0' || type == '\u0000' || type == '7') {
                val body = Bounded(input, size)
                each(name, size, body)
                body.skipRest()
                skipPadding(size)
            } else skipBody(size)
        }
    }

    private fun readFully(b: ByteArray): Boolean {
        var got = 0
        while (got < b.size) {
            val n = input.read(b, got, b.size - got)
            if (n < 0) {
                if (got == 0) return false
                throw IOException("The .tar ends part-way")
            }
            got += n
        }
        return true
    }

    private fun readBody(size: Long): ByteArray {
        if (size > 1 shl 20) throw IOException("The .tar's header is too long")
        val b = ByteArray(size.toInt())
        if (size > 0 && !readFully(b)) throw IOException("The .tar ends part-way")
        skipPadding(size)
        return b
    }

    private fun skipBody(size: Long) {
        Bounded(input, size).skipRest()
        skipPadding(size)
    }

    private fun skipPadding(size: Long) {
        val pad = ((512 - size % 512) % 512).toInt()
        if (pad > 0) Bounded(input, pad.toLong()).skipRest()
    }

    private fun text(b: ByteArray, at: Int, length: Int): String {
        var end = at
        while (end < at + length && b[end] != 0.toByte()) end++
        return String(b, at, end - at, Charsets.UTF_8)
    }

    /** A size: in octal, or in base 256 when its first byte has its top bit set (for files of 8 GB or more). */
    private fun size(b: ByteArray): Long {
        if ((b[124].toInt() and 0x80) != 0) {
            var v = 0L
            for (i in 125 until 136) v = (v shl 8) or (b[i].toLong() and 0xff)
            return v
        }
        val s = text(b, 124, 12).trim().trim('\u0000')
        return if (s.isEmpty()) 0 else s.toLong(8)
    }

    /** A pax header's records: "<length> <key>=<value>\n" each. */
    private fun pax(s: String): Map<String, String> {
        val out = HashMap<String, String>()
        var i = 0
        val bytes = s.toByteArray(Charsets.UTF_8)
        while (i < bytes.size) {
            var sp = i
            while (sp < bytes.size && bytes[sp] != ' '.code.toByte()) sp++
            val length = String(bytes, i, sp - i, Charsets.US_ASCII).toIntOrNull() ?: break
            if (length <= 0 || i + length > bytes.size) break
            val record = String(bytes, sp + 1, i + length - sp - 1, Charsets.UTF_8).trimEnd('\n')
            val eq = record.indexOf('=')
            if (eq > 0) out[record.substring(0, eq)] = record.substring(eq + 1)
            i += length
        }
        return out
    }

    /** No more than [left] bytes of the stream: one file's contents. */
    private class Bounded(private val input: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            if (left <= 0) return -1
            return input.read().also { if (it >= 0) left-- }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }

        fun skipRest() {
            val buffer = ByteArray(1 shl 14)
            while (left > 0) {
                val n = read(buffer, 0, buffer.size)
                if (n < 0) throw IOException("The .tar ends part-way")
            }
        }
    }
}
