package dev.kolib.app.ui.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class FitTabRowTest {
    @Test
    fun roomToSpareIsSharedEqually() {
        assertEquals(listOf(90, 110, 50), fitWidths(listOf(70, 90, 30), 250))
    }

    @Test
    fun withTooLittleRoomEachGivesUpItsShare() {
        val widths = fitWidths(listOf(100, 150, 50), 240)
        assertEquals(240, widths.sum())
        assertEquals(listOf(80, 120, 40), widths)
    }

    @Test
    fun theWidthsAlwaysFillTheRow() {
        for (room in listOf(0, 1, 7, 99, 100, 101, 333)) assertEquals(room, fitWidths(listOf(33, 34, 35), room).sum())
        assertEquals(listOf(3, 3, 4), fitWidths(listOf(0, 0, 0), 10))
    }
}
