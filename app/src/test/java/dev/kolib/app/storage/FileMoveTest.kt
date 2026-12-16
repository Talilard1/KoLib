package dev.kolib.app.storage

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException

/** Moving KoLib's files to another place: copied first, put in place as KoLib starts, then the old ones cleared away. */
class FileMoveTest {
    private val top: File = Files.createTempDirectory("file-move").toFile()
    private val from = File(top, "phone")
    private val to = File(top, "card")

    @After
    fun tearDown() {
        top.deleteRecursively()
    }

    private fun File.put(path: String, bytes: Int, fill: Int = 7) = File(this, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes) { (it % fill).toByte() }) }

    private fun library() {
        from.put("library/b1/book.epub", 300_000).setLastModified(1_700_000_000_000L)
        from.put("library/b1/cover.jpg", 20_000, 13)
        from.put("models/model.gguf", 2_500_000, 11)
        from.put("fonts/Lora.ttf", 9_000, 3)
        // Not one of those that move: it stays where it is.
        from.put("ai/chats/one.json", 40)
    }

    @Test
    fun itsCopiedThenPutInPlaceThenTheOldClearedAway() {
        library()
        val move = FileMove(from, to)
        assertEquals(300_000L + 20_000 + 2_500_000 + 9_000, move.size().bytes)
        assertEquals(4, move.size().files)
        assertFalse(move.filesThere())

        var last = -1L
        var total = 0L
        move.copy(progress = { done, all ->
            assertTrue("It only goes forward", done >= last)
            last = done
            total = all
        })
        assertEquals(move.size().bytes, last)
        assertEquals(last, total)
        assertTrue(FileMove.waiting(to))
        // Nothing is in place yet: KoLib still uses the old ones until it starts again.
        assertFalse(File(to, "library").exists())

        assertTrue(FileMove.settle(to))
        assertFalse(FileMove.waiting(to))
        assertFalse(File(to, FileMove.STAGING).exists())
        for (path in listOf("library/b1/book.epub", "library/b1/cover.jpg", "models/model.gguf", "fonts/Lora.ttf")) {
            assertArrayEquals(path, File(from, path).readBytes(), File(to, path).readBytes())
        }
        assertEquals(1_700_000_000_000L, File(to, "library/b1/book.epub").lastModified())
        assertFalse(File(to, "ai").exists())
        assertFalse("Once is enough", FileMove.settle(to))

        move.clearOld()
        assertFalse(File(from, "library").exists())
        assertFalse(File(from, "models").exists())
        assertTrue("What doesn't move is left", File(from, "ai/chats/one.json").isFile)
    }

    @Test
    fun stoppedPartWayNothingIsChanged() {
        library()
        var calls = 0
        assertThrows(CancellationException::class.java) {
            FileMove(from, to).copy(active = { ++calls < 3 })
        }
        assertFalse(File(to, FileMove.STAGING).exists())
        assertFalse(FileMove.waiting(to))
        assertTrue(File(from, "library/b1/book.epub").isFile)
        assertFalse(FileMove.settle(to))
        assertFalse(File(to, "library").exists())
    }

    @Test
    fun copyingCutShortIsNeverUsed() {
        to.put("library/old/book.epub", 10)
        to.put(FileMove.STAGING + "/library/b1/book.epub", 5)
        assertFalse(FileMove.settle(to))
        assertFalse(File(to, FileMove.STAGING).exists())
        assertTrue(File(to, "library/old/book.epub").isFile)
    }

    @Test
    fun kolibsFilesFromBeforeAreFound() {
        to.put("library/x/book.epub", 10)
        assertTrue(FileMove(from, to).filesThere())
        assertFalse(FileMove(from, File(top, "empty")).filesThere())
    }

    @Test
    fun kolibsFolderInAChosenFolderGoesTooButNothingElseThere() {
        val chosen = File(top, "Books")
        chosen.put("A novel.epub", 10)
        val kolib = File(chosen, FilePlaces.FOLDER_NAME)
        kolib.put("library/b1/book.epub", 10)
        File(kolib, FilePlaces.NO_MEDIA).writeText("")
        FileMove.clear(kolib)
        assertFalse(kolib.exists())
        assertTrue(File(chosen, "A novel.epub").isFile)
    }
}
