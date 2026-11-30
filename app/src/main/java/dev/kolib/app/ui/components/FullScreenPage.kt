package dev.kolib.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import dev.kolib.app.tr
import dev.kolib.app.ui.reader.EdgeBackIndicator
import dev.kolib.app.ui.reader.EdgeBackState
import dev.kolib.app.ui.reader.edgeBackSwipe
import dev.kolib.app.ui.theme.appBackdrop

/**
 * A page of its own over the whole screen, on any device and either way up (a popup is too small for a long page on a
 * phone, and cramped on a phone held sideways): a bar at the top with a way back and its [title] (and [actions], for
 * anything else on that bar), and the page under it, in the app's backdrop. It's a window of its own, so it opens over
 * whatever's on screen, the book included. Back closes it; with [kolibBack], so does KoLib's own back swipe in from the
 * sides, as in the book open under it. The page is given the rest of the screen, at most [maxWidth] wide, in the middle.
 */
@Composable
fun FullScreenWindow(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    kolibBack: Boolean = false,
    backTag: String? = null,
    maxWidth: Dp = 1200.dp,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // A dialog is a window of its own: a pen's tap on a text box in it opens the keyboard, as in the app's other dialogs.
        PenTapsOpenTheKeyboard {
            FullScreenPage(title, onBack, modifier, kolibBack, backTag, maxWidth, actions, content)
        }
    }
}

/** What's in a [FullScreenWindow]: for a page that's in a window of its own already. */
@Composable
fun FullScreenPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    kolibBack: Boolean = false,
    backTag: String? = null,
    maxWidth: Dp = 1200.dp,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    // Dark icons on the bars over a light look, light ones over a dark look.
    val light = MaterialTheme.colorScheme.background.luminance() > 0.5f
    SideEffect {
        window?.let { w ->
            WindowCompat.getInsetsController(w, view).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
    }
    // KoLib's back swipe, as in the book open under it: the sides are kept from Android's own.
    val backSwipe = remember { EdgeBackState() }
    Box(Modifier.fillMaxSize().appBackdrop().edgeBackSwipe(backSwipe, kolibBack, onBack).then(modifier)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack, modifier = backTag?.let { Modifier.testTag(it) } ?: Modifier) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Back"))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    actions()
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                    Column(Modifier.widthIn(max = maxWidth).fillMaxSize(), content = content)
                }
            }
        }
        if (kolibBack) {
            Box(Modifier.align(Alignment.CenterStart).width(48.dp).fillMaxHeight().systemGestureExclusion())
            Box(Modifier.align(Alignment.CenterEnd).width(48.dp).fillMaxHeight().systemGestureExclusion())
            EdgeBackIndicator(backSwipe)
        }
    }
}
