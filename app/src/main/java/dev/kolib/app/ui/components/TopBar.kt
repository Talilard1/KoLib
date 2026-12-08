package dev.kolib.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.kolib.app.tr

/**
 * How the tops of the library and the Kobo look. Modern: the name and buttons, with a search button that opens a search
 * box in the bar, and the tabs straight under them, all staying put. Classic: a search box always there under the name,
 * and the top slides away as the books are scrolled ([hides]; it can be kept put).
 */
@Stable
class TopBarLook(modern: Boolean = true, hides: Boolean = true) {
    var modern by mutableStateOf(modern)
    var hides by mutableStateOf(hides)
}

val LocalTopBarLook = compositionLocalOf { TopBarLook() }

/** Whether a top that slides away as the books are scrolled ([usually]) does, as chosen: never in the modern look. */
@Composable
fun topSlidesAway(usually: Boolean): Boolean {
    val look = LocalTopBarLook.current
    return usually && !look.modern && look.hides
}

/** The modern look's search button, beside the AI's: it opens the search box in the bar. */
@Composable
fun SearchButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier.testTag("top-search")) { Icon(Icons.Filled.Search, tr("Search")) }
}

/**
 * A bar's name, and with the search open ([open]), a way back that closes it ([onClose]) and the search box ([field]),
 * which has the rest of the room. The name goes where there isn't room for it as well, so the way back takes its place.
 * [titleText] is the name in words, to see how much room it needs.
 */
@Composable
fun TitleWithSearch(
    open: Boolean,
    onClose: () -> Unit,
    titleText: String,
    title: @Composable () -> Unit,
    field: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    titleStyle: TextStyle = MaterialTheme.typography.titleLarge,
    /** Just opened from its button: the search box takes the typing, with the keyboard up (then [onFocused]). */
    focusNow: Boolean = false,
    onFocused: () -> Unit = {},
) {
    if (!open) {
        Box(modifier) { title() }
        return
    }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val titleWidth = remember(titleText, titleStyle, density) { with(density) { measurer.measure(titleText, titleStyle).size.width.toDp() } }
    BoxWithConstraints(modifier) {
        // The name stays beside the search only with room for a good-sized search box as well.
        val roomForTitle = maxWidth - titleWidth - 16.dp >= 48.dp + SEARCH_ROOM
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (roomForTitle) {
                title()
                Spacer(Modifier.width(16.dp))
            }
            IconButton(onClick = onClose, modifier = Modifier.testTag("top-search-close")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Close the search")) }
            val focus = remember { FocusRequester() }
            // Opened from its button: straight in, with the keyboard up. (Not when it shows for a search begun elsewhere,
            // a tag tapped, say, nor each time it's back on the screen.)
            LaunchedEffect(focusNow) {
                if (focusNow) {
                    runCatching { focus.requestFocus() }
                    onFocused()
                }
            }
            // The words in it at their usual size, in a bar's title too (where words are bigger).
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides MaterialTheme.typography.bodyLarge) {
                field(Modifier.weight(1f).focusRequester(focus).testTag("top-search-field"))
            }
        }
    }
}

/** How wide a search box is at the least, beside a bar's name. */
private val SEARCH_ROOM = 240.dp

/** The choice of top, Modern or Classic, and in the classic one, whether it slides away: in the Display tab and in Settings. */
@Composable
fun ColumnScope.TopBarChoices(look: TopBarLook = LocalTopBarLook.current, heading: Boolean = true) {
    if (heading) SheetHeading(tr("Top bar"))
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("top-bar-look")) {
        listOf(true to tr("Modern"), false to tr("Classic")).forEachIndexed { i, (modern, label) ->
            SegmentedButton(
                selected = look.modern == modern,
                onClick = { look.modern = modern },
                shape = SegmentedButtonDefaults.itemShape(i, 2),
                modifier = Modifier.testTag(if (modern) "top-bar-modern" else "top-bar-classic"),
            ) { FittedText(label, style = MaterialTheme.typography.labelLarge, smallest = 0.7f) }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        if (look.modern) tr("A search button by the AI's opens a search box at the top. The top stays put.")
        else tr("A search box under the name, always there."),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (!look.modern) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .toggleable(look.hides, role = Role.Switch) { look.hides = it }
                .testTag("top-bar-hides"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(tr("Slides away as you scroll"), style = MaterialTheme.typography.titleSmall)
                Text(tr("The top goes up out of the way as the books are scrolled down, and comes back on a scroll up."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = look.hides, onCheckedChange = null)
        }
    }
}
