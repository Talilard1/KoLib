package dev.kolib.app.dict

import com.github.luben.zstd.ZstdOutputStream
import dev.kolib.app.ai.ModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

/** A download packed with zstd, as the dictionaries are, unpacked and set up the way KoLib does it. */
class DictionaryZstdTest {

    @Test
    fun aTarZstIsUnpacked() {
        val packed = ByteArrayOutputStream().also { out -> ZstdOutputStream(out, 19).use { it.write(TestDictionaries.tar()) } }.toByteArray()
        val dir = Files.createTempDirectory("zstd").toFile()
        val pack = TestDictionaries.pack(packed)
        val store = DictionaryStore(dir)
        store.download(pack, open = { _, from -> ModelStore.Answer(200, ByteArrayInputStream(packed, from.toInt(), packed.size - from.toInt())) })
        assertTrue(store.installed(pack))
        StarDict(File(dir, "en-en")).use { d ->
            assertEquals("Wiktionary English-English", d.name)
            assertEquals(listOf(2), d.find("house"))
            assertEquals(listOf(0), d.forms("brooded"))
        }
    }
}
