package dev.kolib.app.dict

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Entries of the offline Wiktionary dictionaries, laid out as each Wiktionary lays them out, read as plain words. */
class WiktionaryEntryTest {

    @Test
    fun anEnglishEntry() {
        val r = WiktionaryEntry.read(
            """<section class="mw-parser-output" dir="ltr" lang="en"><h4>Verb</h4><ul><li>IPA<span>:</span> <span class="IPA">/bɹuːd/</span></li></ul>""" +
                """<p><span class="headword-line"><strong class="Latn headword" lang="en">brood</strong> (<i>third-person singular simple present</i> """ +
                """<b class="Latn form-of lang-en s-verb-form-form-of"><a title="broods" href="bword://broods">broods</a></b>, <i>simple past and past participle</i> """ +
                """<b class="Latn form-of"><a title="brooded" href="bword://brooded">brooded</a></b>)</span></p>""" +
                """<ol><li>To <a href="bword://sit">sit</a> on eggs to hatch them.<dl><dd><span class="h-usage-example">The hen <b>brooded</b> for weeks.</span></dd></dl>""" +
                """<ul><li>Synonyms: hatch</li></ul></li><li>To keep worrying about something &amp; think it over.</li></ol>""" +
                """<style>.x{color:red}</style></section>""",
        )!!
        assertEquals("Verb", r.entry.partOfSpeech)
        // Its meanings, without their examples and lists under them.
        assertEquals(listOf("To sit on eggs to hatch them.", "To keep worrying about something & think it over."), r.entry.senses)
        assertNull(r.formOf)
        // Its own forms, linked before its meanings; not the words linked in them.
        assertEquals(setOf("broods", "brooded"), r.forms)
    }

    @Test
    fun anEntryThatsOnlyAForm() {
        val r = WiktionaryEntry.read(
            """<section><h4>Verb</h4><p><span class="headword-line"><strong class="headword">brooded</strong></span></p><ol><li>""" +
                """<span class="form-of-definition use-with-mention">simple past and past participle of <span class="form-of-definition-link">""" +
                """<i class="Latn mention" lang="en"><a title="brood" href="bword://brood#English">brood</a></i></span></span></li></ol></section>""",
        )!!
        assertEquals("brood", r.formOf)
        assertEquals(listOf("simple past and past participle of brood"), r.entry.senses)
    }

    @Test
    fun aGermanEntryWithItsMeaningsNumbered() {
        val r = WiktionaryEntry.read(
            """<section><h4>Substantiv, n</h4><table><tr><td>Singular</td><td>Plural</td></tr><tr><td>das Haus</td><td>die Häuser</td></tr></table>""" +
                """<section><h4>Bedeutungen:</h4><dl><dd>[1] Gebäude, in dem Menschen wohnen</dd><dd>[2] Familie, Herkunft</dd></dl></section>""" +
                """<section><h4>Beispiele:</h4><dl><dd>[1] Das Haus ist groß.</dd></dl></section></section>""",
        )!!
        assertEquals("Substantiv, n", r.entry.partOfSpeech)
        assertEquals(listOf("Gebäude, in dem Menschen wohnen", "Familie, Herkunft"), r.entry.senses)
    }

    @Test
    fun aSpanishEntryWithEachMeaningUnderItsNumber() {
        val r = WiktionaryEntry.read(
            """<section><h4><span>Sustantivo femenino</span></h4><table><tr><td>Singular</td><td>Plural</td></tr><tr><td>casa</td><td>casas</td></tr></table>""" +
                """<dl><dt>1 Arquitectura.</dt><dd>Edificio para habitar.</dd><dt>2</dt><dd>Lugar donde vive una familia.</dd><dt>Sinónimos</dt><dd>hogar</dd></dl></section>""",
        )!!
        assertEquals("Sustantivo femenino", r.entry.partOfSpeech)
        assertEquals(listOf("Edificio para habitar.", "Lugar donde vive una familia."), r.entry.senses)
    }

    @Test
    fun aFrenchEntry() {
        val r = WiktionaryEntry.read(
            """<section><h4><span class="titredef">Nom commun</span> 1</h4><p><b>maison</b> féminin</p>""" +
                """<ol><li>Bâtiment servant de logis.<ul><li><i>Une maison de campagne.</i></li></ul></li><li>Famille.</li></ol></section>""",
        )!!
        assertEquals("Nom commun", r.entry.partOfSpeech)
        assertEquals(listOf("Bâtiment servant de logis.", "Famille."), r.entry.senses)
    }

    @Test
    fun aRussianEntryTakesItsKindFromWhatItSays() {
        val r = WiktionaryEntry.read(
            """<section><h4>Морфологические и синтаксические свойства</h4><p>Существительное, неодушевлённое, мужской род.</p>""" +
                """<h4>Значение</h4><ol><li>жилое здание <span class="example-fullblock">◆ Дом стоял на горе.</span></li><li>семья</li></ol></section>""",
        )!!
        assertEquals("Существительное", r.entry.partOfSpeech)
        assertEquals(listOf("жилое здание", "семья"), r.entry.senses)
    }

    @Test
    fun aJapaneseEntryKeepsItsReadings() {
        val r = WiktionaryEntry.read("""<section><h4>名詞</h4><ol><li><ruby>猫<rp>(</rp><rt>ねこ</rt><rp>)</rp></ruby>科の動物。</li></ol></section>""")!!
        assertEquals("名詞", r.entry.partOfSpeech)
        assertTrue(r.entry.senses.single(), r.entry.senses.single().contains("ねこ"))
    }

    @Test
    fun onlyAFewMeaningsAndNoneTooLong() {
        val many = (1..9).joinToString("") { "<li>Meaning $it.</li>" }
        val r = WiktionaryEntry.read("<h4>Noun</h4><ol>$many<li>${"word ".repeat(200)}</li></ol>")!!
        assertEquals(4, r.entry.senses.size)
        val long = WiktionaryEntry.read("<h4>Noun</h4><ol><li>${"word ".repeat(200)}</li></ol>")!!
        assertTrue(long.entry.senses.single().length <= 401)
        assertTrue(long.entry.senses.single().endsWith("…"))
        // Nothing to say: nothing read.
        assertNull(WiktionaryEntry.read("<h4>Noun</h4><p>See also: house.</p>"))
        assertNull(WiktionaryEntry.read(""))
    }
}
