package dev.kolib.app.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NoticesTest {
    /** Every licence the About screen lists can be read in the app: none points at a file that isn't there. */
    @Test
    fun everyLicenceListedIsThereToRead() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val there = context.assets.list("licences")!!.toSet()
        (Notices.all + Notices.own).forEach { assertTrue("${it.name}: ${it.file}", it.file in there) }
        // The AI engine's, with the libraries it includes.
        assertTrue(Notices.all.any { it.name == "llama.cpp" && it.file == "llama.cpp-MIT.txt" })
        val text = context.assets.open("licences/llama.cpp-MIT.txt").bufferedReader().readText()
        listOf("The ggml authors", "Niels Lohmann", "Yann Collet", "William Casarin").forEach { assertTrue(it, text.contains(it)) }
    }
}
