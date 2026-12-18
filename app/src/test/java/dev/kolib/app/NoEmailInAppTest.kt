package dev.kolib.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No email address goes into the app's own code, texts or settings. An address in the app once had Google Play Protect
 * call KoLib unsafe, so one creeping back in fails the build. The font and library licences KoLib must carry name their
 * authors, so they are left out.
 */
class NoEmailInAppTest {

    @Test
    fun theAppHasNoEmailAddressInIt() {
        val main = File("src/main")
        assertTrue("run from the app folder", main.isDirectory)
        val kinds = setOf("kt", "java", "xml", "json", "txt", "md", "html", "properties")
        val found = main.walkTopDown()
            .onEnter { it.name != "licences" }
            .filter { it.isFile && it.extension.lowercase() in kinds }
            .flatMap { file -> EMAIL.findAll(file.readText()).map { "${file.relativeTo(main)}: ${it.value}" } }
            .toList()
        assertTrue("Email addresses in the app:\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test
    fun theCheckFindsAnAddressAndLeavesKotlinLabelsAlone() {
        assertTrue(EMAIL.containsMatchIn("""const val SUPPORT = "someone.name+kolib@mail.example.com""""))
        assertTrue(EMAIL.containsMatchIn("Send logs to reader@gmail.com"))
        assertTrue(!EMAIL.containsMatchIn("this@BoxWithConstraints.maxWidth"))
        assertTrue(!EMAIL.containsMatchIn("return@forEach"))
        assertTrue(!EMAIL.containsMatchIn("this@reader.page"))
    }

    private companion object {
        val EMAIL = Regex("""(?<![A-Za-z0-9._%+-])(?!this@)[A-Za-z0-9._%+-]+@[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,}(?![A-Za-z0-9-])""")
    }
}
