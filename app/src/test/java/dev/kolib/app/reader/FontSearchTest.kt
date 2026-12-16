package dev.kolib.app.reader

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class FontSearchTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun stop() = scope.cancel()

    /** The list as Fontsource gives it, cut down to what's read. */
    private val list = """[
        {"id":"abel","family":"Abel","subsets":["latin"],"weights":[400],"styles":["normal"],"defSubset":"latin","variable":false,"category":"sans-serif","type":"google"},
        {"id":"literata","family":"Literata","subsets":["cyrillic","latin","latin-ext"],"weights":[200,300,400,500,600,700,800,900],"styles":["italic","normal"],"defSubset":"latin","variable":true,"category":"serif","type":"google"},
        {"id":"lora","family":"Lora","subsets":["latin"],"weights":[400,700],"styles":["italic","normal"],"defSubset":"latin","category":"serif","type":"google"},
        {"id":"open-sans","family":"Open Sans","subsets":["latin"],"weights":[300,400,700],"styles":["normal"],"defSubset":"latin","category":"sans-serif","type":"google"},
        {"id":"sans-forgetica","family":"Sans Forgetica","subsets":["latin"],"weights":[400],"styles":["normal"],"defSubset":"latin","category":"display","type":"other"},
        {"family":"No id"},
        {"id":"noto-sans-jp","family":"Noto Sans JP","subsets":["[0]","[1]","japanese","latin"],"weights":[400],"styles":["normal"],"defSubset":"japanese","category":"sans-serif","type":"google"}
    ]"""

    private fun file(id: String, subset: String, weight: Int, style: String) =
        """{"url":{"woff2":"https://cdn.jsdelivr.net/fontsource/fonts/$id@5.0.0/$subset-$weight-$style.woff2","ttf":"https://cdn.jsdelivr.net/fontsource/fonts/$id@5.0.0/$subset-$weight-$style.ttf"}}"""

    /** One font as Fontsource gives it: each weight and style, each set of letters, with where its letters are. */
    private fun details(id: String, family: String, weights: List<Int>, styles: List<String>, subsets: List<String>) = """{
        "id":"$id","family":"$family","subsets":[${subsets.joinToString { "\"$it\"" }}],"weights":[${weights.joinToString()}],
        "styles":[${styles.joinToString { "\"$it\"" }}],"defSubset":"${subsets.first()}","category":"serif",
        "unicodeRange":{${subsets.joinToString { "\"$it\":\"U+${if (it == "latin") "0000-00FF" else "0400-045F"}\"" }}},
        "variants":{${weights.joinToString { w -> "\"$w\":{" + styles.joinToString { st -> "\"$st\":{" + subsets.joinToString { sub -> "\"$sub\":" + file(id, sub, w, st) } + "}" } + "}" }}}
    }"""

    @Test
    fun theListIsReadAndAFontWithoutAnIdIsLeftOut() {
        val all = FontSearch.parseList(list)
        assertEquals(listOf("abel", "literata", "lora", "open-sans", "sans-forgetica", "noto-sans-jp"), all.map { it.id })
        val literata = all.first { it.id == "literata" }
        assertEquals("Literata", literata.family)
        assertEquals("serif", literata.category)
        assertTrue(literata.hasBold && literata.hasItalic)
        val abel = all.first { it.id == "abel" }
        assertFalse(abel.hasBold || abel.hasItalic)
    }

    @Test
    fun withNothingTypedFontsForReadingComeFirst() {
        val all = FontSearch.parseList(list)
        val shown = FontSearch.matching(all, "  ", null).map { it.id }
        assertEquals(listOf("literata", "lora", "open-sans"), shown.take(3))
        assertEquals(all.size, shown.size)
        assertEquals(listOf("literata", "lora"), FontSearch.matching(all, "", "serif").map { it.id })
    }

    @Test
    fun aSearchNeedsEveryWordAndPutsNamesStartingWithItFirst() {
        val all = FontSearch.parseList(list)
        assertEquals(listOf("sans-forgetica", "open-sans", "noto-sans-jp"), FontSearch.matching(all, "Sans", null).map { it.id })
        assertEquals(listOf("open-sans"), FontSearch.matching(all, "sans open", null).map { it.id })
        assertEquals(listOf("sans-forgetica"), FontSearch.matching(all, "sans", "display").map { it.id })
        assertTrue(FontSearch.matching(all, "zzz", null).isEmpty())
    }

    @Test
    fun theRegularAndBoldOfEveryNamedSetOfLettersAreTaken() {
        val font = FontSearch.parseList(list).first { it.id == "literata" }
        val d = FontSearch.parseDetails(font, details("literata", "Literata", listOf(300, 400, 600, 700, 900), listOf("normal", "italic"), listOf("latin", "cyrillic")))
        val files = d.toDownload()
        assertEquals(setOf(400, 700), files.map { it.weight }.toSet())
        assertEquals(8, files.size) // 2 weights x 2 styles x 2 sets of letters
        assertTrue(files.all { it.kind == "ttf" })
        assertEquals("U+0400-045F", files.first { it.subset == "cyrillic" }.range)
        val preview = d.preview()!!
        assertEquals(400, preview.weight)
        assertFalse(preview.italic)
        assertEquals("latin", preview.subset)
    }

    @Test
    fun aFontOfOneWeightHasNoBoldAndAChineseOneTakesAllItsPieces() {
        val abel = FontSearch.parseList(list).first { it.id == "abel" }
        val one = FontSearch.parseDetails(abel, details("abel", "Abel", listOf(400), listOf("normal"), listOf("latin")))
        assertEquals(listOf(400), one.toDownload().map { it.weight })
        val jp = FontSearch.parseList(list).first { it.id == "noto-sans-jp" }
        val pieces = FontSearch.parseDetails(jp, details("noto-sans-jp", "Noto Sans JP", listOf(400), listOf("normal"), listOf("[0]", "[1]")))
        assertEquals(listOf("[0]", "[1]"), pieces.toDownload().map { it.subset })
    }

    /** A TrueType file with just enough in it to be one. */
    private fun ttf(): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply { writeInt(0x00010000); writeShort(0); writeShort(0); writeShort(0); writeShort(0) }
        return out.toByteArray() + ByteArray(64)
    }

    private class FakeHttp(val bodies: Map<String, ByteArray>, val gate: CountDownLatch? = null) : FontHttp {
        val asked = mutableListOf<String>()
        override fun size(url: String): Long = bodies[url]?.size?.toLong() ?: throw IOException("Not found")
        override fun bytes(url: String, onRead: (Int) -> Unit): ByteArray {
            synchronized(asked) { asked += url }
            gate?.await(5, TimeUnit.SECONDS)
            val b = bodies[url] ?: throw IOException("Not found")
            onRead(b.size)
            return b
        }
    }

    private fun waitFor(what: () -> Boolean) = runBlocking { withTimeout(10_000) { while (!what()) delay(20) } }

    @Test
    fun aDownloadedFontIsAddedWithItsLettersAndCanBeRemoved() {
        val font = FontSearch.parseList(list).first { it.id == "lora" }
        val d = FontSearch.parseDetails(font, details("lora", "Lora", listOf(400, 700), listOf("normal", "italic"), listOf("latin", "cyrillic")))
        val http = FakeHttp(d.files.associate { it.url to ttf() })
        val fonts = UserFonts(folder.newFolder("fonts"))
        val downloads = FontDownloads(fonts, scope, folder.newFolder("previews"), http, details = { d })

        downloads.download(font)
        waitFor { fonts.has("Lora") }
        waitFor { downloads.downloads.value.isEmpty() }
        assertEquals(8, http.asked.size)
        val family = fonts.families().single()
        assertEquals("Lora", family.name)
        assertEquals(8, family.faces.size)
        val css = fonts.css("http://x/")
        assertTrue(css, css.contains("unicode-range: U+0400-045F"))
        assertTrue(css, css.contains("font-weight: 700"))
        assertNotNull(fonts.fileOf("Lora"))
        assertEquals("U+0000-00FF", fonts.families().single().faces.first { it.file == fonts.fileOf("Lora")!!.name }.range)

        // Downloaded again, it takes the place of the first.
        downloads.download(font)
        waitFor { http.asked.size == 16 && downloads.downloads.value.isEmpty() }
        assertEquals(8, fonts.families().single().faces.size)

        fonts.remove("Lora")
        assertTrue(fonts.families().isEmpty())
        // What's known of its files goes with them.
        assertFalse(folder.root.resolve("fonts/downloaded.json").readText().contains("Lora"))
        assertTrue(UserFonts(folder.root.resolve("fonts")).families().isEmpty())
    }

    @Test
    fun aDownloadThatFailsSaysSoAndKeepsNothing() {
        val font = FontSearch.parseList(list).first { it.id == "lora" }
        val d = FontSearch.parseDetails(font, details("lora", "Lora", listOf(400), listOf("normal"), listOf("latin")))
        val fonts = UserFonts(folder.newFolder("fonts"))
        val downloads = FontDownloads(fonts, scope, folder.newFolder("previews"), FakeHttp(emptyMap()), details = { d })
        downloads.download(font)
        waitFor { downloads.downloads.value["lora"]?.error != null }
        assertEquals("Couldn't download it. Check the internet connection.", downloads.downloads.value["lora"]!!.error)
        assertTrue(fonts.families().isEmpty())
    }

    @Test
    fun aStoppedDownloadKeepsNothing() {
        val font = FontSearch.parseList(list).first { it.id == "lora" }
        val d = FontSearch.parseDetails(font, details("lora", "Lora", listOf(400), listOf("normal"), listOf("latin")))
        val gate = CountDownLatch(1)
        val fonts = UserFonts(folder.newFolder("fonts"))
        val http = FakeHttp(d.files.associate { it.url to ttf() }, gate)
        val downloads = FontDownloads(fonts, scope, folder.newFolder("previews"), http, details = { d })
        downloads.download(font)
        waitFor { http.asked.isNotEmpty() }
        downloads.stop(font)
        assertNull(downloads.downloads.value["lora"])
        gate.countDown()
        Thread.sleep(300)
        assertTrue(fonts.families().isEmpty())
        assertNull(downloads.downloads.value["lora"])
    }

    @Test
    fun aPreviewIsItsRegularLatinLettersFetchedOnce() {
        val font = FontSearch.parseList(list).first { it.id == "lora" }
        val d = FontSearch.parseDetails(font, details("lora", "Lora", listOf(400, 700), listOf("normal"), listOf("latin", "cyrillic")))
        val http = FakeHttp(d.files.associate { it.url to ttf() })
        val downloads = FontDownloads(UserFonts(folder.newFolder("fonts")), scope, folder.newFolder("previews"), http, details = { d })
        val first = downloads.preview(font)!!
        assertTrue(first.isFile)
        assertEquals(listOf(d.files.first { it.weight == 400 && it.subset == "latin" }.url), http.asked)
        assertEquals(first, downloads.preview(font))
        assertEquals(1, http.asked.size)
    }
}
