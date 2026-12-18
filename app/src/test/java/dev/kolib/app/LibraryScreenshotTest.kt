package dev.kolib.app

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.performScrollTo
import dev.kolib.app.ui.AppRoot
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.onAllNodesWithTag
import dev.kolib.app.ui.library.DuplicatesDialog
import dev.kolib.app.ui.library.ExportDialog
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.kolib.app.epub.BookAssembly
import dev.kolib.app.ui.library.SplitBookDialog
import dev.kolib.app.ui.library.MergeDialog
import dev.kolib.app.ui.library.NewBookDialog
import dev.kolib.app.fake.FakeDocumentsProvider
import dev.kolib.app.fake.FakeKobo
import dev.kolib.app.kobo.KoboRepository
import dev.kolib.app.library.Library
import dev.kolib.app.library.LibraryBook
import dev.kolib.app.library.LibraryCovers
import dev.kolib.app.reader.ReadHere
import dev.kolib.app.ui.AppFrame
import dev.kolib.app.ui.Section
import dev.kolib.app.ui.cover.CoverEditorScreen
import dev.kolib.app.ui.cover.CoverRendering
import dev.kolib.app.ui.edit.DescriptionEditor
import dev.kolib.app.ui.edit.EditDetailsScreen
import dev.kolib.app.ui.edit.EditSuggestions
import dev.kolib.app.kobo.SendFormat
import dev.kolib.app.ui.cover.CoverColors
import dev.kolib.app.ui.cover.CoverDesign
import dev.kolib.app.ui.cover.CoverGenerator
import dev.kolib.app.ui.cover.CoverGeneratorScreen
import dev.kolib.app.ui.cover.CoverStyle
import dev.kolib.app.ui.cover.CoverText
import dev.kolib.app.ui.library.JobDialog
import dev.kolib.app.ui.library.SearchHelpDialog
import dev.kolib.app.ui.library.SendDialog
import dev.kolib.app.ui.library.TagPickerDialog
import dev.kolib.app.ui.library.LibraryBrowseState
import dev.kolib.app.ui.library.LibraryScreen
import dev.kolib.app.ui.library.LibrarySort
import dev.kolib.app.ui.theme.AppSurface
import dev.kolib.app.ui.theme.KoLibTheme
import dev.kolib.app.ui.theme.ThemeChoice
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID
import dev.kolib.app.kobo.KoboBook
import dev.kolib.app.ui.LookDialog
import dev.kolib.app.ui.AboutScreen
import dev.kolib.app.ui.LicenceText
import dev.kolib.app.ui.Notices

private const val LANDSCAPE = "w1280dp-h800dp-land-mdpi"
private const val PORTRAIT = "w800dp-h1280dp-port-mdpi"
private const val LANDSCAPE_NIGHT = "w1280dp-h800dp-land-night-mdpi"
private const val PHONE = "w411dp-h891dp-port-mdpi"

/** The library, the details editor and the cover editor, at a 2560 x 1600 tablet's size. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryScreenshotTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @get:Rule
    val compose = createComposeRule()

    @Before
    fun inLanguage() = TestLanguage.apply()

    private fun shot(name: String, theme: ThemeChoice = ThemeChoice.SYSTEM, act: (() -> Unit)? = null, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { AppSurface(theme) { content() } }
        compose.mainClock.advanceTimeBy(1_000)
        val path = "${TestLanguage.folder("build/outputs/roborazzi")}/$name.png"
        if (act == null) {
            compose.onRoot().captureRoboImage(path)
        } else {
            act()
            compose.mainClock.advanceTimeBy(1_000)
            // Whatever it opened, dialogs included.
            captureScreenRoboImage(path)
        }
    }

    /** The fake Kobo the library was filled from, for its reading progress. */
    private var koboBooks: Map<String, KoboBook> = emptyMap()

    /** A library filled from the fake Kobo, with fuller details on The Histories. */
    private fun library(): Pair<Library, LibraryCovers> = runBlocking {
        val drive = File(context.cacheDir, "shots-kobo").also { FakeKobo.create(it) }
        val session = KoboRepository(context).connect(FakeDocumentsProvider.install(drive)) {}
        koboBooks = session.snapshot.booksById
        val lib = Library(context, File(context.filesDir, "shots-" + UUID.randomUUID()), null)
        lib.load()
        lib.rememberKoboCollections(session.snapshot.collections.map { it.name })
        for (b in session.snapshot.books.filter { it.isSideloaded }) lib.importFromKobo(session, b)
        val h = lib.books.value.first { it.title == "The Histories" }
        lib.updateDetails(
            h.id,
            h.meta.copy(
                tags = listOf("Ancient Greece", "History"),
                publisher = "Penguin Classics",
                published = "2003-02-27",
                rating = 8,
                isbn = "9780140449082",
                description = "<p>Herodotus' account of the wars between Greece and Persia, and of the peoples and places " +
                    "around them, is the <b>first great work of history</b> in the West.</p><p>Translated by Aubrey de Sélincourt.</p>",
            ),
            h.collections,
        )
        val covers = LibraryCovers(lib)
        for (b in lib.books.value) {
            covers.load(b, false, 300)
            covers.load(b, true, 600)
        }
        lib to covers
    }

    private fun Library.titled(title: String): LibraryBook = books.value.first { it.title == title }

    private fun libraryScreen(
        name: String,
        empty: Boolean = false,
        importing: JobProgress? = null,
        theme: ThemeChoice = ThemeChoice.SYSTEM,
        continueFromKobo: Boolean = false,
        /** A phone or tablet is paired, so books can be sent to it. */
        linked: Boolean = false,
        koboNotice: dev.kolib.app.ui.KoboNotice? = null,
        transfers: List<dev.kolib.app.link.Transfer> = emptyList(),
        /** Drawn over the library (a dialog). */
        over: (@Composable () -> Unit)? = null,
        /** Every book part-read in the app's reader, so Continue reading has more than fit across. */
        readingMany: Boolean = false,
        /** How the top looks (Modern unless said). */
        top: dev.kolib.app.ui.components.TopBarLook = dev.kolib.app.ui.components.TopBarLook(),
        act: (() -> Unit)? = null,
        configure: LibraryBrowseState.(Library) -> Unit = {},
    ) {
        val (lib, covers) = library()
        val browse = LibraryBrowseState().apply { configure(lib) }
        shot(name, theme, act) {
            AppFrame(Section.LIBRARY, {}, koboConnected = true, onNarrow = {}) {
                androidx.compose.runtime.CompositionLocalProvider(
                    dev.kolib.app.ui.link.LocalLinkActions provides if (linked) dev.kolib.app.ui.link.LinkActions(syncBook = { synced += it }) {} else null,
                    dev.kolib.app.ui.components.LocalTopBarLook provides top,
                ) {
                LibraryScreen(
                    books = if (empty) emptyList() else lib.books.value,
                    covers = covers,
                    browse = browse,
                    job = importing,
                    koboConnected = !empty,
                    onAddFiles = {}, onAddFromKobo = {}, onShowJob = {}, onEditDetails = {}, onChangeCover = {}, onDelete = {}, onSend = {},
                    onKobo = if (empty) emptyMap() else koboBooks,
                    koboLive = true,
                    // Some books part-read in the app's reader.
                    readingHere = when {
                        empty -> emptyMap()
                        readingMany -> lib.books.value.withIndex().associate { (i, b) -> b.id to ReadHere(0.2f + i * 0.03f, 1_794_400_000_000L - i * 60_000L) }
                        else -> mapOf(
                            lib.titled("The Histories").id to ReadHere(0.42f, 1_794_400_000_000L),
                            lib.titled("Dracula").id to ReadHere(0.08f, 1_794_300_000_000L),
                            lib.titled("Meditations").id to ReadHere(1f, 1_794_200_000_000L, finished = true),
                        )
                    },
                    onContinueFromKobo = if (continueFromKobo) ({ _, _ -> }) else null,
                    koboNotice = koboNotice,
                    transfers = transfers,
                )
                }
            }
            over?.invoke()
        }
    }

    // ---- books on their way to another device: the Devices screen's progress bars, in the library -----

    private val sending = listOf(dev.kolib.app.link.Transfer(1, "Tablet", "The Histories", outgoing = true, done = 620_000, total = 1_000_000, item = 2, items = 5))

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun librarySendingToADevice() = libraryScreen("library_sending_to_device", transfers = sending, act = {
        compose.onNodeWithTag("transfer-strip").assertIsDisplayed()
        // The second of five, 62% through it: a little over a quarter of the way through them all.
        compose.onNodeWithText("32%").assertIsDisplayed()
    })

    @Test
    @Config(qualifiers = PHONE)
    fun librarySendingToADevicePhone() = libraryScreen("library_sending_to_device_phone", transfers = sending, act = {
        compose.onNodeWithTag("transfer-strip").assertIsDisplayed()
    })

    @Test
    @Config(qualifiers = PHONE)
    fun aBookPageWhileItsSentToADevice() = libraryScreen("library_sending_phone_book", transfers = sending, act = {
        compose.onNodeWithTag("transfer-strip").assertIsDisplayed()
    }) { selectedId = it.titled("The Histories").id }

    // ---- the Kobo's notices at the top, and another app taking over when it connects ------------------

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun libraryKoboSafeToUnplug() = libraryScreen("library_kobo_safe_to_unplug", koboNotice = dev.kolib.app.ui.KoboNotice.SAFE_TO_UNPLUG) {
        selectedId = it.titled("The Histories").id
    }

    @Test
    @Config(qualifiers = PORTRAIT)
    fun libraryKoboUnplugged() = libraryScreen("library_kobo_unplugged", koboNotice = dev.kolib.app.ui.KoboNotice.UNPLUGGED)

    @Test
    @Config(qualifiers = PHONE)
    fun libraryKoboOpeningPhone() = libraryScreen("library_kobo_opening_phone", koboNotice = dev.kolib.app.ui.KoboNotice.OPENING)

    @Test
    @Config(qualifiers = PHONE)
    fun libraryKoboSafeToUnplugPhoneBook() = libraryScreen("library_kobo_safe_phone_book", koboNotice = dev.kolib.app.ui.KoboNotice.SAFE_TO_UNPLUG) {
        selectedId = it.titled("Dracula").id
    }

    @Test
    @Config(qualifiers = PHONE)
    fun anotherAppTookOverPhone() = libraryScreen("kobo_takeover_one_phone", act = {}, over = {
        // (A made-up app: in the app, the name is that of whichever installed app Android may open for the Kobo.)
        dev.kolib.app.ui.KoboTakeoverDialog(listOf(dev.kolib.app.kobo.UsbApp("Acme Files", "com.example.acmefiles"))) {}
    })

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun otherAppsCouldTakeOver() = libraryScreen("kobo_takeover_several", act = {}, over = {
        dev.kolib.app.ui.KoboTakeoverDialog(
            listOf(
                dev.kolib.app.kobo.UsbApp("Acme Files", "com.example.acmefiles"),
                dev.kolib.app.kobo.UsbApp("Drive Browser", "com.example.drivebrowser"),
            ),
        ) {}
    })

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun libraryGrid() = libraryScreen("18_library_grid_landscape") { selectedId = it.titled("The Histories").id }

    @Test
    @Config(qualifiers = PORTRAIT)
    fun libraryListPortrait() = libraryScreen("19_library_list_portrait") {
        mode = dev.kolib.app.ui.components.ShelfMode.LIST
        sort = LibrarySort.AUTHOR
    }

    @Test
    @Config(qualifiers = LANDSCAPE_NIGHT)
    fun libraryDark() = libraryScreen("20_library_dark") {
        collection = "Sherlock Holmes"
        selectedId = it.titled("The Sign of the Four").id
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun libraryEmpty() = libraryScreen("21_library_empty", empty = true)

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun libraryCollections() = libraryScreen("21b_library_collections") {
        tab = 1
        collectionKey = "sherlock holmes"
    }

    /** A book tapped in a collection opens on the right; the collections and the collection's books stay where they are. */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun libraryCollectionBook() = libraryScreen("21c_library_collection_book") {
        tab = 1
        collectionKey = "sherlock holmes"
        collectionBookId = it.titled("The Sign of the Four").id
    }

    /**
     * The tabs can be swiped between, as tabs elsewhere in the app can: from the books to the collections. (Along the
     * shelf: a swipe along the Continue reading row scrolls the row.)
     */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun librarySwipedToCollections() {
        var browse: LibraryBrowseState? = null
        libraryScreen("21f_library_swiped_to_collections", act = {
            compose.onRoot().performTouchInput {
                swipe(androidx.compose.ui.geometry.Offset(width * 0.85f, height * 0.8f), androidx.compose.ui.geometry.Offset(width * 0.25f, height * 0.8f), 200)
            }
            compose.mainClock.advanceTimeBy(2_000)
        }) { browse = this }
        assertEquals(1, browse!!.tab)
    }

    /** On a phone too, and choosing books brings the Books tab back. */
    @Test
    @Config(qualifiers = PHONE)
    fun librarySwipedToCollectionsPhone() {
        var browse: LibraryBrowseState? = null
        libraryScreen("22e_library_swiped_to_collections_phone", act = {
            compose.onRoot().performTouchInput { swipe(androidx.compose.ui.geometry.Offset(width * 0.9f, height * 0.6f), androidx.compose.ui.geometry.Offset(width * 0.1f, height * 0.6f), 300) }
            compose.mainClock.advanceTimeBy(2_000)
        }) { browse = this }
        assertEquals(1, browse!!.tab)
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { browse!!.selecting = true }
        compose.waitForIdle()
        assertEquals(0, browse!!.tab)
    }

    /** Standing up: the collections stay down the left, the first open beside them until another is tapped. */
    @Test
    @Config(qualifiers = PORTRAIT)
    fun libraryCollectionsPortrait() = libraryScreen("21d_library_collections_portrait") { tab = 1 }

    /** And a book takes its collection's place there, with a way back to it. */
    @Test
    @Config(qualifiers = PORTRAIT)
    fun libraryCollectionBookPortrait() = libraryScreen("21e_library_collection_book_portrait") {
        tab = 1
        collectionKey = "sherlock holmes"
        collectionBookId = it.titled("The Sign of the Four").id
    }

    @Test
    @Config(qualifiers = PHONE)
    fun libraryCollectionsPhone() = libraryScreen("22b_library_collections_phone") { tab = 1 }

    @Test
    @Config(qualifiers = PHONE)
    fun libraryCollectionPhone() = libraryScreen("22c_library_collection_phone") {
        tab = 1
        collectionKey = "sherlock holmes"
    }

    /**
     * A collection's books can be filtered and sorted, as the Books tab's can: from the button at the top, with the
     * Collections tab showing. Its filters are its own: nothing matching, the line over them says so, with a way back.
     */
    @Test
    @Config(qualifiers = PHONE)
    fun aCollectionsBooksAreFilteredAndSortedPhone() {
        var browse: LibraryBrowseState? = null
        libraryScreen("22f_library_collection_filtered_phone", act = {
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            // Every book came from the Kobo: none of them isn't on it.
            compose.onNodeWithText(tr("No matching books")).assertIsDisplayed()
            compose.onNodeWithTag("shelf-line").assertIsDisplayed()
            compose.onNodeWithTag("shelf-clear").performClick()
            compose.waitForIdle()
            compose.onNodeWithText(tr("No matching books")).assertDoesNotExist()
            compose.onNodeWithTag("shelf-line").assertDoesNotExist()
            // Filter, Sort and Display, from the one button.
            compose.onNodeWithTag("display-button").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("display-tab-filter").assertIsDisplayed()
            compose.onNodeWithTag("display-tab-sort").performClick()
            compose.waitForIdle()
            compose.onNodeWithText(LibrarySort.AUTHOR.label).performClick()
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
        }) {
            browse = this
            tab = 1
            collectionKey = "sherlock holmes"
            collectionFilter = dev.kolib.app.ui.library.LibraryFilter.NOT_ON_KOBO
        }
        assertEquals(dev.kolib.app.ui.library.LibraryFilter.ALL, browse!!.collectionFilter)
        assertEquals(LibrarySort.AUTHOR, browse!!.sort)
        // The Books tab's filters are left as they were.
        assertEquals(dev.kolib.app.ui.library.LibraryFilter.ALL, browse!!.filter)
    }

    /** On a tablet, from the button over the collection's books. */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun aCollectionsBooksAreFilteredAndSorted() = libraryScreen("21g_library_collection_filters", act = {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("display-button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("display-tab-filter").assertIsDisplayed()
        compose.onNodeWithTag("display-tab-sort").assertIsDisplayed()
        // A collection's filters don't include which collection.
        compose.onNodeWithText(tr("Collection and tags")).assertDoesNotExist()
        compose.mainClock.autoAdvance = false
    }) {
        tab = 1
        collectionKey = "sherlock holmes"
    }

    /**
     * A collection's books can be chosen, as the Books tab's can (Choose, or hold one), with the same things to do with
     * them along the foot; and the whole collection can be edited at once.
     */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun aCollectionsBooksAreChosen() = choosingInACollection("21h_library_collection_choosing")

    @Test
    @Config(qualifiers = PHONE)
    fun aCollectionsBooksAreChosenPhone() = choosingInACollection("22g_library_collection_choosing_phone")

    private fun choosingInACollection(name: String) {
        var browse: LibraryBrowseState? = null
        var edited: List<String>? = null
        var holmes: List<String> = emptyList()
        libraryScreen(name, act = {
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            compose.onNodeWithTag("collection-edit-all").performClick()
            compose.waitForIdle()
            assertEquals(holmes.toSet(), edited.orEmpty().toSet())
            compose.onNodeWithTag("collection-choose-books").performClick()
            compose.waitForIdle()
            assertTrue(browse!!.shelfPicking)
            compose.runOnIdle { holmes.take(2).forEach { browse!!.toggleShelfPick(it) } }
            compose.waitForIdle()
            compose.onNodeWithText(tr("{0} books selected", 2)).assertExists()
            // While choosing, the bar for chosen books takes the place of the buttons over them.
            compose.onNodeWithTag("collection-choose-books").assertDoesNotExist()
            compose.mainClock.autoAdvance = false
        }) { lib ->
            browse = this
            tab = 1
            collectionKey = "sherlock holmes"
            holmes = lib.books.value.filter { b -> b.collections.any { it.equals("Sherlock Holmes", ignoreCase = true) } }.map { it.id }
            editMany = { edited = it }
        }
        assertEquals(2, browse!!.shelfPicked.size)
        // Back lets them go.
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { browse!!.stopShelfPicking() }
        compose.waitForIdle()
        compose.onNodeWithTag("collection-choose-books").assertExists()
    }

    @Test
    @Config(qualifiers = PHONE)
    fun libraryCollectionBookPhone() = libraryScreen("22d_library_collection_book_phone") {
        tab = 1
        collectionKey = "sherlock holmes"
        collectionBookId = it.titled("The Sign of the Four").id
    }

    @Test
    @Config(qualifiers = PHONE)
    fun libraryOnAPhone() = libraryScreen("22_library_phone")

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun importing() {
        val p = JobProgress(JobKind.ADD_FROM_KOBO, "Adding books from the Kobo", total = 16, done = 5, current = "The Republic", succeeded = 5)
        libraryScreen("23_library_importing", importing = p)
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun importSummary() {
        val p = JobProgress(
            JobKind.ADD_FILES, "Adding books", total = 7, done = 7, succeeded = 4, alreadyThere = 1, finished = true,
            failures = listOf(
                "notes.epub" to "The file isn't an EPUB (it has no META-INF/container.xml).",
                "broken.epub" to "Couldn't read the file: unexpected end of ZIP input stream",
            ),
        )
        shot("24_import_summary") { JobDialog(p, onHide = {}, onStop = {}, onDone = {}) }
    }

    private fun editScreen(name: String) {
        val (lib, covers) = library()
        val book = lib.titled("The Histories")
        val suggestions = EditSuggestions.from(lib.books.value, lib.allCollections(), lib.koboCollections.value)
        shot(name) { EditDetailsScreen(book, covers, suggestions, saving = false, onSave = { _, _ -> }, onClose = {}) }
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun editDetails() = editScreen("25_edit_details_landscape")

    @Test
    @Config(qualifiers = PORTRAIT)
    fun editDetailsPortrait() = editScreen("26_edit_details_portrait")

    @Test
    @Config(qualifiers = LANDSCAPE_NIGHT)
    fun editDetailsDark() = editScreen("27_edit_details_dark")

    @Test
    @Config(qualifiers = PHONE)
    fun editDetailsPhone() = editScreen("28_edit_details_phone")

    private fun coverScreen(name: String, asIs: Boolean = false) {
        val (lib, _) = library()
        val book = lib.titled("The Histories").copy(coverAsIs = asIs)
        val picture = runBlocking { lib.originalCover(book.id) }!!
            .let { CoverRendering.decode(it)!! }
            .let { CoverRendering.prepare(it, tr("The book's cover")) }
        shot(name) {
            CoverEditorScreen(book, loadOriginal = { null }, saving = false, onSave = {}, onClose = {}, initialPicture = picture)
        }
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun coverEditor() = coverScreen("29_cover_editor_landscape")

    @Test
    @Config(qualifiers = PORTRAIT)
    fun coverEditorPortrait() = coverScreen("30_cover_editor_portrait")

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun coverEditorAsItIs() = coverScreen("75_cover_editor_as_is", asIs = true)

    @Test
    @Config(qualifiers = PHONE)
    fun coverEditorAsItIsPhone() = coverScreen("76_cover_editor_as_is_phone", asIs = true)

    /** The whole app as it starts, with its real view models: the library first, then the Kobo section. */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun appStartsOnTheLibrary() {
        val app = ApplicationProvider.getApplicationContext<KoLibApp>()
        val vm = MainViewModel(app)
        val libraryVm = LibraryViewModel(app)
        compose.mainClock.autoAdvance = false
        compose.setContent { KoLibTheme { AppRoot(vm, libraryVm) } }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(tr("Your library is empty")).assertExists()
        compose.onRoot().captureRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/32_app_start.png")

        // Taps need the clock running; it is paused again for the picture (the Kobo screen has a spinner).
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Kobo").performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText(tr("Connect your Kobo")).assertExists()
        compose.onRoot().captureRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/33_app_kobo_section.png")

        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Library").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add files").assertExists()
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun choosingBooksToSend() = libraryScreen("34_library_choosing") {
        sortBy(LibrarySort.PAGES)
        selecting = true
        listOf("The Histories", "Dracula", "The Republic").forEach { t -> picked[it.titled(t).id] = true }
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun choosingBooksWithADevicePaired() = libraryScreen("34b_library_choosing_linked", linked = true) {
        selecting = true
        listOf("The Histories", "Dracula").forEach { t -> picked[it.titled(t).id] = true }
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun aBookWithADevicePaired() = libraryScreen("34c_library_book_linked", linked = true) { selectedId = it.titled("The Histories").id }

    @Test
    @Config(qualifiers = PHONE)
    fun choosingBooksOnAPhoneWithADevicePaired() = libraryScreen("34d_phone_choosing_linked", linked = true) {
        selecting = true
        picked[it.titled("Dracula").id] = true
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aBookOnAPhoneWithADevicePaired() = libraryScreen("34e_phone_book_linked", linked = true) { selectedId = it.titled("The Histories").id }

    /** Books synced from their panels, with a device paired. */
    private val synced = ArrayList<String>()

    /** A device paired: a book's panel has Sync, which syncs just that book. */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun syncingOneBookFromItsPanel() {
        var id = ""
        libraryScreen("34f_library_book_sync", linked = true) { selectedId = it.titled("The Histories").id.also { i -> id = i } }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("book-sync").performClick()
        compose.waitForIdle()
        assertEquals(listOf(id), synced)
    }

    /** On a phone, Sync is beside the book's other changes, all four across. */
    @Test
    @Config(qualifiers = PHONE)
    fun syncingOneBookFromItsPageOnAPhone() {
        var id = ""
        libraryScreen("34g_phone_book_sync", linked = true) { selectedId = it.titled("The Histories").id.also { i -> id = i } }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("book-sync").performClick()
        compose.waitForIdle()
        assertEquals(listOf(id), synced)
    }

    /** With no device paired, there's no Sync. */
    @Test
    @Config(qualifiers = PHONE)
    fun noSyncWithNoDevicePaired() {
        libraryScreen("34h_phone_book_no_sync") { selectedId = it.titled("The Histories").id }
        assertTrue(compose.onAllNodesWithTag("book-sync").fetchSemanticsNodes().isEmpty())
    }

    /** Swiped along, Continue reading scrolls through the books being read, and the tab stays the same. */
    @Test
    @Config(qualifiers = PHONE)
    fun continueReadingScrollsSideways() {
        var browse: LibraryBrowseState? = null
        var lastTitle = ""
        libraryScreen("36_phone_continue_scrolled", readingMany = true) { lib ->
            browse = this
            lastTitle = lib.books.value.last().title
        }
        compose.mainClock.autoAdvance = true
        fun first() = compose.onAllNodesWithTag("continue-book").fetchSemanticsNodes().minBy { it.boundsInRoot.left }.let { it.boundsInRoot.left to it.config.toString() }
        val before = first()
        compose.onNodeWithTag("continue-reading").performTouchInput { swipeLeft(startX = right - 20f, endX = left + 20f) }
        compose.waitForIdle()
        assertEquals("still the Books tab", 0, browse!!.tab)
        assertTrue("the row didn't move: $before", first() != before)
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/36_phone_continue_scrolled.png")
        // On to its end, and on past it, quickly and slowly: it stops there, and the tab stays.
        repeat(8) { compose.onNodeWithTag("continue-reading").performTouchInput { swipeLeft(startX = right - 20f, endX = left + 20f, durationMillis = 120) } }
        compose.onNodeWithTag("continue-reading").performTouchInput { swipeLeft(startX = right - 20f, endX = left + 20f, durationMillis = 900) }
        compose.waitForIdle()
        assertEquals("still the Books tab, at the row's end", 0, browse!!.tab)
        // Every book being read is there to scroll to, the last read longest ago at its end.
        val lastShown = compose.onAllNodesWithTag("continue-book").fetchSemanticsNodes().maxBy { it.boundsInRoot.left }
        val oldest = lastShown.config.toString()
        assertTrue("the row's end isn't its last book ($lastTitle): $oldest", lastTitle in oldest)
    }

    /**
     * A long shelf has a thumb along its right edge, as Mihon's library has: hidden till the shelf moves, then shown in
     * the look's colour; dragged to the foot, it takes the shelf to its end, and it fades a while after.
     */
    @Test
    @Config(qualifiers = PHONE)
    fun aLongShelfHasAThumbToDrag() {
        var browse: LibraryBrowseState? = null
        libraryScreen("37_phone_fast_scroll_before", readingMany = true) { browse = this }
        compose.mainClock.autoAdvance = false
        // Not shown till the shelf moves: it can't be caught.
        compose.onNodeWithTag("fast-scroll").performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(0f, 600f)); up() }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(0, browse!!.gridState.firstVisibleItemIndex)
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.75f, endY = height * 0.55f, durationMillis = 300) }
        compose.mainClock.advanceTimeBy(600)
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/37_phone_fast_scroll.png")
        compose.onNodeWithTag("fast-scroll").performTouchInput {
            down(center)
            repeat(30) { moveBy(androidx.compose.ui.geometry.Offset(0f, 120f), delayMillis = 16) }
        }
        compose.mainClock.advanceTimeBy(300)
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/37_phone_fast_scroll_held.png")
        compose.onNodeWithTag("fast-scroll").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(300)
        assertFalse("the shelf isn't at its end", browse!!.gridState.canScrollForward)
        // And back to the top.
        compose.onNodeWithTag("fast-scroll").performTouchInput {
            down(center)
            repeat(30) { moveBy(androidx.compose.ui.geometry.Offset(0f, -120f), delayMillis = 16) }
            up()
        }
        compose.mainClock.advanceTimeBy(300)
        assertFalse("the shelf isn't at its top", browse!!.gridState.canScrollBackward)
        compose.mainClock.autoAdvance = true
    }

    /**
     * The modern top: no search box till its button's tapped, then the box takes the name's place (there isn't room for
     * both on a phone), with a way back that closes it and drops the search. The top stays put as the books scroll.
     */
    @Test
    @Config(qualifiers = PHONE)
    fun theModernTopOpensItsSearchFromAButton() {
        var browse: LibraryBrowseState? = null
        libraryScreen("37c_phone_modern_top", readingMany = true) { browse = this }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(tr("Search library")).assertDoesNotExist()
        compose.onNodeWithTag("library-where").assertExists()
        val top = compose.onNodeWithTag("library-where").fetchSemanticsNode().boundsInRoot.top
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.4f, durationMillis = 300) }
        compose.waitForIdle()
        assertTrue("the shelf scrolled", browse!!.gridState.firstVisibleItemIndex > 0 || browse!!.gridState.firstVisibleItemScrollOffset > 0)
        assertEquals("the top stays put", top, compose.onNodeWithTag("library-where").fetchSemanticsNode().boundsInRoot.top, 0.5f)
        compose.onNodeWithTag("top-search").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("top-search-field").assertExists()
        compose.onNodeWithTag("library-where").assertDoesNotExist()
        compose.onNodeWithTag("top-search").assertDoesNotExist()
        compose.onNodeWithTag("top-search-field").performTextInput("austen")
        compose.waitForIdle()
        assertEquals("austen", browse!!.query)
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/37c_phone_modern_top_search.png")
        compose.onNodeWithTag("top-search-close").performClick()
        compose.waitForIdle()
        assertEquals("", browse!!.query)
        assertFalse(browse!!.searchShown)
        compose.onNodeWithTag("library-where").assertExists()
    }

    /** The classic top: the search box under the name, always there; it slides away as the books scroll, unless that's off. */
    @Test
    @Config(qualifiers = PHONE)
    fun theClassicTopHasItsSearchBox() {
        val look = dev.kolib.app.ui.components.TopBarLook(modern = false, hides = false)
        var browse: LibraryBrowseState? = null
        libraryScreen("37d_phone_classic_top", readingMany = true, top = look) { browse = this }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(tr("Search library")).assertExists()
        compose.onNodeWithTag("top-search").assertDoesNotExist()
        val top = compose.onNodeWithTag("library-where").fetchSemanticsNode().boundsInRoot.top
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.4f, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals("kept put", top, compose.onNodeWithTag("library-where").fetchSemanticsNode().boundsInRoot.top, 0.5f)
        // Set to slide away: it goes up as the books are scrolled down.
        look.hides = true
        compose.waitForIdle()
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.4f, durationMillis = 300) }
        compose.waitForIdle()
        val moved = compose.onAllNodesWithTag("library-where").fetchSemanticsNodes().firstOrNull()?.positionInRoot?.y
        assertTrue("it slid away ($moved, was $top)", moved == null || moved < top - 10f)
    }

    /** The choice is in the Display tab: Modern or Classic, and in Classic, whether it slides away. */
    @Test
    @Config(qualifiers = PHONE)
    fun theTopIsChosenInTheDisplayTab() {
        val look = dev.kolib.app.ui.components.TopBarLook()
        libraryScreen("37e_phone_top_choice", top = look)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("display-button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("display-tab-display").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("top-bar-classic", useUnmergedTree = true).performScrollTo().performClick()
        compose.waitForIdle()
        assertFalse(look.modern)
        compose.onNodeWithTag("top-bar-hides", useUnmergedTree = true).performScrollTo().assertExists()
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/37e_phone_top_choice.png")
        compose.onNodeWithTag("top-bar-hides").performClick()
        compose.waitForIdle()
        assertFalse(look.hides)
    }

    /** On a tablet, in the Bookcase look: the thumb in the look's colour, at the shelf's edge beside a book's details. */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun theThumbOnATabletBookcase() {
        libraryScreen("37b_library_fast_scroll_bookcase", theme = ThemeChoice.BOOKCASE, readingMany = true) { lib -> selectedId = lib.titled("Dracula").id }
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            swipe(androidx.compose.ui.geometry.Offset(width * 0.3f, height * 0.8f), androidx.compose.ui.geometry.Offset(width * 0.3f, height * 0.6f), 300)
        }
        compose.mainClock.advanceTimeBy(600)
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/37b_library_fast_scroll_bookcase.png")
        compose.mainClock.autoAdvance = true
    }

    /** A row with room for all its books doesn't scroll, and a swipe along it doesn't change the tab either. */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun aContinueRowThatFitsKeepsItsTab() {
        var browse: LibraryBrowseState? = null
        libraryScreen("36b_library_continue_fits") { browse = this }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("continue-reading").performTouchInput { swipeLeft(startX = right - 20f, endX = left + 20f) }
        compose.waitForIdle()
        assertEquals(0, browse!!.tab)
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun searchingWithTags() = libraryScreen("35_library_search") {
        query = "tag:history and not tag:greece or series:holmes"
        sortBy(LibrarySort.SERIES)
        mode = dev.kolib.app.ui.components.ShelfMode.LIST
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun newBookDialog() = shot("60_new_book_dialog") { NewBookDialog(onMake = { _, _ -> }, onDismiss = {}) }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun mergeDialog() {
        val (lib, covers) = library()
        // Picked out of order: they're put in series order.
        val books = listOf(lib.titled("The Hound of the Baskervilles"), lib.titled("A Study in Scarlet"), lib.titled("The Sign of the Four"))
        shot("61_merge_dialog") { MergeDialog(books, covers, onMerge = { _, _, _, _ -> }, onDismiss = {}) }
    }

    /** The Histories as a reader's edition has it: nine books, each with its chapters. */
    private fun historiesPages(): List<BookAssembly.Page> {
        val muses = listOf("Clio", "Euterpe", "Thalia", "Melpomene", "Terpsichore", "Erato", "Polymnia", "Urania", "Calliope")
        val pages = ArrayList<BookAssembly.Page>()
        fun add(title: String, words: Int, level: Int?) { pages += BookAssembly.Page(pages.size, "p${pages.size}", title, true, words, level, cover = title == "Cover") }
        add("Cover", 2, 0)
        add("Title Page", 24, 0)
        add("Introduction", 5200, 0)
        muses.forEachIndexed { i, m ->
            add("Book ${"I II III IV V VI VII VIII IX".split(' ')[i]}: $m", 12, 0)
            for (c in 1..4) add("Part $c", 4200 + 300 * ((i + c) % 5), 1)
        }
        add("Notes", 9000, 0)
        return pages
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun splitWhere() {
        val (lib, _) = library()
        shot("62_split_where") {
            SplitBookDialog(lib.titled("The Histories"), loadPages = { historiesPages() }, onSplit = { _, _, _, _, _ -> }, onDismiss = {}, initialPages = historiesPages())
        }
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun splitNames() {
        val (lib, _) = library()
        shot("63_split_names") {
            SplitBookDialog(lib.titled("The Histories"), loadPages = { historiesPages() }, onSplit = { _, _, _, _, _ -> }, onDismiss = {}, initialPages = historiesPages(), initialStep = 1)
        }
    }

    /** Splitting with one cover design for every book: designs suggested for it, and each book's cover in its own colour. */
    private fun splitCovers(name: String?, eachColour: Boolean) {
        val (lib, _) = library()
        val pages = historiesPages()
        val design = CoverDesign(CoverStyle.FRAMED, CoverColors.themes[0], dev.kolib.app.ui.cover.CoverGenre.HISTORICAL, 7)
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                SplitBookDialog(
                    lib.titled("The Histories"), loadPages = { pages }, onSplit = { _, _, _, _, _ -> }, onDismiss = {},
                    initialPages = pages, initialStep = 1, initialSameDesign = true, initialDesign = design, initialEachColour = eachColour,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(dev.kolib.app.tr("How they'll look")).performScrollTo()
        // On to the first book's title, just below the covers, so they're all in sight.
        compose.onNodeWithText(dev.kolib.app.tr("Book {0}", 1), useUnmergedTree = true).performScrollTo()
        // The small covers are drawn away from the screen: seven suggested (one chosen) and one for each of the nine books.
        compose.waitUntil(60_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("cover-thumb"), useUnmergedTree = true).fetchSemanticsNodes().size >= 12 }
        // Covers already shown stay while they're drawn in other colours: time for those.
        Thread.sleep(3_000)
        compose.waitForIdle()
        if (name != null) captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/$name.png")
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun splitSameDesign() = splitCovers("63b_split_same_design", eachColour = false)

    @Test
    @Config(qualifiers = PORTRAIT)
    fun splitEachColour() {
        splitCovers("63c_split_each_colour", eachColour = true)
        // "Other colours" deals every book's colour out afresh.
        compose.onNodeWithContentDescription(dev.kolib.app.tr("Other colours")).performClick()
        compose.waitUntil(60_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("cover-thumb"), useUnmergedTree = true).fetchSemanticsNodes().size >= 12 }
        Thread.sleep(3_000)
        compose.waitForIdle()
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/63e_split_other_colours.png")
    }

    /**
     * The split's cover choices at a phone's width (as in the dialog there, 411dp less its margins). On its own: the test
     * runner never settles a dialog holding a text box at under 600dp, whatever's in it (Material's own dialog too).
     */
    @Test
    @Config(qualifiers = PHONE)
    fun splitCoversPhone() {
        val design = CoverDesign(CoverStyle.FRAMED, CoverColors.themes[0], dev.kolib.app.ui.cover.CoverGenre.HISTORICAL, 7)
        val books = listOf("Book I: Clio", "Book II: Euterpe", "Book III: Thalia", "Book IV: Melpomene", "Book V: Terpsichore")
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                androidx.compose.material3.Surface(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                    color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.padding(24.dp),
                ) {
                    androidx.compose.foundation.layout.Box(Modifier.width(315.dp).padding(vertical = 16.dp)) {
                        dev.kolib.app.ui.library.SplitCoverChooser(
                            thumbs = dev.kolib.app.ui.library.rememberCoverThumbs(),
                            books = books.size,
                            textOf = { k -> dev.kolib.app.ui.cover.CoverText(books[k], listOf("Herodotus"), "The Histories", k + 1.0) },
                            suggestions = dev.kolib.app.ui.cover.CoverSet.suggestions(design.genre, 6, kotlin.random.Random(3)),
                            picked = design, onPick = {}, onOtherSuggestions = {}, onBrowse = {},
                            eachColour = true, onEachColour = {}, colourRound = 0, onOtherColours = {},
                        )
                    }
                }
            }
        }
        compose.waitUntil(60_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("cover-thumb"), useUnmergedTree = true).fetchSemanticsNodes().size >= 8 }
        Thread.sleep(3_000)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/63f_split_covers_phone.png")
    }

    /** All the designs, to choose one for every book: the cover maker, over the dialog, without pictures of one's own. */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun splitAllDesigns() {
        splitCovers(null, eachColour = false)
        compose.onNodeWithText(dev.kolib.app.tr("All designs…")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(dev.kolib.app.tr("Use this design")).assertExists()
        compose.onNodeWithText(dev.kolib.app.tr("Photos")).assertDoesNotExist()
        Thread.sleep(4_000)
        compose.waitForIdle()
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/63d_split_all_designs.png")
    }

    /**
     * In a book's details, the title, author and series all work alike: a tap copies it, and holding it offers a search
     * for it in KoLib or on the internet.
     */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun detailsTitleAuthorAndSeries() {
        var browse: LibraryBrowseState? = null
        // The details are on the right, beside the list (which can show the same words on a book's card).
        fun biggest(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().maxBy { it.boundsInRoot.left }.boundsInRoot.center
        libraryScreen("65b_details_title_menu", act = {
            compose.mainClock.autoAdvance = true
            compose.onRoot().performTouchInput { longClick(biggest("The Sign of the Four")) }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
        }, configure = { lib ->
            selectedId = lib.titled("The Sign of the Four").id
            browse = this
        })
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(tr("Search the internet")).assertExists()
        compose.onNodeWithText(tr("Search in KoLib")).performClick()
        compose.waitForIdle()
        assertEquals(dev.kolib.app.ui.components.titleSearch("The Sign of the Four"), browse!!.query)
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        fun copied() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        // A tap copies each: the title, the author, and the series' name without its number.
        compose.onRoot().performTouchInput { click(biggest("The Sign of the Four")) }
        assertEquals("The Sign of the Four", copied())
        compose.onRoot().performTouchInput { click(biggest("Arthur Conan Doyle")) }
        assertEquals("Arthur Conan Doyle", copied())
        compose.onRoot().performTouchInput { click(biggest("Sherlock Holmes #2")) }
        assertEquals("Sherlock Holmes", copied())
        compose.onRoot().performTouchInput { longClick(biggest("Sherlock Holmes #2")) }
        compose.waitForIdle()
        compose.onNodeWithText(tr("Search in KoLib")).performClick()
        compose.waitForIdle()
        assertEquals(dev.kolib.app.ui.components.seriesSearch("Sherlock Holmes"), browse!!.query)
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun addBooksMenu() {
        libraryScreen("65_library_selected", configure = { selectedId = it.titled("Dracula").id })
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(tr("Add books")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Write a new book")).assertExists()
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/66_add_books_menu.png")
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun exportDialog() = shot("67_export_dialog") {
        ExportDialog(count = 1, title = "The Histories", initial = SendFormat.KEPUB, onSave = {}, onDismiss = {})
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun oneBookAlreadyThere() {
        val (lib, covers) = library()
        val h = lib.titled("The Histories")
        val held = listOf(HeldDuplicate("a", "The Histories - Herodotus.epub", File("a.epub"), 1_350_000, "The Histories", "Herodotus", h.id))
        val job = JobProgress(JobKind.ADD_FILES, "Adding books", total = 1, done = 1, alreadyThere = 1, finished = true)
        shot("70_already_there_one") { DuplicatesDialog(held, { id -> lib.book(id) }, covers, job, onDone = {}) }
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun severalBooksAlreadyThere() {
        val (lib, covers) = library()
        val held = listOf("The Histories" to "Herodotus", "Dracula" to "Bram Stoker", "Moby-Dick" to "Herman Melville").mapIndexed { i, (t, a) ->
            HeldDuplicate("k$i", "$t - $a.epub", File("k$i.epub"), 900_000L + i * 260_000L, t, a, lib.titled(t).id)
        }
        val job = JobProgress(JobKind.ADD_FILES, "Adding books", total = 7, done = 7, succeeded = 4, alreadyThere = 3, finished = true)
        shot("71_already_there_several") { DuplicatesDialog(held, { id -> lib.book(id) }, covers, job, onDone = {}) }
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun sendDialog() {
        val (lib, _) = library()
        // Moby-Dick's cover is set to "As it is".
        val books = listOf(lib.titled("The Histories"), lib.titled("Moby-Dick").copy(coverAsIs = true), lib.titled("Dracula"))
        shot("36_send_dialog") {
            SendDialog(books, connected = true, freeBytes = 9_800_000_000, initialFormat = SendFormat.KEPUB, onSend = { _, _, _ -> }, onConnect = {}, onDismiss = {})
        }
    }

    /** Stretched to fill the Kobo's screen, chosen last time: every cover's stretched, one saved at its own size too. */
    @Test
    @Config(qualifiers = PHONE)
    fun sendDialogStretchingCovers() {
        val (lib, _) = library()
        val books = listOf(lib.titled("The Histories"), lib.titled("Moby-Dick").copy(coverAsIs = true))
        shot("36b_send_dialog_stretch_phone") {
            SendDialog(books, connected = true, freeBytes = 9_800_000_000, initialFormat = SendFormat.KEPUB, initialCovers = dev.kolib.app.kobo.CoverFitting.STRETCH, onSend = { _, _, _ -> }, onConnect = {}, onDismiss = {})
        }
        compose.onAllNodesWithText("sent unchanged", substring = true).assertCountEquals(0)
    }

    /** In Change cover, the picture can be stretched to the Kobo's screen: saved at the screen's size, all of it there. */
    @Test
    @Config(qualifiers = PHONE)
    fun aCoverCanBeStretchedToTheScreen() {
        val (lib, _) = library()
        val book = lib.titled("The Histories")
        val picture = runBlocking { lib.originalCover(book.id) }!!
            .let { CoverRendering.decode(it)!! }
            .let { CoverRendering.prepare(it, tr("The book's cover")) }
        var saved: dev.kolib.app.ui.cover.SavedCover? = null
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                CoverEditorScreen(book, loadOriginal = { null }, saving = false, onSave = { saved = it }, onClose = {}, initialPicture = picture)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("cover-fit-stretch").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Fills the screen: the whole cover, stretched to the screen's shape.")).assertExists()
        compose.onNodeWithText(tr("Save cover")).performClick()
        compose.waitUntil(10_000) { saved != null }
        val cover = saved!!
        assertFalse("not kept as it was", cover.asIs)
        val screen = dev.kolib.app.kobo.CoverScreen.current
        assertEquals(screen.width, cover.width)
        assertEquals(screen.height, cover.height)
        val bitmap = CoverRendering.decode(cover.bytes)!!
        assertEquals(screen.width, bitmap.width)
        assertEquals(screen.height, bitmap.height)
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun sendSummary() {
        val p = JobProgress(
            JobKind.SEND, "Sending 12 books to the Kobo", total = 12, done = 12, succeeded = 11, alreadyThere = 3, finished = true,
            failures = listOf("Leviathan" to "Couldn't convert it to kepub (unexpected end of the file)."),
            conversionFailedIds = listOf("x"),
        )
        shot("37_send_summary") { JobDialog(p, onHide = {}, onStop = {}, onDone = {}, onHowToEject = {}, onSendAsEpub = {}) }
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun searchHelp() = shot("38_search_help") { SearchHelpDialog(onPick = {}, onDismiss = {}) }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun tagPicker() = shot("39_tag_picker") {
        TagPickerDialog(
            tags = listOf("Adventure" to 4, "Ancient Greece" to 3, "Classics" to 12, "Gothic" to 2, "History" to 6, "Philosophy" to 5, "Rome" to 1),
            chosen = setOf("History", "Ancient Greece"),
            matchAll = true,
            onApply = { _, _ -> },
            onDismiss = {},
        )
    }

    private fun generatorScreen(name: String) {
        val text = CoverText("The Hound of the Baskervilles", listOf("Arthur Conan Doyle"), "Sherlock Holmes", 5.0)
        shot(name) {
            CoverGeneratorScreen(text, onUse = { _, _ -> }, onCancel = {}, initial = CoverDesign(CoverStyle.CLASSIC, CoverColors.themes[0]))
        }
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun coverGenerator() = generatorScreen("40_cover_generator")

    @Test
    fun coverGeneratorGenres() {
        val text = CoverText("The Iron Crown", listOf("Mara Ellison"), "The Ninefold Gate", 6.0)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            AppSurface(ThemeChoice.SYSTEM) {
                CoverGeneratorScreen(
                    text, onUse = { _, _ -> }, onCancel = {}, genre = dev.kolib.app.ui.cover.CoverGenre.MAGIC_SCHOOL,
                    initial = CoverDesign(CoverStyle.FRAMED, CoverDesign.boardFor(6.0)!!, dev.kolib.app.ui.cover.CoverGenre.MAGIC_SCHOOL, 7),
                )
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText(dev.kolib.app.ui.cover.CoverGenre.MAGIC_SCHOOL.label).performClick()
        compose.mainClock.advanceTimeBy(1_000)
        captureScreenRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/40c_cover_generator_genres.png")
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun coverGeneratorFramed() {
        val text = CoverText("The Iron Crown", listOf("Mara Ellison"), "The Ninefold Gate", 6.0)
        shot("40b_cover_generator_framed") {
            CoverGeneratorScreen(
                text, onUse = { _, _ -> }, onCancel = {}, genre = dev.kolib.app.ui.cover.CoverGenre.FANTASY,
                initial = CoverDesign(CoverStyle.FRAMED, CoverDesign.boardFor(6.0)!!, dev.kolib.app.ui.cover.CoverGenre.FANTASY, 7),
            )
        }
    }

    @Test
    @Config(qualifiers = PORTRAIT)
    fun coverGeneratorPortrait() = generatorScreen("41_cover_generator_portrait")

    /** A prequel, book nought of its series, on the framed design: its number in words, in figures, or none. */
    @Test
    @Config(qualifiers = "w411dp-h891dp-port-mdpi")
    fun coverGeneratorSeriesNumber() {
        val text = CoverText("New Dawn", listOf("Mara Ellison"), "The Ninefold Gate", 0.0)
        shot("40e_cover_generator_number", act = {
            compose.mainClock.autoAdvance = true
            compose.onNodeWithText(tr("Number in the series")).performScrollTo()
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
        }) {
            CoverGeneratorScreen(
                text, onUse = { _, _ -> }, onCancel = {}, genre = dev.kolib.app.ui.cover.CoverGenre.FANTASY,
                initial = CoverDesign(CoverStyle.FRAMED, CoverColors.themes.first { it.name == tr("Spruce") }, dev.kolib.app.ui.cover.CoverGenre.FANTASY, 7),
            )
        }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(tr("Book {0} of", "Zero")).assertExists()
        compose.onNodeWithText(tr("Book {0} of", "0")).assertExists()
        compose.onNodeWithText(tr("Book of")).assertExists()
    }

    /** The framed design's lines and ornaments in a colour of their own, and "A book of". */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun coverGeneratorLines() {
        val text = CoverText("Strike at the Northern Pass", listOf("Mara Ellison"), "The Ninefold Gate", 15.0)
        shot("40f_cover_generator_lines", act = {
            compose.mainClock.autoAdvance = true
            compose.onNodeWithText(tr("A book of")).performScrollTo().performClick()
            compose.onAllNodesWithContentDescription(tr("Silver"))[2].performScrollTo().performClick()
            compose.waitForIdle()
            Thread.sleep(2_000)
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
        }) {
            CoverGeneratorScreen(
                text, onUse = { _, _ -> }, onCancel = {}, genre = dev.kolib.app.ui.cover.CoverGenre.FANTASY,
                initial = CoverDesign(CoverStyle.FRAMED, CoverColors.themes.first { it.name == tr("Dusk") }, dev.kolib.app.ui.cover.CoverGenre.FANTASY, 7),
            )
        }
    }

    /** The lettering in colours of its own: the title and author in gold, the series in white. */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun coverGeneratorLettering() {
        val text = CoverText("The Hound of the Baskervilles", listOf("Arthur Conan Doyle"), "Sherlock Holmes", 5.0)
        shot("40d_cover_generator_lettering", act = {
            compose.mainClock.autoAdvance = true
            compose.onAllNodesWithContentDescription(tr("Gold"))[0].performScrollTo().performClick()
            compose.onAllNodesWithContentDescription(tr("White"))[1].performScrollTo().performClick()
            compose.waitForIdle()
            // The preview is drawn away from the main thread.
            Thread.sleep(2_000)
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
        }) {
            CoverGeneratorScreen(text, onUse = { _, _ -> }, onCancel = {}, initial = CoverDesign(CoverStyle.CLASSIC, CoverColors.themes[0]))
        }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(tr("Lettering")).assertExists()
    }

    /** Every design in every theme and in two colours of its own, to look over. */
    @Test
    @Config(qualifiers = LANDSCAPE)
    fun allGeneratedCovers() {
        val gen = CoverGenerator(context)
        val text = CoverText("The Count of Monte Cristo", listOf("Alexandre Dumas", "Robin Buss"), "Penguin Classics", 12.0)
        val dir = File("${TestLanguage.folder("build/outputs/roborazzi")}/covers").apply { mkdirs() }
        val custom = listOf(CoverColors.fromHue(350f, 0.8f).copy(name = "custom-dark"), CoverColors.fromHue(160f, 0.7f, dark = false).copy(name = "custom-light"))
        for (style in CoverStyle.entries) for (colors in CoverColors.themes + custom) {
            val bmp = gen.render(text, CoverDesign(style, colors), 536, 724)
            File(dir, "${style.name.lowercase()}_${colors.name.lowercase()}.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        // And the words that are hard to fit.
        val hard = listOf(
            CoverText("Emma", listOf("Jane Austen"), null, null),
            CoverText("The Strange Case of Dr Jekyll and Mr Hyde and Other Tales of Terror", listOf("Robert Louis Stevenson"), "The Works of Robert Louis Stevenson, Swanston Edition", 5.0),
            CoverText("Incomprehensibilities", listOf("A. N. Other", "Someone Else", "A Third Person", "And A Fourth"), "Words", 1.5),
            CoverText("吾輩は猫である", listOf("夏目漱石"), "猫", 1.0),
            CoverText("Ἰλιάς", listOf("Ὅμηρος"), null, null),
            CoverText("Война и мир", listOf("Лев Николаевич Толстой"), "Русская классика", 3.0),
            CoverText("A".repeat(120), emptyList(), null, null),
            CoverText("", listOf("Unknown"), null, null),
        )
        hard.forEachIndexed { i, t ->
            for (style in CoverStyle.entries) {
                val bmp = gen.render(t, CoverDesign(style, CoverColors.themes[(i + style.ordinal) % CoverColors.themes.size]), 536, 724)
                File(dir, "hard${i}_${style.name.lowercase()}.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun libraryInTheBookcaseLook() = libraryScreen("44_library_bookcase", theme = ThemeChoice.BOOKCASE) {
        selectedId = it.titled("The Sign of the Four").id
    }

    @Test
    @Config(qualifiers = PORTRAIT)
    fun libraryInTheBookcaseLookPortrait() = libraryScreen("45_library_bookcase_portrait", theme = ThemeChoice.BOOKCASE)

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun lookDialog() = shot("46_look_dialog") { LookDialog(current = ThemeChoice.BOOKCASE, onPick = {}, onDismiss = {}, opening = true, onOpening = {}, openingSound = true, onOpeningSound = {}, openingLight = false, onOpeningLight = {}) }

    @Test
    @Config(qualifiers = PHONE)
    fun aboutOnAPhone() = shot("72_about_phone") { AboutScreen(onBack = {}) }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun about() = shot("73_about") { AboutScreen(onBack = {}) }

    @Test
    @Config(qualifiers = PHONE)
    fun aboutLicence() = shot("74_about_licence") { LicenceText(Notices.all.first(), onBack = {}) }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun libraryInOledBlack() = libraryScreen("76_library_oled", theme = ThemeChoice.OLED) { selectedId = it.titled("Dracula").id }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun coverEditorWithTheOriginal() {
        val (lib, _) = library()
        val book = lib.titled("The Histories")
        val current = CoverRendering.prepare(android.graphics.Bitmap.createBitmap(1072, 1448, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFF2C4A6E.toInt())
        }, tr("The book's cover"))
        val squareBytes = FakeKobo.drawCover(FakeKobo.books.first { it.title == "The Iliad" }, 900, 960)
        val first = CoverRendering.prepare(CoverRendering.decode(squareBytes)!!, "The original cover")
        compose.mainClock.autoAdvance = true
        compose.setContent {
            AppSurface {
                CoverEditorScreen(
                    book = book, loadOriginal = { null }, saving = false, onSave = {}, onClose = {},
                    initialPicture = current, onRestoreFirstCover = {}, initialFirstCover = first,
                )
            }
        }
        compose.onNodeWithText(tr("Original cover")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr("Restore original")).assertExists()
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(500)
        compose.onRoot().captureRoboImage("${TestLanguage.folder("build/outputs/roborazzi")}/47_cover_editor_original.png")
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun descriptionEditor() = shot("31_description_editor") {
        DescriptionEditor("<p>Some <b>text</b>.</p>", "The Histories", onDone = {}, onCancel = {})
    }

    // ---- Continue from the Kobo: under how far the Kobo has got, with a check when the app is further on ----

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun continueFromTheKobo() = libraryScreen("kobo_place_button", continueFromKobo = true) { selectedId = it.titled("The Sign of the Four").id }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun continueFromTheKoboWhenTheAppIsFurtherOn() = libraryScreen(
        "kobo_place_ask", continueFromKobo = true,
        act = {
            compose.onNodeWithText(tr("Continue from the Kobo")).performClick()
            // The dialog has a window of its own, made once the main thread's queue has run.
            val asks = androidx.compose.ui.test.hasText(tr("Go back to the Kobo's place?"))
            var tries = 0
            while (compose.onAllNodes(asks).fetchSemanticsNodes().isEmpty() && tries++ < 40) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                compose.mainClock.advanceTimeBy(100)
            }
            compose.onNode(asks).assertExists()
        },
    ) { selectedId = it.titled("The Histories").id }

    @Test
    @Config(qualifiers = PHONE)
    fun continueFromTheKoboOnAPhone() = libraryScreen(
        "kobo_place_phone", continueFromKobo = true,
        act = { compose.onNodeWithText(tr("Continue from the Kobo")).performScrollTo() },
    ) { selectedId = it.titled("The Sign of the Four").id }

    // ---- every look, on the library ------------------------------------------------------------------

    /** The library in each look in turn (one screen, re-themed), and the looks to choose from in Settings. */
    private fun everyLook(device: String, picker: Boolean = false) {
        val (lib, covers) = library()
        val browse = LibraryBrowseState().apply { if (!picker) selectedId = lib.titled("The Histories").id }
        val theme = androidx.compose.runtime.mutableStateOf(ThemeChoice.LIGHT)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            AppSurface(theme.value) {
                AppFrame(Section.LIBRARY, {}, koboConnected = true, onNarrow = {}) {
                    LibraryScreen(
                        books = lib.books.value, covers = covers, browse = browse, job = null, koboConnected = true,
                        onAddFiles = {}, onAddFromKobo = {}, onShowJob = {}, onEditDetails = {}, onChangeCover = {}, onDelete = {}, onSend = {},
                        onKobo = koboBooks, koboLive = true,
                        readingHere = mapOf(lib.titled("The Histories").id to ReadHere(0.42f, 1_794_400_000_000L)),
                    )
                }
                if (picker) LookDialog(current = theme.value, onPick = {}, onDismiss = {})
            }
        }
        val out = File(TestLanguage.folder("build/outputs/roborazzi"), "looks").apply { mkdirs() }
        for (t in if (picker) listOf(ThemeChoice.LIGHT, ThemeChoice.DARK, ThemeChoice.HOLOGRAM, ThemeChoice.ROMANCE) else ThemeChoice.entries) {
            theme.value = t
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(1_000)
            val name = (if (picker) "picker" else "library") + "_${device}_${t.name.lowercase()}.png"
            if (picker) captureScreenRoboImage(File(out, name).path) else compose.onRoot().captureRoboImage(File(out, name).path)
        }
    }

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun everyLookOnATablet() = everyLook("tablet")

    @Test
    @Config(qualifiers = PHONE)
    fun everyLookOnAPhone() = everyLook("phone")

    @Test
    @Config(qualifiers = LANDSCAPE)
    fun theLooksToChooseFromOnATablet() = everyLook("tablet", picker = true)

    @Test
    @Config(qualifiers = PHONE)
    fun theLooksToChooseFromOnAPhone() = everyLook("phone", picker = true)
}
