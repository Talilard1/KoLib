package dev.kolib.app.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.kolib.app.tr

/**
 * The library's Sync: with the user's other devices ([devices], when one is paired), and with the plugged-in Kobo
 * ([kobo], when it has books whose reading can be synced). With both, a menu asks which; with neither, nothing shows.
 */
@Composable
internal fun LibrarySyncButton(devices: (() -> Unit)?, kobo: (() -> Unit)?, modifier: Modifier = Modifier, buttonModifier: Modifier = Modifier) {
    if (devices == null && kobo == null) return
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(
            onClick = {
                when {
                    devices != null && kobo != null -> menu = true
                    devices != null -> devices()
                    else -> kobo?.invoke()
                }
            },
            modifier = buttonModifier.testTag("library-sync"),
        ) {
            Icon(
                Icons.Outlined.Sync,
                when {
                    kobo == null -> tr("Sync with your devices")
                    devices == null -> tr("Sync reading with the Kobo")
                    else -> tr("Sync")
                },
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(tr("With your devices")) },
                leadingIcon = { Icon(Icons.Outlined.Devices, null) },
                onClick = { menu = false; devices?.invoke() },
                modifier = Modifier.testTag("library-sync-devices"),
            )
            DropdownMenuItem(
                text = { Text(tr("Reading with the Kobo")) },
                leadingIcon = { Icon(Icons.Outlined.Usb, null) },
                onClick = { menu = false; kobo?.invoke() },
                modifier = Modifier.testTag("library-sync-kobo"),
            )
        }
    }
}
