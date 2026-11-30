package dev.kolib.app.ui.theme

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AppIconsTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val pm get() = context.packageManager

    private fun component(alias: String) = ComponentName(context.packageName, context.packageName + alias)
    private fun state(alias: String) = pm.getComponentEnabledSetting(component(alias))

    /** The home-screen icons Android would show now (only those that are on). */
    private fun onTheHomeScreen(): Set<String> = pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName), 0,
    ).map { it.activityInfo.name.removePrefix(context.packageName) }.toSet()

    /**
     * Each icon is a way in from the home screen in the manifest, with its own picture, opening the app's screen; only the
     * one KoLib's installed with is on to start with, under the name the app's screen had before (so home screens keep it).
     */
    @Test
    fun eachIconIsAWayInFromTheHomeScreen() {
        AppIcon.entries.forEach { icon ->
            val info = pm.getActivityInfo(component(icon.alias), PackageManager.MATCH_DISABLED_COMPONENTS)
            assertEquals(icon.name, icon.icon, info.icon)
            assertEquals(icon.name, "dev.kolib.app.KoLibActivity", info.targetActivity)
        }
        val original = pm.getActivityInfo(component(AppIcons.ORIGINAL), PackageManager.MATCH_DISABLED_COMPONENTS)
        assertEquals("dev.kolib.app.MainActivity", original.name)
        assertEquals(AppIcon.WHITE.icon, original.icon)
        val all = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName), PackageManager.MATCH_DISABLED_COMPONENTS,
        ).map { it.activityInfo.name.removePrefix(context.packageName) }.toSet()
        assertEquals(AppIcon.entries.map { it.alias }.toSet() + AppIcons.ORIGINAL, all)
        assertEquals(setOf(AppIcons.ORIGINAL), onTheHomeScreen())
        assertEquals(AppIcon.WHITE, AppIcons.current(context))
        // Every look has one, and the white one has none.
        assertEquals(ThemeChoice.entries.filter { it != ThemeChoice.SYSTEM }.toSet(), AppIcon.entries.mapNotNull { it.look }.toSet())
    }

    /**
     * The first icon chosen turns off the one KoLib's installed with (KoLib opens again); after that, the one that was on
     * is only put back to how the manifest has it (off), never turned off, so Android doesn't close KoLib's window.
     */
    @Test
    fun onlyTheFirstChangeTurnsAnIconOff() {
        assertTrue(AppIcons.reopens(context, AppIcon.BOOKCASE))
        assertFalse(AppIcons.reopens(context, AppIcon.WHITE))
        assertTrue(AppIcons.choose(context, AppIcon.BOOKCASE))
        assertEquals(AppIcon.BOOKCASE, AppIcons.current(context))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state(AppIcons.ORIGINAL))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, state(AppIcon.BOOKCASE.alias))
        assertEquals(setOf(AppIcon.BOOKCASE.alias), onTheHomeScreen())

        assertFalse(AppIcons.reopens(context, AppIcon.RELIC))
        assertFalse(AppIcons.choose(context, AppIcon.RELIC))
        assertEquals(AppIcon.RELIC, AppIcons.current(context))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, state(AppIcon.BOOKCASE.alias))
        assertEquals(setOf(AppIcon.RELIC.alias), onTheHomeScreen())

        // Back to white: its own copy, as the one KoLib's installed with stays off.
        assertFalse(AppIcons.choose(context, AppIcon.WHITE))
        assertEquals(AppIcon.WHITE, AppIcons.current(context))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, state(AppIcon.RELIC.alias))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state(AppIcons.ORIGINAL))
        assertEquals(setOf(AppIcon.WHITE.alias), onTheHomeScreen())
        AppIcon.entries.filter { it != AppIcon.WHITE }.forEach { assertEquals(it.name, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, state(it.alias)) }

        // And on to another without reopening.
        assertFalse(AppIcons.choose(context, AppIcon.STARSHIP))
        assertEquals(setOf(AppIcon.STARSHIP.alias), onTheHomeScreen())
    }

    /** KoLib opened again comes from the new icon, in a window of its own, the old one closed first. */
    @Test
    fun reopeningOpensKoLibFromTheNewIcon() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        AppIcons.choose(context, AppIcon.HOLOGRAM)
        AppIcons.reopen(activity, AppIcon.HOLOGRAM)
        assertTrue(activity.isFinishing)
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(component(AppIcon.HOLOGRAM.alias), started.component)
        assertEquals(Intent.ACTION_MAIN, started.action)
        assertTrue(started.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    /** In Settings: every icon to choose from, the one that's on marked; one tapped, then Change icon, is put on. */
    @Test
    fun anIconChosenIsPutOnTheHomeScreen() {
        AppIcons.choose(context, AppIcon.BOOKCASE)
        var picked: AppIcon? = null
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { AppIconPicker(AppIcon.BOOKCASE, onPick = { picked = it }, onDismiss = {}) } }
        AppIcon.entries.forEach { compose.onNodeWithTag("app-icon-${it.name.lowercase()}").assertExists() }
        compose.onNodeWithTag("app-icon-bookcase").assertIsSelected()
        compose.onNodeWithTag("app-icon-change").assertIsNotEnabled()
        compose.onNodeWithTag("app-icon-relic").performScrollTo().performClick()
        compose.onNodeWithTag("app-icon-relic").assertIsSelected()
        // Nothing's changed till Change icon's tapped; this isn't the first change, so KoLib doesn't open again.
        assertEquals(AppIcon.BOOKCASE, AppIcons.current(context))
        compose.onNodeWithTag("app-icon-reopens").assertDoesNotExist()
        compose.onNodeWithTag("app-icon-change").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { picked != null }
        assertEquals(AppIcon.RELIC, picked)
        assertEquals(AppIcon.RELIC, AppIcons.current(context))
    }

    /** The first change says KoLib will open again, for a look's icon (not for the white one it has). */
    @Test
    fun theFirstChangeSaysKoLibOpensAgain() {
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { AppIconPicker(AppIcon.WHITE, onPick = {}, onDismiss = {}) } }
        compose.onNodeWithTag("app-icon-white").assertIsSelected()
        compose.onNodeWithTag("app-icon-reopens").assertDoesNotExist()
        compose.onNodeWithTag("app-icon-terminal").performScrollTo().performClick()
        compose.onNodeWithTag("app-icon-reopens").assertExists()
    }
}
