package dev.kolib.app.ui.ai

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.kolib.app.tr

/**
 * The switch that lets the AI look a book up online as well as read it, for Read ahead and for writing a book's
 * description: each has its own, off to start with.
 */
@Composable
fun OnlineSwitch(
    on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, tag: String = "online-switch",
    onText: String? = null,
) {
    Row(
        modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!on) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr("Look up online"), style = MaterialTheme.typography.titleSmall)
            Text(
                if (on) onText ?: tr("The AI also looks the book up on the web.") else tr("Off, the AI only reads the book."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = on, onCheckedChange = onChange, enabled = enabled, modifier = Modifier.testTag(tag))
    }
}
