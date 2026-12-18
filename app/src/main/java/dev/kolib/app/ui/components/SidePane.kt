package dev.kolib.app.ui.components

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.kolib.app.tr

/**
 * A book's details beside the shelf on a wide screen, opened by tapping the book: with a ✕ that closes them and gives
 * the shelf the whole width back (as Back does). What's in it slides in from the side as it opens, and again, from
 * the top, each time another book ([showing]) takes its place, starting at its top.
 */
@Composable
fun SidePane(onClose: () -> Unit, modifier: Modifier = Modifier, showing: Any? = null, content: @Composable () -> Unit) {
    val first = androidx.compose.runtime.remember { booleanArrayOf(true) }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp, end = 8.dp), horizontalArrangement = Arrangement.End) {
            IconButton(onClick = onClose, modifier = Modifier.testTag("side-pane-close")) { Icon(Icons.Filled.Close, tr("Close")) }
        }
        androidx.compose.runtime.key(showing) {
            val motion = androidx.compose.runtime.remember {
                if (first[0]) Modifier.arrives(from = 32.dp, millis = Motion.MEDIUM) else Modifier.entrance(Entrance.SWAP)
            }
            androidx.compose.runtime.SideEffect { first[0] = false }
            Box(Modifier.weight(1f).then(motion)) { content() }
        }
    }
}

/**
 * A shelf's scrolling, as covers or as a list, for [KeepsItsPlace]. [distanceTo] is how far the shelf has to scroll
 * for the item at a place to have its top that far down the view: exact where the item's laid out, else reckoned from
 * the rows that are (null with none).
 */
internal class ShelfScroll(
    val first: () -> Int,
    val offset: () -> Int,
    val interactions: androidx.compose.foundation.interaction.InteractionSource,
    /** The item at this place is wholly on the screen. */
    val inView: (Int) -> Boolean,
    val scrollTo: suspend (Int, Int) -> Unit,
    /** The item at this place, if it's laid out: its top and bottom on the view, and the view's own top and bottom. */
    val where: (Int) -> Placed?,
    /** As [where], for the item with this key. */
    val whereKey: (Any) -> Placed?,
    val distanceTo: (index: Int, top: Int) -> Float?,
    val viewHeight: () -> Int,
    val state: androidx.compose.foundation.gestures.ScrollableState,
)

internal class Placed(val top: Int, val bottom: Int, val viewTop: Int, val viewBottom: Int)

internal fun androidx.compose.foundation.lazy.grid.LazyGridState.shelfScroll() = ShelfScroll(
    first = { firstVisibleItemIndex }, offset = { firstVisibleItemScrollOffset }, interactions = interactionSource,
    inView = { i ->
        val info = layoutInfo
        info.visibleItemsInfo.any { it.index == i && it.offset.y >= info.viewportStartOffset && it.offset.y + it.size.height <= info.viewportEndOffset }
    },
    scrollTo = { i, o -> scrollToItem(i, o) },
    where = { i ->
        val info = layoutInfo
        info.visibleItemsInfo.firstOrNull { it.index == i }?.let { Placed(it.offset.y, it.offset.y + it.size.height, info.viewportStartOffset, info.viewportEndOffset) }
    },
    whereKey = { k ->
        val info = layoutInfo
        info.visibleItemsInfo.firstOrNull { it.key == k }?.let { Placed(it.offset.y, it.offset.y + it.size.height, info.viewportStartOffset, info.viewportEndOffset) }
    },
    distanceTo = { i, top -> gridDistance(layoutInfo, i, top) },
    viewHeight = { layoutInfo.viewportSize.height },
    state = this,
)

internal fun androidx.compose.foundation.lazy.LazyListState.shelfScroll() = ShelfScroll(
    first = { firstVisibleItemIndex }, offset = { firstVisibleItemScrollOffset }, interactions = interactionSource,
    inView = { i ->
        val info = layoutInfo
        info.visibleItemsInfo.any { it.index == i && it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }
    },
    scrollTo = { i, o -> scrollToItem(i, o) },
    where = { i ->
        val info = layoutInfo
        info.visibleItemsInfo.firstOrNull { it.index == i }?.let { Placed(it.offset, it.offset + it.size, info.viewportStartOffset, info.viewportEndOffset) }
    },
    whereKey = { k ->
        val info = layoutInfo
        info.visibleItemsInfo.firstOrNull { it.key == k }?.let { Placed(it.offset, it.offset + it.size, info.viewportStartOffset, info.viewportEndOffset) }
    },
    distanceTo = { i, top -> listDistance(layoutInfo, i, top) },
    viewHeight = { layoutInfo.viewportSize.height },
    state = this,
)

/** How far a grid scrolls to bring item [index]'s top to [top]: from where it's laid out, or rows away from those that are. */
internal fun gridDistance(info: androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo, index: Int, top: Int): Float? {
    val items = info.visibleItemsInfo
    if (items.isEmpty()) return null
    items.firstOrNull { it.index == index }?.let { return (it.offset.y - top).toFloat() }
    // Rows of covers all the same height, as many to a row as the widest row laid out has.
    val across = (items.maxOf { it.column } + 1).coerceAtLeast(1)
    val spacing = info.mainAxisItemSpacing
    return if (index > items.last().index) {
        val from = items.last()
        val rows = (from.column + (index - from.index)) / across
        (from.offset.y + rows * (from.size.height + spacing) - top).toFloat()
    } else {
        val from = items.first()
        val rows = ((from.index - index) - from.column + across - 1) / across
        (from.offset.y - rows * (from.size.height + spacing) - top).toFloat()
    }
}

/** As [gridDistance], for a list: one item to a row. */
internal fun listDistance(info: androidx.compose.foundation.lazy.LazyListLayoutInfo, index: Int, top: Int): Float? {
    val items = info.visibleItemsInfo
    if (items.isEmpty()) return null
    items.firstOrNull { it.index == index }?.let { return (it.offset - top).toFloat() }
    val spacing = info.mainAxisItemSpacing
    return if (index > items.last().index) {
        val from = items.last()
        (from.offset + (index - from.index) * (from.size + spacing) - top).toFloat()
    } else {
        val from = items.first()
        (from.offset - (from.index - index) * (from.size + spacing) - top).toFloat()
    }
}

/**
 * Glides the shelf till the item at [index] has its top [top] down the view: a scroll, not a jump, so the covers'
 * own glides to their new places carry on as it goes (a jump would stop them dead). Reckoned first, then put right
 * once the item's laid out; if it still isn't, the shelf goes straight there.
 */
internal suspend fun ShelfScroll.glideTo(index: Int, top: Int) {
    val first = distanceTo(index, top) ?: return
    // More than two screens away (an edited title sorted far off): a glide would lay out every row it passes, a frame
    // at a time, so it jumps instead; none of the covers gliding are on the screen there anyway.
    val far = where(index) == null && kotlin.math.abs(first) > 2f * viewHeight().coerceAtLeast(1)
    if (!far && kotlin.math.abs(first) >= 1f) state.animateScrollBy(first, Motion.glide(1f))
    if (where(index) == null) {
        if (top <= 0) scrollTo(index, -top) else {
            scrollTo(index, 0)
            state.scrollBy(-top.toFloat())
        }
        return
    }
    // Laid out now: exactly where it should be, to the pixel (a scroll, so nothing gliding is stopped).
    val rest = distanceTo(index, top) ?: return
    if (rest != 0f) state.scrollBy(rest)
}

/**
 * A shelf narrowed by what opens beside it (a book's details, a series) keeps the item tapped on the screen; widened
 * again when that closes, it's back where it was before, unless it was scrolled in between. [open] is what's open (null
 * for nothing), and [indexOf] its place among the shelf's items. The shelf glides there (see [glideTo]) while its covers
 * glide to their places in the narrower or wider rows, whichever row the item was in.
 */
@androidx.compose.runtime.Composable
internal fun KeepsItsPlace(scroll: ShelfScroll, open: Any?, indexOf: (Any) -> Int?) {
    val isOpen = open != null
    val latestScroll = androidx.compose.runtime.rememberUpdatedState(scroll)
    val before = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Pair<Int, Int>?>(null) }
    val scrolled = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val latestOpen = androidx.compose.runtime.rememberUpdatedState(open)
    val latestIndexOf = androidx.compose.runtime.rememberUpdatedState(indexOf)
    val margin = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.roundToPx() }
    // Where the item tapped was on the screen, wholly, before the shelf's laid out again: read as this is composed,
    // which comes before the narrower shelf's layout (on a phone or tablet, an effect only starts after it).
    val wasPlaced = androidx.compose.runtime.remember(isOpen) {
        if (!isOpen) null else androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
            open?.let { scroll.whereKey(it) }?.takeIf { it.top >= it.viewTop && it.bottom <= it.viewBottom }
        }
    }
    androidx.compose.runtime.LaunchedEffect(isOpen) {
        val was = wasPlaced
            ?: if (isOpen) latestOpen.value?.let { latestScroll.value.whereKey(it) }?.takeIf { it.top >= it.viewTop && it.bottom <= it.viewBottom } else null
        // The shelf is laid out again, narrower or wider, before it's moved.
        repeat(2) { androidx.compose.runtime.withFrameNanos { } }
        val scroll = latestScroll.value
        if (!isOpen) {
            // Closed: back where it was, if it wasn't scrolled while open; then where it is is kept note of, till it opens.
            try {
                before.value?.let { (i, o) -> if (!scrolled.value && (scroll.first() != i || scroll.offset() != o)) scroll.glideTo(i, -o) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // A finger stopped the glide back: the shelf stays where it's put.
                if (!isActive) throw e
            }
            androidx.compose.runtime.snapshotFlow { scroll.first() to scroll.offset() }.collect { before.value = it }
        } else {
            scrolled.value = false
            launch { scroll.interactions.interactions.collect { if (it is androidx.compose.foundation.interaction.DragInteraction.Start) scrolled.value = true } }
            try {
                latestOpen.value?.let(latestIndexOf.value)?.let { i ->
                    val at = scroll.where(i)
                    // As tall as it is now (the rows are taller in a narrower shelf), or as the covers that are laid out.
                    val tall = (at ?: scroll.where(scroll.first()))?.let { it.bottom - it.top }
                    when {
                        // Wholly on the screen: stays put.
                        at != null && at.top >= at.viewTop && at.bottom <= at.viewBottom -> {}
                        // It was on the screen, in a row further down: back to about where it was, the covers around it
                        // gliding into their new rows as the shelf follows it (just as for the top row).
                        was != null && tall != null -> scroll.glideTo(
                            i, was.top.coerceAtMost(was.viewBottom - margin - tall).coerceAtLeast(was.viewTop + margin),
                        )
                        // Partly: just enough to show it all.
                        at != null && at.top < at.viewTop -> scroll.glideTo(i, at.viewTop + margin)
                        at != null && at.bottom - at.top < at.viewBottom - at.viewTop -> scroll.glideTo(i, at.viewBottom - margin - (at.bottom - at.top))
                        // Off the screen: about a third of the way down.
                        else -> scroll.glideTo(i, scroll.viewHeight() / 3)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Stopped by a finger on the shelf: it's been scrolled, so it's left where it's put when this closes.
                if (!isActive) throw e
                scrolled.value = true
            }
        }
    }
}
