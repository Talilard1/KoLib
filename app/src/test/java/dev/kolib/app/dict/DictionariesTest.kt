package dev.kolib.app.dict

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which offline dictionary is offered for each of KoLib's languages, for the language the AI answers in. */
class DictionariesTest {
    @Test
    fun oneIsOfferedForEachLanguageWhateverTheAnswersAreIn() {
        for (explainIn in listOf("en", "fr", "de", "es", "it", "nl", "pt-BR", "ro", "ru", "ja", "ko", "zh-Hans")) {
            val offered = Dictionaries.offered(explainIn)
            assertEquals(explainIn, Dictionaries.languages, offered.map { it.words })
            assertTrue(explainIn, offered.all { it.explainedIn == Dictionaries.code(explainIn) || it.explainedIn == "en" })
        }
        assertTrue(Dictionaries.offered("en").all { it.explainedIn == "en" })
    }

    @Test
    fun aDictionaryInTheAnswersLanguageIsOfferedOnlyWhenItHasEnoughWords() {
        // Italian words explained in French: 232,677 entries.
        assertEquals("it-fr", Dictionaries.offered("it", "fr")!!.id)
        // English words explained in French: 98,114.
        assertEquals("en-fr", Dictionaries.offered("en", "fr")!!.id)
        // German words explained in Spanish are only 4,174, so they're explained in English.
        assertEquals("de-en", Dictionaries.offered("de", "es")!!.id)
        // No Korean or Romanian Wiktionary.
        assertEquals("ro-en", Dictionaries.offered("ro", "ko")!!.id)
        assertEquals("ko-en", Dictionaries.offered("ko", "ro")!!.id)
        // KoLib's own names for its languages.
        assertEquals("pt-pt", Dictionaries.offered("pt", "pt-BR")!!.id)
        assertEquals("ja-zh", Dictionaries.offered("ja", "zh-Hans")!!.id)
        // The Japanese and Chinese Wiktionaries' own dictionaries came out wrong, so their words are explained in English.
        assertEquals("ja-en", Dictionaries.offered("ja", "ja")!!.id)
        assertEquals("zh-en", Dictionaries.offered("zh", "zh-Hans")!!.id)
        assertEquals("en-ja", Dictionaries.offered("en", "ja")!!.id)
        assertTrue("fr" in Dictionaries.explaining)
        assertTrue("ko" !in Dictionaries.explaining && "ro" !in Dictionaries.explaining)
    }
}
