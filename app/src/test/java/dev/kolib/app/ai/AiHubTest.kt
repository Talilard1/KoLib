package dev.kolib.app.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AiHubTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val opened = ArrayList<Pair<File, Int>>()
    private val engines = ArrayList<FakeEngine>()

    private fun hub(canRun: Boolean = true, memory: Long = 7_400_000_000L, reply: (List<AiMessage>) -> String = { "An answer." }) = AiHub(
        context, scope, canRunHere = { canRun }, deviceMemory = { memory }, deviceSpeed = { Device.Speed.FAST },
        openLocal = { file, tokens ->
            opened += file to tokens
            FakeEngine(tokens, reply).also { engines += it }
        },
        openServer = { FakeEngine(8192) { "From the server." }.also { engines += it } },
    )

    @Before
    fun clean() {
        context.getSharedPreferences("ai", Context.MODE_PRIVATE).edit().clear().commit()
        File(context.filesDir, "models").deleteRecursively()
    }

    @After
    fun done() = scope.cancel()

    private fun AiHub.addOwn(name: String = "Tiny.gguf") = models.addOwn(name, ("GGUF" + "x".repeat(100)).byteInputStream())

    /**
     * The speed's tested only when asked, never as a model opens: told step by step as it goes, the model's left open
     * from it, and it's done till seen. One that can't finish says so, and the model isn't left open.
     */
    @Test
    fun theSpeedIsTestedOnlyWhenAskedStepByStep() {
        val steps = java.util.Collections.synchronizedList(ArrayList<TestStep>())
        val choices = java.util.Collections.synchronizedList(ArrayList<String>())
        var fail = false
        val hub = AiHub(
            context, scope, canRunHere = { true }, deviceMemory = { 7_400_000_000L }, deviceSpeed = { Device.Speed.FAST },
            findAccelerators = { listOf(Chip(0, "GPUOpenCL", "A graphics chip")) },
            openLocal = { file, tokens -> opened += file to tokens; FakeEngine(tokens).also { engines += it } },
            testLocal = { _, tokens, choice, step ->
                choices += choice
                TestStep.entries.forEach { step(it); steps += it }
                if (fail) throw AiException("It couldn't.")
                FakeEngine(tokens).also { engines += it }
            },
        )
        hub.addOwn()
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny", hardware = Runners.CPU, guessAhead = false))
        // Opening it to answer doesn't test it.
        runBlocking { hub.use { it.contextTokens } }
        assertTrue(steps.isEmpty())
        assertEquals(1, opened.size)
        // Asked, it's tested on both, whatever's chosen, and left open from the test.
        hub.testSpeed()
        runBlocking { for (i in 0 until 200) if (hub.speedTest.value?.done != true) delay(10) }
        assertEquals(TestStep.entries, steps.toList())
        assertEquals(listOf(Runners.CPU), choices.toList())
        assertEquals(AiHub.SpeedTest(TestStep.READY, done = true), hub.speedTest.value)
        assertTrue(hub.held.value)
        runBlocking { hub.use { it.contextTokens } }
        assertEquals("Not opened again: the test left it open", 1, opened.size)
        hub.speedTestSeen()
        assertNull(hub.speedTest.value)
        // Tested without guessing ahead: where that's on, it's opened again with it.
        hub.settingsStore.set(hub.settings.value.copy(guessAhead = true))
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(2, opened.size)
        hub.testSpeed()
        runBlocking { for (i in 0 until 200) if (hub.speedTest.value?.done != true) delay(10) }
        runBlocking { hub.use { it.contextTokens } }
        assertEquals("Opened again to guess ahead", 3, opened.size)
        hub.speedTestSeen()
        // One that can't finish.
        fail = true
        hub.testSpeed()
        runBlocking { for (i in 0 until 200) if (hub.speedTest.value?.done != true) delay(10) }
        assertTrue(hub.speedTest.value!!.failed)
        assertFalse(hub.held.value)
        hub.speedTestSeen()
        assertNull(hub.speedTest.value)
    }

    /** A model that counts what it holds read, and keeps it in a file and takes it up from one. */
    private class Reader(private val inner: FakeEngine) : AiEngine by inner {
        var held = 0
        val takenUp = ArrayList<Int>()
        override val heldTokens: Int get() = held
        override fun keep(file: File): Boolean {
            file.writeText(held.toString())
            return true
        }
        override fun restore(file: File): Boolean {
            held = file.readText().toInt()
            takenUp += held
            return true
        }
        override fun generate(messages: List<AiMessage>, maxTokens: Int, temperature: Float, onProgress: (Float) -> Unit, onText: (String) -> Unit): AiEnd {
            held += 700
            return inner.generate(messages, maxTokens, temperature, onProgress, onText)
        }
    }

    /**
     * Finding passages by meaning can be the first thing to use the AI's library, before any model's been opened (as a
     * book opens, say): it's loaded first, and where it can't be, nothing's found by meaning, and KoLib carries on.
     */
    @Test
    fun theMeaningModelBeforeAnyModelIsOpenedDoesntTakeKoLibDown() {
        val hub = hub()
        hub.models.dir.mkdirs()
        java.io.RandomAccessFile(hub.models.file(AiModels.meaning), "rw").use { it.setLength(AiModels.meaning.bytes) }
        hub.settingsStore.set(hub.settings.value.copy(meaning = true))
        assertTrue(hub.meaningReady())
        // (There's no AI library to load in tests: as if it couldn't be, or hadn't been yet.)
        val found = kotlinx.coroutines.runBlocking { hub.embedInBackground(listOf("The wind rose in the hills.")) }
        assertTrue(found is AiHub.Embedded.Failed)
    }

    @Test
    fun whatWasReadIsKeptAndTakenUpAgainComingBackToAConversation() {
        File(context.cacheDir, "ai-read").deleteRecursively()
        val readers = ArrayList<Reader>()
        val hub = AiHub(
            context, scope, canRunHere = { true }, deviceMemory = { 7_400_000_000L }, deviceSpeed = { Device.Speed.FAST },
            openLocal = { _, tokens -> Reader(FakeEngine(tokens)).also { readers += it } },
        )
        hub.addOwn()
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
        fun ask(place: String?) = runBlocking { hub.use(place) { e -> e.generate(listOf(AiMessage.user("?")), 5, 0.2f, {}) {} } }
        ask("book:A")
        // Over to the library: the book's reading is kept; there's nothing kept for the library yet.
        ask("library")
        val first = readers.single()
        assertTrue(first.takenUp.isEmpty())
        // Back to the book: the library's kept, and the book's taken up as it was left.
        ask("book:A")
        assertEquals(listOf(700), first.takenUp)
        // Something else (a word looked up): the book's reading kept again first.
        ask(null)
        ask("book:A")
        assertEquals(listOf(700, 1400), first.takenUp)
        // Let go of, and opened again: it takes up where it was.
        runBlocking {
            hub.unload()
            delay(300)
        }
        ask("book:A")
        assertEquals(2, readers.size)
        assertEquals(listOf(2100), readers[1].takenUp)
        // A little read isn't worth keeping.
        File(context.cacheDir, "ai-read").deleteRecursively()
        readers[1].held = 100
        ask("library")
        assertEquals(0, File(context.cacheDir, "ai-read").listFiles()?.count { it.name.endsWith(".bin") } ?: 0)
    }

    @Test
    fun nothingAnswersUntilAModelIsChosen() {
        val hub = hub()
        assertFalse(hub.ready())
        assertEquals("", hub.name())
        assertThrows(AiException::class.java) { runBlocking { hub.use { it.contextTokens } } }
        // A model of the user's own, chosen: ready, and opened when it's first asked something.
        hub.addOwn()
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
        assertTrue(hub.ready())
        assertEquals("Tiny", hub.name())
        assertTrue(opened.isEmpty())
        val said = runBlocking { hub.use { e -> StringBuilder().also { s -> e.generate(listOf(AiMessage.user("?")), 20, 0.2f, {}) { s.append(it) } }.toString() } }
        assertEquals("An answer.", said)
        assertEquals("own-Tiny.gguf", opened.single().first.name)
        // A device with 8 GB holds the most at once.
        assertEquals(8192, opened.single().second)
        // Asked again, the same model answers: it isn't opened twice.
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(1, opened.size)
        assertEquals(AiHub.State.IDLE, hub.busy.value)
    }

    @Test
    fun aModelHeldInMemoryIsToldOfAsItsOpenedAndLetGo() {
        val hub = hub()
        val told = java.util.Collections.synchronizedList(ArrayList<Boolean>())
        hub.onHolding = { told += it }
        hub.addOwn()
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(listOf(true), told.toList())
        hub.release()
        runBlocking { for (i in 0 until 100) if (told.size < 2) delay(20) }
        assertEquals(listOf(true, false), told.toList())
        // Another model, chosen: the one held is let go as it opens.
        hub.addOwn("Other.gguf")
        runBlocking { hub.use { it.contextTokens } }
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Other"))
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(listOf(true, false, true, false, true), told.toList())
    }

    @Test
    fun asTheDeviceWarmsTheModelGoesEasier() {
        var warmth = Warmth.COOL
        val heard = ArrayList<() -> Unit>()
        val hub = AiHub(
            context, scope, canRunHere = { true }, deviceMemory = { 7_400_000_000L }, deviceSpeed = { Device.Speed.FAST },
            openLocal = { file, tokens -> opened += file to tokens; FakeEngine(tokens).also { engines += it } },
            readWarmth = { warmth }, watchWarmth = { heard += it },
        )
        hub.addOwn()
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
        // Cool: what's asked, read ahead and done in the background all go, told it's cool.
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(Warmth.COOL, engines.single().warmth)
        assertEquals(1, heard.size)
        assertEquals("done", runBlocking { hub.background { "done" } })
        // Warm: what's asked goes, more gently; work in the background waits for it to cool.
        warmth = Warmth.WARM
        assertEquals(Warmth.WARM, hub.warmth())
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(Warmth.WARM, engines.single().warmth)
        assertNull(runBlocking { hub.background { "done" } })
        // Hot: no reading ahead either.
        warmth = Warmth.HOT
        hub.warm { listOf(AiMessage.user("ahead")) }
        runBlocking { delay(200) }
        assertTrue(engines.single().ahead.isEmpty())
        // As it warms or cools mid-answer, the answer takes it up.
        runBlocking {
            hub.use { e ->
                warmth = Warmth.WARM
                heard.single()()
                assertEquals(Warmth.WARM, (e as FakeEngine).warmth)
            }
        }
        // Turned off: always at full speed.
        hub.settingsStore.set(hub.settings.value.copy(easeWhenWarm = false))
        assertEquals(Warmth.COOL, hub.warmth())
        assertEquals("done", runBlocking { hub.background { "done" } })
    }

    /**
     * A model guesses ahead with its own guesser once that's been downloaded (it's opened again then with it), not when
     * guessing ahead is turned off or there isn't memory for both; one of the user's own gets the guesser for its kind
     * and size; and a guesser goes when the last model it's for does.
     */
    @Test
    fun aModelGuessesAheadWithItsOwnGuesser() {
        val hub = hub(memory = 11_200_000_000L)
        fun install(m: AiModel) = java.io.RandomAccessFile(hub.models.file(m).also { it.parentFile?.mkdirs() }, "rw").use { it.setLength(m.bytes) }
        val big = AiModels.byId("qwen3.5-9b-chips")!!
        val guesser = AiModels.guesser("qwen3.5-9b-guesser")!!
        install(big)
        hub.settingsStore.set(hub.settings.value.copy(source = "model:${big.id}"))
        assertEquals(guesser, hub.guesserOf())
        assertFalse(hub.guesserInFile())
        assertNull(hub.guesserFile())
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(1, opened.size)
        install(guesser)
        assertEquals(hub.models.file(guesser), hub.guesserFile())
        // With its guesser now, the model's opened again (with it).
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(2, opened.size)
        // Turned off: none, and it's opened again without.
        hub.settingsStore.set(hub.settings.value.copy(guessAhead = false))
        assertNull(hub.guesserFile())
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(3, opened.size)
        hub.settingsStore.set(hub.settings.value.copy(guessAhead = true))
        // The model's other file uses the same guesser.
        val plain = AiModels.byId("qwen3.5-9b")!!
        install(plain)
        hub.settingsStore.set(hub.settings.value.copy(source = "model:${plain.id}"))
        assertEquals(hub.models.file(guesser), hub.guesserFile())
        // Not with too little memory for both.
        val tight = hub(memory = 4_000_000_000L)
        assertEquals(guesser, tight.guesserOf())
        assertNull(tight.guesserFile())
        // One of the user's own, of the same kind and size as Qwen3.5 4B: that one's guesser.
        hub.models.addOwn("Mine.gguf", javaClass.getResourceAsStream("/gguf/qwen35-4b-like.gguf")!!)
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Mine"))
        assertEquals("qwen3.5-4b-guesser", hub.guesserOf()?.id)
        // One with its guesser in its file needs none.
        hub.models.addOwn("Whole.gguf", javaClass.getResourceAsStream("/gguf/guessing-layer.gguf")!!)
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Whole"))
        assertNull(hub.guesserOf())
        assertTrue(hub.guesserInFile())
        // The guesser stays while one of the 9B's files is here, and goes with the last.
        hub.delete(big)
        runBlocking { delay(300) }
        assertTrue(hub.models.installed(guesser))
        hub.delete(plain)
        runBlocking { for (i in 0 until 100) if (hub.models.installed(guesser)) delay(20) }
        assertFalse(hub.models.installed(guesser))
    }

    @Test
    fun unloadedItStaysUnloadedTillSomethingsAsked() {
        val hub = hub()
        hub.addOwn()
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
        assertFalse(hub.held.value)
        runBlocking { hub.use { it.contextTokens } }
        assertTrue(hub.held.value)
        // Unloaded: let go of at once.
        hub.unload()
        runBlocking { for (i in 0 until 100) if (hub.held.value) delay(20) }
        assertFalse(hub.held.value)
        assertTrue(engines.single().closed)
        // Reading ahead and work in the background don't open it again.
        hub.warm { listOf(AiMessage.user("ahead")) }
        assertNull(runBlocking { hub.background { it.contextTokens } })
        runBlocking { delay(200) }
        assertEquals(1, opened.size)
        assertFalse(hub.held.value)
        // Something asked: it loads again, and then reads ahead as before.
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(2, opened.size)
        assertTrue(hub.held.value)
        assertFalse(hub.resting)
    }

    @Test
    fun aStoppedDownloadStopsAndLetsGoOfWhatItHad() {
        // A download that hands over a piece only when one's put in: it would never end on its own.
        val pieces = java.util.concurrent.LinkedBlockingQueue<Int>()
        val read = java.util.concurrent.atomic.AtomicLong()
        val opened = java.util.concurrent.atomic.AtomicInteger()
        fun body() = object : java.io.InputStream() {
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = pieces.poll(10, java.util.concurrent.TimeUnit.SECONDS) ?: return -1
                read.addAndGet(n.toLong())
                return n.coerceAtMost(len)
            }
        }
        val model = AiModel("big", "Big", "Nobody", "https://example.invalid/big.gguf", 10_000_000L, "0".repeat(64), "Apache 2.0") { "" }
        val hub = AiHub(
            context, scope, canRunHere = { true }, deviceMemory = { 7_400_000_000L }, deviceSpeed = { Device.Speed.FAST },
            openLocal = { _, tokens -> FakeEngine(tokens) { "" } }, fetch = { _, _ -> opened.incrementAndGet(); ModelStore.Answer(200, body()) },
        )
        fun until(what: () -> Boolean) = runBlocking { for (i in 0 until 250) if (!what()) delay(20) }
        val part = File(context.filesDir, "models/big.gguf.part")
        hub.download(model)
        pieces.put(1000)
        until { hub.downloads.value["big"]?.bytes == 1000L }
        assertEquals(1000L, hub.downloads.value["big"]?.bytes)
        assertTrue(part.isFile)
        // Stopped while it waits for the next piece: it takes that one in, then stops for good.
        hub.stopDownload(model)
        assertNull(hub.downloads.value["big"])
        pieces.put(1000)
        until { !part.exists() }
        assertFalse(part.exists())
        pieces.put(1000)
        Thread.sleep(300)
        assertEquals(2000L, read.get())
        assertNull(hub.downloads.value["big"])
        assertFalse(hub.downloading)
        // Downloaded again: a fresh start, and only the one download at a time.
        pieces.clear()
        hub.download(model)
        hub.download(model)
        pieces.put(500)
        until { hub.downloads.value["big"]?.bytes == 500L }
        assertEquals(2, opened.get())
        hub.stopDownload(model)
        pieces.put(500)
        until { !part.exists() }
        assertFalse(part.exists())
    }

    @Test
    fun aDownloadCutOffPartWayCanBeLetGoOf() {
        val model = AiModel("big", "Big", "Nobody", "https://example.invalid/big.gguf", 10_000_000L, "0".repeat(64), "Apache 2.0") { "" }
        val hub = AiHub(
            context, scope, canRunHere = { true }, deviceMemory = { 7_400_000_000L }, deviceSpeed = { Device.Speed.FAST },
            openLocal = { _, tokens -> FakeEngine(tokens) { "" } },
            fetch = { _, _ ->
                ModelStore.Answer(200, object : java.io.InputStream() {
                    var sent = false
                    override fun read(): Int = throw UnsupportedOperationException()
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (sent) throw java.io.IOException("Cut off")
                        sent = true
                        return 1000.coerceAtMost(len)
                    }
                })
            },
        )
        fun until(what: () -> Boolean) = runBlocking { for (i in 0 until 250) if (!what()) delay(20) }
        hub.download(model)
        until { hub.downloads.value["big"]?.error != null && hub.unfinishedBytes() > 0L }
        val part = File(context.filesDir, "models/big.gguf.part")
        assertTrue(part.isFile)
        assertEquals(1000L, hub.unfinishedBytes())
        hub.dropUnfinished()
        assertFalse(part.exists())
        assertEquals(0L, hub.unfinishedBytes())
        assertNull(hub.downloads.value["big"])
    }

    @Test
    fun instructionsKeptAsPresetsAreSwitchedBetween() {
        val hub = hub()
        hub.settingsStore.set(hub.settings.value.withPreset("Brief", "Answer in a sentence.").withPreset(" Teacher ", "Explain it simply."))
        assertEquals("Explain it simply.", hub.settings.value.chatPrompt)
        assertEquals("Teacher", hub.settings.value.preset?.name)
        // Kept: read back as they were.
        val again = AiSettingsStore(context).settings.value
        assertEquals(listOf("Brief", "Teacher"), again.presets.map { it.name })
        assertEquals("Teacher", again.preset?.name)
        // Switched; back to the usual; one replaced by its name; one deleted.
        assertEquals("Answer in a sentence.", again.using(again.presets[0]).chatPrompt)
        assertEquals("", again.using(null).chatPrompt)
        assertNull(again.using(null).preset)
        val replaced = again.withPreset("brief", "Two sentences at most.")
        assertEquals(listOf("brief", "Teacher"), replaced.presets.map { it.name })
        assertEquals("Two sentences at most.", replaced.presets[0].text)
        assertEquals(listOf("Teacher"), replaced.withoutPreset("brief").presets.map { it.name })
        // Changed after it's picked: not that preset any more.
        assertNull(again.copy(chatPrompt = "Explain it simply!").preset)
    }

    @Test
    fun aSmallerDeviceHoldsLessAtOnce() {
        val hub = hub(memory = 3_700_000_000L)
        hub.addOwn()
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
        assertEquals(4096, runBlocking { hub.use { it.contextTokens } })
        // With a fast processor, the next smallest model.
        assertEquals("qwen3.5-2b", hub.suggested.id)
    }

    @Test
    fun choosingAnotherModelLetsGoOfTheFirst() {
        val hub = hub()
        hub.addOwn("One.gguf")
        hub.addOwn("Two.gguf")
        hub.settingsStore.set(hub.settings.value.copy(source = "own:One"))
        runBlocking { hub.use { it.contextTokens } }
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Two"))
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(listOf("own-One.gguf", "own-Two.gguf"), opened.map { it.first.name })
        assertTrue(engines[0].closed)
        assertFalse(engines[1].closed)
        // Turning the dictionary on or off isn't another model.
        hub.settingsStore.set(hub.settings.value.copy(dictionary = false))
        runBlocking { hub.use { it.contextTokens } }
        assertEquals(2, opened.size)
        // Deleting the one in use lets go of it and leaves nothing chosen.
        hub.deleteOwn(hub.models.ownFile("Two"))
        assertFalse(hub.ready())
        assertEquals("", hub.settings.value.source)
    }

    @Test
    fun aServerOfTheUsersAnswersInstead() {
        val hub = hub(canRun = false)
        hub.addOwn()
        // This device can't run models itself: one on it is no use.
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
        assertFalse(hub.ready())
        hub.settingsStore.set(hub.settings.value.copy(source = "server", serverAddress = "http://192.168.1.20:11434"))
        assertFalse(hub.ready())
        hub.settingsStore.set(hub.settings.value.copy(serverModel = "gemma3:4b"))
        assertTrue(hub.ready())
        assertEquals("gemma3:4b", hub.name())
        assertEquals("From the server.", runBlocking { hub.use { e -> StringBuilder().also { s -> e.generate(listOf(AiMessage.user("?")), 20, 0.2f, {}) { s.append(it) } }.toString() } })
        assertTrue(opened.isEmpty())
    }

    @Test
    fun cancellingStopsTheModelWriting() {
        val hub = hub { "word ".repeat(400) }
        hub.addOwn()
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
        val end = runBlocking {
            val job = async(Dispatchers.Default) {
                hub.use { e -> e.generate(listOf(AiMessage.user("?")), 400, 0.2f, {}) { Thread.sleep(5) } }
            }
            delay(150)
            job.cancel()
            runCatching { job.await() }
            // The model was told to stop, and did, well before it had written everything.
            var waited = 0
            while (hub.busy.value != AiHub.State.IDLE && waited++ < 400) delay(10)
            engines.single().stopped
        }
        assertTrue(end)
        assertEquals(AiHub.State.IDLE, hub.busy.value)
    }

    private fun waitFor(what: String, until: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!until() && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue(what, until())
    }

    @Test
    fun whatsReadAheadIsReadWhenTheModelIsFree() {
        val hub = hub()
        hub.addOwn()
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
        val context = listOf(AiMessage.system("You remember the book."), AiMessage.user("Question: Who?"), AiMessage.assistant("Ansel."))
        hub.warm { e -> assertEquals(8192, e.contextTokens); context }
        waitFor("read ahead") { engines.isNotEmpty() && engines[0].ahead.isNotEmpty() }
        // It opened the model to read ahead, and read what it was given.
        assertEquals(context, engines.single().ahead.single())
        waitFor("done") { !hub.working }
        assertTrue(hub.quietFor() < 5_000)
        // With no model chosen, there's nothing to read ahead with.
        hub.settingsStore.set(hub.settings.value.copy(source = ""))
        hub.warm { context }
        Thread.sleep(200)
        assertEquals(1, engines.single().ahead.size)
    }

    @Test
    fun aQuestionDoesntWaitForReadingAhead() {
        val hub = hub()
        hub.addOwn()
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
        runBlocking { hub.use { } }
        val engine = engines.single()
        // Reading ahead that would take ten seconds.
        engine.aheadTakes = 10_000
        hub.warm { listOf(AiMessage.system("A long book.")) }
        waitFor("reading ahead") { engine.ahead.isNotEmpty() }
        val started = System.currentTimeMillis()
        val said = runBlocking { hub.use { e -> StringBuilder().also { s -> e.generate(listOf(AiMessage.user("?")), 20, 0.2f, {}) { s.append(it) } }.toString() } }
        assertEquals("An answer.", said)
        // It gave way as soon as it was asked.
        assertTrue(engine.yielded)
        assertTrue(System.currentTimeMillis() - started < 3_000)
    }

    @Test
    fun workInTheBackgroundStopsForAQuestionAndWaitsForAQuietSpell() {
        val hub = hub { "word ".repeat(400) }
        hub.addOwn()
        hub.settingsStore.set(hub.settings.value.copy(source = "own:Tiny"))
        runBlocking { hub.use { } }
        val engine = engines.single()
        val background = runBlocking {
            val notes = async(Dispatchers.Default) {
                hub.background { e -> e.generate(listOf(AiMessage.user("Note this.")), 400, 0.2f, {}) { Thread.sleep(5) } }
            }
            waitFor("writing in the background") { hub.working }
            delay(100)
            // A question: the background work is stopped for it, and it's answered.
            val answer = hub.use { e -> e.contextTokens }
            assertEquals(8192, answer)
            notes.await()
        }
        assertEquals(AiEnd.CANCELLED, background)
        assertTrue(engine.stopped || engine.asked.size >= 1)
        // Just asked: no quiet spell yet.
        assertTrue(hub.quietFor() < 1_000)
        // While something's waiting, work in the background isn't started at all.
        val none = runBlocking {
            val long = async(Dispatchers.Default) { hub.use { e -> e.generate(listOf(AiMessage.user("?")), 400, 0.2f, {}) { Thread.sleep(2) } } }
            waitFor("answering") { hub.working }
            val notes = async(Dispatchers.Default) { hub.background { "written" } }
            long.await()
            notes.await()
        }
        assertTrue(none == null || none == "written")
    }

    @Test
    fun theSettingsAreKept() {
        val hub = hub()
        hub.settingsStore.set(AiSettings(source = "server", serverAddress = "host:1234", serverKey = "k", serverModel = "m", dictionary = false))
        assertEquals(AiSettings("server", "host:1234", "k", "m", false), AiSettingsStore(context).settings.value)
    }
}
