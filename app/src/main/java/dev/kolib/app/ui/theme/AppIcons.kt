package dev.kolib.app.ui.theme

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import dev.kolib.app.R
import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import dev.kolib.app.ui.components.AlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * KoLib's icon on the home screen: the usual white one, or one in a look's colours ([look]), chosen apart from the
 * look. Each is an activity-alias in the manifest ([alias], after the package), of which one is on at a time; the white
 * one is also [AppIcons.ORIGINAL], the one KoLib is installed with.
 */
enum class AppIcon(val alias: String, val icon: Int, val look: ThemeChoice?) {
    WHITE(".icon.White", R.mipmap.ic_launcher, null),
    LIGHT(".icon.Light", R.mipmap.ic_launcher_light, ThemeChoice.LIGHT),
    DARK(".icon.Dark", R.mipmap.ic_launcher_dark, ThemeChoice.DARK),
    OLED(".icon.Oled", R.mipmap.ic_launcher_oled, ThemeChoice.OLED),
    BOOKCASE(".icon.Bookcase", R.mipmap.ic_launcher_bookcase, ThemeChoice.BOOKCASE),
    BOOKCASE_DARK(".icon.BookcaseDark", R.mipmap.ic_launcher_bookcase_dark, ThemeChoice.BOOKCASE_DARK),
    CLEAN_LIGHT(".icon.CleanLight", R.mipmap.ic_launcher_clean_light, ThemeChoice.CLEAN_LIGHT),
    CLEAN_DARK(".icon.CleanDark", R.mipmap.ic_launcher_clean_dark, ThemeChoice.CLEAN_DARK),
    MANUSCRIPT(".icon.Manuscript", R.mipmap.ic_launcher_manuscript, ThemeChoice.MANUSCRIPT),
    ROMANCE(".icon.Romance", R.mipmap.ic_launcher_romance, ThemeChoice.ROMANCE),
    CINEMA(".icon.Cinema", R.mipmap.ic_launcher_cinema, ThemeChoice.CINEMA),
    TERMINAL(".icon.Terminal", R.mipmap.ic_launcher_terminal, ThemeChoice.TERMINAL),
    STARSHIP(".icon.Starship", R.mipmap.ic_launcher_starship, ThemeChoice.STARSHIP),
    HOLOGRAM(".icon.Hologram", R.mipmap.ic_launcher_hologram, ThemeChoice.HOLOGRAM),
    RELIC(".icon.Relic", R.mipmap.ic_launcher_relic, ThemeChoice.RELIC);

    /** Its name: the look's it's in the colours of. */
    val label: String get() = look?.label ?: tr("White")
}

/**
 * Which icon KoLib has on the home screen, and changing it.
 *
 * Android closes every window of KoLib's opened from a home-screen icon that's turned off while it's open (even keeping
 * KoLib running), but not one opened from an icon put back to how the manifest has it. So the icons in the looks'
 * colours, off in the manifest, are only ever put back to that, never turned off; the one KoLib is installed with, on in
 * the manifest, has to be turned off, once, the first time another's chosen, and then KoLib's opened again from the new
 * one ([reopen]). Going back to white after that is [AppIcon.WHITE]'s own copy of it, off in the manifest like the rest.
 */
object AppIcons {
    /** The home-screen icon KoLib's installed with: the white one, under the name the app's screen had before 3.6. */
    const val ORIGINAL = ".MainActivity"

    private fun component(context: Context, alias: String) = ComponentName(context.packageName, context.packageName + alias)

    private fun state(context: Context, alias: String): Int =
        runCatching { context.packageManager.getComponentEnabledSetting(component(context, alias)) }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)

    /** Whether the icon at [alias] is on: as set, or as the manifest has it (only [ORIGINAL] is). */
    private fun isOn(context: Context, alias: String): Boolean = when (state(context, alias)) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> alias == ORIGINAL
        else -> false
    }

    /** The icon on the home screen now. */
    fun current(context: Context): AppIcon = AppIcon.entries.firstOrNull { it != AppIcon.WHITE && isOn(context, it.alias) } ?: AppIcon.WHITE

    /** Whether choosing [icon] turns off the icon KoLib's installed with, so KoLib has to be opened again ([reopen]). */
    fun reopens(context: Context, icon: AppIcon): Boolean = icon != AppIcon.WHITE && isOn(context, ORIGINAL)

    /**
     * Puts [icon] on the home screen in place of the one that's there; the new one's turned on first, so KoLib always has
     * one. Returns whether that took the icon KoLib's installed with off, which Android closes KoLib's window for
     * ([reopen] opens it again). KoLib keeps running ([PackageManager.DONT_KILL_APP]).
     */
    fun choose(context: Context, icon: AppIcon): Boolean {
        val pm = context.packageManager
        val stillOriginal = icon == AppIcon.WHITE && isOn(context, ORIGINAL)
        if (!stillOriginal) pm.setComponentEnabledSetting(component(context, icon.alias), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        AppIcon.entries.filter { it != icon && state(context, it.alias) != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT }.forEach {
            pm.setComponentEnabledSetting(component(context, it.alias), PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
        }
        val offNow = !stillOriginal && isOn(context, ORIGINAL)
        if (offNow) pm.setComponentEnabledSetting(component(context, ORIGINAL), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        AppLog.i("Settings", "App icon: ${icon.name}" + if (offNow) " (the first change: KoLib opens again)" else "")
        return offNow
    }

    /**
     * Opens KoLib again from [icon], in a window of its own, and closes [activity]'s (opened from the icon that's been
     * turned off, which Android would close anyway). Closed first, so the new one isn't put in the window that's going.
     */
    fun reopen(activity: Activity, icon: AppIcon) {
        activity.finishAndRemoveTask()
        activity.startActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component(activity, icon.alias)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /**
     * Puts the shortcuts for paired devices out again, once Android's caught up with the change: it lets go of those tied
     * to the icon that's gone. On the app's own scope, as KoLib's window may be opening again.
     */
    fun shortcutsAgain(context: Context) {
        val app = context.applicationContext as? dev.kolib.app.KoLibApp ?: return
        app.appScope.launch {
            delay(2_500)
            runCatching { dev.kolib.app.link.DeviceShortcuts.update(app, app.link.paired.value) }
                .onFailure { AppLog.w("Settings", "Couldn't put the shortcuts out again after changing the app icon", it) }
        }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** [icon] as the home screen draws it, in Android's own shape for icons. */
@Composable
private fun AppIconPicture(icon: AppIcon, size: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(1)
    val bitmap = remember(icon, px) { runCatching { context.getDrawable(icon.icon)?.toBitmap(px, px)?.asImageBitmap() }.getOrNull() }
    if (bitmap != null) Image(bitmap, null, modifier.size(size)) else Spacer(modifier.size(size))
}

/** The app icon in Settings: the one on the home screen, and a tap to choose another. */
@Composable
fun AppIconLine(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var current by remember { mutableStateOf(AppIcons.current(context)) }
    var choosing by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().clickable { choosing = true }.padding(vertical = 8.dp, horizontal = 4.dp).testTag("app-icon"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconPicture(current, 40.dp, Modifier.padding(horizontal = 2.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(tr("App icon"), style = MaterialTheme.typography.titleSmall)
            Text(current.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (choosing) AppIconPicker(current, onPick = { current = it }, onDismiss = { choosing = false })
}

private const val PER_ROW = 4

/**
 * Choosing KoLib's icon: the white one, and one in each look's colours, whichever look is on. One tapped is marked;
 * Change icon puts it on the home screen (opening KoLib again the first time: see [AppIcons]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppIconPicker(current: AppIcon, onPick: (AppIcon) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var chosen by remember { mutableStateOf(current) }
    var changing by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("App icon")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // Four to a row, as wide as there's room for, the last row's left over kept to the columns.
                FlowRow(
                    Modifier.fillMaxWidth(), maxItemsInEachRow = PER_ROW,
                    horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AppIcon.entries.forEach { icon ->
                        val on = icon == chosen
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .then(if (on) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)
                                .clickable(role = Role.RadioButton) { chosen = icon }
                                .semantics { selected = on }
                                .padding(vertical = 8.dp, horizontal = 4.dp)
                                .testTag("app-icon-${icon.name.lowercase()}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            AppIconPicture(icon, 52.dp)
                            Text(
                                icon.label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
                                maxLines = 2, modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    repeat((PER_ROW - AppIcon.entries.size % PER_ROW) % PER_ROW) { Spacer(Modifier.weight(1f)) }
                }
                if (remember(chosen) { AppIcons.reopens(context, chosen) }) {
                    Text(
                        tr("The first time, KoLib closes and opens again to change its icon."),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 12.dp).testTag("app-icon-reopens"),
                    )
                }
                Text(
                    tr("On some phones, KoLib has to be put back on the home screen from the apps screen after a change. Notifications may keep the white icon."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = chosen != current && !changing,
                onClick = {
                    val icon = chosen
                    changing = true
                    scope.launch {
                        val reopen = withContext(Dispatchers.IO) {
                            runCatching { AppIcons.choose(context, icon) }.onFailure { AppLog.w("Settings", "Couldn't change the app icon", it) }.getOrNull()
                        }
                        changing = false
                        if (reopen == null) return@launch
                        onPick(icon)
                        AppIcons.shortcutsAgain(context)
                        val activity = context.activity()
                        if (reopen && activity != null) AppIcons.reopen(activity, icon) else onDismiss()
                    }
                },
                modifier = Modifier.testTag("app-icon-change"),
            ) { Text(tr("Change icon")) }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("app-icon-cancel")) { Text(tr("Cancel")) } },
    )
}
