package dev.kolib.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Putting books in a collection, renaming one and deleting one, as a book's list of collections sees it. */
class CollectionEditsTest {

    @Test
    fun addsAtTheEndOnce() {
        assertEquals(listOf("Fantasy", "To read"), CollectionEdits.add(listOf("Fantasy"), "  To read "))
        assertNull("in it already, in other capitals", CollectionEdits.add(listOf("Fantasy"), "FANTASY"))
        assertNull("a blank name changes nothing", CollectionEdits.add(listOf("Fantasy"), "   "))
    }

    @Test
    fun renamesInPlaceAndJoinsOneItsInAlready() {
        assertEquals(listOf("A", "Epic fantasy", "C"), CollectionEdits.rename(listOf("A", "fantasy", "C"), "Fantasy", "Epic fantasy"))
        // In both: the two become one, where the first was.
        assertEquals(listOf("Sci-fi", "Classics"), CollectionEdits.rename(listOf("SF", "Classics", "Sci-fi"), "sf", "Sci-fi"))
        // Only the capitals change.
        assertEquals(listOf("Fantasy"), CollectionEdits.rename(listOf("fantasy"), "fantasy", "Fantasy"))
        assertNull("not in it", CollectionEdits.rename(listOf("A"), "B", "C"))
        assertNull("the same name", CollectionEdits.rename(listOf("A"), "A", "A"))
        assertNull("a blank name", CollectionEdits.rename(listOf("A"), "A", " "))
    }

    @Test
    fun removesWhicheverItsIn() {
        assertEquals(listOf("B"), CollectionEdits.remove(listOf("a", "B", "c"), listOf("A", "C", "D")))
        assertEquals(emptyList<String>(), CollectionEdits.remove(listOf("A"), listOf("a")))
        assertNull(CollectionEdits.remove(listOf("A"), listOf("B")))
    }

    @Test
    fun spellsANameAsTheCollectionThereAlready() {
        assertEquals("Science Fiction", CollectionEdits.spelling(" science fiction ", listOf("Fantasy", "Science Fiction ")))
        assertEquals("New one", CollectionEdits.spelling(" New one ", listOf("Fantasy")))
    }

    @Test
    fun theKobosOwnNamesAndBlankOnesCantBeUsed() {
        assertEquals(CollectionEdits.Problem.EMPTY, CollectionEdits.problem("  "))
        assertEquals(CollectionEdits.Problem.KOBO_OWN, CollectionEdits.problem("Wishlist"))
        assertEquals(CollectionEdits.Problem.KOBO_OWN, CollectionEdits.problem(" shortlist"))
        assertNull(CollectionEdits.problem("Wish list for later"))
    }
}
