package dev.kolib.app.dict

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

/**
 * The real dictionaries, downloaded from where KoLib downloads them, set up and looked up in the way the app does it.
 * Only on the test computer with [real] in the message (KL_REAL_DICTIONARIES lists which), as each is a real download.
 * Plain JUnit, not Robolectric: zstd-jni won't unpack inside Robolectric's sandbox.
 */
class RealDictionariesTest {
    private val words = mapOf(
        "en" to listOf("house", "brooded", "running", "went"),
        "fr" to listOf("maison", "mangé", "allait"),
        "de" to listOf("Haus", "ging", "Häuser"),
        "es" to listOf("casa", "comió", "casas"),
        "it" to listOf("casa", "mangiato", "case"),
        "nl" to listOf("huis", "liep", "huizen"),
        "pt" to listOf("casa", "comeu", "casas"),
        "ro" to listOf("casă", "casa", "case"),
        "ru" to listOf("дом", "шёл", "дома"),
        "ja" to listOf("猫", "食べた", "家"),
        "ko" to listOf("고양이", "먹었다", "집"),
        "zh" to listOf("猫", "貓", "房子"),
    )

    private val dump = mapOf(
        "it-it" to listOf("casa"),
        "de-de" to listOf("ging", "gehen"),
        "ja-ja" to listOf("猫", "家", "食べた"),
        "zh-zh" to listOf("猫"),
        "zh-en" to listOf("猫"),
        "ko-en" to listOf("집"),
        "en-en" to listOf("went"),
        "ru-ru" to listOf("дома"),
        "nl-nl" to listOf("huizen"),
    )

    @Test
    fun theRealDictionariesAreDownloadedSetUpAndLookedUpIn() {
        val ids = System.getenv("KL_REAL_DICTIONARIES").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        assumeTrue("Only with real dictionaries asked for", ids.isNotEmpty())
        val dir = Files.createTempDirectory("real-dictionaries").toFile()
        val missed = ArrayList<String>()
        try {
            for (id in ids) {
                val pack = Dictionaries.byId(id)
                assertNotNull(id, pack)
                pack!!
                val store = DictionaryStore(dir)
                val started = System.nanoTime()
                var downloaded = 0L
                store.download(pack, progress = { bytes, settingUp -> if (!settingUp) downloaded = System.nanoTime() })
                val ended = System.nanoTime()
                assertTrue(id, store.installed(pack))
                println(
                    "PACK $id: ${pack.bytes / 1_000_000} MB, download ${(downloaded - started) / 1_000_000} ms, " +
                        "setting up ${(ended - downloaded) / 1_000_000} ms, ${store.bytesOnDevice(pack) / 1_000_000} MB on the device, " +
                        "files ${java.io.File(dir, pack.id).list()?.sorted()}",
                )
                for ((i, word) in words.getValue(pack.words).withIndex()) {
                    val t = System.nanoTime()
                    val r = store.lookUp(word, pack.words, pack.explainedIn)
                    val ms = (System.nanoTime() - t) / 1_000_000.0
                    if (r == null) {
                        println("  $word: nothing ($ms ms)")
                        if (i == 0) missed += "$id $word"
                        continue
                    }
                    println("  $word → ${r.word}${r.formOf?.let { " (form of $it: ${r.form})" } ?: ""} in ${r.edition} ($ms ms)")
                    for (e in r.entries) {
                        println("    ${e.partOfSpeech}")
                        for (s in e.senses) println("      - $s")
                        assertTrue("$id $word: ${e.senses.size} senses", e.senses.size <= 4)
                        assertTrue("$id $word: a sense too long", e.senses.all { it.length <= 401 })
                    }
                    if (i == 0 && r.entries.none { it.senses.isNotEmpty() } && r.formOf == null) missed += "$id $word (empty)"
                }
                // What the dictionary has for the words that came out wrong, to see why.
                StarDict(java.io.File(dir, pack.id)).use { dict ->
                    for (word in dump[pack.id].orEmpty()) {
                        val own = dict.find(word)
                        val forms = dict.forms(word)
                        println("DUMP ${pack.id} $word: own ${own.size}, forms ${forms.size} ${forms.take(12).map { dict.word(it) }}")
                        for (i in own.take(3)) println("  OWN ${dict.word(i)}: ${dict.entry(i).take(2500)}")
                        for (i in forms.take(3)) println("  FORM ${dict.word(i)}: ${dict.entry(i).take(1200)}")
                    }
                }
                store.delete(pack)
            }
        } finally {
            dir.deleteRecursively()
        }
        assertTrue("Not found: $missed", missed.isEmpty())
    }
}
