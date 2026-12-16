package dev.kolib.app.ui.library

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.fake.FakeKobo
import dev.kolib.app.library.BookSource
import dev.kolib.app.library.Library
import dev.kolib.app.library.LibraryCovers
import dev.kolib.app.ui.MoreScreen
import dev.kolib.app.ui.theme.AppSurface
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Back up and restore is in More, just above Database backups, and in the library's three-dot menu, on a phone and on
 * a tablet.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class BackupPlacesTest {

    @get:Rule
    val compose = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun moreHasItJustAboveDatabaseBackups() {
        var opened = 0
        compose.setContent {
            AppSurface {
                MoreScreen(
                    version = "Version 3.7", onSettings = {}, onStats = {}, onLog = {}, onBackups = {}, onAbout = {},
                    onBackup = { opened++ }, backupDetail = "Everything in KoLib in one file",
                )
            }
        }
        val backup = compose.onNodeWithTag("more-backup").performScrollTo().fetchSemanticsNode().boundsInRoot
        val database = compose.onNodeWithTag("more-backups").fetchSemanticsNode().boundsInRoot
        assertTrue("Back up and restore is just above Database backups", backup.bottom <= database.top + 1f && database.top - backup.bottom < 2f)
        compose.onNodeWithText("Everything in KoLib in one file").assertExists()
        compose.onNodeWithTag("more-backup").performClick()
        assertEquals("the backup's window opens", 1, opened)
    }

    @Test
    fun moreLeavesItOutWhenItIsNotOffered() {
        compose.setContent {
            AppSurface { MoreScreen(version = "Version 3.7", onSettings = {}, onStats = {}, onLog = {}, onBackups = {}, onAbout = {}) }
        }
        compose.onNodeWithTag("more-backup").assertDoesNotExist()
    }

    @Test
    fun thePhonesLibraryMenuHasIt() {
        var opened = 0
        show { opened++ }
        compose.onAllNodesWithContentDescription("More options").onFirst().performClick()
        compose.onNodeWithText("Back up and restore").performClick()
        assertEquals("the backup's window opens", 1, opened)
    }

    @Test
    @Config(qualifiers = "w1200dp-h800dp-land-mdpi")
    fun theTabletsLibraryMenuHasIt() {
        var opened = 0
        show { opened++ }
        compose.onNodeWithTag("library-more").performClick()
        compose.onNodeWithTag("library-backup").performClick()
        assertEquals("the backup's window opens", 1, opened)
    }

    private fun show(onBackup: () -> Unit) {
        val name = "backup-places-" + UUID.randomUUID()
        val lib = runBlocking {
            Library(context, File(context.filesDir, name), "$name.db").apply {
                load()
                val f = FakeKobo.epub(File(context.cacheDir, "$name.epub"), FakeKobo.Book("The Iliad", "Homer", mime = "application/epub+zip"))
                import("The Iliad.epub", { f.inputStream() }, BookSource.FILE)
            }
        }
        val covers = LibraryCovers(lib)
        compose.setContent {
            AppSurface {
                LibraryScreen(
                    books = lib.books.value, covers = covers, browse = LibraryBrowseState(), job = null, koboConnected = false,
                    onAddFiles = {}, onAddFromKobo = {}, onShowJob = {}, onEditDetails = {}, onChangeCover = {}, onDelete = {}, onSend = {},
                    onBackup = onBackup,
                )
            }
        }
        compose.waitForIdle()
    }
}
