package dev.kolib.app.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.library.LibraryDb
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
class FullBackupTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun File.put(path: String, text: String) = File(this, path).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun File.put(path: String, bytes: ByteArray) = File(this, path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }

    /** Everything under [dir] but the folders a restore leaves aside, by path, with what's in each file. */
    private fun contents(dir: File, vararg roots: String): Map<String, String> = roots.flatMap { root ->
        File(dir, root).walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath to it.readBytes().contentHashCode().toString() }.toList()
    }.toMap()

    /** KoLib's folder as it might be: books and their covers, fonts, chats, an AI model, settings, the library's database. */
    private fun app(data: File): LibraryDb {
        data.put("files/library/a1/book.epub", ByteArray(300_000) { (it % 251).toByte() })
        data.put("files/library/a1/cover.jpg", ByteArray(20_000) { (it % 13).toByte() })
        data.put("files/library/b2/book.pdf", ByteArray(50_000) { (it % 7).toByte() })
        data.put("files/fonts/Lora-400-1.ttf", ByteArray(9_000) { 3 })
        data.put("files/fonts/downloaded.json", """{"Lora-400-1.ttf":{"family":"Lora","weight":400,"italic":false}}""")
        data.put("files/ai/chats/one.json", """{"said":"hello"}""")
        data.put("files/reading-log.json", """{"a1":[1,2,3]}""")
        data.put("files/models/model.gguf", ByteArray(1_000_000) { 9 })
        data.put("shared_prefs/reader.xml", "<map><string name=\"font\">half-written")
        // Android keeps the last whole copy beside one being written: that's the one backed up.
        data.put("shared_prefs/reader.xml.bak", "<map><string name=\"font\">LORA</string></map>")
        data.put("shared_prefs/settings.xml", "<map><boolean name=\"comicsTab\" value=\"true\" /></map>")
        data.put("cache/covers/a1.jpg", "made again")
        val db = LibraryDb(context, File(data, "databases/library.db").path)
        db.replaceKoboCollections(listOf("Fantasy", "Science Fiction"))
        return db
    }

    private fun engine(data: File, db: LibraryDb, versionCode: Int = 116) =
        FullBackup(data, File(folder.root, "work"), copyDatabase = db::copyTo, versionCode = versionCode, versionName = "3.7", clock = { 1_765_000_000_000L })

    @Test
    fun everythingComesBackAfterAReinstall() {
        val data = folder.newFolder("data")
        val db = app(data)
        val e = engine(data, db)

        val without = e.plan(models = false)
        val with = e.plan(models = true)
        assertEquals(1_000_000L, without.modelsBytes)
        assertEquals(1_000_000L, with.bytes - without.bytes)
        assertTrue(without.items.none { it.name.startsWith("files/models/") || it.name.startsWith("cache/") })

        // Backed up, without the AI models.
        val zip = File(folder.root, "KoLib backup.zip")
        var last = -1L
        var steps = 0
        val info = zip.outputStream().use { out ->
            e.write(out, models = false, books = 2, progress = { done, total ->
                assertTrue("It only goes forward", done >= last)
                assertTrue(done <= total)
                last = done
                steps++
            })
        }
        assertTrue(steps > 0)
        assertEquals(last, info.bytes)
        assertEquals(2, info.books)
        assertFalse(info.models)
        assertTrue("Books and pictures are stored as they are, so it's about as big as they are", zip.length() > 370_000)

        val names = ZipInputStream(zip.inputStream()).use { z -> generateSequence { z.nextEntry }.map { it.name }.toList() }
        assertEquals(FullBackup.MANIFEST, names.first())
        assertTrue(names.containsAll(listOf("databases/library.db", "shared_prefs/reader.xml", "shared_prefs/settings.xml", "files/library/a1/book.epub")))
        assertTrue(names.none { it.startsWith("files/models/") || it.startsWith("cache/") || it.endsWith(".bak") })
        assertEquals(info, zip.inputStream().use { e.read(it) })

        // A new install: nothing but an AI model downloaded again.
        val before = contents(data, "files", "shared_prefs").filterKeys { !it.endsWith(".bak") }
        db.close()
        listOf("files", "databases", "shared_prefs").forEach { File(data, it).deleteRecursively() }
        data.put("files/models/model.gguf", ByteArray(1_000_000) { 9 })
        data.put("shared_prefs/settings.xml", "<map />")
        data.put("files/library/zz/new.epub", "added since")

        val fresh = LibraryDb(context, File(data, "databases/library.db").path)
        fresh.replaceKoboCollections(listOf("Other"))
        fresh.close()
        val e2 = engine(data, fresh)
        val staged = zip.inputStream().use { e2.stage(it, progress = { _, _ -> }) }
        assertEquals(info, staged)
        assertTrue(e2.pending())
        // Nothing here has changed yet: it all changes at once as KoLib starts.
        assertTrue(File(data, "files/library/zz/new.epub").isFile)

        assertEquals(info, FullBackup.applyPending(data))
        assertFalse(e2.pending())
        assertFalse(File(data, "files/library/zz/new.epub").exists())
        val after = contents(data, "files", "shared_prefs")
        assertEquals(before - "shared_prefs/reader.xml" - "files/models/model.gguf", after - "shared_prefs/reader.xml" - "files/models/model.gguf")
        assertEquals("<map><string name=\"font\">LORA</string></map>", File(data, "shared_prefs/reader.xml").readText())
        assertTrue("The AI model here is kept", File(data, "files/models/model.gguf").isFile)
        assertFalse("What's made again is cleared", File(data, "cache/covers/a1.jpg").exists())
        val back = LibraryDb(context, File(data, "databases/library.db").path)
        assertEquals(listOf("Fantasy", "Science Fiction"), back.koboCollections())
        back.close()

        // What it took the place of is cleared away afterwards.
        assertTrue(data.listFiles()!!.any { it.name.startsWith("restore-old") })
        FullBackup.clearOld(data)
        assertTrue(data.listFiles()!!.none { it.name.startsWith("restore-old") || it.name.startsWith("restore-pending") })
        assertNull("Once is enough", FullBackup.applyPending(data))
    }

    @Test
    fun aRestoreStoppedMidwayCarriesOnAtTheNextStart() {
        val data = folder.newFolder("data")
        val db = app(data)
        val e = engine(data, db)
        val zip = File(folder.root, "b.zip")
        zip.outputStream().use { e.write(it, models = true, books = 2, progress = { _, _ -> }) }
        db.close()
        File(data, "files/library").deleteRecursively()
        data.put("files/library/new/book.epub", "new")
        zip.inputStream().use { e.stage(it, progress = { _, _ -> }) }

        // KoLib stopped after the first folder was swapped: the files are the backup's, the settings still not.
        val staging = File(data, "restore-pending")
        val old = File(data, "restore-old").apply { mkdirs() }
        File(staging, "APPLYING").writeText("applying")
        assertTrue(File(data, "files").renameTo(File(old, "files")))
        assertTrue(File(staging, "files").renameTo(File(data, "files")))
        File(data, "shared_prefs/settings.xml").writeText("changed")

        assertNotNull(FullBackup.applyPending(data))
        assertTrue(File(data, "files/library/a1/book.epub").isFile)
        assertFalse(File(data, "files/library/new").exists())
        assertTrue(File(data, "shared_prefs/settings.xml").readText().contains("comicsTab"))
        assertTrue("With the models in the backup, they're the backup's", File(data, "files/models/model.gguf").isFile)
    }

    @Test
    fun unpackingCutShortIsNeverUsed() {
        val data = folder.newFolder("data")
        val db = app(data)
        File(data, "restore-pending/files/library/x/book.epub").apply { parentFile!!.mkdirs(); writeText("half") }
        assertNull(FullBackup.applyPending(data))
        assertFalse(File(data, "restore-pending").exists())
        assertTrue(File(data, "files/library/a1/book.epub").isFile)
        db.close()
    }

    @Test
    fun aBackupFromANewerKoLibOrNotABackupAtAllIsTurnedAway() {
        val data = folder.newFolder("data")
        val db = app(data)
        val zip = File(folder.root, "new.zip")
        zip.outputStream().use { engine(data, db, versionCode = 120).write(it, models = false, books = 0, progress = { _, _ -> }) }
        val older = engine(data, db, versionCode = 116)
        val info = zip.inputStream().use { older.read(it) }!!
        assertTrue(older.tooNew(info))
        val e = assertThrows(BackupProblem::class.java) { zip.inputStream().use { older.stage(it, progress = { _, _ -> }) } }
        assertTrue(e.message!!.contains("newer KoLib"))
        assertFalse(older.pending())
        assertFalse(File(data, "restore-pending").exists())

        val notOne = File(folder.root, "photos.zip")
        java.util.zip.ZipOutputStream(notOne.outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("a.jpg")); z.write(1) }
        assertNull(notOne.inputStream().use { older.read(it) })
        assertThrows(BackupProblem::class.java) { notOne.inputStream().use { older.stage(it, progress = { _, _ -> }) } }
        db.close()
    }

    @Test
    fun aBackupStoppedPartWayThrowsAndLeavesNothing() {
        val data = folder.newFolder("data")
        val db = app(data)
        val e = engine(data, db)
        var calls = 0
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            File(folder.root, "c.zip").outputStream().use { out -> e.write(out, models = false, books = 0, progress = { _, _ -> }, active = { calls++ < 3 }) }
        }
        assertFalse(File(folder.root, "work/library.db").exists())

        val zip = File(folder.root, "d.zip")
        zip.outputStream().use { e.write(it, models = false, books = 0, progress = { _, _ -> }) }
        var reads = 0
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            zip.inputStream().use { e.stage(it, progress = { _, _ -> }, active = { reads++ < 3 }) }
        }
        assertFalse(e.pending())
        assertFalse(File(data, "restore-pending").exists())
        db.close()
    }

    @Test
    fun onlyTheAppsOwnFoldersAreUnpacked() {
        val top = folder.newFolder("top").canonicalFile
        assertEquals(File(top, "files/library/a/book.epub"), FullBackup.targetFor(top, "files/library/a/book.epub"))
        assertEquals(File(top, "shared_prefs"), FullBackup.targetFor(top, "shared_prefs/"))
        listOf(
            "../evil", "files/../../evil", "files/./x", "/files/x", "other/x", "cache/x", "files\\..\\x", "files//x", FullBackup.MANIFEST, "",
        ).forEach { assertNull(it, FullBackup.targetFor(top, it)) }
    }

    @Test
    fun whatABackupHoldsIsReadBackTheSame() {
        val info = BackupInfo(116, "3.7", 1_765_000_000_000L, 123_456_789_012L, 2_345, models = true)
        assertEquals(info, BackupInfo.parse(info.toJson()))
        assertNull(BackupInfo.parse("""{"kolib":"backup","format":99}"""))
        assertNull(BackupInfo.parse("not json"))
        assertArrayEquals(info.toJson().toByteArray(), BackupInfo.parse(info.toJson())!!.toJson().toByteArray())
    }
}
