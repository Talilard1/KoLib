package dev.kolib.app.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment
import java.io.File

/** Where KoLib's files are, what moving them somewhere else would be, and settling in there as KoLib starts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FilePlacesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val phone get() = context.filesDir
    private val books get() = File(context.cacheDir.parentFile, "drive/Books")

    private fun File.put(path: String, bytes: Int = 1000) = File(this, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes) { 5 }) }

    @Before
    fun setUp() {
        context.getSharedPreferences("file_place", Context.MODE_PRIVATE).edit().clear().commit()
        FilePlaces.forget()
        books.mkdirs()
    }

    @After
    fun tearDown() {
        context.getSharedPreferences("file_place", Context.MODE_PRIVATE).edit().clear().commit()
        FilePlaces.forget()
        ShadowEnvironment.setIsExternalStorageManager(false)
        File(context.cacheDir.parentFile, "drive").deleteRecursively()
        FilePlaces.PARTS.forEach { File(phone, it).deleteRecursively() }
    }

    @Test
    fun atFirstTheyreOnThePhoneAsAlways() {
        assertEquals(FilePlace.PHONE, FilePlaces.place(context))
        assertEquals(phone, FilePlaces.root(context))
        assertTrue(FilePlaces.reachable(context))
        assertNull(FilePlaces.settle(context))
        assertFalse(FilePlaces.away)
        assertEquals(MoveCheck.Same, FileMoves.check(context, FilePlace.PHONE, null))
    }

    @Test
    fun movedToAFolderTheyreUsedThereAndTheOldOnesCleared() {
        phone.put("library/b1/book.epub", 4000)
        phone.put("fonts/Lora.ttf")
        val check = FileMoves.check(context, FilePlace.FOLDER, books)
        assertTrue(check.toString(), check is MoveCheck.Move)
        check as MoveCheck.Move
        val kolib = File(books, FilePlaces.FOLDER_NAME)
        assertEquals(phone.canonicalFile, check.from.canonicalFile)
        assertEquals(kolib.canonicalFile, check.to.canonicalFile)
        assertEquals(2, check.size.files)
        assertEquals(5000L, check.size.bytes)

        FileMove(check.from, check.to).copy()
        FilePlaces.change(context, FilePlace.FOLDER, books, null, check.from)
        ShadowEnvironment.setIsExternalStorageManager(true)

        // KoLib starts again.
        val from = FilePlaces.settle(context)
        assertFalse(FilePlaces.away)
        assertEquals(phone.canonicalFile, from?.canonicalFile)
        assertEquals(kolib.canonicalFile, FilePlaces.root(context).canonicalFile)
        assertEquals(books.path, FilePlaces.folder(context)?.path)
        assertTrue(File(kolib, "library/b1/book.epub").isFile)
        assertTrue("Covers stay out of the gallery", File(kolib, FilePlaces.NO_MEDIA).isFile)
        FilePlaces.clearMovedFrom(context, from!!)
        assertFalse(File(phone, "library").exists())
        FilePlaces.forget()
        assertNull("Cleared once", FilePlaces.settle(context))

        assertEquals(MoveCheck.Same, FileMoves.check(context, FilePlace.FOLDER, books))
        assertEquals(MoveCheck.Inside, FileMoves.check(context, FilePlace.FOLDER, File(kolib, "library")))
        val back = FileMoves.check(context, FilePlace.PHONE, null)
        assertTrue(back.toString(), back is MoveCheck.Move && back.to.canonicalFile == phone.canonicalFile)
    }

    @Test
    fun withoutAccessToTheFolderTheyreAwayAndNothingIsTakenForGone() {
        File(books, FilePlaces.FOLDER_NAME).put("library/b1/book.epub")
        FilePlaces.change(context, FilePlace.FOLDER, books, null, from = null)
        ShadowEnvironment.setIsExternalStorageManager(false)
        assertNull(FilePlaces.settle(context))
        assertTrue(FilePlaces.away)
        // They can't be moved from there, but KoLib can use another place.
        val check = FileMoves.check(context, FilePlace.PHONE, null)
        assertTrue(check.toString(), check is MoveCheck.Switch && !check.filesThere)
        assertTrue("Nothing of them is touched", File(books, FilePlaces.FOLDER_NAME + "/library/b1/book.epub").isFile)
    }

    @Test
    fun kolibsFilesAlreadyThereArentGoneOver() {
        phone.put("library/b1/book.epub")
        File(books, FilePlaces.FOLDER_NAME).put("library/old/book.epub")
        assertEquals(MoveCheck.FilesThere, FileMoves.check(context, FilePlace.FOLDER, books))
    }

    @Test
    fun withNothingToMoveItsJustUsed() {
        val check = FileMoves.check(context, FilePlace.FOLDER, books)
        assertTrue(check.toString(), check is MoveCheck.Switch && !check.filesThere)
        assertFalse("Nothing's made there just to look", File(books, FilePlaces.FOLDER_NAME).exists())
    }

    @Test
    fun withNoSdCardItCantBeUsed() {
        assertNull(FilePlaces.sdCard(context))
        assertEquals(MoveCheck.CantWrite, FileMoves.check(context, FilePlace.SD_CARD, null))
    }
}
