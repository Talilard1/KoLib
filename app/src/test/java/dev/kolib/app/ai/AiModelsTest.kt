package dev.kolib.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiModelsTest {
    private val gb = 1_000_000_000L
    /** What a device sold with so many GB reports: a little less. */
    private fun sold(n: Int) = (n * gb * 0.92).toLong()

    @Test
    fun gemma4E2BIsSuggestedWhereverItRunsWell() {
        val (slow, mid, fast) = Triple(Device.Speed.SLOW, Device.Speed.MID, Device.Speed.FAST)
        // Quick, and good enough for most of what's asked: suggested on any device that runs it comfortably.
        for ((gb, speed) in listOf(6 to mid, 8 to mid, 8 to fast, 12 to fast, 16 to fast, 12 to mid)) {
            assertEquals("$gb GB, $speed", "gemma-4-e2b", AiModels.bestFor(sold(gb), speed).id)
        }
        // An old phone, or too little memory for it: the best that does run comfortably, or the smallest.
        assertEquals("qwen3.5-0.8b", AiModels.bestFor(sold(4), slow).id)
        assertEquals("qwen3.5-2b", AiModels.bestFor(sold(4), fast).id)
        assertEquals("qwen3.5-0.8b", AiModels.bestFor(1_000_000_000L, fast).id)
    }

    @Test
    fun eachDeviceIsOfferedTheThreeThatSuitItBest() {
        fun picks(gb: Int, speed: Device.Speed) = AiModels.picks(sold(gb), speed).map { it.id }
        // The one suggested first; then the best it runs comfortably above that, for better answers; then the next quicker.
        assertEquals(listOf("gemma-4-e2b", "gemma-4-e4b", "qwen3.5-2b"), picks(8, Device.Speed.FAST))
        assertEquals(listOf("gemma-4-e2b", "gemma-4-e4b", "qwen3.5-2b"), picks(12, Device.Speed.FAST))
        // With 16 GB, the best there is above it.
        assertEquals(listOf("gemma-4-e2b", "qwen3.5-9b", "qwen3.5-2b"), picks(16, Device.Speed.FAST))
        // The mid-range phone with 6 GB: above it, the best that runs at all (slowly).
        assertEquals(listOf("gemma-4-e2b", "gemma-4-e4b", "qwen3.5-2b"), picks(6, Device.Speed.MID))
        // An old phone: the small one it runs well; Gemma 4 E2B, slowly; the one between.
        assertEquals(listOf("qwen3.5-0.8b", "gemma-4-e2b", "qwen3.5-2b"), picks(4, Device.Speed.SLOW))
        // Always the one suggested.
        for (gb in listOf(2, 3, 4, 6, 8, 12, 16)) for (speed in Device.Speed.values()) {
            assertTrue("$gb GB, $speed", AiModels.bestFor(sold(gb), speed) in AiModels.picks(sold(gb), speed))
        }
        assertEquals(8, AiModels.soldGb((7.4 * gb).toLong()))
        assertEquals(12, AiModels.soldGb((11.2 * gb).toLong()))
        assertEquals(6, AiModels.soldGb((5.6 * gb).toLong()))
    }

    @Test
    fun withAGraphicsOrAiChipTheQwenModelsComeInTheFilesMadeForThem() {
        fun picks(gb: Int, chips: Boolean) = AiModels.picks(sold(gb), Device.Speed.FAST, chips = chips).map { it.id }
        assertEquals(listOf("gemma-4-e2b", "gemma-4-e4b", "qwen3.5-2b-chips"), picks(8, true))
        assertEquals(listOf("gemma-4-e2b", "qwen3.5-9b-chips", "qwen3.5-2b-chips"), picks(16, true))
        assertEquals(listOf("gemma-4-e2b", "gemma-4-e4b", "qwen3.5-2b"), picks(8, false))
        assertEquals("qwen3.5-0.8b-chips", AiModels.bestFor(sold(4), Device.Speed.SLOW, chips = true).id)
        // Each model once: its file for the chips in place of its first, where it has one (the Gemma files suit both).
        val withChips = AiModels.offered(true)
        assertEquals(6, withChips.size)
        assertEquals(withChips.map { it.name }.distinct(), withChips.map { it.name })
        assertTrue(withChips.filter { it.name.startsWith("Qwen") }.all { it.forChips && it.url.endsWith("-Q4_0.gguf") })
        assertTrue(AiModels.offered(false).none { it.forChips })
        assertEquals(AiModels.offered(true).map { it.quality }.sorted(), AiModels.offered(true).map { it.quality })
        // A model's two files see pictures with the same eyes, downloaded once.
        assertEquals(AiModels.byId("qwen3.5-4b")!!.eyes, AiModels.byId("qwen3.5-4b-chips")!!.eyes)
        assertTrue(AiModels.byId("qwen3.5-4b-chips")!!.bytes < AiModels.byId("qwen3.5-4b")!!.bytes)
    }

    @Test
    fun theModelsAreOnesAnyoneMayDownloadAndUse() {
        assertEquals(10, AiModels.all.size)
        for (m in AiModels.all) {
            assertTrue(m.url.startsWith("https://huggingface.co/") && m.url.endsWith(".gguf"))
            assertEquals(64, m.sha256.length)
            assertEquals("Apache 2.0", m.licence)
            assertTrue(m.bytes > 100_000_000L)
            assertTrue(m.description.isNotBlank())
        }
        // The simplest first.
        val first = AiModels.all.filter { !it.forChips }
        assertEquals(first.map { it.quality }.sorted(), first.map { it.quality })
        assertEquals(AiModels.all.size, AiModels.all.map { it.id }.distinct().size)
        // The "E" models hold only part of their files in memory.
        assertTrue(AiModels.byId("gemma-4-e4b")!!.held < AiModels.byId("gemma-4-e4b")!!.bytes)
        assertEquals(AiModels.byId("qwen3.5-4b")!!.bytes, AiModels.byId("qwen3.5-4b")!!.held)
    }

    @Test
    fun aModelRunsOnTheFastCoresOnly() {
        // A fast tablet's processor: one very fast core, four fast, three slow.
        assertEquals(4, Device.threads(listOf(3360000L, 2800000, 2800000, 2800000, 2800000, 2000000, 2000000, 2000000), 8))
        // A mid-range phone's: two fast, six slow.
        assertEquals(2, Device.threads(listOf(2300000L, 2300000, 1800000, 1800000, 1800000, 1800000, 1800000, 1800000), 8))
        // Where the system doesn't say: all but two, four at most.
        assertEquals(4, Device.threads(emptyList(), 8))
        assertEquals(2, Device.threads(emptyList(), 2))
    }

    @Test
    fun aRecentProcessorIsToldFromAnOlderOne() {
        val tabS9 = "processor\t: 0\nFeatures\t: fp asimd aes sha2 asimddp sve2 i8mm bf16\n"
        val a72 = "processor\t: 0\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp asimddp\n"
        val old = "processor\t: 0\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32\n"
        assertTrue(Device.fast(tabS9))
        assertFalse(Device.fast(a72))
        assertFalse(Device.fast(""))
        assertEquals(Device.Speed.FAST, Device.speed(tabS9, emptyList()))
        assertEquals(Device.Speed.MID, Device.speed(a72, listOf(2_300_000L, 1_800_000L)))
        assertEquals(Device.Speed.SLOW, Device.speed(old, listOf(1_800_000L, 1_400_000L)))
        // Without the features listed, quick cores still count.
        assertEquals(Device.Speed.MID, Device.speed("", listOf(2_400_000L)))
        // A computer's processor with AVX2.
        assertEquals(Device.Speed.MID, Device.speed("flags\t: fpu sse4_2 avx avx2 fma\n", emptyList()))
    }

    @Test
    fun aModelsThinkingOutLoudIsLeftOutOfItsAnswer() {
        assertEquals("The answer.", cleanAnswer("<think>Let me see… the house.</think>\nThe answer."))
        assertEquals("Start.", cleanAnswer("Start. <think>unfinished"))
        assertEquals("Plain.", cleanAnswer("  Plain.  "))
    }

    @Test
    fun aLookUpsAnswerIsReadInItsTwoParts() {
        val both = Prompts.LookedUp("verb, to think deeply", "The house loomed over the valley.")
        assertEquals(both, Prompts.readLookUp("Meaning: verb, to think deeply\nHere: The house loomed over the valley."))
        // The other way round, or with the old label for the meaning: the same.
        assertEquals(both, Prompts.readLookUp("Here: The house loomed over the valley.\nUsually: verb, to think deeply"))
        // Still being written: the meaning as far as it's got, with no half-written label after it, or nothing yet.
        assertEquals(Prompts.LookedUp("verb, to think", ""), Prompts.readLookUp("Meaning: verb, to think"))
        assertEquals(Prompts.LookedUp("verb, to think deeply", ""), Prompts.readLookUp("Meaning: verb, to think deeply\nHer"))
        assertEquals(Prompts.LookedUp("", ""), Prompts.readLookUp("Mean"))
        assertEquals(Prompts.LookedUp("verb, to think deeply", "The house"), Prompts.readLookUp("Meaning: verb, to think deeply\nHere: The house"))
        // A model that didn't keep to the form: its words as they are, as the meaning.
        assertEquals(Prompts.LookedUp("It means to loom.", ""), Prompts.readLookUp("It means to loom."))
        // Or that left the labels off: the first line is the meaning, the next what it means here (not run into it).
        assertEquals(
            Prompts.LookedUp("verb, to breathe out with weariness or relief", "Lanoree let out a tired breath as she sat up."),
            Prompts.readLookUp("verb, to breathe out with weariness or relief\nLanoree let out a tired breath as she sat up."),
        )
        // Labels of its own, in bold; or both parts on the one line.
        assertEquals(both, Prompts.readLookUp("**Definition:** verb, to think deeply\n**In this sentence:** The house loomed over the valley."))
        assertEquals(both, Prompts.readLookUp("Meaning: verb, to think deeply Here: The house loomed over the valley."))
        assertEquals("French", Prompts.languageName("fr"))
        assertEquals("Japanese", Prompts.languageName("ja-JP"))
        assertEquals("English", Prompts.languageName(null))
    }

    /** Each of KoLib's Qwen3.5 and Gemma 4 models has its own guesser: the same for the file made for the chips as for the other. */
    @Test
    fun eachModelHasItsOwnGuesser() {
        for (size in listOf("0.8b", "2b", "4b", "9b")) {
            val guesser = AiModels.guesser("qwen3.5-$size-guesser")!!
            assertTrue(guesser.isGuesser)
            assertTrue(guesser.guessingLayer)
            assertTrue(size, guesser.bytes in 10_000_000L..1_000_000_000L)
            assertEquals(64, guesser.sha256.length)
            assertEquals(guesser, AiModels.guesserOf(AiModels.byId("qwen3.5-$size")))
            assertEquals(guesser, AiModels.guesserOf(AiModels.byId("qwen3.5-$size-chips")))
        }
        for (size in listOf("e2b", "e4b")) {
            val guesser = AiModels.guesser("gemma-4-$size-guesser")!!
            assertFalse(guesser.guessingLayer)
            assertEquals(guesser, AiModels.guesserOf(AiModels.byId("gemma-4-$size")))
        }
        assertNull(AiModels.guesserOf(null))
        // The guessers aren't offered as models to talk to.
        assertTrue(AiModels.all.none { it.isGuesser })
        assertEquals(6, AiModels.guessers.size)
        // On an 8 GB tablet, beside the 4B but not the 9B; on a 12 GB phone, beside either.
        val qwen9 = AiModels.byId("qwen3.5-9b-chips")!!
        val qwen4 = AiModels.byId("qwen3.5-4b-chips")!!
        assertTrue(AiModels.roomForGuesser(qwen4.held, AiModels.guesserOf(qwen4), 7_400_000_000L))
        assertTrue(AiModels.roomForGuesser(qwen9.held, AiModels.guesserOf(qwen9), 11_200_000_000L))
    }
}
