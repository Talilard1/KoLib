package dev.kolib.app

import dev.kolib.app.ui.ai.instructionsNow
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.performSemanticsAction
import dev.kolib.app.ui.ai.Fidget
import dev.kolib.app.ui.ai.Act
import dev.kolib.app.ui.ai.MascotHead
import dev.kolib.app.ui.ai.MascotView
import dev.kolib.app.ui.ai.Mascot
import dev.kolib.app.ui.ai.MascotMotion
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.kolib.app.ai.AiHub
import dev.kolib.app.ai.AiMessage
import dev.kolib.app.ai.AiModels
import dev.kolib.app.ai.FakeEngine
import dev.kolib.app.dict.Wiktionary
import dev.kolib.app.epub.BookStructure
import dev.kolib.app.epub.EpubFile
import dev.kolib.app.epub.EpubFileFiles
import dev.kolib.app.epub.TestBooks
import dev.kolib.app.fake.FakeDocumentsProvider
import dev.kolib.app.fake.FakeKobo
import dev.kolib.app.kobo.KnownKobo
import dev.kolib.app.kobo.KoboRepository
import dev.kolib.app.kobo.KoboView
import dev.kolib.app.kobo.LastSeenStore
import dev.kolib.app.reader.ReaderController
import androidx.compose.foundation.layout.size
import dev.kolib.app.reader.ReaderFlow
import dev.kolib.app.reader.Cutouts
import dev.kolib.app.reader.ReaderSettings
import dev.kolib.app.reader.ReaderTheme
import dev.kolib.app.ui.BrowseState
import dev.kolib.app.ui.DeviceScreen
import dev.kolib.app.ui.KoboExtras
import dev.kolib.app.ui.ai.AiSetupDialog
import dev.kolib.app.ui.reader.ReaderScreen
import dev.kolib.app.ui.theme.AppSurface
import dev.kolib.app.ui.theme.ThemeChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

private const val TABLET = "w1280dp-h800dp-land-mdpi"
private const val PHONE = "w411dp-h891dp-port-xxhdpi"

/**
 * What 2.0 adds, as it looks and as it works with a model answering: looking a word up without leaving the
 * book, the chapter's summary and questions about the book, the AI settings, and choosing between two Kobos.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AiScreenshotTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app get() = context as KoLibApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val asked: MutableList<List<AiMessage>> = java.util.Collections.synchronizedList(ArrayList<List<AiMessage>>())
    private val engines = java.util.Collections.synchronizedList(ArrayList<FakeEngine>())
    /** When set, the model's answers wait for it: as if the model were slow. */
    @Volatile
    private var holding: java.util.concurrent.Semaphore? = null
    /** What's been looked up online, from the lore card. */
    private val searched = java.util.Collections.synchronizedList(ArrayList<String>())
    private var savedSearch = dev.kolib.app.ui.reader.loreSearch

    @get:Rule
    val compose = createComposeRule()

    @Before
    fun setUp() {
        TestLanguage.apply()
        // The characters stand still here: pictures are taken of them at moments the tests choose.
        dev.kolib.app.ui.ai.mascotsMove = false
        context.getSharedPreferences("ai", Context.MODE_PRIVATE).edit().clear().commit()
        File(context.filesDir, "models").deleteRecursively()
        File(context.filesDir, "ai").deleteRecursively()
        File(context.filesDir, "lore").deleteRecursively()
        Wiktionary.fetcher = { url ->
            when (url.substringAfterLast('/')) {
                "brooded" -> javaClass.getResourceAsStream("/wiktionary/brooded.json")!!.bufferedReader().readText()
                "brood" -> javaClass.getResourceAsStream("/wiktionary/brood.json")!!.bufferedReader().readText()
                else -> null
            }
        }
    }

    @After
    fun tearDown() {
        dev.kolib.app.ui.reader.loreSearch = savedSearch
        Wiktionary.fetcher = Wiktionary::get
        scope.cancel()
    }

    /** A hub whose model answers as a good one would, for the picture. */
    private fun hub(withModel: Boolean = true): AiHub {
        val hub = AiHub(
            context, scope, canRunHere = { true }, deviceMemory = { 7_400_000_000L }, deviceSpeed = { dev.kolib.app.ai.Device.Speed.FAST },
            openLocal = { _, tokens ->
                FakeEngine(tokens) { messages ->
                    asked += messages
                    holding?.acquire()
                    val last = messages.last().content
                    val system = messages.first().content
                    when {
                        system.startsWith("You take brief notes") -> "- Rosa comes back to her father's walled garden after eleven years.\n- Tam, a boy from the mill, helps her clear it."
                        system.startsWith("You tell a reader what a book is really about") ->
                            "Eleven years after her father locked its gate, Rosa climbs back into the walled garden she grew up in and finds it gone wild. " +
                                "With Tam, a boy from the mill, she sets out to bring it back, one path at a time.\n\n" +
                                "It's a quiet, warm story about grief and patience, and about the things people leave behind for those who come after them."
                        system.startsWith("You fill in the details") ->
                            "Here are the details:\nTitle: The Garden\nAuthors: Ellen Marsh\nSeries: The Walled Garden, Book 1\n" +
                                "Tags: Literary fiction, Gardens\nPublisher: Hollow Lane Press\nPublished: 2019\nLanguage: English\nISBN: unknown"
                        system.startsWith("You list the characters") -> "Here are the main characters:\n1. Rosa\n2. Tam - a boy from the mill\n3. **Rosa's father**"
                        system.startsWith("You write descriptions of books") ->
                            "Eleven years after her father locked its gate, Rosa climbs back into the garden she grew up in. Ivy has buried the sundial and " +
                                "brambles have closed the paths, but with Tam, a boy from the mill, she sets out to bring it back.\n\n" +
                                "*The Garden* is a quiet, warm story of grief, patience and the slow return of green things."
                        last.startsWith("Instruction:") && last.contains("Teh gate") -> "Rosa came back to *the* garden at the end of winter.\n\nThe gate was rusted shut."
                        last.startsWith("Instruction:") -> "Rosa came back to *the* garden at the end of winter."
                        messages.first().content.contains("Books in the library:") -> "You have The Garden, by A. Gardener. It's the only one, so start there."
                        messages.first().content.contains("You have not been shown any of it") -> "It's a quiet story about a garden brought back to life."
                        last.contains("in the story so far? Reply in this form") -> "What it is: a boy from the village, who lives at the mill below it.\n" +
                            "- He has offered to help Rosa clear the garden.\n- He reads out the words on the sundial.\nRelated: Rosa, the mill, Gandalf"
                        last.contains("means as it's used in") -> "\"Tam\" here means the boy from the mill. The sentence says he read the sundial's words aloud, slowly."
                        last.contains("Define \"") -> "Meaning: verb, to think about something sad or worrying for a long time\nHere: The old house stood over the valley in a dark, heavy way, as if it were watching it."
                        last.contains("Summarise it") -> "Rosa comes back to the garden after the winter and finds it overgrown, with the gate rusted shut.\n\n" +
                            "- Rosa climbs the wall and finds the garden gone wild.\n- She uncovers the old sundial under the ivy.\n- A boy from the village offers to help her clear the paths.\n- They find the first green shoots by the pond."
                        else -> "She is the gardener's daughter, who has come back to look after the garden now that he is too old to. So far she has only met the boy from the village."
                    }
                }.also { engines += it }
            },
        )
        if (withModel) {
            // The model as if it were downloaded: a file of its size (with nothing in it), chosen.
            val model = AiModels.byId("gemma-4-e2b")!!
            hub.models.dir.mkdirs()
            RandomAccessFile(hub.models.file(model), "rw").use { it.setLength(model.bytes) }
            hub.settingsStore.set(hub.settings.value.copy(source = "model:${model.id}"))
        }
        app.ai = hub
        return hub
    }

    private fun shoot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/$name.png")
    }

    /**
     * A book of three chapters with enough in them to summarise and to ask about; with [more], that many more chapters
     * after them, and an ending, so there's enough of it to read ahead.
     */
    private fun garden(more: Int = 0): File {
        val chapters = linkedMapOf(
            "ch1" to ("The Wall" to listOf(
                "Rosa came back to the garden at the end of winter, eleven years after her father had locked its gate for the last time.",
                "The gate had rusted shut. She climbed the wall where the old pear tree leaned against it, as she had when she was small.",
                "Inside, the garden had gone wild. Ivy covered the sundial and brambles had closed the paths her father used to rake every morning.",
                "“You'll want a hand with that,” said a boy from the top of the wall. His name was Tam, and he lived at the mill below the village.",
            )),
            "ch2" to ("The Sundial" to listOf(
                "They cleared the ivy from the sundial first. Under it the brass was green, but the words cut round its edge could still be read.",
                "Tam read them out slowly: the hours pass, the garden stays. Rosa had heard her father say it a hundred times.",
                "By the pond they found the first green shoots, pushing up through last year's leaves.",
                "“He planted those the spring before he stopped,” said Rosa. “He thought nobody would see them come up.”",
            )),
            "ch3" to ("The Letter" to listOf(
                "The letter was in the potting shed, in the tin where her father kept his seed packets.",
                "It was addressed to her, and it had been written the week he locked the gate.",
            )),
        )
        val weeks = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth")
        for (k in 0 until more) chapters["more$k"] = ("The ${weeks[k % weeks.size].replaceFirstChar { it.uppercase() }} Week" to listOf(
            "In the ${weeks[k % weeks.size]} week of spring Rosa and Tam cut back the roses along the south wall, and found the old bench under them, its paint long gone.",
            "Tam's mother sent up bread and cheese at noon, and they ate it on the bench, looking at what was left to do, which was most of it.",
            "Rosa kept her father's rake by the gate. She told Tam it was so she wouldn't lose it, but she never used it, and he didn't ask her why.",
            "Each evening she wrote down what they had found in a notebook from the shed: a trowel, a ring of keys, a bird's nest, a child's shoe.",
            "The village began to talk about the garden again, and some of the older people came up the lane to look over the wall at it.",
        ))
        if (more > 0) chapters["end"] = ("The Gate" to listOf(
            "At midsummer Rosa read the letter at last, and learned that her father had sold the garden the week he locked the gate.",
            "She opened the gate for the new owner on the last page, and the story ends with her walking down the lane alone.",
        ))
        val opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">urn:uuid:20</dc:identifier><dc:title>The Garden</dc:title><dc:language>en</dc:language></metadata>
  <manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
${chapters.keys.joinToString("\n") { """<item id="$it" href="text/$it.xhtml" media-type="application/xhtml+xml"/>""" }}</manifest>
  <spine>${chapters.keys.joinToString("") { """<itemref idref="$it"/>""" }}</spine>
</package>"""
        val nav = """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head>
<body><nav epub:type="toc"><ol>${chapters.entries.joinToString("") { (f, c) -> """<li><a href="text/$f.xhtml">${c.first}</a></li>""" }}</ol></nav></body></html>"""
        val entries = linkedMapOf<String, ByteArray>(
            "META-INF/container.xml" to dev.kolib.app.epub.TestEpubs.CONTAINER.toByteArray(),
            "OEBPS/content.opf" to opf.toByteArray(),
            "OEBPS/nav.xhtml" to nav.toByteArray(),
        )
        for ((f, c) in chapters) entries["OEBPS/text/$f.xhtml"] = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>${c.first}</title></head><body><h1>${c.first}</h1>${c.second.joinToString("") { "<p>$it</p>" }}</body></html>""".toByteArray()
        return dev.kolib.app.epub.TestEpubs.build(File(context.cacheDir, "garden-${UUID.randomUUID()}.epub"), entries)
    }

    private fun reader(columns: Int, more: Int = 0): ReaderController {
        val files = EpubFileFiles(EpubFile.open(garden(more)))
        val c = ReaderController(files, BookStructure(files), "The Garden", "en", null, ReaderSettings(theme = ReaderTheme.PAPER), context.assets, bookAuthor = "A. Gardener")
        // At the end of the second chapter.
        c.showForPreview(1, 11, 12, columns)
        c.controlsVisible = true
        return c
    }

    @Composable
    private fun Page() {
        Box(Modifier.fillMaxSize().background(Color(0xFFFBF7EE)).padding(horizontal = 48.dp, vertical = 96.dp)) {
            Text(
                "At the top, the old house brooded over the valley, its windows dark except for one. A lamp burned in the turret, small and steady, like a lamp left on for someone expected home.",
                fontSize = 20.sp, lineHeight = 32.sp, color = Color(0xFF2B2620),
            )
        }
    }

    private fun show(c: ReaderController) {
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { ReaderScreen(c, onSettings = {}, onClose = {}, onEdit = {}, pagePreview = { Page() }) } }
    }

    /**
     * A phone with a camera in the middle of its top. [placed]: the headings at the foot and the time and battery
     * in the top corners, as the reader starts on such a phone; otherwise as it was, with the heading moved below.
     */
    private fun camera(name: String, placed: Boolean, scroll: Boolean = false) {
        val cut = Cutouts(top = Cutouts.Span(190f, 221f, 32f))
        val base = ReaderSettings.PHONE.copy(theme = ReaderTheme.PAPER).let { if (scroll) it.copy(flow = ReaderFlow.SCROLL) else it }
        val settings = if (placed) base.aroundCamera() else base
        val files = EpubFileFiles(EpubFile.open(garden()))
        val c = ReaderController(files, BookStructure(files), "The Garden", "en", null, settings, context.assets, bookAuthor = "A. Gardener")
        c.showForPreview(1, 3, 12, 1)
        c.controlsVisible = false
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                Box {
                    ReaderScreen(c, onSettings = {}, onClose = {}, onEdit = {}, pagePreview = { Page() }, cutouts = cut)
                    // The camera.
                    Box(Modifier.padding(start = 193.dp, top = 5.dp).size(25.dp).background(Color.Black, androidx.compose.foundation.shape.CircleShape))
                }
            }
        }
        compose.waitForIdle()
        // The reader knows where the camera is on its screen, and what's shown keeps clear of it.
        assertEquals(411f, c.cutouts.width)
        assertEquals(placed, !c.settings.cameraInTheWay(c.cutouts))
        val time = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date())
        val clock = compose.onNodeWithText(time).fetchSemanticsNode().boundsInRoot
        val density = context.resources.displayMetrics.density
        if (placed) {
            // Beside the camera, in the corner, at the top row's usual height.
            assertTrue(clock.right / density < 190f - 8f)
            assertTrue(clock.top / density < 20f)
        } else if (!scroll) {
            // The time is at the foot; the heading, which would be under the camera, is below it.
            assertTrue(clock.top / density > 800f)
        }
        shoot(name)
    }

    /** The page kept below the camera: a black strip across the top with the camera in it, and the page under it. */
    @Test
    @Config(qualifiers = PHONE)
    fun aPageKeptBelowTheCameraStartsUnderABlackStrip() {
        val cut = Cutouts(top = Cutouts.Span(190f, 221f, 32f))
        val settings = ReaderSettings.PHONE.copy(theme = ReaderTheme.PAPER, roundCamera = false)
        val files = EpubFileFiles(EpubFile.open(garden()))
        val c = ReaderController(files, BookStructure(files), "The Garden", "en", null, settings, context.assets, bookAuthor = "A. Gardener")
        c.showForPreview(1, 3, 12, 1)
        c.controlsVisible = false
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                Box {
                    ReaderScreen(c, onSettings = {}, onClose = {}, onEdit = {}, pagePreview = { Page() }, cutouts = cut)
                    Box(Modifier.padding(start = 193.dp, top = 5.dp).size(25.dp).background(Color.Black, androidx.compose.foundation.shape.CircleShape))
                }
            }
        }
        compose.waitForIdle()
        // The page is below the camera: as the reader sees it, there's no camera in it.
        assertNull(c.cutouts.top)
        val screen = compose.onRoot().fetchSemanticsNode().size.height / context.resources.displayMetrics.density
        assertEquals(screen - 32f, c.cutouts.height, 1f)
        shoot("97_camera_below")
        val shot = android.graphics.BitmapFactory.decodeFile("${TestLanguage.folder("build/outputs/roborazzi")}/97_camera_below.png")
        val density = context.resources.displayMetrics.density
        // Black at the top left, beside the camera; the page below the strip.
        assertEquals(android.graphics.Color.BLACK, shot.getPixel((20 * density).toInt(), (10 * density).toInt()))
        assertTrue(shot.getPixel((20 * density).toInt(), (40 * density).toInt()) != android.graphics.Color.BLACK)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aCameraInTheTopOfTheScreenHasTheTimeEitherSideOfIt() = camera("97_camera_placed", placed = true)

    @Test
    @Config(qualifiers = PHONE)
    fun aHeadingUnderTheCameraGoesBelowIt() = camera("97_camera_heading_below", placed = false)

    @Test
    @Config(qualifiers = PHONE)
    fun scrollingWithACameraInTheTopOfTheScreen() = camera("97_camera_scrolling", placed = true, scroll = true)

    @Test
    @Config(qualifiers = PHONE)
    fun scrollingWithTheChaptersTitleUnderTheCamera() = camera("97_camera_scrolling_below", placed = false, scroll = true)

    private val paragraph = "The road climbed out of the village in slow, patient bends. At the top, the old house brooded over the valley, its windows dark except for one."

    /** Where "brooded" is in the page these tests show, in dp. */
    private fun wordAt(columns: Int) = if (columns == 1) android.graphics.RectF(283f, 100f, 361f, 128f) else android.graphics.RectF(330f, 118f, 420f, 142f)

    private fun lookUp(name: String, columns: Int) {
        hub()
        val c = reader(columns)
        c.lookUpForPreview("brooded", paragraph, wordAt(columns))
        show(c)
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("look-up-ai")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(20_000) { app.ai.busy.value == AiHub.State.IDLE }
        // What the word means first; what it means here, and the dictionary's entry, wait behind their buttons.
        compose.onNodeWithText("verb, to think about something sad or worrying for a long time").assertExists()
        compose.onNodeWithTag("look-up-here").assertDoesNotExist()
        compose.onNodeWithTag("look-up-dictionary").assertDoesNotExist()
        val screen = compose.onRoot().fetchSemanticsNode().size
        val small = compose.onNodeWithTag("look-up-card").fetchSemanticsNode().size
        assertTrue("the card is ${small.height} of ${screen.height} high", small.height < screen.height * 0.36f)
        assertTrue(small.width <= screen.width - 2 * 16 * context.resources.displayMetrics.density.toInt())
        // The model was shown the sentence the word is in, and told the book.
        val user = asked.single().last().content
        assertTrue(user.contains("\"At the top, the old house brooded over the valley, its windows dark except for one.\""))
        assertTrue(user.contains("“The Garden” by A. Gardener"))
        shoot(name)
        // What it means in this sentence: written already, opened out when asked for.
        compose.onNodeWithTag("look-up-here-button").performClick()
        compose.onNodeWithText("The old house stood over the valley in a dark, heavy way, as if it were watching it.").assertExists()
        assertEquals(1, asked.size)
        compose.onNodeWithTag("look-up-here-button").performClick()
        compose.waitForIdle()
        // Asked for, the entry opens out in the card, which grows to hold it.
        compose.onNodeWithTag("look-up-dictionary-button").performClick()
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("look-up-dictionary")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("simple past and past participle of brood").assertExists()
        compose.waitForIdle()
        val big = compose.onNodeWithTag("look-up-card").fetchSemanticsNode().size
        assertTrue(big.height > small.height)
        assertTrue(big.height <= screen.height * 0.63f)
        shoot(name + "_dictionary")
    }

    /** The card is as big as what's in it, and follows the answer as it's written: it grows, it doesn't jump. */
    @Test
    @Config(qualifiers = PHONE)
    fun theLookUpCardGrowsAsTheAnswerIsWritten() {
        val gate = java.util.concurrent.Semaphore(0)
        val engine = object : dev.kolib.app.ai.AiEngine {
            override val contextTokens = 4096
            override val lastError: String? = null
            override fun countTokens(text: String) = text.split(' ').size
            override fun generate(messages: List<dev.kolib.app.ai.AiMessage>, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit, onText: (String) -> Unit): dev.kolib.app.ai.AiEnd {
                onText("Meaning: verb, to think")
                gate.acquire()
                onText(" about something sad or worrying for a long time, over and over, without coming to any end of it, by day and by night, at great length.\nHere: The old house stood over the valley.")
                return dev.kolib.app.ai.AiEnd.DONE
            }
            override fun stop() = gate.release()
            override fun close() {}
        }
        val hub = hub()
        app.ai = AiHub(context, scope, canRunHere = { true }, deviceMemory = { 7_400_000_000L }, deviceSpeed = { dev.kolib.app.ai.Device.Speed.FAST }, openLocal = { _, _ -> engine }).also {
            it.settingsStore.set(hub.settings.value)
        }
        val c = reader(1)
        c.lookUpForPreview("brooded", paragraph, wordAt(1))
        show(c)
        // The first words are there, with more to come.
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("look-up-ai")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        fun height() = compose.onNodeWithTag("look-up-card").fetchSemanticsNode().size.height
        val before = height()
        compose.onNodeWithTag("look-up-time").assertExists()
        // The rest arrives. A frame at a time, the card is somewhere between the two sizes before it reaches the new one.
        compose.mainClock.autoAdvance = false
        gate.release()
        val until = System.currentTimeMillis() + 20_000
        while (app.ai.busy.value != AiHub.State.IDLE && System.currentTimeMillis() < until) Thread.sleep(20)
        val sizes = ArrayList<Int>()
        repeat(90) {
            compose.mainClock.advanceTimeByFrame()
            sizes += height()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val after = height()
        assertTrue("it grew: $before to $after", after > before + 40)
        assertEquals(after, sizes.last())
        assertTrue("it passed through sizes between: $sizes", sizes.count { it > before + 2 && it < after - 2 } >= 3)
        assertEquals("it only grew", sizes.sorted(), sizes)
    }

    @Test
    @Config(qualifiers = TABLET)
    fun lookingAWordUpInTheBook() = lookUp("90_look_up", 2)

    @Test
    @Config(qualifiers = PHONE)
    fun lookingAWordUpInTheBookOnAPhone() = lookUp("90_look_up_phone", 1)

    private val tamSaid = "Tam read them out slowly: the hours pass, the garden stays."

    /** Lore: who or what a name is in the story so far, from what's been read; the names with it; and what's online, covered. */
    private fun lore(name: String, columns: Int) {
        hub()
        dev.kolib.app.ui.reader.loreSearch = { _, _, query ->
            searched += query
            listOf(dev.kolib.app.ai.WebLookup.Found("Tam (The Garden)", "https://garden.example.org/wiki/Tam", "Tam is the miller's son. Later in the book he marries Rosa and takes over the mill."))
        }
        val c = reader(columns)
        c.lookUpForPreview("Tam", tamSaid, wordAt(columns), lore = true)
        show(c)
        // Where it comes up is there at once; then what it is, and what's known of it so far.
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("lore-what")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(20_000) { app.ai.busy.value == AiHub.State.IDLE }
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("lore-related")).fetchSemanticsNodes().size == 2 }
        compose.onNodeWithText(tr("Comes up {0} times so far, first in “{1}”.", 2, "The Wall")).assertExists()
        compose.onNodeWithText("a boy from the village, who lives at the mill below it.").assertExists()
        assertEquals(2, compose.onAllNodes(hasTestTag("lore-fact")).fetchSemanticsNodes().size)
        compose.onNodeWithText("He reads out the words on the sundial.").assertExists()
        // Asked once, and told only what's been read: the chapters so far, not the letter in the next.
        val lores = synchronized(asked) { asked.filter { it.last().content.contains("in the story so far? Reply in this form") } }
        assertEquals(1, lores.size)
        val user = lores.single().last().content
        assertTrue(user.contains("His name was Tam"))
        assertFalse(user.contains("potting shed"))
        // Who or what it is in the story, not what it means in the sentence it was found in: that's Look up's.
        assertFalse(user.contains("Where the reader found it"))
        compose.onNodeWithTag("lore-here-button").assertDoesNotExist()
        // Of the names the model gave with it, only those in what's been read.
        compose.onNodeWithText("Rosa").assertExists()
        compose.onNodeWithText("Gandalf").assertDoesNotExist()
        val screen = compose.onRoot().fetchSemanticsNode().size
        assertTrue(compose.onNodeWithTag("lore-card").fetchSemanticsNode().size.height < screen.height * 0.6f)
        shoot(name)
        // Online: found, but covered, as it can give away what's ahead; shown when tapped.
        compose.onNodeWithTag("lore-online-button").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("lore-online-covered")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(searched.single().contains("Tam") && searched.single().contains("The Garden"))
        compose.onNodeWithText("Later in the book", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("lore-online-covered").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Later in the book", substring = true).assertExists()
        shoot(name + "_online")
        // A name that goes with it, tapped: the same for that, carrying on from what the model read for Tam; and back again.
        compose.onNodeWithText("Rosa").performScrollTo().performClick()
        compose.waitForIdle()
        compose.waitUntil(20_000) { synchronized(asked) { asked.any { it.last().content.contains("is \"Rosa\" in the story so far") } } }
        val rosa = synchronized(asked) { asked.last { it.last().content.contains("is \"Rosa\" in the story so far") } }
        assertTrue(rosa.any { it.content.contains("Who or what is \"Tam\"") })
        assertTrue(rosa.any { it.role == "assistant" && it.content.contains("a boy from the village") })
        compose.onNodeWithTag("lore-term").assertTextEquals("Rosa")
        compose.waitUntil(20_000) { app.ai.busy.value == AiHub.State.IDLE }
        compose.onNodeWithTag("lore-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("lore-term").assertTextEquals("Tam")
        // Kept: there at once, not asked again.
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("lore-what")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("a boy from the village, who lives at the mill below it.").assertExists()
        assertEquals(1, synchronized(asked) { asked.count { it.last().content.contains("Who or what is \"Tam\"") } })
    }

    @Test
    @Config(qualifiers = PHONE)
    fun loreOnAPhone() = lore("93_lore_phone", 1)

    @Test
    @Config(qualifiers = TABLET)
    fun loreOnATablet() = lore("93_lore", 2)

    /** The look-up card and the lore card go to each other, for the same words. */
    @Test
    @Config(qualifiers = PHONE)
    fun theLookUpCardOpensLore() {
        hub()
        val c = reader(1)
        c.lookUpForPreview("Tam", tamSaid, wordAt(1))
        show(c)
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("look-up-ai")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(20_000) { app.ai.busy.value == AiHub.State.IDLE }
        compose.onNodeWithTag("look-up-lore").performClick()
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("lore-what")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("look-up-card").assertDoesNotExist()
        compose.waitUntil(20_000) { app.ai.busy.value == AiHub.State.IDLE }
        compose.onNodeWithTag("lore-look-up").performClick()
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("look-up-card")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("lore-card").assertDoesNotExist()
        // Looked up again, now Lore has said what Tam is: it's told that, so a name's told as the story has it.
        compose.waitUntil(20_000) { synchronized(asked) { asked.any { it.last().content.contains("In the story so far, \"Tam\" is a boy from the village") } } }
    }

    /** With no model, the lore card still says where the name comes up, and how to have more. */
    @Test
    @Config(qualifiers = PHONE)
    fun loreWithNoModelStillSaysWhereItComesUp() {
        hub(withModel = false)
        val c = reader(1)
        c.lookUpForPreview("Tam", tamSaid, wordAt(1), lore = true)
        show(c)
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("lore-seen")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("lore-what").assertDoesNotExist()
        compose.onNodeWithText(tr("Who or what it is in the story")).assertExists()
        assertTrue(asked.isEmpty())
        shoot("93_lore_no_model_phone")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun lookingAWordUpWithNoModelStillHasTheDictionary() {
        hub(withModel = false)
        val c = reader(1)
        c.lookUpForPreview("brooded", paragraph, wordAt(1))
        show(c)
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("look-up-dictionary")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("look-up-ai").assertDoesNotExist()
        assertTrue(asked.isEmpty())
        // The gist of the entry to start with: the rest is a tap away.
        compose.onNodeWithText("1. (transitive) To keep an egg warm to make it hatch.").assertExists()
        compose.onNodeWithText("1. The young of certain animals, especially a group of young birds or fowl hatched at one time by the same mother.").assertDoesNotExist()
        shoot("90_look_up_no_model_phone")
        compose.onNodeWithTag("look-up-more").performClick()
        compose.onNodeWithText("1. The young of certain animals, especially a group of young birds or fowl hatched at one time by the same mother.").assertExists()
    }

    private fun summary(name: String, columns: Int) {
        hub()
        val c = reader(columns)
        show(c)
        compose.onNodeWithTag("reader-companion").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("companion-summarise")).fetchSemanticsNodes().isNotEmpty() }
        // The window is as big as what's in it: small before there's a summary, bigger with one.
        compose.waitForIdle()
        val screenHeight = context.resources.displayMetrics.heightPixels
        val before = compose.onNodeWithTag("ai-window").fetchSemanticsNode().size.height
        assertTrue("the window is $before of $screenHeight high", before < screenHeight * 0.45f)
        compose.onNodeWithTag("companion-summarise").performClick()
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("companion-summary")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
        compose.waitForIdle()
        assertTrue(compose.onNodeWithTag("ai-window").fetchSemanticsNode().size.height > before)
        // It's kept: asked for again, the model isn't.
        assertEquals(1, asked.size)
        assertTrue(File(context.filesDir, "ai/summaries.json").readText().contains("Rosa comes back"))
        shoot(name)
    }

    @Test
    @Config(qualifiers = TABLET)
    fun aChaptersSummary() = summary("91_summary", 2)

    @Test
    @Config(qualifiers = PHONE)
    fun aChaptersSummaryOnAPhone() = summary("91_summary_phone", 1)

    /** Everything the model was asked, as one text. */
    private fun allAsked(): String = synchronized(asked) { asked.joinToString("\n") { m -> m.joinToString("\n") { it.content } } }

    private fun readAhead(name: String, columns: Int) {
        hub()
        val c = reader(columns, more = 6)
        show(c)
        compose.onNodeWithTag("reader-companion").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("ai-tab-read-ahead")).fetchSemanticsNodes().isNotEmpty() }
        // Its tab sits between the summary's and the chat's.
        val tabs = listOf("ai-tab-summary", "ai-tab-read-ahead", "ai-tab-ask").map { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot }
        assertTrue(tabs.zipWithNext().all { (a, b) -> a.right <= b.left + 1f })
        compose.onNodeWithTag("ai-tab-read-ahead").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("readahead-start")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("readahead-online").assertExists()
        assertFalse(app.ai.settings.value.readAheadOnline)
        shoot("${name}_start")
        compose.onNodeWithTag("readahead-start").performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("readahead-again")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
        compose.waitForIdle()
        // It read the start and further in, never the end, and nothing was looked up online.
        val sent = allAsked()
        assertTrue(sent.contains("This is from the start of"))
        assertTrue(sent.contains("No spoilers at all"))
        assertFalse(sent.contains("sold the garden"))
        assertFalse(sent.contains("walking down the lane alone"))
        assertFalse(sent.contains("What's said about it online"))
        compose.onNodeWithTag("readahead-text").assertExists()
        shoot(name)
        // With minor spoilers it's written afresh, and still never from the end.
        val before = asked.size
        compose.onNodeWithTag("readahead-minor").performClick()
        compose.onNodeWithTag("readahead-start").performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("readahead-again")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
        assertTrue(asked.size > before + 1)
        assertTrue(allAsked().contains("Small hints are fine"))
        assertFalse(allAsked().contains("sold the garden"))
        // Back to no spoilers: the one written before, without asking again.
        val now = asked.size
        compose.onNodeWithTag("readahead-none").performClick()
        compose.onNodeWithTag("readahead-start").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("readahead-again")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
        assertEquals(now, asked.size)
    }

    @Test
    @Config(qualifiers = TABLET)
    fun readingAhead() = readAhead("91b_read_ahead", 2)

    @Test
    @Config(qualifiers = PHONE)
    fun readingAheadOnAPhone() = readAhead("91b_read_ahead_phone", 1)

    /** The AI window's three tabs on a phone, in every language: each name shown whole, made a little smaller if need be. */
    @Test
    @Config(qualifiers = PHONE)
    fun theAiTabsFitOnAPhoneInEveryLanguage() {
        hub()
        show(reader(1, more = 6))
        compose.onNodeWithTag("reader-companion").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("ai-tab-read-ahead")).fetchSemanticsNodes().isNotEmpty() }
        val tags = listOf("ai-tab-summary", "ai-tab-read-ahead", "ai-tab-ask")
        val cut = ArrayList<String>()
        try {
            for (lang in listOf("en", "fr", "de", "es", "it", "nl", "pt-BR", "ro", "ru", "ja", "ko", "zh-Hans")) {
                L10n.use(lang, if (lang == "en") emptyMap() else languageTable(lang))
                // Choosing a tab draws the row again, in the language now in use.
                compose.onNodeWithTag("ai-tab-summary").performClick()
                compose.onNodeWithTag("ai-tab-read-ahead").performClick()
                compose.waitForIdle()
                for ((tag, english) in tags.zip(listOf("Summary", "Read ahead", "Ask"))) {
                    val label = tr(english)
                    val node = compose.onNode(hasAnyAncestor(hasTestTag(tag)) and hasText(label), useUnmergedTree = true).fetchSemanticsNode()
                    val layouts = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
                    node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                    if (layouts.single().isLineEllipsized(0)) cut += "$lang: $label"
                }
                if (lang == "de" || lang == "fr") shoot("91b_ai_tabs_phone_$lang")
            }
        } finally {
            L10n.use("en", emptyMap())
            TestLanguage.apply()
        }
        assertTrue("Cut short: $cut", cut.isEmpty())
    }

    private fun languageTable(lang: String): Map<String, String> {
        val table = HashMap<String, String>()
        java.io.File("src/main/assets/i18n/$lang.json").reader(Charsets.UTF_8).use { input ->
            android.util.JsonReader(input).use { r ->
                r.beginObject()
                while (r.hasNext()) table[r.nextName()] = r.nextString()
                r.endObject()
            }
        }
        return table
    }

    @Test
    @Config(qualifiers = PHONE)
    fun readingAheadCanLookTheBookUpOnline() {
        val searchedFor = java.util.Collections.synchronizedList(ArrayList<String>())
        val saved = dev.kolib.app.ai.ReadAhead.search
        dev.kolib.app.ai.ReadAhead.search = { _, _, q ->
            searchedFor += q
            listOf(dev.kolib.app.ai.WebLookup.Found("The Garden (novel)", "https://example.org/garden", "A novel about a walled garden brought back to life."))
        }
        try {
            hub()
            show(reader(1, more = 6))
            compose.onNodeWithTag("reader-companion").performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("ai-tab-read-ahead")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("ai-tab-read-ahead").performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("readahead-online")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("readahead-online").performClick()
            compose.waitUntil(5_000) { app.ai.settings.value.readAheadOnline }
            compose.onNodeWithTag("readahead-start").performClick()
            compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("readahead-again")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
            assertEquals(listOf("The Garden A. Gardener book"), searchedFor.toList())
            assertTrue(allAsked().contains("The Garden (novel): A novel about a walled garden brought back to life."))
        } finally {
            dev.kolib.app.ai.ReadAhead.search = saved
        }
    }

    /** Edit details for a book of the library, with the AI writing its description. */
    private fun describing(name: String) {
        hub()
        val file = garden(more = 6)
        val book = runBlocking {
            app.library.load()
            when (val r = app.library.import("garden.epub", { file.inputStream() }, dev.kolib.app.library.BookSource.FILE)) {
                is dev.kolib.app.library.ImportOutcome.Added -> r.book
                is dev.kolib.app.library.ImportOutcome.AlreadyThere -> r.existing
                is dev.kolib.app.library.ImportOutcome.Failed -> error(r.reason)
            }
        }
        var saved: String? = null
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                dev.kolib.app.ui.edit.EditDetailsScreen(
                    book, app.libraryCovers, dev.kolib.app.ui.edit.EditSuggestions(), saving = false,
                    onSave = { meta, _ -> saved = meta.description }, onClose = {},
                )
            }
        }
        compose.onNodeWithTag("describe-open").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("describe-write")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("describe-online").assertExists()
        // How it's written: chosen, and kept for next time.
        compose.onNodeWithTag("describe-style-literary").performClick()
        compose.waitUntil(5_000) { app.ai.settings.value.describeStyle == "LITERARY" }
        compose.onNodeWithTag("describe-write").performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("describe-use")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
        compose.waitForIdle()
        val sent = allAsked()
        assertTrue(sent.contains(dev.kolib.app.ai.ReadAhead.Style.LITERARY.asked))
        assertTrue(sent.contains("must not spoil the story"))
        assertFalse(sent.contains("sold the garden"))
        shoot(name)
        // Try again writes it once more, from the notes already made.
        val before = asked.size
        compose.onNodeWithTag("describe-again").performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("describe-use")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
        assertEquals(before + 1, asked.size)
        assertFalse(asked.last().last().content.contains(dev.kolib.app.ai.Prompts.FIRST_PERSON))
        // In the first person: told by the main character, whichever way it's written, and kept for next time.
        compose.onNodeWithTag("describe-first-person").performScrollTo().performClick()
        compose.waitUntil(5_000) { app.ai.settings.value.describeFirstPerson }
        compose.onNodeWithTag("describe-again").performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("describe-use")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
        assertEquals(before + 2, asked.size)
        assertTrue(asked.last().last().content.contains(dev.kolib.app.ai.Prompts.FIRST_PERSON))
        assertTrue(asked.last().last().content.contains(dev.kolib.app.ai.ReadAhead.Style.LITERARY.asked))
        // Who tells it: one of the characters the AI finds in the book, or anyone whose name is typed.
        compose.onNodeWithTag("describe-voice-main").assertIsSelected()
        compose.onNodeWithTag("describe-find-characters").performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("describe-voice-character")).fetchSemanticsNodes().size == 3 && app.ai.busy.value == AiHub.State.IDLE }
        assertTrue(asked.last().first().content.startsWith("You list the characters"))
        compose.onNodeWithText("Tam").performScrollTo().performClick()
        compose.onNodeWithTag("describe-again").performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("describe-use")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
        assertTrue(asked.last().last().content.contains(dev.kolib.app.ai.Prompts.voiceOf("Tam")))
        assertFalse(asked.last().last().content.contains(dev.kolib.app.ai.Prompts.FIRST_PERSON))
        shoot("${name}_voice")
        compose.onNodeWithTag("describe-voice-other").performScrollTo().performClick()
        compose.onNodeWithTag("describe-voice-name").performTextInput("The sundial")
        compose.onNodeWithTag("describe-again").performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("describe-use")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
        assertTrue(asked.last().last().content.contains(dev.kolib.app.ai.Prompts.voiceOf("The sundial")))
        // Use this puts it in the description box, for Save.
        compose.onNodeWithTag("describe-use").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("describe-window")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Ivy has buried the sundial", substring = true).assertExists()
        shoot("${name}_used")
    }

    @Test
    @Config(qualifiers = TABLET)
    fun aDescriptionWrittenByTheAi() = describing("91c_describe")

    @Test
    @Config(qualifiers = PHONE)
    fun aDescriptionWrittenByTheAiOnAPhone() = describing("91c_describe_phone")

    /** Edit details, laid out for the screen, with the AI filling in a book's details: all at once, then one card's. */
    private fun filling(name: String) {
        hub()
        val file = garden()
        val book = runBlocking {
            app.library.load()
            when (val r = app.library.import("garden.epub", { file.inputStream() }, dev.kolib.app.library.BookSource.FILE)) {
                is dev.kolib.app.library.ImportOutcome.Added -> r.book
                is dev.kolib.app.library.ImportOutcome.AlreadyThere -> r.existing
                is dev.kolib.app.library.ImportOutcome.Failed -> error(r.reason)
            }
        }
        var saved: dev.kolib.app.epub.BookMetadata? = null
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                dev.kolib.app.ui.edit.EditDetailsScreen(
                    book, app.libraryCovers, dev.kolib.app.ui.edit.EditSuggestions(tags = listOf("Gardens", "Mystery")), saving = false,
                    onSave = { meta, _ -> saved = meta }, onClose = {},
                )
            }
        }
        compose.onNodeWithTag("fill-all").assertExists()
        shoot("${name}_edit")
        // All at once: every detail chosen to begin with, and nothing asked until Fill in.
        compose.onNodeWithTag("fill-all").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("fill-run")).fetchSemanticsNodes().isNotEmpty() }
        val before = asked.size
        compose.onNodeWithTag("fill-field-isbn").assertIsSelected()
        compose.onNodeWithTag("fill-online").assertExists()
        compose.onNodeWithTag("fill-run").performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("fill-use")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
        compose.waitForIdle()
        assertEquals(before + 1, asked.size)
        val sent = allAsked()
        assertTrue(sent.contains("The Garden") && sent.contains("garden.epub"))
        // What's new is ticked; what's the same as now isn't; an ISBN it wasn't sure of is left as it is.
        compose.onNodeWithTag("fill-keep-series").assertIsOn()
        compose.onNodeWithTag("fill-keep-language").assertIsOff()
        compose.onNodeWithTag("fill-found-isbn").assertDoesNotExist()
        shoot(name)
        // One of them again, on its own.
        compose.onNodeWithTag("fill-again-publisher").performScrollTo().performClick()
        compose.waitUntil(30_000) { asked.size == before + 2 && app.ai.busy.value == AiHub.State.IDLE }
        compose.waitForIdle()
        // Leave the publisher out, and use the rest.
        compose.onNodeWithTag("fill-keep-publisher").performScrollTo().performClick()
        compose.onNodeWithTag("fill-use").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("fill-window")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("The Walled Garden").performScrollTo().assertExists()
        shoot("${name}_used")
        // One card's: it starts at once, and asks only for what's on that card.
        compose.onNodeWithTag("fill-series").performScrollTo().performClick()
        try {
            compose.waitUntil(30_000) { asked.size >= before + 3 && app.ai.busy.value == AiHub.State.IDLE }
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("fill-found-series"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            fun tags(unmerged: Boolean): List<String> {
                val out = mutableListOf<String>()
                fun walk(n: androidx.compose.ui.semantics.SemanticsNode) {
                    n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }?.let { out += it }
                    n.children.forEach { child -> walk(child) }
                }
                compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = unmerged).fetchSemanticsNodes().forEach { root -> walk(root) }
                return out
            }
            throw AssertionError("asked ${asked.size - before}, busy ${app.ai.busy.value}, merged tags ${tags(false)}, unmerged tags ${tags(true)}", e)
        }
        assertEquals(before + 3, asked.size)
        compose.waitForIdle()
        compose.onNodeWithTag("fill-field-series").assertIsSelected()
        compose.onNodeWithTag("fill-field-title").assertIsNotSelected()
        compose.onNodeWithTag("fill-found-series", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("fill-found-title", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("fill-keep-series").assertIsOff()
        shoot("${name}_card")
    }

    @Test
    @Config(qualifiers = TABLET)
    fun detailsFilledInByTheAi() = filling("91d_fill")

    @Test
    @Config(qualifiers = PHONE)
    fun detailsFilledInByTheAiOnAPhone() = filling("91d_fill_phone")

    /** [condition], once the work waiting on the main thread's queue is done (the chat's work goes through it). */
    private fun idled(condition: () -> Boolean): Boolean {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        return condition()
    }

    /** Whether the chat has asked the model [count] times and finished. */
    private fun answered(count: Int): Boolean = idled { asked.size == count && app.ai.busy.value == AiHub.State.IDLE && !app.chat.asking }

    private fun ask(name: String, columns: Int) {
        hub()
        val c = reader(columns)
        show(c)
        compose.onNodeWithTag("reader-companion").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("companion-summarise")).fetchSemanticsNodes().isNotEmpty() }
        // What's on the screen: the page the reader is looking at.
        c.screenForPreview = ReaderController.OnScreen("She found the key under the sundial.\nIt was addressed to her, and it had been written the week he locked the gate.", "")
        compose.onNodeWithText(tr("Ask")).performClick()
        // The window's top: one button for full screen and no menu, on a phone as on a tablet.
        compose.onNodeWithTag("ai-full").assertExists()
        compose.onNodeWithTag("ai-more").assertDoesNotExist()
        // With the chat showing, what comes before a question is read ahead while it's typed.
        compose.waitUntil(10_000) { idled { synchronized(engines) { engines.any { it.ahead.isNotEmpty() } } } }
        compose.onNodeWithTag("companion-question").performTextInput("Who is Rosa?")
        compose.onNodeWithTag("companion-send").performClick()
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("companion-answer")).fetchSemanticsNodes().isNotEmpty() && app.ai.busy.value == AiHub.State.IDLE }
        val sent = asked.single()
        assertTrue(sent.first().content.contains("Never reveal anything that happens later"))
        assertTrue(sent.last().content.endsWith("Question: Who is Rosa?"))
        // It was told the page on the screen, before the question, and what the book has said about her so far; nothing
        // from the chapter not yet read.
        assertTrue(sent.first().content.contains("The page on the reader's screen now:\nShe found the key under the sundial.\nIt was addressed to her"))
        assertTrue(sent.any { it.content.contains("Rosa came back to the garden at the end of winter") })
        assertTrue(sent.none { it.content.contains("potting shed") })
        // What was read ahead is everything the question was asked after: only the question was left to read.
        val ahead = synchronized(engines) { engines.flatMap { it.ahead } }
        assertEquals(sent.dropLast(1), ahead.first())
        shoot(name)
        // Held, a question can be copied, or changed and asked again: the chat carries on from there, and what followed it goes.
        compose.onNodeWithTag("chat-question-0").performTouchInput { longClick() }
        compose.onNodeWithTag("chat-question-0-copy").performClick()
        assertEquals("Who is Rosa?", context.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString())
        compose.onNodeWithTag("chat-question-0").performTouchInput { longClick() }
        compose.onNodeWithTag("chat-question-0-edit").performClick()
        compose.onNodeWithText("Changing your message: what came after it will go.").assertExists()
        compose.onNodeWithTag("companion-question").performTextReplacement("Who is Tam?")
        compose.onNodeWithTag("companion-send").performClick()
        compose.waitUntil(20_000) { answered(2) }
        compose.waitForIdle()
        assertEquals(listOf("Who is Tam?"), app.chat.turns.map { it.question })
        // The first answer isn't in what the model is reminded of: it was taken back.
        assertEquals(2, asked.last().size)
        // With the reading of the book turned off (in the chat's options), it's asked without being shown any of it.
        compose.onNodeWithTag("chat-options").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("chat-reads-book").performClick()
        compose.waitForIdle()
        androidx.test.espresso.Espresso.pressBack()
        compose.waitForIdle()
        compose.onNodeWithTag("companion-question").performTextInput("What kind of book is it?")
        compose.onNodeWithTag("companion-send").performClick()
        compose.waitUntil(20_000) { answered(3) }
        val plain = asked.last()
        assertTrue(plain.first().content.contains("You have not been shown any of it this time"))
        assertEquals("Question: What kind of book is it?", plain.last().content)
        assertTrue(plain.none { it.content.contains("Rosa came back to the garden") })
        // It's all kept as one chat, called by its first question.
        compose.waitForIdle()
        assertEquals(listOf("Who is Tam?"), app.chat.saved.value.map { it.title })
        assertEquals(2, app.chat.saved.value.single().questions)
        // The AI's settings are at the end of the chat's options.
        compose.onNodeWithTag("chat-options").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("chat-settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ai-setup-page").assertExists()
    }

    /** The chat from the library: it's told what's in it, it's the same conversation as in a book, and chats are kept. */
    @Test
    @Config(qualifiers = PHONE)
    fun theChatInTheLibraryAndItsSavedChats() {
        hub()
        val lib = dev.kolib.app.library.Library(context, File(context.filesDir, "lib-${UUID.randomUUID()}"), null)
        runBlocking { lib.load() }
        val f = garden()
        runBlocking { lib.import("garden.epub", { f.inputStream() }, dev.kolib.app.library.BookSource.FILE) }
        val books = lib.books.value
        val place = dev.kolib.app.ui.ai.ChatPlace.Library(books) { dev.kolib.app.ui.ai.LibraryOnScreen("The library, showing 1 book, by title, in this order.", books.map { it.id }) }
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { dev.kolib.app.ui.ai.AiLayer(place) } }
        // Told the whole list with every question: it's off as the chat starts, and turned on here.
        assertFalse(app.chat.libraryList)
        app.chat.libraryList = true
        app.aiPanel.open()
        compose.onNodeWithText("What should I read next?").performClick()
        compose.waitUntil(20_000) { answered(1) }
        compose.waitForIdle()
        val sent = asked.single()
        // Told what's on the screen and what's in the library, before the question.
        assertTrue(sent.first().content.contains("their library, which has 1 book."))
        assertTrue(sent.first().content.contains("On the reader's screen now: The library, showing 1 book"))
        assertTrue(sent.first().content.contains("- The Garden"))
        assertEquals("Question: What should I read next?", sent.last().content)
        compose.onNodeWithText("You have The Garden, by A. Gardener. It's the only one, so start there.").assertExists()
        shoot("98_chat_library_phone")
        // Instructions kept as presets, switched in the chat on the fly: the next question is asked with them.
        app.ai.settingsStore.set(app.ai.settings.value.withPreset("Brief", "Answer in one sentence.").using(null))
        compose.onNodeWithTag("chat-instructions").performClick()
        compose.onNodeWithTag("chat-preset-Brief").performClick()
        compose.waitForIdle()
        assertEquals("Brief", app.ai.settings.value.preset?.name)
        compose.onNodeWithText(tr("It's using your “{0}” instructions.", "Brief"), substring = true).assertExists()
        // Another character, named at the top, with instructions of its own; switched back, Bolt has the ones it had.
        compose.onNodeWithTag("ai-character").assertTextContains("Bolt")
        compose.onNodeWithTag("ai-character").performClick()
        compose.onNodeWithTag("ai-character-cat").performClick()
        compose.waitForIdle()
        assertEquals("cat", app.ai.settings.value.mascot)
        assertEquals("", app.ai.settings.value.chatPrompt)
        compose.onNodeWithTag("ai-character").assertTextContains("Mochi")
        shoot("98_chat_character_phone")
        compose.onNodeWithTag("ai-character").performClick()
        compose.onNodeWithTag("ai-character-robot").performClick()
        compose.waitForIdle()
        assertEquals("Answer in one sentence.", app.ai.settings.value.chatPrompt)
        // A new chat: the first is kept, and can be opened again or deleted.
        compose.onNodeWithTag("chat-new").performClick()
        assertTrue(app.chat.turns.isEmpty())
        compose.onNodeWithTag("companion-question").performTextInput("Have I any horror?")
        compose.onNodeWithTag("companion-send").performClick()
        // Closed while it answers, it goes on answering: the answer is there, and kept, when the chat is opened again.
        app.aiPanel.close()
        compose.waitForIdle()
        compose.onNodeWithTag("ai-window").assertDoesNotExist()
        compose.waitUntil(20_000) { answered(2) }
        assertTrue(app.chat.turns.single().answer.value.isNotBlank())
        assertTrue(asked.last().first().content.contains("Answer in one sentence."))
        assertEquals(2, app.chat.saved.value.size)
        // Out of sight, it was flagged as done; opened, it isn't any more.
        assertTrue(app.aiPanel.unseen)
        app.aiPanel.open()
        assertFalse(app.aiPanel.unseen)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Have I any horror?").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithTag("companion-answer").assertExists()
        compose.onNodeWithTag("chat-saved").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Have I any horror?", "What should I read next?"), app.chat.saved.value.map { it.title })
        shoot("98_chat_saved_phone")
        val first = app.chat.saved.value.last()
        compose.onNodeWithTag("chat-${first.id}").performClick()
        compose.waitForIdle()
        assertEquals(listOf("What should I read next?"), app.chat.turns.map { it.question })
        compose.onNodeWithTag("chat-saved").performClick()
        compose.onNodeWithTag("chat-delete-${first.id}").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Have I any horror?"), app.chat.saved.value.map { it.title })
        // The one that was open is gone: a new chat takes its place.
        assertTrue(app.chat.turns.isEmpty())
    }

    /** Finding a model on Hugging Face: what suits the device, with the size of file to take, and everything when asked. */
    @Test
    @Config(qualifiers = PHONE)
    fun findingAModelOnHuggingFace() {
        val hub = hub()
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val before = dev.kolib.app.ai.ModelSearch.fetcher
        fun file(name: String, bytes: Long) = """{"type":"file","path":"$name","size":135,"lfs":{"oid":"${"ab".repeat(32)}","size":$bytes}}"""
        dev.kolib.app.ai.ModelSearch.fetcher = { url ->
            asked += url
            when {
                url.contains("/tree/") && url.contains("Big-27B") -> "[" + file("Big-27B-Q4_K_M.gguf", 16_500_000_000) + "]"
                url.contains("/tree/") -> "[" + listOf(file("Small-4B-Q4_K_M.gguf", 2_707_513_696), file("Small-4B-Q8_0.gguf", 4_482_402_656), file("mmproj-Small-4B.gguf", 675_568_768)).joinToString(",") + "]"
                else -> """[
                  {"id":"unsloth/Small-4B-GGUF","downloads":1633531,"gated":false,"tags":["gguf","license:apache-2.0","conversational"]},
                  {"id":"HauhauCS/Small-4B-Uncensored-GGUF","downloads":353187,"gated":false,"tags":["gguf","license:apache-2.0"]},
                  {"id":"unsloth/Big-27B-GGUF","downloads":6998076,"gated":false,"tags":["gguf","license:apache-2.0"]}
                ]"""
            }
        }
        try {
            compose.setContent { AppSurface(ThemeChoice.SYSTEM) { dev.kolib.app.ui.ai.ModelSearchWindow(hub, onDismiss = {}) } }
            compose.waitUntil(20_000) { compose.onAllNodesWithText("Q4_K_M · 2.7 GB").fetchSemanticsNodes().size == 2 }
            compose.waitForIdle()
            // For what suits this device it left out the one too big by its name, without looking at its files.
            assertFalse(asked.first().contains("num_parameters"))
            compose.onNodeWithTag("found-unsloth/Big-27B-GGUF").assertDoesNotExist()
            assertTrue(asked.none { it.contains("Big-27B") })
            compose.onAllNodesWithText("Suits this device")[1].assertExists()
            shoot("98_model_search_phone")
            // Everything, when asked: the big one is listed too, and says it's too big; it can still be taken.
            compose.onNodeWithTag("model-search-all").performClick()
            compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("found-unsloth/Big-27B-GGUF")).fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(20_000) { compose.onAllNodesWithText("Wants more memory than this device has").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(asked.any { it.contains("search") .not() && !it.contains("num_parameters") && it.contains("/api/models?") })
            // Taking one downloads it as a model of the user's own.
            compose.onAllNodes(hasTestTag("found-download-Small-4B-Q4_K_M.gguf"))[0].performClick()
            compose.waitUntil(10_000) { hub.found.value.containsKey("own-Small-4B-Q4_K_M") || hub.downloads.value.containsKey("own-Small-4B-Q4_K_M") }
            hub.stopDownload(hub.found.value.values.first())
        } finally {
            dev.kolib.app.ai.ModelSearch.fetcher = before
        }
    }

    /** A newer KoLib: what's new in it, and the choice to update. */
    @Test
    @Config(qualifiers = PHONE)
    fun aNewerVersionIsOffered() {
        val notes = "### What's new\n\n- Look a word up in a small card by the word\n- Summaries and questions about a book\n- **Updates** from inside the app\n"
        val json = """{"tag_name":"v2.1","html_url":"https://github.com/Talilard1/KoLib/releases/tag/v2.1","body":"$notes",
          "assets":[{"name":"KoLib-2.1-arm64-v8a.apk","size":24800676,"browser_download_url":"https://github.com/Talilard1/KoLib/releases/download/v2.1/KoLib-2.1-arm64-v8a.apk"}]}"""
        val handed = ArrayList<File>()
        val updater = dev.kolib.app.update.Updater(
            context, scope, installed = "2.0", abis = listOf("arm64-v8a"), fetch = { json },
            open = { _, _ -> dev.kolib.app.ai.ModelStore.Answer(200, ByteArray(24_800_676).inputStream()) }, verify = { null }, install = { handed += it },
        )
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { dev.kolib.app.ui.update.UpdateWindow(updater) } }
        // Nothing to say: nothing shown.
        compose.onNodeWithTag("update-window").assertDoesNotExist()
        updater.lookNow()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("update-go")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("KoLib 2.1 is available").assertExists()
        compose.onNodeWithText("You have 2.0.").assertExists()
        compose.onNodeWithTag("update-notes").assertTextEquals("•  Look a word up in a small card by the word\n•  Summaries and questions about a book\n•  Updates from inside the app")
        compose.waitForIdle()
        shoot("99_update_phone")
        compose.onNodeWithTag("update-go").performClick()
        compose.waitUntil(20_000) { updater.state.value is dev.kolib.app.update.Updater.State.Installing }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Installing KoLib 2.1…").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(24_800_676L, handed.single().length())
    }

    @Test
    @Config(qualifiers = TABLET)
    fun askingAboutTheBook() = ask("92_ask", 2)

    @Test
    @Config(qualifiers = PHONE)
    fun askingAboutTheBookOnAPhone() = ask("92_ask_phone", 1)

    /**
     * The AI's characters, each in all it does: what the AI's up to, what's done to it, and its fidgets; then their
     * heads, as the button's icon.
     */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun theMascots() {
        val cells = listOf(
            "Idle" to { m: MascotMotion -> m.forced = Act.IDLE },
            "Hello" to { m: MascotMotion -> m.forced = Act.HELLO },
            "Reading" to { m: MascotMotion -> m.forced = Act.READING },
            "Library" to { m: MascotMotion -> m.forced = Act.READING; m.library = true },
            "Thinking" to { m: MascotMotion -> m.forced = Act.THINKING },
            "Writing" to { m: MascotMotion -> m.forced = Act.WRITING },
            "Happy" to { m: MascotMotion -> m.forced = Act.HAPPY },
            "Sad" to { m: MascotMotion -> m.forced = Act.SAD },
            "Asleep" to { m: MascotMotion -> m.forced = Act.SLEEPING },
            "Held" to { m: MascotMotion -> m.forced = Act.HELD },
            "Over the ✕" to { m: MascotMotion -> m.forced = Act.SCARED },
            "Flying" to { m: MascotMotion -> m.forced = Act.FLYING; m.velocity = androidx.compose.ui.geometry.Offset(2600f, -900f) },
            "Dizzy" to { m: MascotMotion -> m.forced = Act.DIZZY },
            "Bumped" to { m: MascotMotion -> m.forced = Act.BUMPED },
            "Wave" to { m: MascotMotion -> m.forced = Act.IDLE; m.forcedFidget = Fidget.WAVE },
            "Yawn" to { m: MascotMotion -> m.forced = Act.IDLE; m.forcedFidget = Fidget.YAWN },
            "Hum" to { m: MascotMotion -> m.forced = Act.IDLE; m.forcedFidget = Fidget.HUM },
            "Wink" to { m: MascotMotion -> m.forced = Act.IDLE; m.forcedFidget = Fidget.WINK },
            "Hop" to { m: MascotMotion -> m.forced = Act.IDLE; m.forcedFidget = Fidget.HOP },
            "Special" to { m: MascotMotion -> m.forced = Act.IDLE; m.forcedFidget = Fidget.SPECIAL; m.forcedFidgetAt = 0.35f },
            "Special 2" to { m: MascotMotion -> m.forced = Act.IDLE; m.forcedFidget = Fidget.SPECIAL; m.forcedFidgetAt = 0.62f },
        )
        // Each put in its act and moved on a while, as it would be on the screen.
        val motions = cells.mapIndexed { i, (_, set) ->
            MascotMotion(seed = i).also { m ->
                m.noBlinks = true
                set(m)
                repeat(66) { k ->
                    if (cells[i].first == "Bumped" && k == 60) m.bump(3_000f)
                    m.step(1 / 60f)
                }
            }
        }
        val heads = listOf(Act.IDLE, Act.READING, Act.THINKING, Act.WRITING, Act.HAPPY, Act.SAD).map { act ->
            MascotMotion(calm = true).also { m ->
                m.noBlinks = true
                m.forced = act
                repeat(90) { m.step(1 / 60f) }
            }
        }
        var shown by androidx.compose.runtime.mutableStateOf(Mascot.ROBOT)
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                androidx.compose.foundation.layout.Row(Modifier.fillMaxSize().background(Color(0xFFF4EFE6)).padding(12.dp)) {
                    androidx.compose.foundation.layout.Column {
                        for (row in cells.indices.chunked(7)) {
                            androidx.compose.foundation.layout.Row {
                                for (i in row) {
                                    androidx.compose.foundation.layout.Column(Modifier.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                        MascotView(shown, motions[i], Modifier.size(140.dp).background(Color.White.copy(alpha = 0.55f)))
                                        Text(cells[i].first, style = androidx.compose.material3.MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                    androidx.compose.foundation.layout.Column(Modifier.padding(start = 8.dp)) {
                        for (size in listOf(24, 28, 56)) {
                            androidx.compose.foundation.layout.Row(Modifier.padding(vertical = 6.dp)) {
                                heads.forEach { MascotHead(shown, it, Modifier.padding(2.dp).size(size.dp)) }
                            }
                        }
                    }
                }
            }
        }
        for (mascot in Mascot.entries) {
            shown = mascot
            compose.waitForIdle()
            shoot("93_mascot_${mascot.id}")
        }
    }

    /** The window's newer parts: book notes, words picked out to ask about, why KoLib closed last time, and the bubble. */
    @Test
    @Config(qualifiers = PHONE)
    fun bookNotesPickedOutWordsAndTheBubble() {
        val hub = hub()
        val c = reader(1)
        val notes = dev.kolib.app.ai.BookNotes(File(context.filesDir, "notes-${UUID.randomUUID()}.json"))
        val book = dev.kolib.app.ai.BookAi.Book(c.bookTitle, c.bookAuthor, "en", null)
        val writer = dev.kolib.app.ai.NotesWriter(
            notes, hub, book, finished = { dev.kolib.app.ui.ai.finishedChapters(c) }, paragraphs = { c.paragraphsOf(it) }, blocked = { null },
        )
        val place = dev.kolib.app.ui.ai.ChatPlace.Book(c, "en", notes = notes, writer = writer)
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { Box(Modifier.fillMaxSize()) { Page(); dev.kolib.app.ui.ai.AiLayer(place) } } }
        app.aiPanel.open(tab = 1)
        compose.waitForIdle()
        // Book notes, turned on in the chat's options: kept to the charger if wanted, and how far they've got.
        compose.onNodeWithTag("chat-options").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("chat-notes").performClick()
        compose.waitForIdle()
        assertTrue(notes.on.value)
        compose.onNodeWithTag("chat-notes-charging").assertExists()
        compose.onNodeWithTag("chat-notes-status").assertExists()
        androidx.test.espresso.Espresso.pressBack()
        compose.waitForIdle()
        // Words picked out on the page to ask about; and KoLib closed last time while the model was open.
        app.chat.attached = "the hours pass, the garden stays"
        app.aiClosed.value = dev.kolib.app.ai.AiClosed.MEMORY
        compose.waitForIdle()
        compose.onNodeWithTag("chat-attached").assertExists()
        compose.onNodeWithTag("ai-closed-note").assertExists()
        shoot("92_ask_notes_phone")
        compose.onNodeWithTag("ai-closed-note").onChildren().filterToOne(hasClickAction()).performClick()
        compose.waitForIdle()
        assertNull(app.aiClosed.value)
        // Minimised: a bubble at the side, which says how to open and close it the first time. (The clock is held
        // still for the pictures: the bubble's words show for a few seconds.)
        compose.mainClock.autoAdvance = false
        app.aiPanel.minimise()
        // The window warps into the bubble, which then pops up.
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_200)
        compose.onNodeWithTag("ai-window").assertDoesNotExist()
        compose.onNodeWithTag("ai-bubble").assertExists()
        compose.onNodeWithText(tr("Tap to open. Drag to the ✕ to close.")).assertExists()
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/92_bubble_hint_phone.png")
        // Once an answer is ready, it says so for a moment, and keeps a dot until it's opened.
        compose.mainClock.advanceTimeBy(7_000)
        app.aiPanel.finished("An answer.")
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText(tr("Answer ready")).assertExists()
        compose.onNodeWithTag("ai-bubble-done").assertExists()
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/92_bubble_phone.png")
        // A tap opens the window again, and the dot goes; the window's own button minimises it.
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("ai-bubble").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ai-window").assertExists()
        assertFalse(app.aiPanel.unseen)
        compose.onNodeWithTag("ai-minimise").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ai-window").assertDoesNotExist()
        compose.onNodeWithTag("ai-bubble").assertExists()
    }

    @Test
    @Config(qualifiers = PHONE)
    fun thePhonesBarKeepsItsLeastUsedButtonsInAMenu() {
        hub()
        show(reader(1))
        compose.onNodeWithTag("reader-more").performClick()
        compose.onNodeWithText(tr("Reading stats")).assertExists()
        compose.onNodeWithText(tr("Edit this chapter's text")).assertExists()
        shoot("93_reader_more_phone")
    }

    /**
     * (No waiting for the screen to settle here: a text field in a dialog takes the focus in these tests, and its
     * blinking cursor never settles.)
     */
    private fun setup(name: String) {
        val hub = hub()
        compose.mainClock.autoAdvance = false
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { AiSetupDialog(onDismiss = {}, hub = hub) } }
        compose.mainClock.advanceTimeBy(1_000)
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/$name.png")
        // Laid out as Settings is: a card for each part, under its heading.
        compose.onNodeWithText(tr("AI and dictionary")).assertExists()
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.isHeading()).fetchSemanticsNodes().size >= 3)
        // Further down: how the storage is taken up, a piece of the bar for each model. (Scrolling there is animated:
        // the clock goes on by itself again for it.)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("ai-storage-bar").performScrollTo()
        compose.waitForIdle()
        compose.onNodeWithText("Everything else on this device").assertExists()
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/${name}_storage.png")
        // Picked for the device: 8 GB and a fast processor. Gemma 4 E2B first, then the better one it runs well, then a quicker one.
        assertEquals("gemma-4-e2b", hub.suggested.id)
        assertEquals(listOf("gemma-4-e2b", "gemma-4-e4b", "qwen3.5-2b"), hub.picks.map { it.id })
        compose.onNodeWithTag("ai-picked-for").assertTextEquals(tr("Picked for this device: {0} of memory and a fast processor.", tr("{0} GB", 8)))
        assertTrue(hub.ready())
        // The chat's instructions, changed and kept as a preset: then there's a choice of them to switch between.
        compose.onNodeWithTag("ai-chat-prompt").performScrollTo()
        compose.onNodeWithTag("ai-chat-prompt").performTextReplacement("Answer in one sentence.")
        compose.onNodeWithTag("ai-preset-save").performClick()
        compose.onNodeWithTag("ai-preset-name").performTextReplacement("Brief")
        compose.onNodeWithTag("ai-preset-name-save").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Brief"), hub.settings.value.presets.map { it.name })
        assertEquals("Brief", hub.settings.value.preset?.name)
        compose.onNodeWithTag("ai-preset-usual").performClick()
        compose.waitForIdle()
        assertEquals("", hub.settings.value.chatPrompt)
        compose.onNodeWithTag("ai-preset-Brief").performClick()
        compose.waitForIdle()
        assertEquals("Answer in one sentence.", hub.settings.value.chatPrompt)
        // The characters to choose from: picked, it's the AI's.
        compose.onNodeWithTag("ai-mascot-owl").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals("owl", hub.settings.value.mascot)
        // Renamed: called that wherever it's named, and in its own instructions.
        compose.onNodeWithTag("ai-rename").performScrollTo().performClick()
        compose.onNodeWithTag("ai-name").performTextReplacement("Professor")
        compose.onNodeWithTag("ai-name-save").performClick()
        compose.waitForIdle()
        assertEquals("Professor", hub.settings.value.nameOf("owl", "Sage"))
        assertTrue(hub.settings.value.copy(chatPrompt = "").instructionsNow().startsWith("You are Professor,"))
        // Making one's own: the sheet to draw on.
        compose.onNodeWithTag("ai-mascot-make").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNodeWithTag("ai-maker").assertExists()
        compose.onNodeWithTag("ai-sheet-save").assertExists()
        compose.onNodeWithTag("ai-sheet-copy").assertDoesNotExist()
        compose.onNodeWithTag("ai-maker-make").assertIsNotEnabled()
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/${name}_maker.png")
    }

    @Test
    @Config(qualifiers = TABLET)
    fun theAiSettings() = setup("94_ai_setup")

    /**
     * The speed's tested only when asked: after a word on what it takes and what the graphics chip can cost, in a window
     * that shows how far it's got, with nothing to close it by till it's done. Then what it found. On the graphics chip,
     * what that can cost is said under the choices.
     */
    @Test
    @Config(qualifiers = TABLET)
    fun theSpeedIsTestedInAWindowWhenAsked() {
        val going = java.util.concurrent.Semaphore(0)
        val store = dev.kolib.app.ai.SpeedStore(context)
        val hub = AiHub(
            context, scope, canRunHere = { true }, deviceMemory = { 7_400_000_000L }, deviceSpeed = { dev.kolib.app.ai.Device.Speed.FAST },
            findAccelerators = { listOf(dev.kolib.app.ai.Chip(0, "GPUOpenCL", "QUALCOMM Adreno(TM) 830")) },
            openLocal = { _, tokens -> FakeEngine(tokens) { "An answer." } },
            testLocal = { file, tokens, _, step ->
                step(dev.kolib.app.ai.TestStep.CPU_OPEN)
                step(dev.kolib.app.ai.TestStep.CPU_RUN)
                going.acquire()
                store.put(file, dev.kolib.app.ai.Speeds(47f, 7.8f, 811f, 22f, dev.kolib.app.ai.GpuResult.OK))
                FakeEngine(tokens) { "An answer." }
            },
        )
        val model = AiModels.byId("gemma-4-e2b")!!
        hub.models.dir.mkdirs()
        RandomAccessFile(hub.models.file(model), "rw").use { it.setLength(model.bytes) }
        hub.settingsStore.set(hub.settings.value.copy(source = "model:${model.id}"))
        app.ai = hub
        compose.mainClock.autoAdvance = true
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { AiSetupDialog(onDismiss = {}, hub = hub) } }
        compose.waitForIdle()
        compose.onNodeWithTag("ai-retest").performScrollTo()
        // Never tested: Automatic's on the processor, and nothing's said of the graphics chip's catches.
        compose.onNodeWithText(tr("The processor, until you test the speed: then whichever is quicker.")).assertExists()
        compose.onNodeWithTag("ai-retest").assertTextEquals(tr("Test the speed"))
        compose.onNodeWithTag("ai-gpu-catches").assertDoesNotExist()
        compose.onNodeWithTag("ai-retest").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Test the speed?")).assertExists()
        compose.onNodeWithTag("ai-test-start").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(tr("Timing the processor…"))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(tr("Testing the speed")).assertExists()
        compose.onNodeWithTag("ai-test-progress").assertExists()
        compose.onNodeWithTag("ai-test-done").assertDoesNotExist()
        shoot("94b_ai_speed_test")
        going.release()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("ai-test-done")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(tr("Speed tested")).assertExists()
        val inWindow = androidx.compose.ui.test.hasAnyAncestor(hasTestTag("ai-speed-test"))
        compose.onNode(hasText(tr("The graphics chip: the quicker for this model.")) and inWindow).assertExists()
        compose.onNode(hasText(tr("Graphics chip: reads {0} tokens a second, writes {1}.", "811", "22")) and inWindow).assertExists()
        shoot("94c_ai_speed_tested")
        compose.onNodeWithTag("ai-test-done").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ai-speed-test").assertDoesNotExist()
        assertEquals(null, hub.speedTest.value)
        // On Automatic, it runs on the graphics chip now: what that can cost is said.
        compose.onNodeWithTag("ai-gpu-catches").performScrollTo().assertExists()
        compose.onNodeWithTag("ai-retest").assertTextEquals(tr("Test the speed again"))
    }

    /**
     * On a Snapdragon with an AI chip, it's a choice of its own, and the speed test times it too: here it's the
     * quickest, so Automatic uses it, and what that can cost is said.
     */
    @Test
    @Config(qualifiers = TABLET)
    fun theAiChipIsTestedToo() {
        val store = dev.kolib.app.ai.SpeedStore(context)
        val steps = java.util.Collections.synchronizedList(ArrayList<dev.kolib.app.ai.TestStep>())
        val hub = AiHub(
            context, scope, canRunHere = { true }, deviceMemory = { 12_000_000_000L }, deviceSpeed = { dev.kolib.app.ai.Device.Speed.FAST },
            findAccelerators = { listOf(dev.kolib.app.ai.Chip(0, "GPUOpenCL", "QUALCOMM Adreno(TM) 830"), dev.kolib.app.ai.Chip(1, "HTP0", "Hexagon")) },
            openLocal = { _, tokens -> FakeEngine(tokens) { "An answer." } },
            testLocal = { file, tokens, _, step ->
                dev.kolib.app.ai.TestStep.entries.forEach { step(it); steps += it }
                store.put(file, dev.kolib.app.ai.Speeds(47f, 7.8f, 811f, 22f, dev.kolib.app.ai.GpuResult.OK, 900f, 31f, dev.kolib.app.ai.GpuResult.OK))
                FakeEngine(tokens) { "An answer." }
            },
        )
        val model = AiModels.byId("gemma-4-e2b")!!
        hub.models.dir.mkdirs()
        RandomAccessFile(hub.models.file(model), "rw").use { it.setLength(model.bytes) }
        hub.settingsStore.set(hub.settings.value.copy(source = "model:${model.id}"))
        app.ai = hub
        compose.mainClock.autoAdvance = true
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { AiSetupDialog(onDismiss = {}, hub = hub) } }
        compose.waitForIdle()
        compose.onNodeWithTag("ai-runs-npu").performScrollTo().assertExists()
        compose.onNodeWithTag("ai-npu-catches").assertDoesNotExist()
        compose.onNodeWithTag("ai-retest").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(
            tr("KoLib runs the model on the processor, then on the graphics chip and then on the AI chip, to see which is quickest. It takes a minute or so, so please wait while it runs."),
        ).assertExists()
        compose.onNodeWithTag("ai-test-start").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("ai-test-done")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(dev.kolib.app.ai.TestStep.entries, steps.toList())
        val inWindow = androidx.compose.ui.test.hasAnyAncestor(hasTestTag("ai-speed-test"))
        compose.onNode(hasText(tr("The AI chip: the quickest for this model.")) and inWindow).assertExists()
        compose.onNode(hasText(tr("AI chip: reads {0} tokens a second, writes {1}.", "900", "31")) and inWindow).assertExists()
        shoot("94d_ai_chip_tested")
        compose.onNodeWithTag("ai-test-done").performClick()
        compose.waitForIdle()
        // On Automatic, it runs on the AI chip now: what that can cost is said, and not the graphics chip's.
        compose.onNodeWithText(tr("The AI chip: the quickest for this model.")).assertExists()
        compose.onNodeWithTag("ai-npu-catches").performScrollTo().assertExists()
        compose.onNodeWithTag("ai-gpu-catches").assertDoesNotExist()
        shoot("94e_ai_chip_runs_on")
    }




    // No picture of this on a phone: there, Robolectric measures a dialog at two widths in turn (it gives every
    // window the whole screen), and with text boxes in it that never settles. A real phone measures it once.

    private val oneParagraph = dev.kolib.app.ui.textedit.TextEditState.Around(
        "Rosa cmae back to teh garden at the end of winter.", "<p>Rosa cmae back to <i>teh</i> garden at the end of winter.</p>", "",
    )

    private fun assistant(name: String?, auto: Boolean, given: dev.kolib.app.ui.textedit.TextEditState.Around = oneParagraph, asks: Boolean = !auto) {
        hub()
        dev.kolib.app.ui.textedit.EditorAssistantChoice.setAuto(context, auto)
        val lib = dev.kolib.app.library.Library(context, File(context.filesDir, "lib-${UUID.randomUUID()}"), null)
        runBlocking { lib.load() }
        val f = garden()
        runBlocking { lib.import("garden.epub", { f.inputStream() }, dev.kolib.app.library.BookSource.FILE) }
        val book = lib.books.value.first()
        val state = dev.kolib.app.ui.textedit.TextEditState(book.id, book.title, lib, CoroutineScope(Dispatchers.Unconfined), context.assets, "OEBPS/text/ch1.xhtml")
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { dev.kolib.app.ui.textedit.EditorAssistant(state, onDismiss = {}, given = given) } }
        compose.onNodeWithTag("assistant-spelling").performClick()
        if (!asks) {
            // Let off asking: the change goes straight in, and says so.
            compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("assistant-done")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("assistant-apply").assertDoesNotExist()
        } else {
            // A change to the writer's own words is shown first, and waits to be accepted.
            compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("assistant-apply")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("assistant-done").assertDoesNotExist()
        }
        // The model was given the words with their italics marked, and told only to fix them.
        val sent = asked.single().last().content
        assertTrue(sent.startsWith("Instruction: Correct spelling mistakes"))
        assertTrue(sent.contains("Rosa cmae back to *teh* garden at the end of winter."))
        name?.let { shoot(it) }
    }

    /** Over several paragraphs it's given whole paragraphs to change, and says what it leaves alone. */
    @Test
    @Config(qualifiers = TABLET)
    fun theEditorsAssistantChangesWholeParagraphs() {
        val runs = listOf(listOf("Rosa cmae back to *teh* garden at the end of winter.", "Teh gate was rusted shut."))
        assistant("96_assistant_paragraphs", auto = false, given = dev.kolib.app.ui.textedit.TextEditState.Around(runs[0].joinToString("\n\n"), "", "", runs, skipped = 2))
        compose.onNodeWithText("Headings, and paragraphs with links, pictures or special styling, are left as they are.").assertExists()
        compose.onNodeWithTag("assistant-preview").assertTextEquals("Rosa came back to the garden at the end of winter.\n\nThe gate was rusted shut.")
        compose.onNodeWithTag("assistant-note").assertDoesNotExist()
        assertEquals("Instruction: Correct spelling mistakes, typos and punctuation. Change nothing else.\n\nText:\n" + runs[0].joinToString("\n\n"), asked.single().last().content)
    }

    /** Even let off asking, it asks before a change that would lose a link, a picture or styling. */
    @Test
    @Config(qualifiers = PHONE)
    fun theEditorsAssistantStillAsksWhenSomethingWouldBeLost() {
        assistant(null, auto = true, asks = true, given = dev.kolib.app.ui.textedit.TextEditState.Around(oneParagraph.text, oneParagraph.html, "", more = true))
        compose.onNodeWithTag("assistant-note").assertTextEquals("Links, pictures and special styling in it will be lost.")
    }

    /** And before one that comes back much shorter than what went in. */
    @Test
    @Config(qualifiers = PHONE)
    fun theEditorsAssistantStillAsksWhenMuchOfTheTextWouldGo() {
        val long = oneParagraph.text + " " + "It had been a long winter, and the lane was deep in last year's leaves. ".repeat(3).trim()
        assistant(null, auto = true, asks = true, given = dev.kolib.app.ui.textedit.TextEditState.Around(long, "<p>" + long.replace("teh", "<i>teh</i>") + "</p>", ""))
        compose.onNodeWithTag("assistant-note").assertTextEquals("This is much shorter than what you selected.")
    }

    @Test
    @Config(qualifiers = TABLET)
    fun theEditorsAssistantAsksBeforeChangingText() = assistant("96_assistant", auto = false)

    @Test
    @Config(qualifiers = PHONE)
    fun theEditorsAssistantLetOffAsking() = assistant("96_assistant_auto_phone", auto = true)

    @Test
    @Config(qualifiers = TABLET)
    fun choosingBetweenTwoKobos() {
        val drive = File(context.cacheDir, "two-" + UUID.randomUUID()).also { FakeKobo.create(it) }
        val repo = KoboRepository(context)
        val session = runBlocking { repo.connect(FakeDocumentsProvider.install(drive)) {} }
        val view = KoboView.of(session).let { v -> KoboView(v.info, v.snapshot, v.covers, v.readAtMillis, v.databaseBytes, v.databaseHadWal, null) }
        val mine = LastSeenStore.keyOf(view.info)
        val known = listOf(
            KnownKobo(mine, view.info.displayName, "4821", 1_763_000_000_000L, view.snapshot.books.size, view.snapshot.collections.size),
            KnownKobo("N418C2222222", "Kobo Libra Colour", "2222", 1_761_000_000_000L, 212, 9),
        )
        val shown = ArrayList<String>()
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                DeviceScreen(
                    view = view, unplugged = false, state = UiState(lastSeen = view, knownKobos = known), browse = BrowseState(),
                    onReconnect = {}, onWriteCheck = {}, onBackupNow = {}, onForget = {}, onOpenBackups = {}, onOpenLog = {},
                    extras = KoboExtras(emptyList(), emptyMap()), onShowKobo = { shown += it },
                )
            }
        }
        compose.onNodeWithTag("kobo-switch").performClick()
        compose.onNodeWithText("Kobo Libra Colour").assertExists()
        shoot("95_two_kobos")
        compose.onNodeWithTag("kobo-N418C2222222").performClick()
        assertEquals(listOf("N418C2222222"), shown)
    }
}
