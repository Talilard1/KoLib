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
    fun speedsAreKeptAndReadBack() {
        val s = Speeds(81.5f, 12.25f, 322f, 13.5f, GpuResult.WRONG)
        assertEquals(s, Speeds.of(s.json()))
        assertNull(Speeds.of(null))
        assertNull(Speeds.of("not json"))
        assertEquals(GpuResult.UNTESTED, Speeds.of("""{"cr":1,"cw":2,"gr":0,"gw":0,"g":"SOMETHING NEW"}""")!!.gpu)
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
