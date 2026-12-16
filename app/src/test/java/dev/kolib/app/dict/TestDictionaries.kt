package dev.kolib.app.dict

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/** A small dictionary, as the .tar a download unpacks to: made here for the tests. */
object TestDictionaries {
    /** Its words, in StarDict's order, with their entries as the English Wiktionary's are written. */
    val words = listOf(
        "brood" to """<section><h4>Verb</h4><p><span class="headword-line"><strong class="headword">brood</strong> (<b class="form-of"><a href="bword://broods">broods</a></b>, """ +
            """<b class="form-of"><a href="bword://brooded">brooded</a></b>)</span></p><ol><li>To sit on eggs to hatch them.</li><li>To keep worrying about something.</li></ol></section>""",
        "brooded" to """<section><h4>Verb</h4><ol><li><span class="form-of-definition use-with-mention">simple past and past participle of """ +
            """<span class="form-of-definition-link"><i><a href="bword://brood">brood</a></i></span></span></li></ol></section>""",
        "house" to """<section><h4>Noun</h4><ol><li>A building people live in.</li></ol></section>""",
    )

    /** The forms that point at a word: "brooded" and "broods" at "brood". */
    val forms = listOf("brooded" to 0, "broods" to 0)

    /** The dictionary's own files: what's kept when it's unpacked. */
    fun files(): Map<String, ByteArray> {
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
        val syn = ByteArrayOutputStream()
        DataOutputStream(syn).use { out ->
            for ((form, to) in forms) {
                out.write(form.toByteArray())
                out.write(0)
                out.writeInt(to)
            }
        }
        val ifo = "StarDict's dict ifo file\nversion=3.0.0\nbookname=Wiktionary English-English\nwordcount=${words.size}\n" +
            "synwordcount=${forms.size}\nidxfilesize=${idx.size()}\nidxoffsetbits=32\nsametypesequence=h\n"
        return linkedMapOf(
            "en-en.ifo" to ifo.toByteArray(),
            "en-en.idx" to idx.toByteArray(),
            "en-en.syn" to syn.toByteArray(),
            "en-en.dict" to text.toByteArray(),
        )
    }

    /** The .tar of it, laid out as the downloads are: in "./", with a style sheet and pictures that aren't kept. */
    fun tar(): ByteArray {
        val out = ByteArrayOutputStream()
        entry(out, "./", ByteArray(0), '5')
        entry(out, "./en-en.css", "body { color: black }".toByteArray())
        for ((name, bytes) in files()) entry(out, "./$name", bytes)
        entry(out, "./res/", ByteArray(0), '5')
        entry(out, "./res/picture.png", ByteArray(700) { it.toByte() })
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    /** One entry of a .tar: its header, then its contents, made up to a whole number of 512-byte blocks. */
    fun entry(out: ByteArrayOutputStream, name: String, body: ByteArray, type: Char = '0', prefix: String = "") {
        val h = ByteArray(512)
        fun put(at: Int, s: String) = s.toByteArray().copyInto(h, at)
        put(0, name)
        put(100, "0000644\u0000")
        put(108, "0000000\u0000")
        put(116, "0000000\u0000")
        put(124, "%011o\u0000".format(body.size))
        put(136, "00000000000\u0000")
        h[156] = type.code.toByte()
        put(257, "ustar\u0000")
        put(263, "00")
        put(345, prefix)
        "        ".toByteArray().copyInto(h, 148)
        val sum = h.sumOf { it.toInt() and 0xff }
        put(148, "%06o\u0000 ".format(sum))
        out.write(h)
        out.write(body)
        val pad = (512 - body.size % 512) % 512
        out.write(ByteArray(pad))
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** A dictionary as Dictionaries lists one, for [archive]: "en-en", English words explained in English. */
    fun pack(archive: ByteArray) = DictionaryPack("en", "en", archive.size.toLong(), words.size, sha256(archive))
}
