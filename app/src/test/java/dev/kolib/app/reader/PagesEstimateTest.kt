package dev.kolib.app.reader

import org.junit.Assert.assertEquals
import org.junit.Test

/** While a book's pages are counted, the guess at how many it has is rounded, as it's only a guess. */
class PagesEstimateTest {

    @Test
    fun aGuessIsRoundedMoreTheBiggerItIs() {
        assertEquals(7, ReaderController.roughly(7))
        assertEquals(99, ReaderController.roughly(99))
        assertEquals(100, ReaderController.roughly(104))
        assertEquals(110, ReaderController.roughly(105))
        assertEquals(990, ReaderController.roughly(994))
        assertEquals(1000, ReaderController.roughly(995))
        assertEquals(1200, ReaderController.roughly(1234))
        assertEquals(1300, ReaderController.roughly(1250))
    }
}
