package dev.kolib.app.dict

import dev.kolib.app.ai.ModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Downloading an offline dictionary, setting it up, and looking words up in it. */
@RunWith(RobolectricTestRunner::class)
class DictionaryStoreTest {
    private val dir = Files.createTempDirectory("dictionaries").toFile()

    // The download here is a .tar as it is: unpacking zstd is DictionaryZstdTest's.
    private fun store() = DictionaryStore(dir, unzstd = { it })

    /** Answers a download of [file] from where it's asked from, as Hugging Face does. */
    private fun server(file: ByteArray, asked: MutableList<Long> = ArrayList()): (String, Long) -> ModelStore.Answer = { _, from ->
        asked += from
        // A little at a time, as it comes over the internet.
        val body = object : ByteArrayInputStream(file, from.toInt(), file.size - from.toInt()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 512))
        }
        ModelStore.Answer(if (from > 0) 206 else 200, body)
    }

    @Test
    fun aDictionaryIsDownloadedSetUpAndLookedUpIn() {
        val tar = TestDictionaries.tar()
        val pack = TestDictionaries.pack(tar)
        val store = store()
        val heard = ArrayList<Pair<Long, Boolean>>()
        store.download(pack, open = server(tar), progress = { bytes, settingUp -> heard += bytes to settingUp })
        assertTrue(store.installed(pack))
        // Only the dictionary's own files are kept: not the download, its style sheet or its pictures.
        val kept = File(dir, "en-en").list()!!.toSet()
        assertTrue(kept.toString(), kept.containsAll(listOf("en-en.ifo", "en-en.idx", "en-en.syn", "en-en.dict")))
        assertFalse(kept.toString(), kept.any { it.endsWith(".css") || it.endsWith(".png") || it == "res" })
        assertFalse(File(dir, "en-en.tar.zst").exists())
        assertFalse(File(dir, "en-en.tar.zst.part").exists())
        assertTrue(store.bytesOnDevice(pack) > 0)
        // It's heard downloading, then setting up, to the end.
        assertEquals(tar.size.toLong(), heard.last { !it.second }.first)
        assertEquals(pack.bytes to true, heard.last())

        // It's one of the dictionaries KoLib lists: English words explained in English.
        assertTrue(store.covers("en"))
        assertTrue(store.covers(null))
        assertFalse(store.covers("fr"))
        val house = store.lookUp("house", "en", "en")!!
        assertEquals("house", house.word)
        assertEquals(listOf(DictEntry("Noun", listOf("A building people live in."))), house.entries)
        assertNull(house.formOf)
        assertEquals("en", house.edition)
        // A form is looked up under its word, as written or with a capital.
        for (asked in listOf("brooded", "Brooded,")) {
            val brooded = store.lookUp(asked, "en-GB", "fr")!!
            assertEquals("brooded", brooded.word)
            assertEquals("brood", brooded.formOf)
            assertEquals("simple past and past participle of brood", brooded.form)
            assertEquals(listOf("To sit on eggs to hatch them.", "To keep worrying about something."), brooded.entries.first().senses)
        }
        // A form with no entry of its own.
        val broods = store.lookUp("broods", "en", "en")!!
        assertEquals("brood", broods.formOf)
        assertNotNull(broods.form)
        assertNull(store.lookUp("pear", "en", "en"))
        // A book in a language with no dictionary here: nothing.
        assertNull(store.lookUp("house", "fr", "en"))

        store.delete(pack)
        assertFalse(store.installed(pack))
        assertFalse(File(dir, "en-en").exists())
        assertNull(store.lookUp("house", "en", "en"))
    }

    @Test
    fun aStoppedDownloadCarriesOnFromWhereItStopped() {
        val tar = TestDictionaries.tar()
        val pack = TestDictionaries.pack(tar)
        val store = store()
        val asked = ArrayList<Long>()
        var reads = 0
        try {
            // Stopped after the first piece has come.
            store.download(pack, open = server(tar, asked), stillWanted = { reads++ < 1 })
            fail("It should have stopped")
        } catch (e: ModelStore.StoppedException) {
            // Stopped, as asked.
        }
        val part = store.partBytes(pack)
        assertTrue(part in 1 until tar.size)
        store.download(pack, open = server(tar, asked))
        assertEquals(listOf(0L, part), asked)
        assertTrue(store.installed(pack))
        assertNotNull(store.lookUp("house", "en", "en"))
    }

    @Test
    fun aDownloadThatIsntTheFileItShouldBeIsntKept() {
        val tar = TestDictionaries.tar()
        val pack = TestDictionaries.pack(tar).copy(sha256 = "0".repeat(64))
        val store = store()
        try {
            store.download(pack, open = server(tar))
            fail("It should have failed")
        } catch (e: IOException) {
            // As it should.
        }
        assertFalse(store.installed(pack))
        assertEquals(0L, store.partBytes(pack))
        // A server that turns it away.
        try {
            store.download(TestDictionaries.pack(tar), open = { _, _ -> ModelStore.Answer(404, ByteArrayInputStream(ByteArray(0))) })
            fail("It should have failed")
        } catch (e: IOException) {
            assertFalse(e is ModelStore.StoppedException)
        }
        // A download that isn't a dictionary.
        val notOne = ByteArrayOutputStream().also { out ->
            TestDictionaries.entry(out, "./read-me.txt", "Hello".toByteArray())
            out.write(ByteArray(1024))
        }.toByteArray()
        try {
            store.download(TestDictionaries.pack(notOne), open = server(notOne))
            fail("It should have failed")
        } catch (e: IOException) {
            // As it should.
        }
        assertFalse(store.installed(TestDictionaries.pack(notOne)))
    }

    @Test
    fun aTarIsReadWithLongNamesAndPaxHeaders() {
        val out = ByteArrayOutputStream()
        val long = "words/" + "a".repeat(120) + ".idx"
        TestDictionaries.entry(out, "././@LongLink", (long + "\u0000").toByteArray(), 'L')
        TestDictionaries.entry(out, long.take(99), ByteArray(600) { 1 })
        val pax = "path=dict/fr-en.ifo\n"
        val record = "${pax.length + 3} $pax"
        TestDictionaries.entry(out, "PaxHeaders/fr-en.ifo", record.toByteArray(), 'x')
        TestDictionaries.entry(out, "fr-en.ifo", "ifo".toByteArray())
        TestDictionaries.entry(out, "link", ByteArray(0), '2')
        TestDictionaries.entry(out, "en-en.syn", "syn".toByteArray(), prefix = "some/folder")
        out.write(ByteArray(1024))
        val seen = ArrayList<Pair<String, String>>()
        TarReader(ByteArrayInputStream(out.toByteArray())).forEach { name, size, body ->
            val bytes = body.readBytes()
            assertEquals(size, bytes.size.toLong())
            seen += name to (if (bytes.size > 20) "${bytes.size} bytes" else String(bytes))
        }
        assertEquals(listOf(long to "600 bytes", "dict/fr-en.ifo" to "ifo", "some/folder/en-en.syn" to "syn"), seen)
    }
}
