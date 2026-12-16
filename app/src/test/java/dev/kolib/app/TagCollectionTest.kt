package dev.kolib.app

import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.fake.FakeKobo
import dev.kolib.app.library.BookSource
import dev.kolib.app.ui.library.TagPickerDialog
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
 * A tag made into a collection: every book with the tag (in any capitals) goes in a collection of its name, joining
 * one the library has already, and the tag list's button for it asks first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TagCollectionTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<KoLibApp>()

    private fun until(what: String, seconds: Int = 30, done: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val end = System.currentTimeMillis() + seconds * 1000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Still waiting after $seconds s: $what" }
            main.idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    @Test
    fun aTagsBooksGoInACollectionOfItsName() {
        val root = File(app.cacheDir, "tag-collection-" + UUID.randomUUID()).apply { mkdirs() }
        val vm = LibraryViewModel(app)
        fun add(title: String, tags: List<String>) = runBlocking {
            val f = FakeKobo.epub(File(root, "$title.epub"), FakeKobo.Book(title, "Someone", mime = "application/epub+zip", tags = tags))
            vm.library.import("$title.epub", { f.inputStream() }, BookSource.FILE)
        }
        add("Dune", listOf("Science Fiction", "Classic"))
        add("Hyperion", listOf("science fiction"))
        add("Emma", listOf("Classic"))
        until("the books are in") { vm.library.books.value.count { it.title in setOf("Dune", "Hyperion", "Emma") } == 3 }
        // The library has the collection already, in other capitals: the books join it.
        val emma = vm.library.books.value.first { it.title == "Emma" }
        runBlocking { vm.library.updateDetails(emma.id, emma.meta, listOf("SCIENCE FICTION"), unchanged = true) }

        vm.collectionFromTag("Science Fiction")
        until("the collection is made") { vm.message.value != null }
        assertEquals("Put 2 books in the collection “SCIENCE FICTION”.", vm.message.value)
        assertTrue(vm.library.books.value.filter { it.title == "Dune" || it.title == "Hyperion" }.all { "SCIENCE FICTION" in it.collections })
        val dune = vm.library.books.value.first { it.title == "Dune" }
        assertEquals("Tags don't change", listOf("Science Fiction", "Classic"), dune.meta.tags)

        // Again: nothing to add.
        vm.consumeMessage()
        vm.collectionFromTag("science fiction")
        until("it says so") { vm.message.value != null }
        assertEquals("Every book tagged “science fiction” is in that collection already.", vm.message.value)
    }

    @Test
    fun theTagListsButtonAsksFirst() {
        var made: String? = null
        compose.setContent {
            AppSurface {
                TagPickerDialog(
                    tags = listOf("Fantasy" to 12, "Horror" to 3),
                    chosen = emptySet(),
                    matchAll = false,
                    onApply = { _, _ -> },
                    onDismiss = {},
                    onMakeCollection = { made = it },
                )
            }
        }
        compose.onNodeWithTag("tag-collection-Fantasy").performClick()
        compose.onNodeWithText("Make a collection called “Fantasy”?").assertExists()
        compose.onNodeWithText("Puts 12 books tagged “Fantasy” in a collection with the same name.").assertExists()
        assertEquals(null, made)
        compose.onNodeWithTag("tag-collection-make").performClick()
        compose.waitForIdle()
        assertEquals("Fantasy", made)
    }
}
