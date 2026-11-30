package dev.kolib.app.ai

import dev.kolib.app.ui.ai.downloadLeft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A model's download: how fast it's going, steadily, and how long it has left. */
class DownloadSpeedTest {

    @Test
    fun theSpeedIsOverTheLastFewSecondsAndNotKnownAtFirst() {
        val speed = DownloadSpeed(window = 5_000)
        // 2 MB a second, a piece every 300 ms.
        assertEquals(0L, speed.add(0, 0))
        assertEquals(0L, speed.add(300, 600_000))
        var last = 0L
        for (i in 2..40) last = speed.add(i * 300L, i * 600_000L)
        assertEquals(2_000_000L, last)
        // It slows to half: the speed follows within the window, not all at once.
        var t = 40 * 300L
        var b = 40 * 600_000L
        val after = (1..5).map { t += 300; b += 300_000; speed.add(t, b) }
        assertTrue("easing down: $after", after.first() in 1_500_001L..1_999_999L && after.last() < after.first())
        repeat(30) { t += 300; b += 300_000; last = speed.add(t, b) }
        assertEquals(1_000_000L, last)
    }

    @Test
    fun theTimeLeftComesFromTheSpeed() {
        assertNull(AiDownload(100, 1_000).left)
        assertEquals(450L, AiDownload(100, 1_000, speed = 2_000).left)
        assertNull(AiDownload(1_000, 1_000, speed = 2_000, checking = true).left)
        assertNull(AiDownload(100, 1_000, speed = 2_000, error = "No connection").left)
    }

    @Test
    fun underAMinuteItsInSecondsToTheNearestFive() {
        assertEquals("about 5 seconds left", downloadLeft(1_200))
        assertEquals("about 40 seconds left", downloadLeft(41_000))
        assertEquals("about 55 seconds left", downloadLeft(56_000))
        assertEquals("about 1 minute left", downloadLeft(60_000))
        assertEquals("about 3 minutes left", downloadLeft(170_000))
    }
}
