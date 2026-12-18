package dev.kolib.app.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

/** Read ahead and the AI's descriptions: what of a book the model reads (never its end), and what it's asked. */
@RunWith(RobolectricTestRunner::class)
class ReadAheadTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = Files.createTempDirectory("ahead").toFile()
    private val asked = java.util.Collections.synchronizedList(ArrayList<List<AiMessage>>())
    private val savedSearch = ReadAhead.search

    private fun words(text: String) = text.split(Regex("\\s+")).count { it.isNotEmpty() }

    /** A paragraph that says which it is: "P12 ..." and nineteen more words. */
    private fun paragraph(i: Int) = "P$i " + (1..19).joinToString(" ") { "word$it" } + "."

    /** A book of [count] numbered paragraphs in two chapters, with contents before them and acknowledgements after. */
    private fun book(count: Int): List<ReadAhead.Chapter> = listOf(
        ReadAhead.Chapter("Contents", listOf("Chapter One", "Chapter Two")),
        ReadAhead.Chapter("Chapter One", (0 until count / 2).map(::paragraph)),
        ReadAhead.Chapter("", emptyList()),
        ReadAhead.Chapter("Chapter Two", (count / 2 until count).map(::paragraph)),
        ReadAhead.Chapter("Acknowledgements", listOf("Thanks to everyone who read it first.")),
    )

    /** The paragraphs' numbers in [text]. */
    private fun numbers(text: String) = Regex("\\bP(\\d+) ").findAll(text).map { it.groupValues[1].toInt() }.toList()

    private fun hub() = AiHub(
        context, scope, canRunHere = { true }, deviceMemory = { 7_400_000_000L }, deviceSpeed = { Device.Speed.FAST },
        openLocal = { _, tokens ->
            FakeEngine(tokens) { m ->
                asked += m
                when {
                    m.first().content.startsWith("You take brief notes") -> "- Mara keeps the lighthouse on the island.\n- It's quiet and sad."
                    m.first().content.startsWith("You tell a reader") -> "Mara keeps the lighthouse, and the island keeps her."
                    m.first().content.startsWith("You write descriptions") -> "Description: Mara keeps the last lighthouse on the coast."
                    else -> "A note."
                }
            }
        },
    ).also { hub ->
        hub.models.addOwn("Tiny.gguf", ("GGUF" + "x".repeat(100)).byteInputStream())
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
    }

    @Before
    fun clean() {
        context.getSharedPreferences("ai", Context.MODE_PRIVATE).edit().clear().commit()
        File(context.filesDir, "models").deleteRecursively()
    }

    @After
    fun done() {
        ReadAhead.search = savedSearch
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun itNeverReadsPastWhereItMay() {
        val chapters = book(200)
        for (spoilers in ReadAhead.Spoilers.entries) {
            val limit = ReadAhead.limit(spoilers)
            val pieces = ReadAhead.pieces(chapters, limit, 100, ::words)
            assertTrue(pieces.size in 3..ReadAhead.MOST)
            val read = pieces.flatMap { numbers(it.text) }
            // The start, from its first paragraph, and then on through the story...
            assertEquals(0, read.first())
            assertTrue(pieces.take(ReadAhead.OPENING).all { it.opening })
            assertFalse(pieces.last().opening)
            assertTrue(pieces.zipWithNext().all { (a, b) -> a.at < b.at })
            // ...but never past the limit: the end of the story is never read.
            assertTrue("read up to ${read.max()}", read.max() < 200 * limit)
            assertTrue("read up to ${read.max()}", read.max() > 200 * limit - 30)
            // What's round the story isn't read.
            assertTrue(pieces.none { it.text.contains("Chapter One") || it.text.contains("Thanks to everyone") })
            // Each piece fits.
            assertTrue(pieces.all { words(it.text) <= 100 })
        }
        // Minor spoilers read further than none.
        assertTrue(ReadAhead.MINOR_LIMIT > ReadAhead.NONE_LIMIT && ReadAhead.MINOR_LIMIT < 0.8f)
    }

    @Test
    fun aShortStoryIsReadUpToTheLimitInOnePiece() {
        val pieces = ReadAhead.pieces(book(20), ReadAhead.NONE_LIMIT, 1000, ::words)
        assertEquals(1, pieces.size)
        assertTrue(pieces.single().opening)
        assertEquals((0 until 12).toList(), numbers(pieces.single().text))
    }

    @Test
    fun theStoryLeavesOutWhatsRoundIt() {
        val story = ReadAhead.story(book(10))
        assertEquals(listOf("Chapter One", "Chapter Two"), story.map { it.name })
        // A book that's all "front matter" by its names still has its text read.
        val odd = listOf(ReadAhead.Chapter("Preface", listOf("Only this.")))
        assertEquals(odd.map { it.name }, ReadAhead.story(odd).map { it.name })
        assertEquals(ReadAhead.length(book(10)), (0 until 10).sumOf { paragraph(it).length + 1 })
    }

    @Test
    fun aDescriptionIsTidiedOfWhatsRoundIt() {
        assertEquals("Mara keeps the lighthouse.", ReadAhead.tidy("**The Lamp**\n\nDescription: Mara keeps the lighthouse.", "The Lamp"))
        assertEquals("Mara keeps the lighthouse.\n\nThe sea is cold.", ReadAhead.tidy("Here's a description of the book:\n\nMara keeps the lighthouse.\n\nThe sea is cold.", "The Lamp"))
        assertEquals("Mara keeps the lighthouse.", ReadAhead.tidy("<think>hmm</think>Mara keeps the lighthouse.", "The Lamp"))
        // A first line that only starts with the title is the description's own.
        assertEquals("The Lamp burns all night.", ReadAhead.tidy("The Lamp burns all night.", "The Lamp"))
    }

    @Test
    fun theModelIsToldWhatItMayGiveAway() {
        val none = ReadAhead.let { Prompts.aheadFurther("Text.", "The Lamp", "A. Writer", 50, ReadAhead.Spoilers.NONE) }.last().content
        assertTrue(none.contains("name no one") && none.contains("hasn't read it"))
        val minor = Prompts.aheadFurther("Text.", "The Lamp", null, 70, ReadAhead.Spoilers.MINOR).last().content
        assertTrue(minor.contains("Leave out any surprise or twist") && minor.contains("how anything ends"))
        val gist = Prompts.aheadGist("- notes", "The Lamp", null, null, "Found it.", ReadAhead.Spoilers.MINOR, "French")
        assertTrue(gist.first().content.contains("Answer in French"))
        assertTrue(gist.last().content.contains("never a twist") && gist.last().content.contains("may give away more than it should"))
        assertTrue(Prompts.aheadGist("- notes", "The Lamp", null, null, null, ReadAhead.Spoilers.NONE, "English").last().content.contains("No spoilers at all"))
        for (style in ReadAhead.Style.entries) {
            val d = Prompts.describe("- notes", "The Lamp", null, "It's about a lamp.", null, style, "German").last().content
            assertTrue(d.contains(style.asked) && d.contains("must not spoil") && d.contains("It's about a lamp.") && d.endsWith("Write in German."))
        }
        assertEquals(ReadAhead.Style.BACK_COVER, ReadAhead.Style.of(""))
        assertEquals(ReadAhead.Style.SHORT, ReadAhead.Style.of("SHORT"))
    }

    @Test
    fun aDescriptionCanBeToldByTheMainCharacterInAnyStyle() {
        for (style in ReadAhead.Style.entries) {
            val plain = Prompts.describe("- notes", "The Lamp", null, null, null, style, "German").last().content
            assertFalse(plain.contains("first person"))
            val told = Prompts.describe("- notes", "The Lamp", null, null, null, style, "German", firstPerson = true).last().content
            assertTrue(told.contains(style.asked) && told.contains("must not spoil") && told.contains(Prompts.FIRST_PERSON) && told.endsWith("Write in German."))
        }
        // It's kept with the other settings, off to start with.
        val store = AiSettingsStore(context)
        assertFalse(store.settings.value.describeFirstPerson)
        store.set(store.settings.value.copy(describeFirstPerson = true))
        assertTrue(AiSettingsStore(context).settings.value.describeFirstPerson)
    }

    @Test
    fun theCharactersAreFoundAndAnyOfThemCanTellIt() {
        assertEquals(
            listOf("Rosa", "Tam", "Rosa's father", "Old Mrs. Hale"),
            ReadAhead.characterNames("Here are the main characters:\n1. Rosa\n2. Tam - a boy from the mill\n- **Rosa's father**\n* Old Mrs. Hale (the neighbour)\nrosa\n"),
        )
        assertEquals(listOf("Ivy"), ReadAhead.characterNames("Ivy: the narrator's sister"))
        assertTrue(ReadAhead.characterNames("none").isEmpty())
        // A line leading into the list, with no colon, isn't a name.
        assertEquals(listOf("Rosa", "Tam"), ReadAhead.characterNames("Here are the main characters\nRosa\nThe characters in the book.\nTam"))
        assertEquals(listOf("Rosa"), ReadAhead.characterNames("Sure, here are the characters\nCharacters\nRosa"))
        assertTrue(ReadAhead.characterNames(ReadAhead.NO_CHARACTERS).isEmpty())
        assertEquals(8, ReadAhead.characterNames((1..12).joinToString("\n") { "Person $it" }).size)
        // Told by one of them, in their own way of speaking, in any style.
        for (style in ReadAhead.Style.entries) {
            val told = Prompts.describe("- notes", "The Lamp", null, null, null, style, "German", firstPerson = true, voice = "Tam").last().content
            assertTrue(told.contains(style.asked) && told.contains(Prompts.voiceOf("Tam")) && told.endsWith("Write in German."))
            assertFalse(told.contains(Prompts.FIRST_PERSON))
        }
        // Without a name, it's the main character; off, nobody tells it.
        assertTrue(Prompts.describe("- n", "The Lamp", null, null, null, ReadAhead.Style.SHORT, "English", firstPerson = true, voice = " ").last().content.contains(Prompts.FIRST_PERSON))
        assertFalse(Prompts.describe("- n", "The Lamp", null, null, null, ReadAhead.Style.SHORT, "English", voice = "Tam").last().content.contains("Tam"))
        // Each teller's description is kept apart.
        val kinds = listOf(
            dev.kolib.app.ui.edit.describeKind(ReadAhead.Style.SHORT, false, "Tam"),
            dev.kolib.app.ui.edit.describeKind(ReadAhead.Style.SHORT, true, null),
            dev.kolib.app.ui.edit.describeKind(ReadAhead.Style.SHORT, true, "Tam"),
            dev.kolib.app.ui.edit.describeKind(ReadAhead.Style.SHORT, true, "Rosa"),
        )
        assertEquals(kinds.size, kinds.distinct().size)
        assertEquals("description:SHORT:first-person", kinds[1])
    }

    @Test
    fun aFirstPersonDescriptionIsWrittenApartFromTheUsualOne() = runBlocking {
        val hub = hub()
        val store = SummaryStore(File(dir, "s.json"))
        val book = BookAi.Book("The Lamp", "A. Writer", "en")
        suspend fun write(me: Boolean) = ReadAhead.write(
            hub, store, { book(100) }, book, ReadAhead.Spoilers.NONE, false, "description:SHORT" + (if (me) ":first-person" else ""), false, {},
        ) { e, n, f, s -> ReadAhead.describe(e, n, book, ReadAhead.Style.SHORT, "English", f, s, {}, firstPerson = me) }
        write(false)
        assertFalse(asked.last().last().content.contains(Prompts.FIRST_PERSON))
        val before = asked.size
        write(true)
        assertTrue(asked.size > before)
        assertTrue(asked.last().last().content.contains(Prompts.FIRST_PERSON))
        // Each is kept: asked again, neither is written afresh.
        val after = asked.size
        write(false)
        write(true)
        assertEquals(after, asked.size)
    }

    private fun gist(hub: AiHub, store: SummaryStore, chapters: List<ReadAhead.Chapter>, spoilers: ReadAhead.Spoilers, fresh: Boolean = false, online: Boolean = false) =
        runBlocking {
            val book = BookAi.Book("The Lamp", "A. Writer", "en")
            ReadAhead.write(hub, store, { chapters }, book, spoilers, online, "read ahead", fresh, {}) { engine, notes, found, stage ->
                ReadAhead.gist(engine, notes, book, spoilers, "English", found, stage, {})
            }
        }

    @Test
    fun theNotesAreKeptSoWritingItAgainOnlyWrites() {
        val hub = hub()
        val store = SummaryStore(File(dir, "summaries.json"))
        val chapters = book(400)
        val first = gist(hub, store, chapters, ReadAhead.Spoilers.NONE)
        assertEquals(ReadAhead.Outcome.Written("Mara keeps the lighthouse, and the island keeps her."), first)
        val notes = asked.count { it.first().content.startsWith("You take brief notes") }
        assertTrue(notes >= 2)
        assertEquals(notes + 1, asked.size)
        // What the model read stopped well before the end.
        assertTrue(asked.flatMap { m -> m.flatMap { numbers(it.content) } }.max() < 400 * ReadAhead.NONE_LIMIT)
        assertTrue(asked.last().last().content.contains("From the start:\n- Mara keeps the lighthouse"))
        // Asked again, it's the one written before.
        assertEquals(first, gist(hub, store, chapters, ReadAhead.Spoilers.NONE))
        assertEquals(notes + 1, asked.size)
        // Written again: only the writing.
        assertEquals(first, gist(hub, store, chapters, ReadAhead.Spoilers.NONE, fresh = true))
        assertEquals(notes + 2, asked.size)
        // With minor spoilers it reads further, so its notes are its own.
        gist(hub, store, chapters, ReadAhead.Spoilers.MINOR)
        val minor = asked.drop(notes + 2)
        assertTrue(minor.size > 1)
        assertTrue(minor.flatMap { m -> m.flatMap { numbers(it.content) } }.max() > 400 * ReadAhead.NONE_LIMIT)
        assertTrue(minor.flatMap { m -> m.flatMap { numbers(it.content) } }.max() < 400 * ReadAhead.MINOR_LIMIT)
    }

    @Test
    fun tooLittleOfAStoryIsntRead() {
        assertEquals(ReadAhead.Outcome.TooLittle, gist(hub(), SummaryStore(File(dir, "s.json")), book(10), ReadAhead.Spoilers.NONE))
        assertTrue(asked.isEmpty())
    }

    @Test
    fun lookedUpOnlineOnlyWhenAsked() {
        val searched = ArrayList<String>()
        ReadAhead.search = { _, _, q -> searched += q; listOf(WebLookup.Found("The Lamp - a novel", "https://example.org", "A   novel about a lighthouse keeper.")) }
        val hub = hub()
        val store = SummaryStore(File(dir, "s.json"))
        gist(hub, store, book(100), ReadAhead.Spoilers.NONE)
        assertTrue(searched.isEmpty())
        assertFalse(asked.last().last().content.contains("online"))
        gist(hub, store, book(100), ReadAhead.Spoilers.NONE, online = true)
        assertEquals(listOf("The Lamp A. Writer book"), searched)
        assertTrue(asked.last().last().content.contains("What's said about it online"))
        assertTrue(asked.last().last().content.contains("The Lamp - a novel: A novel about a lighthouse keeper."))
        assertNotNull(ReadAhead.online(BookAi.Book("The Lamp", null, "en")) { emptyList() }.let { it ?: "none" })
    }

    @Test
    fun aDescriptionIsWrittenAndTidied() = runBlocking {
        val hub = hub()
        val book = BookAi.Book("The Lamp", "A. Writer", "en", "An old description.")
        val out = ReadAhead.write(hub, SummaryStore(File(dir, "s.json")), { book(100) }, book, ReadAhead.Spoilers.NONE, false, "description:SHORT", false, {}) { e, n, f, s ->
            ReadAhead.describe(e, n, book, ReadAhead.Style.SHORT, "English", f, s, {})
        }
        assertEquals(ReadAhead.Outcome.Written("Mara keeps the last lighthouse on the coast."), out)
        assertTrue(asked.last().last().content.contains(ReadAhead.Style.SHORT.asked))
        assertTrue(asked.last().last().content.contains("An old description."))
    }
}
