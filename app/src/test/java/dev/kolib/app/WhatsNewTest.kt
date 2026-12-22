package dev.kolib.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.epub.TestBooks
import dev.kolib.app.library.BookSource
import dev.kolib.app.ui.AppRoot
import dev.kolib.app.ui.WhatsNew
import dev.kolib.app.ui.theme.KoLibTheme
import dev.kolib.app.ui.tour.Tours
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

/** What's new: shown once after an update, before any tour, and again from More. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-port-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WhatsNewTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<KoLibApp>()
    private var due by mutableStateOf(true)
    private var seen by mutableStateOf(setOf(Tours.SAMPLES))
    private var told = 0
    private var opening by mutableStateOf(false)

    @Before
    fun setUp() {
        TestLanguage.apply()
        runBlocking {
            if (!app.library.loaded) app.library.load()
            val f = TestBooks.garden(File(app.cacheDir, "g-${UUID.randomUUID()}.epub"))
            app.library.import("garden.epub", { f.inputStream() }, BookSource.FILE)
        }
    }

    private fun show() {
        val vm = MainViewModel(app)
        val libraryVm = LibraryViewModel(app)
        compose.mainClock.autoAdvance = true
        compose.setContent {
            KoLibTheme {
                AppRoot(
                    vm, libraryVm, toursSeen = seen, onTourSeen = { seen = seen + it },
                    newsDue = due, onNewsSeen = { told++; due = false }, openingPlaying = opening,
                )
            }
        }
        settle()
    }

    private fun settle() {
        repeat(6) {
            compose.mainClock.advanceTimeBy(250)
            compose.waitForIdle()
        }
    }

    private fun showing(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun thisVersionHasNotes() {
        val notes = WhatsNew.notes(BuildConfig.VERSION_NAME)
        assertTrue("notes for ${BuildConfig.VERSION_NAME}", !notes.isNullOrEmpty())
        assertEquals(null, WhatsNew.notes("0.1"))
    }

    /** 3.5.1 has 3.5's notes, and says so: someone coming from 3.5 has seen them, and the reading setup too. */
    @Test
    fun the351NotesSayTheyCameIn35() {
        assertTrue(WhatsNew.seenBefore("3.5.1") != null && WhatsNew.seenBefore("3.5.1 preview") != null)
        assertTrue(WhatsNew.setupSeenBefore("3.5.1") != null)
        assertEquals(null, WhatsNew.seenBefore("3.5"))
        assertEquals(null, WhatsNew.setupSeenBefore("3.5"))
    }

    /** 3.6.1's notes are its own: syncing, and nothing of 3.6's. */
    @Test
    fun the361NotesAreOnlyItsOwn() {
        val notes = WhatsNew.notes("3.6.1")!!.map { it.title }
        assertEquals(
            listOf("Sync brings your edits over", "Sync one book", "Your Kobo and reading stats too", "Syncs after you use your Kobo").map { dev.kolib.app.tr(it) },
            notes,
        )
        assertTrue(notes.none { it in WhatsNew.notes("3.6")!!.map { n -> n.title } })
        assertEquals(null, WhatsNew.seenBefore("3.6.1"))
    }

    /** 3.6.2's notes: the top bar, covers, leaving a book, and copied sections. */
    @Test
    fun the362NotesAreItsOwn() {
        val notes = WhatsNew.notes("3.6.2")!!.map { it.title }
        assertEquals(
            listOf("A new top bar", "Covers that fill the screen", "Leaving a book", "Copied sections sync").map { dev.kolib.app.tr(it) },
            notes,
        )
        assertTrue(notes.none { it in WhatsNew.notes("3.6.1")!!.map { n -> n.title } })
        assertEquals(null, WhatsNew.seenBefore("3.6.2"))
    }

    /** 3.7's notes are its own. */
    @Test
    fun the37NotesAreItsOwn() {
        val notes = WhatsNew.notes("3.7")!!.map { it.title }
        assertTrue(notes.isNotEmpty())
        assertTrue(dev.kolib.app.tr("Back up everything") in notes)
        assertTrue(dev.kolib.app.tr("Offline dictionaries") in notes)
        assertEquals(notes, WhatsNew.notes("3.7-preview-1")!!.map { it.title })
        assertTrue(notes.none { it in WhatsNew.notes("3.6.2")!!.map { n -> n.title } })
        assertEquals(null, WhatsNew.seenBefore("3.7"))
        assertEquals(null, WhatsNew.notes("4.0"))
    }

    /** 3.7.1's notes: its own two about collections first, then 3.7's, and it says which are new. */
    @Test
    fun the371NotesAreItsOwnThen37s() {
        val notes = WhatsNew.notes("3.7.1")!!.map { it.title }
        val of37 = WhatsNew.notes("3.7")!!.map { it.title }
        assertEquals(
            listOf("Rename and delete collections", "Add books to collections").map { dev.kolib.app.tr(it) },
            notes.take(2),
        )
        assertEquals(of37, notes.drop(2))
        assertTrue(notes.take(2).none { it in of37 })
        assertTrue(WhatsNew.seenBefore("3.7.1") != null)
        assertEquals(null, WhatsNew.setupSeenBefore("3.7.1"))
    }

    /** 3.7.2's notes: its own about where books are stored first, then 3.7.1's (and so 3.7's), and it says which is new. */
    @Test
    fun the372NotesAreItsOwnThen371s() {
        val notes = WhatsNew.notes("3.7.2")!!.map { it.title }
        val of371 = WhatsNew.notes("3.7.1")!!.map { it.title }
        assertEquals(dev.kolib.app.tr("Choose where your books are stored"), notes.first())
        assertEquals(of371, notes.drop(1))
        assertTrue(notes.first() !in of371)
        assertTrue(WhatsNew.seenBefore("3.7.2") != null)
        assertEquals(null, WhatsNew.setupSeenBefore("3.7.2"))
    }

    /** 3.8's notes: its own about Read ahead and the AI's descriptions first, then 3.7.2's (and so 3.7.1's and 3.7's). */
    @Test
    fun the38NotesAreItsOwnThen372s() {
        val notes = WhatsNew.notes("3.8")!!.map { it.title }
        val of372 = WhatsNew.notes("3.7.2")!!.map { it.title }
        assertEquals(listOf(dev.kolib.app.tr("Read ahead"), dev.kolib.app.tr("Descriptions written by the AI")), notes.take(2))
        assertEquals(of372, notes.drop(2))
        assertTrue(notes.take(2).none { it in of372 })
        assertTrue(WhatsNew.seenBefore("3.8") != null)
        assertEquals(null, WhatsNew.setupSeenBefore("3.8"))
    }

    /**
     * 3.8.6's notes: only what changed since 3.8, the last version put out. Its own about the AI chip and updates first,
     * then 3.8.5's, which wasn't put out on its own; nothing from 3.8 or before, and no word of 3.8.5.
     */
    @Test
    fun the386NotesAreOnlyWhatChangedSince38() {
        val notes = WhatsNew.notes("3.8.6")!!
        val titles = notes.map { it.title }
        val of38 = WhatsNew.notes("3.8")!!.map { it.title }
        val of385 = WhatsNew.notes("3.8.5")!!.map { it.title }
        assertEquals(listOf(dev.kolib.app.tr("The AI chip keeps working"), dev.kolib.app.tr("Updates open Android's installer")), titles.take(2))
        assertEquals(of385.filter { it !in of38 }, titles.drop(2))
        assertTrue(titles.none { it in of38 })
        assertTrue(notes.none { "3.8.5" in it.title || "3.8.5" in it.text })
        assertEquals(null, WhatsNew.seenBefore("3.8.6"))
        assertEquals(null, WhatsNew.setupSeenBefore("3.8.6"))
    }

    /** The first thing it says is that the layout's been reworked. */
    @Test
    fun theReworkedLayoutComesFirst() {
        assertEquals(dev.kolib.app.tr("A simpler layout"), WhatsNew.notes("3.5")!!.first().title)
        // 3.5.1 has 3.5's notes: someone updating to it from an earlier KoLib hasn't seen them.
        assertEquals(WhatsNew.notes("3.5")!!.map { it.title }, WhatsNew.notes("3.5.1")!!.map { it.title })
    }

    /** While the opening animation plays, it waits (and so do the tours); once it's done, it shows. */
    @Test
    fun itWaitsForTheOpeningAnimation() {
        opening = true
        show()
        assertTrue(!showing("whats-new"))
        assertTrue(!showing("tour"))
        opening = false
        settle()
        assertTrue(showing("whats-new"))
    }

    @Test
    fun afterAnUpdateItShowsOnceAndTheToursWaitForIt() {
        show()
        assertTrue(showing("whats-new"))
        assertTrue("no tour under it", !showing("tour"))
        // This version's notes came in 3.5 (or it is 3.5): it says so, or doesn't.
        assertEquals(WhatsNew.seenBefore(BuildConfig.VERSION_NAME) != null, showing("whats-new-seen-before"))
        compose.onNodeWithTag("whats-new-done").performClick()
        settle()
        assertEquals(1, told)
        assertTrue(!showing("whats-new"))
        if (WhatsNew.suggestsReadingSetup(BuildConfig.VERSION_NAME)) {
            // The reader changed in this update: going through the reading setup again is suggested, before any tour.
            assertTrue(showing("reader-changed"))
            assertEquals(WhatsNew.setupSeenBefore(BuildConfig.VERSION_NAME) != null, showing("reader-changed-seen-before"))
            assertTrue("no tour under it", !showing("tour"))
            compose.onNodeWithTag("reader-changed-later").performClick()
            settle()
        }
        assertTrue(!showing("reader-changed"))
        // The library's tour, now.
        assertTrue(showing("tour"))
    }

    /** After the update's What's new, the reading setup is a tap away. */
    @Test
    fun afterTheUpdateTheReadingSetupIsSuggested() {
        assertTrue(WhatsNew.suggestsReadingSetup("3.5") && WhatsNew.suggestsReadingSetup("3.5 preview"))
        assertTrue(WhatsNew.suggestsReadingSetup("3.5.1") && WhatsNew.suggestsReadingSetup("3.5.1 preview"))
        assertTrue(!WhatsNew.suggestsReadingSetup("3.6"))
        // Only where this version's update changed the reader.
        assumeTrue(WhatsNew.suggestsReadingSetup(BuildConfig.VERSION_NAME))
        show()
        compose.onNodeWithTag("whats-new-done").performClick()
        settle()
        compose.onNodeWithTag("reader-changed-setup").performClick()
        settle()
        assertTrue(!showing("reader-changed"))
        assertTrue("the reading setup", showing("setup-card"))
    }

    @Test
    fun withoutAnUpdateItIsntShownButMoreHasIt() {
        assumeTrue(TestLanguage.code == null)
        due = false
        seen = setOf(Tours.SAMPLES, Tours.LIBRARY)
        show()
        assertTrue(!showing("whats-new"))
        compose.onNodeWithTag("nav-more").performClick()
        settle()
        compose.onNodeWithTag("more-whats-new").performClick()
        settle()
        assertTrue(showing("whats-new"))
        compose.onNodeWithText("What's new in KoLib ${BuildConfig.VERSION_NAME}").assertExists()
        compose.onNodeWithTag("whats-new-done").performClick()
        settle()
        assertTrue(!showing("whats-new"))
        assertTrue("only after an update", !showing("reader-changed"))
        assertEquals("nothing to remember", 0, told)
    }
}
