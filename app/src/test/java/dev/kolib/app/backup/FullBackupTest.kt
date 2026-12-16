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
        data.put("files/library/b2/source.pdf", ByteArray(50_000) { (it % 7).toByte() })
        data.put("files/library/b2/comic.json", """{"page":4}""")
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

    /** The books in [app]'s folder, as the library has them. */
    private val labels = mapOf(
        "a1" to BookLabel("The Iliad", listOf("Homer"), comic = false, collections = listOf("Science Fiction", "Fantasy")),
        "b2" to BookLabel("Watchmen", listOf("Unknown"), comic = true),
    )

    private fun engine(data: File, db: LibraryDb, versionCode: Int = 116, parts: File = File(data, "files")) =
        FullBackup(data, File(folder.root, "work"), copyDatabase = db::copyTo, versionCode = versionCode, versionName = "3.7", clock = { 1_765_000_000_000L }, books = { labels }, parts = parts)

    /** [zip] as the first 3.7 made it: the app's own names in it, and none to say where each goes back to. */
    private fun asTheFirst37(zip: File, to: File) {
        val entries = ZipInputStream(zip.inputStream()).use { z -> generateSequence { z.nextEntry }.map { it.name to z.readBytes() }.toList() }
        val manifest = org.json.JSONObject(entries.first().second.decodeToString())
        val paths = BackupInfo.pathsIn(manifest.toString())!!
        manifest.remove("names")
        manifest.put("format", 1)
        java.util.zip.ZipOutputStream(to.outputStream()).use { out ->
            out.putNextEntry(java.util.zip.ZipEntry(FullBackup.MANIFEST))
            out.write(manifest.toString().toByteArray())
            for (root in listOf("files/", "databases/", "shared_prefs/")) out.putNextEntry(java.util.zip.ZipEntry(root))
            for ((name, bytes) in entries.drop(1)) {
                val path = paths[name] ?: continue
                out.putNextEntry(java.util.zip.ZipEntry(path))
                out.write(bytes)
            }
        }
    }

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
        // Names anyone can read, opened without KoLib.
        assertEquals("Read me.txt", names[1])
        assertTrue(
            names.toString(),
            names.containsAll(
                listOf(
                    "Books/Fantasy/The Iliad - Homer.epub", "Books/Fantasy/Covers/The Iliad - Homer.jpg", "Comics/Not in a collection/Watchmen.pdf",
                    "KoLib data/Comics/Watchmen/comic.json",
                    "Fonts/Lora-400-1.ttf", "AI chats/one.json", "KoLib data/reading-log.json", "KoLib data/Library database/library.db",
                    "KoLib data/Settings/reader.xml", "KoLib data/Settings/settings.xml",
                ),
            ),
        )
        assertTrue(names.none { it.startsWith("files/") || it.startsWith("databases/") || it.startsWith("shared_prefs/") || it.contains("/a1/") })
        assertTrue(names.none { it.startsWith("AI models/") || it.startsWith("cache/") || it.endsWith(".bak") })
        val readMe = ZipInputStream(zip.inputStream()).use { z -> generateSequence { z.nextEntry }.first { it.name == "Read me.txt" }; z.readBytes().decodeToString() }
        assertTrue(readMe, readMe.startsWith("This is a backup of KoLib 3.7, made on "))
        assertTrue(readMe, readMe.contains("- Books: A folder for each of your collections") && readMe.contains("- Comics: ") && readMe.contains("- KoLib data: "))
        assertFalse("No AI models in it, so they're not listed", readMe.contains("- AI models"))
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

    /**
     * With the library, fonts and AI models kept on an SD card or in a folder, a backup names them as it always has, and
     * brings them back to where this device keeps them; where this device keeps them isn't taken from the backup.
     */
    @Test
    fun whatsKeptElsewhereIsBackedUpAndComesBackThere() {
        val data = folder.newFolder("data")
        val card = folder.newFolder("card")
        val db = app(data)
        for (p in listOf("library", "fonts", "models")) assertTrue(File(data, "files/$p").renameTo(File(card, p)))
        data.put("shared_prefs/file_place.xml", "<map><string name=\"place\">SD_CARD</string></map>")
        // A move under way isn't backed up.
        card.put(".kolib-moving/library/x/half.epub", "half")
        val e = engine(data, db, parts = card)

        val plan = e.plan(models = true)
        val names = plan.items.map { it.name }
        assertTrue(names.toString(), names.containsAll(listOf("files/library/a1/book.epub", "files/fonts/Lora-400-1.ttf", "files/models/model.gguf", "files/ai/chats/one.json")))
        assertTrue(names.none { "file_place" in it || ".kolib-moving" in it })
        assertEquals(1_000_000L, plan.modelsBytes)

        val zip = File(folder.root, "apart.zip")
        zip.outputStream().use { e.write(it, models = false, books = 2, progress = { _, _ -> }) }
        val inZip = ZipInputStream(zip.inputStream()).use { z -> generateSequence { z.nextEntry }.map { it.name }.toList() }
        assertTrue(inZip.toString(), inZip.containsAll(listOf("Books/Fantasy/The Iliad - Homer.epub", "Fonts/Lora-400-1.ttf")))
        assertTrue(inZip.none { "file_place" in it })
        val book = File(card, "library/a1/book.epub").readBytes()

        // Brought back on a device that keeps them on its card: its own place for them stays as it is.
        db.close()
        listOf("files", "databases", "shared_prefs").forEach { File(data, it).deleteRecursively() }
        card.listFiles()!!.forEach { it.deleteRecursively() }
        data.put("shared_prefs/file_place.xml", "<map><string name=\"place\">FOLDER</string></map>")
        card.put("library/zz/new.epub", "added since")
        card.put("models/model.gguf", ByteArray(1_000_000) { 9 })
        val fresh = LibraryDb(context, File(data, "databases/library.db").path)
        fresh.close()
        val e2 = engine(data, fresh, parts = card)
        zip.inputStream().use { e2.stage(it, progress = { _, _ -> }) }
        assertTrue(File(card, "restore-pending/files/library/a1/book.epub").isFile)
        assertTrue("Nothing changes yet", File(card, "library/zz/new.epub").isFile)

        assertNotNull(FullBackup.applyPending(data, card))
        assertArrayEquals(book, File(card, "library/a1/book.epub").readBytes())
        assertFalse(File(card, "library/zz").exists())
        assertTrue(File(card, "fonts/Lora-400-1.ttf").isFile)
        assertTrue("The AI models there are kept", File(card, "models/model.gguf").isFile)
        assertFalse("Nothing of it on the phone", File(data, "files/library").exists())
        assertTrue(File(data, "files/ai/chats/one.json").isFile)
        assertTrue(File(data, "shared_prefs/settings.xml").readText().contains("comicsTab"))
        assertEquals("<map><string name=\"place\">FOLDER</string></map>", File(data, "shared_prefs/file_place.xml").readText())
        assertFalse(File(card, "restore-pending").exists())

        FullBackup.clearOld(data, card)
        assertTrue(card.listFiles()!!.none { it.name.startsWith("restore-") })
        assertTrue(data.listFiles()!!.none { it.name.startsWith("restore-") })

        // And on a device that keeps them on the phone, they come back there.
        val phone = folder.newFolder("phone")
        val other = LibraryDb(context, File(phone, "databases/library.db").path)
        other.close()
        val e3 = engine(phone, other)
        zip.inputStream().use { e3.stage(it, progress = { _, _ -> }) }
        assertNotNull(FullBackup.applyPending(phone))
        assertArrayEquals(book, File(phone, "files/library/a1/book.epub").readBytes())
        assertTrue(File(phone, "files/fonts/Lora-400-1.ttf").isFile)
    }

    @Test
    fun whatsKeptElsewhereIsKnownByItsPlaceInTheBackup() {
        assertTrue(FullBackup.isPart("files/library/a1/book.epub"))
        assertTrue(FullBackup.isPart("files/models/"))
        assertTrue(FullBackup.isPart("files/dictionaries/en.db"))
        assertFalse(FullBackup.isPart("files/ai/chats/one.json"))
        assertFalse(FullBackup.isPart("files/reading-log.json"))
        assertFalse(FullBackup.isPart("files/"))
        assertFalse(FullBackup.isPart("shared_prefs/settings.xml"))
        val data = folder.newFolder("d")
        assertFalse(FullBackup.isApart(data, File(data, "files")))
        assertTrue(FullBackup.isApart(data, folder.newFolder("elsewhere")))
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
    fun aBackupFromTheFirst37StillComesBack() {
        val data = folder.newFolder("data")
        val db = app(data)
        val e = engine(data, db)
        val zip = File(folder.root, "new.zip")
        zip.outputStream().use { e.write(it, models = false, books = 2, progress = { _, _ -> }) }
        val old = File(folder.root, "first 3.7.zip")
        asTheFirst37(zip, old)
        val before = contents(data, "files", "shared_prefs").filterKeys { !it.endsWith(".bak") && !it.startsWith("files/models/") } - "shared_prefs/reader.xml"
        db.close()
        listOf("files", "databases", "shared_prefs").forEach { File(data, it).deleteRecursively() }

        assertNotNull(old.inputStream().use { e.read(it) })
        old.inputStream().use { e.stage(it, progress = { _, _ -> }) }
        assertNotNull(FullBackup.applyPending(data))
        assertEquals(before, contents(data, "files", "shared_prefs") - "shared_prefs/reader.xml")
        assertEquals("<map><string name=\"font\">LORA</string></map>", File(data, "shared_prefs/reader.xml").readText())
        val back = LibraryDb(context, File(data, "databases/library.db").path)
        assertEquals(listOf("Fantasy", "Science Fiction"), back.koboCollections())
        back.close()
    }

    @Test
    fun eachBookIsInItsCollectionNamedByItsTitleAndAuthor() {
        val books = mapOf(
            "a" to BookLabel("The Iliad", listOf("Homer"), comic = false, collections = listOf("Myths", "Classics")),
            "b" to BookLabel("The Iliad", listOf("Homer"), comic = false, collections = listOf("classics")),
            "c" to BookLabel("Dune", listOf("Unknown", " "), comic = false, collections = listOf("Sci-fi: Best")),
            "d" to BookLabel("", emptyList(), comic = false),
            "e" to BookLabel("Good Omens", listOf("Terry Pratchett", "Neil Gaiman"), comic = false, collections = listOf("Funny")),
            "f" to BookLabel("Saga: Volume 1", listOf("Brian K. Vaughan"), comic = true, collections = listOf("Saga")),
            "g" to BookLabel("What? <Really> \"Now\"", listOf("A/B"), comic = false),
        )
        val names = FullBackup.readableNames(
            listOf(
                "files/library/a/book.epub", "files/library/a/cover.jpg", "files/library/a/source.mobi", "files/library/a/original-cover.png",
                "files/library/a/original.epub", "files/library/a/ocr/page-1.txt", "files/library/a/reader.json", "files/library/b/book.epub",
                "files/library/b/cover.jpg", "files/library/c/book.epub", "files/library/d/book.epub", "files/library/e/book.epub",
                "files/library/e/source.epub", "files/library/f/book.epub", "files/library/f/source.cbz", "files/library/f/scan.epub",
                "files/library/g/book.epub", "files/library/zz/book.epub", "files/library/index.json", "files/fonts/Lora.ttf",
                "files/models/m.gguf", "files/ai/chats/1.json", "files/backups/x.sqlite", "databases/library.db", "shared_prefs/reader.xml",
                "files/comic-series.json",
            ),
            books,
        )
        assertEquals(
            mapOf(
                // In two collections: in the first by name, once.
                "files/library/a/book.epub" to "Books/Classics/The Iliad - Homer.epub",
                "files/library/a/cover.jpg" to "Books/Classics/Covers/The Iliad - Homer.jpg",
                "files/library/a/source.mobi" to "Books/Classics/The Iliad - Homer.mobi",
                "files/library/a/original-cover.png" to "Books/Classics/Covers/The Iliad - Homer (original).png",
                "files/library/a/original.epub" to "Books/Classics/The Iliad - Homer (before your edits).epub",
                "files/library/a/ocr/page-1.txt" to "KoLib data/Books/The Iliad - Homer/Text from the pages/page-1.txt",
                "files/library/a/reader.json" to "KoLib data/Books/The Iliad - Homer/reader.json",
                // Another book of the same name, in the same collection (its name as the other's case had it).
                "files/library/b/book.epub" to "Books/Classics/The Iliad - Homer (2).epub",
                "files/library/b/cover.jpg" to "Books/Classics/Covers/The Iliad - Homer (2).jpg",
                "files/library/c/book.epub" to "Books/Sci-fi - Best/Dune.epub",
                "files/library/d/book.epub" to "Books/Not in a collection/Untitled.epub",
                "files/library/e/book.epub" to "Books/Funny/Good Omens - Terry Pratchett & Neil Gaiman.epub",
                "files/library/e/source.epub" to "Books/Funny/Good Omens - Terry Pratchett & Neil Gaiman (original).epub",
                "files/library/f/book.epub" to "Comics/Saga/Saga - Volume 1 - Brian K. Vaughan.epub",
                "files/library/f/source.cbz" to "Comics/Saga/Saga - Volume 1 - Brian K. Vaughan.cbz",
                "files/library/f/scan.epub" to "Comics/Saga/Saga - Volume 1 - Brian K. Vaughan (text from the pages).epub",
                "files/library/g/book.epub" to "Books/Not in a collection/What Really 'Now' - A-B.epub",
                "files/library/zz/book.epub" to "KoLib data/library/zz/book.epub",
                "files/library/index.json" to "KoLib data/library/index.json",
                "files/fonts/Lora.ttf" to "Fonts/Lora.ttf",
                "files/models/m.gguf" to "AI models/m.gguf",
                "files/ai/chats/1.json" to "AI chats/1.json",
                "files/backups/x.sqlite" to "Database backups/x.sqlite",
                "databases/library.db" to "KoLib data/Library database/library.db",
                "shared_prefs/reader.xml" to "KoLib data/Settings/reader.xml",
                "files/comic-series.json" to "KoLib data/comic-series.json",
            ),
            names,
        )
    }

    @Test
    fun aBooksNameIsOneAnyStorageTakes() {
        assertEquals("_CON", FullBackup.fileName("CON"))
        assertEquals("nul_", FullBackup.fileName("nul_"))
        assertEquals("Twenty Thousand Leagues", FullBackup.fileName("  Twenty\tThousand   Leagues... "))
        val long = FullBackup.bookName(BookLabel("A".repeat(200), listOf("Somebody"), comic = false))
        assertTrue(long, long.length <= 80)
        assertEquals("Emma", FullBackup.bookName(BookLabel("Emma", listOf("unknown author"), comic = false)))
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
        val names = mapOf("Books/Fantasy/The Iliad - Homer.epub" to "files/library/a1/book.epub")
        assertEquals(info, BackupInfo.parse(info.toJson(names)))
        assertEquals(names, BackupInfo.pathsIn(info.toJson(names)))
        assertNull("The first 3.7's backups have the app's own names", BackupInfo.pathsIn(info.toJson()))
        assertEquals(info, BackupInfo.parse(info.toJson().replace("\"format\":2", "\"format\":1")))
    }
}
