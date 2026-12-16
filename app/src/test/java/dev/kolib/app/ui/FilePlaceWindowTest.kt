package dev.kolib.app.ui

import android.content.Context
import android.provider.DocumentsContract
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kolib.app.KoLibApp
import dev.kolib.app.TestLanguage
import dev.kolib.app.storage.FilePlaces
import dev.kolib.app.ui.theme.AppSurface
import dev.kolib.app.ui.theme.ThemeChoice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowEnvironment
import java.io.File

/** Choosing where KoLib stores the books: from Settings and Storage, a window with the phone, the SD card or a folder. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class FilePlaceWindowTest {
    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<KoLibApp>()
    private val shots = TestLanguage.folder("build/outputs/roborazzi")

    @Before
    fun setUp() {
        app.getSharedPreferences("file_place", Context.MODE_PRIVATE).edit().clear().commit()
        FilePlaces.forget()
    }

    @After
    fun tearDown() {
        ShadowEnvironment.setIsExternalStorageManager(false)
        File(app.filesDir, "library/b1").deleteRecursively()
        FilePlaces.forget()
    }

    @Test
    fun itShowsTheThreePlacesWithThePhoneInUse() {
        compose.setContent { AppSurface { FilePlaceWindow(onBack = {}) } }
        compose.waitForIdle()
        compose.onNodeWithTag("file-place-window").assertExists()
        compose.onNodeWithTag("file-place-phone").assertExists()
        compose.onNodeWithTag("file-place-card").assertExists()
        compose.onNodeWithTag("file-place-folder").assertExists()
        compose.onNodeWithText("In use").assertExists()
        compose.onNodeWithText("There's no SD card in this device.").assertExists()
        compose.onNodeWithTag("file-place-choose").assertExists()
        // With no books folder chosen, there's none to offer.
        compose.onNodeWithTag("file-place-books-folder").assertDoesNotExist()
        compose.onRoot().captureRoboImage("$shots/90_where_books_are_stored.png")
    }

    @Test
    fun theBooksFolderAsksForAccessThenToMoveTheBooks() {
        File(app.filesDir, "library/b1/book.epub").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(50_000) { 1 }) }
        val books = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Books")
        compose.setContent { AppSurface { FilePlaceWindow(onBack = {}, booksFolder = books) } }
        compose.waitForIdle()

        compose.onNodeWithTag("file-place-books-folder").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Let KoLib use folders?").assertExists()
        compose.onNodeWithTag("file-place-access").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        ShadowEnvironment.setIsExternalStorageManager(true)
        compose.onNodeWithTag("file-place-books-folder").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Move your books?").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("file-place-move").assertExists()
        compose.onRoot().captureRoboImage("$shots/91_move_your_books.png")
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Move your books?").assertDoesNotExist()
        // Nothing was changed.
        assertEquals(dev.kolib.app.storage.FilePlace.PHONE, FilePlaces.place(app))
    }

    @Test
    fun settingsAndStorageOpenIt() {
        var opened = 0
        compose.setContent {
            AppSurface {
                LookDialog(current = ThemeChoice.SYSTEM, onPick = {}, onDismiss = {}, filePlace = filePlaceName(app), onFilePlace = { opened++ })
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Phone storage").assertExists()
        compose.onNodeWithTag("settings-file-place").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, opened)
    }

    @Test
    fun storageSaysWhereTheyAreAndOpensIt() {
        var opened = 0
        val use = dev.kolib.app.StorageUse(listOf(dev.kolib.app.StorageUse.Kind.BOOKS to 3_000_000L), total = 100_000_000L, free = 40_000_000L)
        compose.setContent { AppSurface { StorageScreen(onBack = {}, measure = { use }, onFilePlace = { opened++ }) } }
        compose.waitForIdle()
        compose.onNodeWithText("Where your books are stored").assertExists()
        compose.onNodeWithText("Phone storage", substring = true).assertExists()
        compose.onNodeWithTag("storage-file-place-change").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, opened)
    }
}
