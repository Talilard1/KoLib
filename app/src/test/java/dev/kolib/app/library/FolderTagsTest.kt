package dev.kolib.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** A book's folder names as tags and collections, for books added from a folder. */
class FolderTagsTest {

    @Test
    fun eachFolderItsInGivesAName() {
        assertEquals(listOf("Fantasy", "Epic"), FolderTags.names("Fantasy/Epic"))
        assertEquals(listOf("Sci-Fi"), FolderTags.names(" Sci-Fi /"))
        assertEquals(emptyList<String>(), FolderTags.names(null))
    }

    @Test
    fun foldersNamedAfterTheBookArentTaken() {
        // A Calibre library: the author's folder, then the book's with its number.
        assertEquals(
            listOf("Fantasy"),
            FolderTags.names("Fantasy/Sanderson, Brandon/Mistborn (12)", "Mistborn", listOf("Brandon Sanderson")),
        )
        assertEquals(listOf("Classics"), FolderTags.names("Classics/Homer/The Odyssey", "The Odyssey", listOf("Homer")))
        assertEquals(emptyList<String>(), FolderTags.names("J.R.R. Tolkien", "The Hobbit", listOf("J. R. R. Tolkien")))
        // The same name twice in a path is one tag.
        assertEquals(listOf("Fantasy", "Epic"), FolderTags.names("Fantasy/Epic/fantasy"))
    }

    @Test
    fun namesAreAddedAfterTheOnesThereInAnyCapitals() {
        assertEquals(listOf("fantasy", "Owned", "Epic"), FolderTags.add(listOf("fantasy", "Owned"), listOf("Fantasy", "Epic")))
        val have = listOf("Fantasy", "Epic")
        assertSame(have, FolderTags.add(have, listOf("epic", "FANTASY")))
        assertEquals(listOf("Epic"), FolderTags.add(emptyList(), listOf("Epic")))
    }
}
