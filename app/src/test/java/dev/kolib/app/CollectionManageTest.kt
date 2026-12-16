package dev.kolib.app

import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.fake.FakeKobo
import dev.kolib.app.library.BookSource
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.ui.library.ChooseCollectionDialog
import dev.kolib.app.ui.library.DeleteCollectionsDialog
import dev.kolib.app.ui.library.NewCollectionWindow
import dev.kolib.app.ui.library.RenameCollectionDialog
import dev.kolib.app.ui.theme.AppSurface
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
 * Managing collections (3.7.1): putting chosen books in one, a new one with its books, renaming (two can become
 * one), deleting with the books kept or deleted too, and books from this device added straight into one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CollectionManageTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<KoLibApp>()
    private val tag = UUID.randomUUID().toString().take(8)
    private val root = File(app.cacheDir, "collections-$tag").apply { mkdirs() }

    private fun until(what: String, seconds: Int = 30, done: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val end = System.currentTimeMillis() + seconds * 1000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Still waiting after $seconds s: $what" }
            main.idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    private fun epub(title: String): File =
        FakeKobo.epub(File(root, "$title.epub"), FakeKobo.Book(title, "Someone", mime = "application/epub+zip"))

    private fun LibraryViewModel.add(title: String): LibraryBook = runBlocking {
        val f = epub(title)
        library.import("$title.epub", { f.inputStream() }, BookSource.FILE)
        library.books.value.first { it.title == title }
    }

    private fun LibraryViewModel.book(title: String) = library.books.value.first { it.title == title }

    private fun LibraryViewModel.said(): String {
        until("it says what it did") { message.value != null }
        return message.value!!.also { consumeMessage() }
    }

    @Test
    fun chosenBooksGoInACollectionAndItRenamesAndDeletes() {
        val vm = LibraryViewModel(app)
        until("the library loads") { vm.library.loaded }
        val a = vm.add("Anna $tag")
        val b = vm.add("Bede $tag")
        val c = vm.add("Cato $tag")
        val shelf = "Shelf $tag"
        val other = "Other $tag"

        vm.addToCollection(listOf(a.id, b.id), shelf)
        assertEquals("Put 2 books in the collection “$shelf”.", vm.said())
        assertTrue(listOf(a, b).all { shelf in vm.book(it.title).collections })
        // Again, in other capitals: it joins the one there, and nothing changes.
        vm.addToCollection(listOf(a.id), shelf.uppercase())
        assertEquals("That book is in “$shelf” already.", vm.said())

        vm.addToCollection(listOf(c.id, b.id), other)
        assertEquals("Put 2 books in the collection “$other”.", vm.said())

        // Renamed to the other's name: the two become one, and Bede is in it once.
        vm.renameCollection(shelf, other.lowercase())
        assertEquals("Renamed “$shelf” to “$other”.", vm.said())
        assertEquals(listOf(other), vm.book(b.title).collections)
        assertEquals(listOf(other), vm.book(a.title).collections)

        // Deleted, keeping the books: they're no longer in it.
        vm.deleteCollections(listOf(other), deleteBooks = false)
        assertEquals("Deleted the collection “$other”. Its books are still in your library.", vm.said())
        listOf(a, b, c).forEach { assertTrue(vm.book(it.title).collections.isEmpty()) }

        // Deleted with its books: they go from the library.
        vm.addToCollection(listOf(a.id, c.id), shelf)
        vm.said()
        vm.deleteCollections(listOf(shelf), deleteBooks = true)
        assertEquals("Deleted the collection “$shelf” and its 2 books.", vm.said())
        val left = vm.library.books.value.map { it.title }
        assertTrue(a.title !in left && c.title !in left && b.title in left)
    }

    @Test
    fun theChangesAreSavedWithTheBooks() = runBlocking {
        val dir = File(app.filesDir, "collections-db-$tag")
        val lib = dev.kolib.app.library.Library(app, dir, "collections-$tag.db").apply { load() }
        val f = epub("Saved $tag")
        lib.import("saved.epub", { f.inputStream() }, BookSource.FILE)
        val id = lib.books.value.single().id
        val changed = lib.changeCollections { if (it.id == id) listOf(" Keep ", "keep", "Later") else null }
        assertEquals(1, changed.size)
        assertEquals(listOf("Keep", "Later"), lib.book(id)!!.collections)
        // Nothing to change: nothing saved.
        assertTrue(lib.changeCollections { it.collections }.isEmpty())
        val again = dev.kolib.app.library.Library(app, dir, "collections-$tag.db").apply { load() }
        assertEquals(listOf("Keep", "Later"), again.book(id)!!.collections)
    }

    @Test
    fun filesFromTheDeviceGoStraightIntoACollection() {
        val vm = LibraryViewModel(app)
        until("the library loads") { vm.library.loaded }
        val there = vm.add("There $tag")
        val into = "Into $tag"
        val fresh = epub("Fresh $tag")
        val old = epub("There $tag")
        vm.importUris(listOf(Uri.fromFile(fresh), Uri.fromFile(old)), into = into)
        until("both are in the collection") {
            vm.library.books.value.count { into in it.collections } == 2
        }
        assertEquals(listOf(into), vm.book("Fresh $tag").collections)
        // The one the library had already went into it, not added again.
        assertEquals(1, vm.library.books.value.count { it.title == there.title })
    }

    @Test
    fun deletingAsksWhetherTheBooksGoToo() {
        val inBoth = book("One", listOf("Shelf", "Other"))
        val inShelf = book("Two", listOf("shelf"))
        var deleted: Boolean? = null
        compose.setContent {
            AppSurface { DeleteCollectionsDialog(listOf("Shelf"), listOf(inBoth, inShelf, book("Three", listOf("Other"))), { deleted = it }, {}) }
        }
        compose.onNodeWithText("Delete the collection “Shelf”?").assertExists()
        compose.onNodeWithText("Its 2 books stay in your library, just not in this collection.").assertExists()
        compose.onNodeWithText("1 of them is in another collection too.").assertExists()
        compose.onNodeWithText("Do you want to delete the books from your library too?").assertExists()
        compose.onNodeWithTag("collection-delete-only").performClick()
        assertEquals(false, deleted)
        compose.onNodeWithTag("collection-delete-books").performClick()
        assertEquals(true, deleted)
    }

    @Test
    fun choosingACollectionOrANewOne() {
        var chosen: String? = null
        compose.setContent {
            AppSurface {
                ChooseCollectionDialog(
                    title = "Add to a collection",
                    names = listOf("Fantasy", "Wishlist"),
                    onKobo = setOf("fantasy"),
                    books = listOf(book("One", listOf("fantasy"))),
                    onChoose = { chosen = it },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("1 book · on your Kobo").assertExists()
        compose.onNodeWithTag("collection-choose").assertIsNotEnabled()
        compose.onNodeWithText("A new collection").performClick()
        compose.onNodeWithTag("collection-new-name").performTextInput("shortlist")
        compose.onNodeWithText("The Kobo keeps that name for itself. Try another.").assertExists()
        compose.onNodeWithTag("collection-choose").assertIsNotEnabled()
        compose.onNodeWithTag("collection-new-name").performTextReplacement("fantasy")
        compose.onNodeWithText("There's a collection called “Fantasy” already. The books go into it.").assertExists()
        compose.onNodeWithTag("collection-new-name").performTextReplacement("Summer")
        compose.onNodeWithTag("collection-choose").assertIsEnabled().performClick()
        assertEquals("Summer", chosen)
        compose.onNodeWithText("Fantasy").performClick()
        compose.onNodeWithTag("collection-choose").performClick()
        assertEquals("Fantasy", chosen)
    }

    @Test
    fun aNewCollectionNeedsItsNameAndABook() {
        var made: Pair<String, List<String>>? = null
        val books = listOf(book("Persuasion", emptyList()), book("Emma", emptyList()), book("Middlemarch", emptyList()))
        compose.setContent {
            AppSurface {
                NewCollectionWindow(books, app.libraryCovers, listOf("Austen"), onMake = { n, ids -> made = n to ids }, onDismiss = {})
            }
        }
        compose.onNodeWithText("Choose at least one").assertExists()
        compose.onNodeWithTag("collection-name").performTextInput("Classics")
        compose.onNodeWithTag("collection-make").assertIsNotEnabled()
        compose.onNodeWithText("Persuasion").performClick()
        compose.onNodeWithText("Emma").performClick()
        compose.onNodeWithText("2 chosen").assertExists()
        compose.onNodeWithTag("collection-make").assertIsEnabled().performClick()
        assertEquals("Classics", made!!.first)
        // A to Z, as they're shown.
        assertEquals(listOf(books[1].id, books[0].id), made!!.second)
    }

    @Test
    fun renamingToAnotherCollectionsNameSaysTheyBecomeOne() {
        var renamed: String? = null
        compose.setContent {
            AppSurface {
                RenameCollectionDialog("Sci-fi", listOf("Sci-fi", "Science fiction"), onKobo = emptySet(), onKoboBooks = 0, onRename = { renamed = it }, onDismiss = {})
            }
        }
        compose.onNodeWithTag("collection-rename").assertIsNotEnabled()
        compose.onNodeWithTag("collection-rename-name").performTextReplacement("science FICTION")
        compose.onNodeWithText("There's a collection called “Science fiction” already. The two become one.").assertExists()
        compose.onNodeWithTag("collection-rename").performClick()
        assertEquals("science FICTION", renamed)
    }

    private fun book(title: String, collections: List<String>) = LibraryBook(
        id = "$title-$tag",
        meta = dev.kolib.app.epub.BookMetadata(title = title, authors = listOf("Someone")),
        collections = collections,
        fileSize = 1,
        hasCover = false,
        coverVersion = 0,
        addedAt = 0,
        modifiedAt = 0,
        source = BookSource.FILE,
        originalName = null,
        koboPath = null,
    )
}
