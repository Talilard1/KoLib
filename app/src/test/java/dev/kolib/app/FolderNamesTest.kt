package dev.kolib.app

import android.net.Uri
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.fake.FakeDocumentsProvider
import dev.kolib.app.fake.FakeKobo
import dev.kolib.app.library.BookSource
import dev.kolib.app.library.FolderScan
import dev.kolib.app.library.FoundBook
import dev.kolib.app.ui.library.FolderScanDialog
import dev.kolib.app.ui.theme.AppSurface
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.util.UUID

/**
 * Adding a folder of books with its folders' names used as tags and collections: a book in Fantasy/Epic gets both,
 * a book there already gets them too, and the switch for it is in the box that shows what the folder has.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FolderNamesTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<KoLibApp>()

    private fun until(what: String, seconds: Int = 60, done: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val end = System.currentTimeMillis() + seconds * 1000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Still waiting after $seconds s: $what" }
            main.idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    @Test
    fun booksGetTheirFoldersNamesAsTagsAndCollections() {
        val root = File(app.cacheDir, "folder-names-" + UUID.randomUUID())
        fun put(path: String, title: String, author: String, tags: List<String> = emptyList()) =
            FakeKobo.epub(File(root, path).apply { parentFile?.mkdirs() }, FakeKobo.Book(title, author, mime = "application/epub+zip", tags = tags))
        put("Fantasy/Epic/The Way of Kings.epub", "The Way of Kings", "Brandon Sanderson", tags = listOf("fantasy"))
        put("Classics/Homer/The Odyssey.epub", "The Odyssey", "Homer")
        val iliad = put("Classics/Homer/The Iliad.epub", "The Iliad", "Homer")
        put("Loose Book.epub", "Loose Book", "Anon")

        val vm = LibraryViewModel(app)
        assertFalse("Off to start with", vm.folderNames)
        // One of them is in the library already.
        runBlocking { vm.library.import("The Iliad.epub", { iliad.inputStream() }, BookSource.FILE) }

        vm.scanFolder(FakeDocumentsProvider.install(root))
        until("the folder is looked through") { vm.folderScan.value is FolderScan.Found }
        vm.addFoundBooks(true)
        until("the books are added") { vm.job.value?.finished == true && vm.library.books.value.size == 4 }
        until("the folder names are used") { vm.library.books.value.first { it.title == "The Iliad" }.collections.isNotEmpty() }

        fun book(title: String) = vm.library.books.value.first { it.title == title }
        val kings = book("The Way of Kings")
        assertEquals(listOf("fantasy", "Epic"), kings.meta.tags)
        assertEquals(listOf("Fantasy", "Epic"), kings.collections)
        // Homer's own folder isn't a tag.
        assertEquals(listOf("Classics"), book("The Odyssey").meta.tags)
        assertEquals(listOf("Classics"), book("The Odyssey").collections)
        assertEquals(listOf("Classics"), book("The Iliad").meta.tags)
        assertEquals(listOf("Classics"), book("The Iliad").collections)
        // Straight in the folder chosen: nothing to name it after.
        assertTrue(book("Loose Book").meta.tags.isEmpty())
        assertTrue(book("Loose Book").collections.isEmpty())
    }

    @Test
    fun theSwitchIsInTheBoxWhenSomeBooksAreInFolders() {
        fun found(vararg folders: String?) = FolderScan.Found(
            "Books",
            folders.mapIndexed { i, f -> FoundBook(Uri.parse("content://books/$i"), "Book $i.epub", 10, f) },
        )
        var scan by mutableStateOf(found(null, "Fantasy/Epic"))
        val chosen = ArrayList<Boolean>()
        compose.setContent {
            var shown by remember { mutableStateOf(false) }
            AppSurface {
                FolderScanDialog(
                    scan = scan, onAdd = {}, onChooseAnother = {}, onDismiss = {},
                    folderNames = shown, onFolderNames = { shown = it; chosen += it },
                )
            }
        }
        compose.onNodeWithText("Use folder names as tags and collections").assertExists()
        compose.onNodeWithTag("folder-names").assertIsOff().performClick()
        compose.onNodeWithTag("folder-names").assertIsOn()
        assertEquals(listOf(true), chosen)
        // All straight in the folder: no switch.
        scan = found(null, null)
        compose.waitForIdle()
        compose.onNodeWithTag("folder-names").assertDoesNotExist()
    }
}
