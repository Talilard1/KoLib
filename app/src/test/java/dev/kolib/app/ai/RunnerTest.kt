package dev.kolib.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** With Robolectric, for its JSON (the plain unit tests' is an empty stand-in). */
@RunWith(RobolectricTestRunner::class)
class RunnerTest {
    @Test
    fun theGraphicsChipIsUsedOnlyWhereItWorkedAndIsClearlyQuicker() {
        // Reading four times as fast, writing about the same: a typical question is much quicker on the chip.
        assertEquals(Runner.GPU, Speeds(80f, 12f, 320f, 13f, GpuResult.OK).best)
        // A little quicker isn't enough to be worth it.
        assertEquals(Runner.CPU, Speeds(100f, 12f, 105f, 12.5f, GpuResult.OK).best)
        // Slower on the chip.
        assertEquals(Runner.CPU, Speeds(150f, 14f, 90f, 9f, GpuResult.OK).best)
        // Quicker, but its answers came out wrong, or it couldn't open the model, or it took KoLib down.
        for (bad in listOf(GpuResult.WRONG, GpuResult.FAILED, GpuResult.STOPPED, GpuResult.UNTESTED)) {
            assertEquals(Runner.CPU, Speeds(80f, 12f, 320f, 13f, bad).best)
        }
        // Nothing measured on the processor: the chip, if it ran.
        assertEquals(Runner.GPU, Speeds(0f, 0f, 320f, 13f, GpuResult.OK).best)
    }

    @Test
    fun theAiChipIsUsedWhereItsTheQuickestThatWorked() {
        // Quicker than both.
        assertEquals(Runner.NPU, Speeds(80f, 12f, 320f, 13f, GpuResult.OK, 900f, 20f, GpuResult.OK).best)
        // The graphics chip's quicker still.
        assertEquals(Runner.GPU, Speeds(80f, 12f, 900f, 20f, GpuResult.OK, 320f, 13f, GpuResult.OK).best)
        // Quicker, but its answers came out wrong, or it couldn't open the model, or it took KoLib down.
        for (bad in listOf(GpuResult.WRONG, GpuResult.FAILED, GpuResult.STOPPED, GpuResult.UNTESTED)) {
            assertEquals(Runner.GPU, Speeds(80f, 12f, 320f, 13f, GpuResult.OK, 900f, 20f, bad).best)
            assertEquals(Runner.CPU, Speeds(80f, 12f, 0f, 0f, GpuResult.FAILED, 900f, 20f, bad).best)
        }
        // A little quicker than the processor isn't enough.
        assertEquals(Runner.CPU, Speeds(100f, 12f, npuRead = 105f, npuWrite = 12.5f, npu = GpuResult.OK).best)
        assertFalse(Speeds(80f, 12f).chipsTested)
        assertTrue(Speeds(80f, 12f, npu = GpuResult.FAILED).chipsTested)
    }

    @Test
    fun chipsAreToldApartByName() {
        val chips = Chip.list("GPUOpenCL\tQUALCOMM Adreno(TM) 740\nHTP0\tHexagon\n\n")
        assertEquals(listOf(Chip(0, "GPUOpenCL", "QUALCOMM Adreno(TM) 740"), Chip(1, "HTP0", "Hexagon")), chips)
        assertEquals(listOf(Runner.GPU, Runner.NPU), chips.map { it.runner })
        assertEquals(emptyList<Chip>(), Chip.list(""))
        // A chip with nothing said of it goes by its name.
        assertEquals("Vulkan0", Chip.list("Vulkan0").single().about)
    }

    @Test
    fun theChipAtWorkWhenKoLibStoppedIsKnown() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val store = SpeedStore(context)
        val file = java.io.File(context.cacheDir, "m.gguf").apply { writeText("model") }
        assertNull(store.wasTrying(file))
        store.trying(file, Runner.NPU)
        assertEquals(Runner.NPU, store.wasTrying(file))
        store.trying(file, null)
        assertNull(store.wasTrying(file))
        // As 3.7 marked it: the graphics chip.
        context.getSharedPreferences("ai_speeds", android.content.Context.MODE_PRIVATE).edit().putString("trying", "m.gguf|5").commit()
        assertEquals(Runner.GPU, store.wasTrying(file))
    }

    @Test
    fun guessingThatWasSlowerIsRememberedForThatModelAndChip() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val store = SpeedStore(context)
        val file = java.io.File(context.cacheDir, "slow.gguf").apply { writeText("model") }
        val other = java.io.File(context.cacheDir, "other.gguf").apply { writeText("model two") }
        assertFalse(store.guessingSlower(file, Runner.CPU))
        store.markGuessingSlower(file, Runner.CPU)
        store.markGuessingSlower(other, Runner.GPU)
        assertTrue(store.guessingSlower(file, Runner.CPU))
        assertFalse(store.guessingSlower(file, Runner.GPU))
        assertFalse(store.guessingSlower(other, Runner.CPU))
        assertTrue(store.guessingSlower(other, Runner.GPU))
        // A new file of the same name is a new model.
        file.writeText("a newer model")
        assertFalse(store.guessingSlower(file, Runner.CPU))
        store.markGuessingSlower(file, Runner.CPU)
        store.retryGuessing()
        assertFalse(store.guessingSlower(file, Runner.CPU))
        assertFalse(store.guessingSlower(other, Runner.GPU))
    }

    @Test
    fun whatsChosenIsWhatsWanted() {
        val npuBest = Speeds(80f, 12f, 320f, 13f, GpuResult.OK, 900f, 20f, GpuResult.OK)
        assertEquals(Runner.NPU, Runners.wanted(Runners.AUTO, npuBest))
        assertEquals(Runner.CPU, Runners.wanted(Runners.AUTO, null))
        assertEquals(Runner.GPU, Runners.wanted(Runners.GPU, npuBest))
        assertEquals(Runner.NPU, Runners.wanted(Runners.NPU, null))
        assertEquals(Runner.CPU, Runners.wanted(Runners.CPU, npuBest))
        // An older choice it doesn't know: Automatic.
        assertEquals(Runner.NPU, Runners.wanted("something", npuBest))
    }

    @Test
    fun speedsAreKeptAndReadBack() {
        val s = Speeds(81.5f, 12.25f, 322f, 13.5f, GpuResult.WRONG)
        assertEquals(s, Speeds.of(s.json()))
        assertNull(Speeds.of(null))
        assertNull(Speeds.of("not json"))
        assertEquals(GpuResult.UNTESTED, Speeds.of("""{"cr":1,"cw":2,"gr":0,"gw":0,"g":"SOMETHING NEW"}""")!!.gpu)
        // With the AI chip's too; and as 3.7 kept them, without.
        val all = Speeds(81.5f, 12.25f, 322f, 13.5f, GpuResult.OK, 900f, 21.5f, GpuResult.STOPPED)
        assertEquals(all, Speeds.of(all.json()))
        assertEquals(Speeds(1f, 2f, 3f, 4f, GpuResult.OK), Speeds.of("""{"cr":1,"cw":2,"gr":3,"gw":4,"g":"OK"}"""))
    }

    @Test
    fun theGraphicsChipsAnswerIsRightWhenItCountsOrSaysWhatTheProcessorSaid() {
        assertTrue(Runners.sane("1, 2, 3, 4, 5, 6, 7, 8, 9, 10", "1, 2, 3, 4, 5, 6, 7, 8, 9, 10"))
        assertTrue(Runners.sane("", "Sure! 1,2,3,4"))
        assertTrue(Runners.sane("Here you go: one, two", "Here you go: one, three"))
        // Nonsense, or nothing: its sums went wrong.
        assertFalse(Runners.sane("1, 2, 3, 4, 5", "!!!!!!!!!!!!!!!!!!!!!!!!"))
        assertFalse(Runners.sane("1, 2, 3, 4, 5", ""))
        assertFalse(Runners.sane("1, 2, 3, 4, 5", "   "))
        assertFalse(Runners.sane("Here you go: one, two", "GGGGGGGGGGGGGGGG"))
        // Its thinking out loud isn't what's judged.
        assertTrue(Runners.sane("", "<think>Counting.</think>1, 2, 3"))
    }

    @Test
    fun readingUsesEveryFastCoreUpToEight() {
        // A Snapdragon 8 Elite: two cores at 4.32 GHz and six at 3.53, all fast: all but one, left for the screen.
        assertEquals(7, Device.readingThreads(listOf(4320000L, 4320000, 3530000, 3530000, 3530000, 3530000, 3530000, 3530000), 8))
        // A Snapdragon 8 Gen 2: one at 3.36, four at 2.8, three slow ones at 2.0.
        assertEquals(5, Device.readingThreads(listOf(3360000L, 2800000, 2800000, 2800000, 2800000, 2000000, 2000000, 2000000), 8))
        // A Snapdragon 720G: two fast cores and six slow ones.
        assertEquals(2, Device.readingThreads(listOf(2300000L, 2300000, 1800000, 1800000, 1800000, 1800000, 1800000, 1800000), 8))
        // Where the system doesn't say.
        assertEquals(4, Device.readingThreads(emptyList(), 8))
        // Writing stays at four at most.
        assertEquals(4, Device.threads(listOf(4320000L, 4320000, 3530000, 3530000, 3530000, 3530000, 3530000, 3530000), 8))
    }
}
