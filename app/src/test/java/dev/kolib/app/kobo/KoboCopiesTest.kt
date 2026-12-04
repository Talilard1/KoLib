package dev.kolib.app.kobo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.link.KoboCopies
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

/** What's kept of a Kobo goes to the user's other devices: the copy, the covers they haven't got, and its reading by day. */
@RunWith(RobolectricTestRunner::class)
class KoboCopiesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun store() = LastSeenStore(File(context.filesDir, "copies-" + UUID.randomUUID()))

    private fun kobo(serial: String, at: Long) = LastSeenStore.LastSeen(
        KoboDeviceInfo("Clara 2E", null, KoboVersionInfo(serial, "4.38.23171", "00000000-0000-0000-0000-000000000386"), "UUID-$serial", null, 8_000_000_000L, 4_000_000_000L, false),
        KoboSnapshot(170, emptyList(), emptyList(), emptyMap(), emptyList()),
        at, 1000L, false,
    )

    /** As the link brings them: each file, by the name it goes by, in a folder of its own. */
    private fun sent(files: List<Pair<String, ByteArray>>): File =
        File(context.cacheDir, "in-" + UUID.randomUUID()).apply { mkdirs() }.also { dir -> files.forEach { (name, bytes) -> File(dir, name).writeBytes(bytes) } }

    @Test
    fun aCopyGoesWithTheCoversTheOtherHasntGot() {
        val tablet = store()
        val phone = store()
        val clara = kobo("N506B1111111", 1_000L)
        tablet.save(clara)
        val key = LastSeenStore.keyOf(clara.info)
        val thumbs = File(tablet.coverDir(key), "thumbnail").apply { mkdirs() }
        File(thumbs, "a.jpg").writeBytes(byteArrayOf(1, 2, 3))
        File(thumbs, "b.jpg").writeBytes(byteArrayOf(4, 5))
        // (One still being written.)
        File(thumbs, "c.jpg.part").writeBytes(byteArrayOf(9))
        File(tablet.coverDir(key).parentFile, KoboReadingDays.FILE).writeText("""{"books":{"x":900},"days":{"2026-12-01":600,"2026-12-02":300},"at":5}""")

        val summary = tablet.summaries().single()
        assertEquals(key, summary.key)
        assertTrue(summary.savedAt > 0)
        assertEquals(setOf("a.jpg", "b.jpg"), summary.covers)
        assertTrue(phone.summaries().isEmpty())

        // The phone saw this Kobo once before, and kept one of its covers then.
        val phoneFolder = phone.coverDir(key).parentFile!!.apply { mkdirs() }
        File(phoneFolder, KoboReadingDays.FILE).writeText("""{"books":{"x":300},"days":{"2026-11-30":120,"2026-12-01":400},"at":1}""")
        val files = tablet.filesOf(key, theirCovers = setOf("a.jpg"))
        assertEquals(setOf("last-seen.json", "about.json", KoboReadingDays.FILE, "cover-b.jpg"), files.map { it.first }.toSet())
        phone.take(key, sent(files))

        assertEquals(clara, phone.load(key))
        assertEquals(key, phone.selected)
        assertEquals(listOf(key), phone.known().map { it.key })
        assertArrayEquals(byteArrayOf(4, 5), File(phone.coverDir(key), "thumbnail/b.jpg").readBytes())
        assertFalse(File(phone.coverDir(key), "thumbnail/a.jpg").exists())
        // Each day's reading is the more of the two (both may have counted it), and what each book had been read for
        // is the later copy's, for the next time the Kobo's plugged in.
        assertEquals(mapOf("2026-11-30" to 120, "2026-12-01" to 600, "2026-12-02" to 300), phone.readingDays(key))
        // When the copy was made comes with it: the two are the same now, and neither goes again.
        assertEquals(tablet.summaries().single().savedAt, phone.summaries().single().savedAt)

        // Nothing there's no copy of, and nothing kept under a name that isn't a Kobo's.
        assertTrue(tablet.filesOf("N000", emptySet()).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { phone.take("../elsewhere", sent(files)) }
    }

    @Test
    fun theLaterCopyOfEachKoboGoesTheOtherWay() {
        fun at(t: Long) = KoboCopies.Copy(t, emptySet())
        val mine = mapOf("clara" to at(2_000L), "libra" to at(1_000L), "sage" to at(1_000L))
        val theirs = mapOf("clara" to at(1_000L), "libra" to at(3_000L), "elipsa" to at(1_000L), "sage" to at(1_000L))
        val (take, give) = KoboCopies.newer(mine, theirs)
        assertEquals(setOf("libra", "elipsa"), take.toSet())
        assertEquals(setOf("clara"), give.toSet())
    }
}
