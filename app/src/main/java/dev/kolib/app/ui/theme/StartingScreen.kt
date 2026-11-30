package dev.kolib.app.ui.theme

import android.app.Activity
import android.content.Context
import android.os.Build
import dev.kolib.app.R
import dev.kolib.app.log.AppLog

/**
 * What Android shows while KoLib starts, in the look chosen (the themes are in values/themes_starting.xml, written by
 * tools/icons/starting_screens.py): just a colour, with no icon to clash with the opening animation. The dark the opening
 * begins from in that look's colours, when the opening plays each time, so it carries straight on from it; otherwise the
 * look's own background, so the app does. KoLib tells Android which from the next start on (Android 13 and later);
 * before it has, and before Android 13, Android shows plain black.
 */
object StartingScreen {
    private const val PREFS = "starting_screen"
    private const val SET = "set"

    /** The starting theme for [look]: the opening's dark ([opening]), or the look's background. */
    fun style(look: ThemeChoice, opening: Boolean): Int = if (opening) when (look) {
        ThemeChoice.SYSTEM -> R.style.Theme_KoLib_Starting_Open_System
        ThemeChoice.LIGHT -> R.style.Theme_KoLib_Starting_Open_Light
        ThemeChoice.DARK -> R.style.Theme_KoLib_Starting_Open_Dark
        ThemeChoice.OLED -> R.style.Theme_KoLib_Starting_Open_Oled
        ThemeChoice.BOOKCASE -> R.style.Theme_KoLib_Starting_Open_Bookcase
        ThemeChoice.BOOKCASE_DARK -> R.style.Theme_KoLib_Starting_Open_BookcaseDark
        ThemeChoice.CLEAN_LIGHT -> R.style.Theme_KoLib_Starting_Open_CleanLight
        ThemeChoice.CLEAN_DARK -> R.style.Theme_KoLib_Starting_Open_CleanDark
        ThemeChoice.MANUSCRIPT -> R.style.Theme_KoLib_Starting_Open_Manuscript
        ThemeChoice.ROMANCE -> R.style.Theme_KoLib_Starting_Open_Romance
        ThemeChoice.CINEMA -> R.style.Theme_KoLib_Starting_Open_Cinema
        ThemeChoice.TERMINAL -> R.style.Theme_KoLib_Starting_Open_Terminal
        ThemeChoice.STARSHIP -> R.style.Theme_KoLib_Starting_Open_Starship
        ThemeChoice.HOLOGRAM -> R.style.Theme_KoLib_Starting_Open_Hologram
        ThemeChoice.RELIC -> R.style.Theme_KoLib_Starting_Open_Relic
    } else when (look) {
        ThemeChoice.SYSTEM -> R.style.Theme_KoLib_Starting_Look_System
        ThemeChoice.LIGHT -> R.style.Theme_KoLib_Starting_Look_Light
        ThemeChoice.DARK -> R.style.Theme_KoLib_Starting_Look_Dark
        ThemeChoice.OLED -> R.style.Theme_KoLib_Starting_Look_Oled
        ThemeChoice.BOOKCASE -> R.style.Theme_KoLib_Starting_Look_Bookcase
        ThemeChoice.BOOKCASE_DARK -> R.style.Theme_KoLib_Starting_Look_BookcaseDark
        ThemeChoice.CLEAN_LIGHT -> R.style.Theme_KoLib_Starting_Look_CleanLight
        ThemeChoice.CLEAN_DARK -> R.style.Theme_KoLib_Starting_Look_CleanDark
        ThemeChoice.MANUSCRIPT -> R.style.Theme_KoLib_Starting_Look_Manuscript
        ThemeChoice.ROMANCE -> R.style.Theme_KoLib_Starting_Look_Romance
        ThemeChoice.CINEMA -> R.style.Theme_KoLib_Starting_Look_Cinema
        ThemeChoice.TERMINAL -> R.style.Theme_KoLib_Starting_Look_Terminal
        ThemeChoice.STARSHIP -> R.style.Theme_KoLib_Starting_Look_Starship
        ThemeChoice.HOLOGRAM -> R.style.Theme_KoLib_Starting_Look_Hologram
        ThemeChoice.RELIC -> R.style.Theme_KoLib_Starting_Look_Relic
    }

    /** The colour of the starting theme [style] (by night, for System default, when the device is set to dark). */
    fun colourOf(context: Context, style: Int): Int {
        val a = context.obtainStyledAttributes(style, intArrayOf(android.R.attr.windowBackground))
        return try { a.getColor(0, 0xFF000000.toInt()) } finally { a.recycle() }
    }

    /**
     * The colour Android started KoLib on this time: that of the look it was last told, or black (before it has been, and
     * before Android 13). Read before [set], which changes it for the next start.
     */
    fun shown(context: Context): Int {
        val told = if (Build.VERSION.SDK_INT >= 33) prefs(context).getString(SET, null) else null
        val style = told?.split('|')?.takeIf { it.size == 2 }?.let { (look, opening) ->
            runCatching { style(ThemeChoice.valueOf(look), opening.toBoolean()) }.getOrNull()
        } ?: R.style.Theme_KoLib_Starting
        return colourOf(context, style)
    }

    /** Tells Android what to show while KoLib starts, from the next start on: [look]'s, the opening's dark ([opening]) or its background. */
    fun set(activity: Activity, look: ThemeChoice, opening: Boolean) {
        if (Build.VERSION.SDK_INT < 33) return
        runCatching { activity.splashScreen.setSplashScreenTheme(style(look, opening)) }
            .onSuccess { prefs(activity).edit().putString(SET, "${look.name}|$opening").apply() }
            .onFailure { AppLog.w("Screen", "Couldn't set what shows while KoLib starts", it) }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
