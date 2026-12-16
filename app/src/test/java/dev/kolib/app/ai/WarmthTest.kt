package dev.kolib.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class WarmthTest {
    @Test
    fun howWarmTheDeviceIsComesFromWhatAndroidSays() {
        // Android's thermal status: none, light, moderate, severe, critical.
        assertEquals(Warmth.COOL, Warmth.of(0))
        assertEquals(Warmth.WARM, Warmth.of(1))
        assertEquals(Warmth.WARM, Warmth.of(2))
        assertEquals(Warmth.HOT, Warmth.of(3))
        assertEquals(Warmth.HOT, Warmth.of(4))
        // How close it is to slowing itself down, where it says: a little before, it's warm; there, it's hot.
        assertEquals(Warmth.COOL, Warmth.of(0, 0.5f))
        assertEquals(Warmth.WARM, Warmth.of(0, 0.9f))
        assertEquals(Warmth.HOT, Warmth.of(0, 1.05f))
        assertEquals(Warmth.HOT, Warmth.of(1, 1f))
        assertEquals(Warmth.COOL, Warmth.of(0, Float.NaN))
    }
}
