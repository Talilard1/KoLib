package dev.kolib.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Swipe
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FontDownload
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.LocalLibrary
import androidx.compose.material.icons.outlined.Animation
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.kolib.app.tr
import dev.kolib.app.ui.components.GoldButton
import dev.kolib.app.update.Updates

/** What's new in a version of KoLib: shown once after it's installed over an older one, and from More. */
object WhatsNew {
    class Note(val icon: ImageVector, val title: String, val text: String)

    /**
     * Whether, once the What's new that follows an update to [version] is closed, the reading setup is suggested: in it,
     * the reader's settings changed and new ones came. (Someone new to KoLib isn't shown What's new, so isn't asked.)
     */
    fun suggestsReadingSetup(version: String): Boolean = version.substringBefore('-').substringBefore(' ').trim() in setOf("3.5", "3.5.1")

    /**
     * Said over What's new for a [version] whose notes came in the one before (3.5.1 has 3.5's): someone updating from
     * that one has seen them. Null where there's nothing to say.
     */
    fun seenBefore(version: String): String? = when (version.substringBefore('-').substringBefore(' ').trim()) {
        "3.5.1" -> tr("These came in 3.5. If you're updating from 3.5 and have seen them already, you can skip this.")
        "3.7.1" -> tr("The first two are new in 3.7.1. The rest came in 3.7, so if you're updating from 3.7 you've seen them already.")
        "3.7.2" -> tr("The first one is new in 3.7.2. The next two came in 3.7.1 and the rest in 3.7, so you may have seen them already.")
        "3.8.6" -> tr("The first two are new in 3.8.6. The rest came in 3.8.5, 3.8, 3.7.2, 3.7.1 and 3.7, so you may have seen them already.")
        "3.8.5" -> tr("The first eight are new in 3.8.5. The rest came in 3.8, 3.7.2, 3.7.1 and 3.7, so you may have seen them already.")
        "3.8" -> tr("The first two are new in 3.8. The rest came in 3.7.2, 3.7.1 and 3.7, so you may have seen them already.")
        else -> null
    }

    /** Said under the reading setup's suggestion for a [version] that repeats the one before's (see [seenBefore]). */
    fun setupSeenBefore(version: String): String? = when (version.substringBefore('-').substringBefore(' ').trim()) {
        "3.5.1" -> tr("If you're updating from 3.5 and went through the reading setup then, you can skip this.")
        else -> null
    }

    /** The notes for KoLib [version] (its name, as "3.5"); null for a version that has none. */
    fun notes(version: String): List<Note>? = when (version.substringBefore('-').substringBefore(' ').trim()) {
        // 3.8.6's own, then 3.8.5's (and those before it): 3.8.5 wasn't put out on its own.
        "3.8.6" -> listOf(
            Note(
                Icons.Outlined.Memory, tr("The AI chip keeps working"),
                tr("If the AI chip stops answering, KoLib now starts it again by itself, so you no longer have to close KoLib to get the AI back."),
            ),
            Note(
                Icons.Outlined.SystemUpdate, tr("Updates come through your browser"),
                tr("Tap Update and your browser downloads the new KoLib. Open the download to install it. KoLib no longer needs permission to install apps."),
            ),
        ) + notes("3.8.5").orEmpty()
        // 3.8.5's own, then 3.8's (and those before it).
        "3.8.5" -> listOf(
            Note(
                Icons.Outlined.EditNote, tr("Edit many books at once"),
                tr("Choose some books, or open a collection, and change their series, authors, tags, collections and more in one go. Each book shows as it will look before you save."),
            ),
            Note(
                Icons.Outlined.FormatListNumbered, tr("Titles and series numbers your way"),
                tr("Type how titles should look, like 01 Title or Title Book 1, and take old numbers out of them. KoLib works out each book's number from its title or date, or the AI does."),
            ),
            Note(
                Icons.Outlined.AutoAwesome, tr("The AI fills in the details"),
                tr("In Edit details, the AI can fill in any detail, one at a time or all at once, and look the book up online if you like. You choose what to keep and can ask again for any of them."),
            ),
            Note(
                Icons.Outlined.RecordVoiceOver, tr("Descriptions in a character's voice"),
                tr("Write with AI can tell a book's description as one of its characters, chosen from those the AI finds in the book or typed in."),
            ),
            Note(
                Icons.Outlined.ViewAgenda, tr("A tidier Edit details"),
                tr("Edit details, the AI window and the dictionary settings are laid out in cards, with a layout made for phones and one for tablets."),
            ),
            Note(
                Icons.Outlined.Dashboard, tr("Covers glide wherever you tap"),
                tr("Open a book's details beside the shelf and the covers glide into their new places, whichever row the book is in, even when you've scrolled down."),
            ),
            Note(
                Icons.Outlined.Swipe, tr("Swipe from book to book"),
                tr("Where a book's details fill the screen, swipe left or right for the next or previous book on the shelf, as you swipe between tabs."),
            ),
            Note(
                Icons.Outlined.Animation, tr("Smoother all round"),
                tr("Screens, book pages and menus open and close more smoothly, covers press in when you tap them, and More is sorted into groups."),
            ),
        ) + notes("3.8").orEmpty()
        // 3.8's own, then 3.7.2's (which has 3.7.1's and 3.7's after it): many will come to it from 3.6.2.
        "3.8" -> listOf(
            Note(
                Icons.Outlined.AutoStories, tr("Read ahead"),
                tr("In a book's AI window, Read ahead tells you what the story is really about, with no spoilers or only minor ones, never major ones. The AI reads the start and dips into the rest, but never the end."),
            ),
            Note(
                Icons.Outlined.AutoAwesome, tr("Descriptions written by the AI"),
                tr("In Edit details, Write with AI reads the book and writes a description that gives nothing away. Choose how it's written, from Back cover to Light and fun, and tap Try again for another. Both can also look the book up online, if you switch it on."),
            ),
        ) + notes("3.7.2").orEmpty()
        // 3.7.2's own, then 3.7.1's (which has 3.7's after it): many will come to it from 3.6.2.
        "3.7.2" -> listOf(
            Note(
                Icons.Outlined.SdStorage, tr("Choose where your books are stored"),
                tr("Store your books and KoLib's files on the phone, on an SD card, or in a folder you choose on any drive, such as your books folder. Change it in Settings or Storage, and KoLib moves everything for you."),
            ),
        ) + notes("3.7.1").orEmpty()
        // 3.7.1's own, then 3.7's: many will come to it from 3.6.2.
        "3.7.1" -> listOf(
            Note(
                Icons.Outlined.CollectionsBookmark, tr("Rename and delete collections"),
                tr("In the Collections tab, tap Choose, or hold a collection, to rename or delete it. Deleting a collection keeps its books, unless you say to delete them too."),
            ),
            Note(
                Icons.Outlined.LibraryAdd, tr("Add books to collections"),
                tr("Add in the Collections tab makes a new collection and lets you choose its books, or adds files or a folder straight into one. In the library, choose books and tap Collection (on a phone, it's under More), or open a book and tap Add to a collection."),
            ),
        ) + notes("3.7").orEmpty()
        "3.7" -> listOf(
            Note(
                Icons.Outlined.Speed, tr("Quicker all round"),
                tr("Searching, sorting and opening a big library are quicker, and choosing books to send to your Kobo is many times quicker. Turning pages never waits for your place to be saved."),
            ),
            Note(
                Icons.Outlined.SettingsBackupRestore, tr("Back up everything"),
                tr("Save your books, collections, reading progress, notes and settings to one file, from More or the library's menu. Restore it after a reinstall and everything is back as it was."),
            ),
            Note(
                Icons.Outlined.FontDownload, tr("Download fonts"),
                tr("Add a font opens a window with your fonts and free fonts to search online. See each one before you download it, and how long the download has left."),
            ),
            Note(
                Icons.Outlined.FilterList, tr("New filters"),
                tr("Show the books you're reading, haven't started or have finished, the next book in each series you've begun, or books you may have added twice."),
            ),
            Note(
                Icons.AutoMirrored.Outlined.ManageSearch, tr("A quicker, smarter AI"),
                tr("Chats answer sooner, as the AI rereads less each time, and answers show bold, lists and headings. Models on your own server can search the book and look things up too."),
            ),
            Note(
                Icons.Outlined.Bolt, tr("Answers come quicker"),
                tr("Turn on Guess ahead in the AI settings: the model guesses its next few words and checks them all in one go. Qwen3.5 and Gemma 4 models get their own small guesser for it."),
            ),
            Note(
                Icons.Outlined.Memory, tr("The phone's AI chip"),
                tr("On Snapdragon phones the AI can run on the AI chip too. Test the speed in the AI settings, and Automatic uses the quickest. Go easy when the device is warm slows it down when your phone heats up."),
            ),
            Note(
                Icons.Outlined.Translate, tr("Offline dictionaries"),
                tr("Look up can use a dictionary on your device, made from Wiktionary, in any of KoLib's 12 languages. Get one in the AI settings, under Dictionary. It's a one-time download."),
            ),
            Note(
                Icons.Outlined.Language, tr("The AI in your language"),
                tr("Choose the language the AI answers in, at the top of the AI settings. Chats, chapter summaries, Look up and lore all follow it."),
            ),
            Note(
                Icons.Outlined.LocalLibrary, tr("Ask about your library"),
                tr("The library's chat can look up any book's details, and find what you're reading, what you've finished and what you added lately."),
            ),
            Note(
                Icons.Outlined.FolderOpen, tr("Folder names as collections"),
                tr("Adding a folder can put its books in collections named after the folders they're in, with those tags too. Switch it on as you add the folder."),
            ),
            Note(
                Icons.Outlined.LibraryAdd, tr("Tags into collections"),
                tr("In the library's tag filter, the button beside a tag puts all its books in a collection with the same name."),
            ),
            Note(Icons.Outlined.Animation, tr("Smoother"), tr("Covers glide to their new places when you sort or filter, and tabs fade from one to the next.")),
        )
        "3.6.2" -> listOf(
            Note(
                Icons.Outlined.Search, tr("A new top bar"),
                tr("More room for your books: search from the button by the AI's, and the tabs sit higher. Prefer the old one? Choose Classic in the Display tab or in Settings."),
            ),
            Note(
                Icons.Outlined.Image, tr("Covers that fill the screen"),
                tr("Change cover has Stretch to fill. And when sending, Stretch to fill now stretches covers you've changed too."),
            ),
            Note(
                Icons.AutoMirrored.Outlined.MenuBook, tr("Leaving a book"),
                tr("With the menu up, Android's back closes the book, and home and recent apps work first time. The contents have a back button too."),
            ),
            Note(Icons.Outlined.Sync, tr("Copied sections sync"), tr("Sections you copy in the text editor go to your other devices when you sync.")),
        )
        "3.6.1" -> listOf(
            Note(
                Icons.Outlined.Sync, tr("Sync brings your edits over"),
                tr("Syncing with your other devices now brings over your latest edits to a book's details, collections, text and cover, as well as where you were. The original text and cover, and a scan's pages, come too, so you can still go back to them."),
            ),
            Note(Icons.Outlined.Devices, tr("Sync one book"), tr("Tap a book in the library, then Sync, to sync just that book with your other devices.")),
            Note(
                Icons.Outlined.BarChart, tr("Your Kobo and reading stats too"),
                tr("Sync also brings over which books are on your Kobo, what was on the Kobo when it was last plugged in, and your reading stats from every device, added together."),
            ),
            Note(
                Icons.Outlined.Usb, tr("Syncs after you use your Kobo"),
                tr("When you send books to your Kobo or plug it in, KoLib syncs with your other devices nearby. One that isn't nearby catches up the next time they sync, from whichever saw the Kobo last."),
            ),
        )
        "3.6" -> listOf(
            Note(Icons.Outlined.Speed, tr("A quicker AI"), tr("Choose what runs it: the processor or the graphics chip. Test the speed in AI settings, and Automatic uses the quicker. Coming back to a chat, it picks up where it left off straight away.")),
            Note(Icons.Outlined.TravelExplore, tr("It can look things up online"), tr("Turn it on and the AI can search the web and read pages, when you ask it to or when a question needs it. Off, it can't reach the internet at all.")),
            Note(Icons.AutoMirrored.Outlined.ManageSearch, tr("It searches the book"), tr("It looks through what you've read so far for itself, never further on, and shows you where it found things. It can find passages by meaning too.")),
            Note(Icons.Outlined.AutoStories, tr("Lore"), tr("Select a name or word and tap Lore: who or what it is in the story so far, and where it first came up. It only goes by what you've read, so it gives nothing away.")),
            Note(Icons.Outlined.Image, tr("Pictures and comic pages"), tr("Ask the AI about a picture in a book, or a page of a comic.")),
            Note(Icons.Outlined.EditNote, tr("Your own instructions"), tr("Write the chat's instructions from scratch. The library's chat leaves your book list out unless you want it, and keeps to what you've told it.")),
            Note(Icons.Outlined.Palette, tr("Choose the app icon"), tr("KoLib's icon is white now. In Settings, under Look, you can choose it in the colours of any look, not just the one you use. Bookcase's is the old icon.")),
        )
        "3.5", "3.5.1" -> listOf(
            Note(
                Icons.Outlined.Dashboard, tr("A simpler layout"),
                tr("One button to filter, sort and choose how books show, a More tab, the reading settings you change most up front, and a layout for phones held sideways."),
            ),
            Note(
                Icons.Outlined.PhotoLibrary, tr("Comic editor"),
                tr("Put a comic's pages in order, turn and crop them, split two-page spreads, or split it into several comics. You can make a comic from pictures too."),
            ),
            Note(Icons.Outlined.EditNote, tr("More in the text editor"), tr("Links, tables, lists, quotes and footnotes, underline and more, special characters and a word count.")),
            Note(
                Icons.AutoMirrored.Outlined.MenuBook, tr("The book reader"),
                tr("Pages and scrolling keep their own settings. Choose where the brightness swipe works, swipe the side panels in and out with your finger, and pull up at a chapter's end for the next."),
            ),
            Note(
                Icons.Outlined.AutoStories, tr("Comics"),
                tr("A series opens beside the shelf. Send comics to another device, duplicate them or save them as files from the bar. The reader's menu stays up when you swipe to turn a page."),
            ),
            Note(Icons.Outlined.Devices, tr("Your devices"), tr("The notification says which devices you're connected to, and their battery. So does the Devices screen.")),
            Note(Icons.Outlined.Storage, tr("Storage"), tr("See how much space KoLib takes up, and by what, under More.")),
            Note(Icons.Outlined.SystemUpdate, tr("Updates and help"), tr("Check for updates under More, and report a problem on GitHub from the log.")),
            Note(Icons.Outlined.VerifiedUser, tr("Permissions in one place"), tr("What KoLib needs Android to allow is asked for on one screen.")),
            Note(Icons.Outlined.Lightbulb, tr("New tours"), tr("Short tours show you a book's options, the Comics tab and a series. Any of them can turn tours off.")),
        )
        else -> null
    }
}

/** The window of what's new in KoLib [version]: its [notes], and the way to the full notes on GitHub. */
@Composable
fun WhatsNewWindow(version: String, notes: List<WhatsNew.Note>, onDone: () -> Unit) {
    val links = LocalUriHandler.current
    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(0.92f).heightIn(max = 720.dp).testTag("whats-new"),
        ) {
            Column {
                Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 8.dp)) {
                    Icon(Icons.Outlined.NewReleases, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.size(12.dp))
                    Text(tr("What's new in KoLib {0}", version), style = MaterialTheme.typography.headlineSmall)
                    WhatsNew.seenBefore(version)?.let { said ->
                        Spacer(Modifier.size(8.dp))
                        Text(said, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("whats-new-seen-before"))
                    }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
                    notes.forEach { n ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.Top) {
                            Icon(n.icon, null, Modifier.padding(top = 2.dp).size(24.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(16.dp))
                            Column {
                                Text(n.title, style = MaterialTheme.typography.titleSmall)
                                Text(n.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 20.dp, top = 8.dp, bottom = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { runCatching { links.openUri(Updates.RELEASES) } }, modifier = Modifier.testTag("whats-new-notes")) {
                        Text(tr("Full notes on GitHub"))
                    }
                    GoldButton(onClick = onDone, modifier = Modifier.testTag("whats-new-done")) { Text(tr("Got it")) }
                }
            }
        }
    }
}

/**
 * After an update's What's new, when the reader's settings changed in it: going through the reading setup again is
 * suggested, with the way to it, and the reader's own settings, laid out anew, are worth a look.
 */
@Composable
fun ReaderChangedWindow(onSetUp: () -> Unit, onLater: () -> Unit, seenBefore: String? = null) {
    Dialog(onDismissRequest = onLater, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(0.92f).testTag("reader-changed"),
        ) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.MenuBook, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.size(12.dp))
                    Text(tr("The reader has changed"), style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.size(12.dp))
                    Text(
                        tr("Some reading settings work differently now, and there are new ones. It's worth going through the reading setup again to set them how you like."),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.size(12.dp))
                    Text(
                        tr("Have a look through the reader's settings too (tap the middle of a page, then the settings button): they're laid out in a new way."),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    seenBefore?.let { said ->
                        Spacer(Modifier.size(12.dp))
                        Text(said, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("reader-changed-seen-before"))
                    }
                }
                ButtonsAtEnd(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 20.dp, top = 16.dp, bottom = 20.dp),
                    later = { TextButton(onClick = onLater, modifier = Modifier.testTag("reader-changed-later")) { Text(tr("Not now")) } },
                    go = { GoldButton(onClick = onSetUp, modifier = Modifier.testTag("reader-changed-setup")) { Text(tr("Start the reading setup")) } },
                )
            }
        }
    }
}

/** Two buttons at the end of a window, [later] then [go]; where they don't fit side by side, [go] above [later]. */
@Composable
private fun ButtonsAtEnd(modifier: Modifier, later: @Composable () -> Unit, go: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content = { later(); go() }, modifier = modifier) { parts, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val l = parts[0].measure(loose)
        val g = parts[1].measure(loose)
        val gap = 8.dp.roundToPx()
        val w = constraints.maxWidth
        if (l.width + gap + g.width <= w) {
            val h = maxOf(l.height, g.height)
            layout(w, h) {
                g.placeRelative(w - g.width, (h - g.height) / 2)
                l.placeRelative(w - g.width - gap - l.width, (h - l.height) / 2)
            }
        } else {
            val between = 4.dp.roundToPx()
            layout(w, g.height + between + l.height) {
                g.placeRelative(w - g.width, 0)
                l.placeRelative(w - l.width, g.height + between)
            }
        }
    }
}
