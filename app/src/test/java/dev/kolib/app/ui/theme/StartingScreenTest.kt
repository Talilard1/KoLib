package dev.kolib.app.ui.theme

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import dev.kolib.app.ui.opening.OpeningLook
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StartingScreenTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun hex(colour: Int) = "#%08X".format(colour)

    /** Each look's starting screens are in its own colours, the opening's dark and the look's background, with no icon. */
    @Test
    fun eachLookStartsInItsOwnColours() {
        ThemeChoice.entries.forEach { look ->
            assertEquals("${look.name}, the opening's", hex(OpeningLook.of(look).night.toArgb()), hex(StartingScreen.colourOf(context, StartingScreen.style(look, opening = true))))
            assertEquals("${look.name}, the look's", hex(lookOf(look, systemDark = false).scheme.background.toArgb()), hex(StartingScreen.colourOf(context, StartingScreen.style(look, opening = false))))
        }
    }

    /** System default's background is the Dark look's by night. */
    @Test
    @Config(qualifiers = "night")
    fun systemDefaultStartsDarkByNight() {
        assertEquals(hex(lookOf(ThemeChoice.SYSTEM, systemDark = true).scheme.background.toArgb()), hex(StartingScreen.colourOf(context, StartingScreen.style(ThemeChoice.SYSTEM, opening = false))))
    }

    /** No starting screen has an icon: it would clash with the opening. */
    @Test
    fun noStartingScreenHasAnIcon() {
        val styles = listOf(dev.kolib.app.R.style.Theme_KoLib_Starting, dev.kolib.app.R.style.Theme_KoLib_Starting_Mark) +
            ThemeChoice.entries.flatMap { listOf(StartingScreen.style(it, true), StartingScreen.style(it, false)) }
        styles.forEach { style ->
            val a = context.obtainStyledAttributes(style, intArrayOf(android.R.attr.windowSplashScreenAnimatedIcon))
            val id = a.getResourceId(0, 0)
            a.recycle()
            assertEquals(context.resources.getResourceName(style), dev.kolib.app.R.drawable.splash_blank, id)
        }
    }

    /** Before Android's been told a look, it starts KoLib on black; after, on that look's, from the next start. */
    @Test
    fun whatAndroidShowsIsTheLookItWasLastTold() {
        assertEquals(hex(0xFF000000.toInt()), hex(StartingScreen.shown(context)))
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        StartingScreen.set(activity, ThemeChoice.MANUSCRIPT, opening = false)
        assertEquals(hex(lookOf(ThemeChoice.MANUSCRIPT, false).scheme.background.toArgb()), hex(StartingScreen.shown(context)))
        StartingScreen.set(activity, ThemeChoice.CINEMA, opening = true)
        assertEquals(hex(OpeningLook.of(ThemeChoice.CINEMA).night.toArgb()), hex(StartingScreen.shown(context)))
    }
}
