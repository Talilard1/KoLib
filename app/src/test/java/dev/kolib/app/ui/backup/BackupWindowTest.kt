package dev.kolib.app.ui.backup

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.KoLibApp
import dev.kolib.app.backup.FullBackups
import dev.kolib.app.ui.theme.AppSurface
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Opened from the library, the backup window is a popup, as Send to Kobo is; from More, a screen of its own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class BackupWindowTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<KoLibApp>()
    private val backups get() = FullBackups.of(app)

    @After
    fun close() {
        backups.windowOpen.value = false
    }

    @Test
    fun fromTheLibraryItIsAPopup() {
        backups.openWindow(popup = true)
        compose.setContent { AppSurface { BackupHost() } }
        compose.waitForIdle()
        compose.onNodeWithTag("backup-popup").assertExists()
        compose.onNodeWithTag("backup-window").assertDoesNotExist()
        compose.onNodeWithText("Back up and restore").assertExists()
        compose.onNodeWithTag("backup-start").assertExists()
        compose.onNodeWithTag("backup-restore").assertExists()

        compose.onNodeWithTag("backup-close").performClick()
        compose.waitForIdle()
        assertFalse(backups.windowOpen.value)
        compose.onNodeWithTag("backup-popup").assertDoesNotExist()
    }

    @Test
    fun fromMoreItIsAScreenOfItsOwn() {
        backups.openWindow(popup = false)
        compose.setContent { AppSurface { BackupHost() } }
        compose.waitForIdle()
        compose.onNodeWithTag("backup-window").assertExists()
        compose.onNodeWithTag("backup-popup").assertDoesNotExist()
        compose.onNodeWithTag("backup-start").assertExists()
    }
}
