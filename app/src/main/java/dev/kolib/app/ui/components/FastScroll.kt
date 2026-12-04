package dev.kolib.app.ui.components

import android.view.ViewConfiguration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * A thumb along the right edge of a long shelf or list, as in Mihon's library: it shows in the look's colour while the
 * shelf moves, and fades a couple of seconds after it stops. Held and dragged, it takes the shelf anywhere in it at
 * once. It isn't there when everything fits.
 */

/** [content] (a grid of covers using [state]) with a thumb to drag it by, flush with its right edge. */
@Composable
fun FastScrolled(state: LazyGridState, modifier: Modifier = Modifier.fillMaxSize(), content: @Composable () -> Unit) {
    val place = remember(state) { GridPlace(state) }
    Box(modifier) {
        content()
        Thumb(place, state, inset = 0.dp)
    }
}

/** [content] (a list using [state]) with a thumb to drag it by, a little in from its right edge. */
@Composable
fun FastScrolled(state: LazyListState, modifier: Modifier = Modifier.fillMaxSize(), content: @Composable () -> Unit) {
    val place = remember(state) { ListPlace(state) }
    Box(modifier) {
        content()
        Thumb(place, state, inset = 8.dp)
    }
}

/** How long the thumb stays after the shelf stops, and how long it takes to fade. */
private const val SHOWN_FOR = 2_000L
private val FADE_MS = ViewConfiguration.getScrollBarFadeDuration()

private val THUMB_LENGTH = 48.dp
private val THUMB_THICKNESS = 12.dp

/** Room beside the thumb that takes a finger too, so it's easy to catch. */
private val TOUCH_SLACK = 16.dp

@Composable
private fun BoxScope.Thumb(place: ShelfPlace, scrollable: ScrollableState, inset: Dp) {
    val colour = MaterialTheme.colorScheme.primary
    val alpha = remember { Animatable(0f) }
    val shown by remember { derivedStateOf { alpha.value > 0f } }
    var held by remember { mutableStateOf(false) }
    var heldAt by remember { mutableFloatStateOf(0f) }
    // Where the shelf's to go, each time the thumb's moved (numbered, so moving it to the same place again counts).
    var goTo by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    val pokes = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST) }

    LaunchedEffect(alpha) {
        pokes.collectLatest {
            alpha.snapTo(1f)
            // Stays while it's held, and fades a while after it's let go.
            snapshotFlow { held }.first { !it }
            delay(SHOWN_FOR)
            alpha.animateTo(0f, tween(FADE_MS))
        }
    }
    // Dragged: the shelf goes where the thumb is (even when it's let go of straight away).
    LaunchedEffect(place) {
        snapshotFlow { goTo }.filterNotNull().collectLatest { (_, y) -> place.goTo(place.fractionAt(y)) }
    }

    Box(
        Modifier
            .align(Alignment.TopEnd)
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                layout(placeable.width, constraints.maxHeight) {
                    // (Read while placing, so the shelf moving moves the thumb without anything being composed again.)
                    if (!place.update(constraints.maxHeight, THUMB_LENGTH.toPx(), held, scrollable.isScrollInProgress)) return@layout
                    if (place.moved) pokes.tryEmit(Unit)
                    placeable.place(0, (if (held) heldAt else place.thumbY).roundToInt())
                }
            }
            .then(
                if (shown || held) {
                    Modifier
                        // Android's back swipe from the edge doesn't take it.
                        .systemGestureExclusion()
                        .pointerInput(place) {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    heldAt = place.thumbY
                                    held = true
                                    pokes.tryEmit(Unit)
                                },
                                onDragEnd = {
                                    held = false
                                    pokes.tryEmit(Unit)
                                },
                                onDragCancel = {
                                    held = false
                                    pokes.tryEmit(Unit)
                                },
                            ) { change, dy ->
                                change.consume()
                                heldAt = (heldAt + dy).coerceIn(place.trackTop, place.trackTop + place.trackHeight)
                                goTo = (goTo?.first ?: 0) + 1 to heldAt
                            }
                        }
                } else {
                    Modifier
                },
            )
            .testTag("fast-scroll")
            .padding(start = TOUCH_SLACK, end = inset)
            .size(THUMB_THICKNESS, THUMB_LENGTH)
            .graphicsLayer { this.alpha = alpha.value }
            .background(colour, RoundedCornerShape(THUMB_THICKNESS / 2)),
    )
}

/**
 * Where a shelf is scrolled to, worked out from what's on the screen: the sizes of the rows seen so far, the others
 * taken to be like them. [update] places the thumb for it; [goTo] takes the shelf to a point along it.
 */
private abstract class ShelfPlace {
    var trackTop = 0f
        private set
    var trackHeight = 0f
        private set
    var thumbY = 0f
        private set
    /** The shelf moved (scrolled, not just changed) since the last [update]: the thumb shows. */
    var moved = false
        private set
    private var lastOffset = -1
    private var range = 0

    /** The sizes of the shelf's lines (rows, or a list's items), each with the gap after it; 0 where not seen yet. */
    protected var lines = IntArray(0)
        private set
    /** How many lines seen are of each size, for the size the others are taken to be. */
    private val sizeCounts = HashMap<Int, Int>()
    private var typical = 0

    /** Makes room for [count] lines (keeping the sizes seen of the ones that are still there). */
    protected fun resize(count: Int) {
        if (lines.size == count) return
        lines = lines.copyOf(count)
        sizeCounts.clear()
        for (size in lines) if (size > 0) sizeCounts[size] = (sizeCounts[size] ?: 0) + 1
    }

    /** How many lines the shelf has, and records the sizes of those on the screen (see [lines]). */
    protected abstract fun measureLines(): Int

    /** The line at the top of the screen, and how far its top is above the top of the shelf's items (0 or less). */
    protected abstract fun topLine(): Pair<Int, Int>?
    protected abstract val beforePadding: Int
    protected abstract val afterPadding: Int
    protected abstract val viewport: Int
    /** At the very top, or the very foot: the thumb is too, whatever the sizes of the lines not seen. */
    protected abstract val atTop: Boolean
    protected abstract val atFoot: Boolean
    protected abstract val itemCount: Int

    /** Scrolls so item [index] is at the top (or as near as it goes). */
    protected abstract suspend fun scrollToItem(index: Int)

    /** Scrolls so line [line] is at the top, [into] pixels into it. */
    protected abstract suspend fun scrollToLine(line: Int, into: Int)

    protected fun record(line: Int, size: Int) {
        if (line !in lines.indices || size <= 0) return
        val was = lines[line]
        if (was == size) return
        if (was > 0) sizeCounts[was]?.let { if (it <= 1) sizeCounts.remove(was) else sizeCounts[was] = it - 1 }
        sizeCounts[size] = (sizeCounts[size] ?: 0) + 1
        lines[line] = size
    }

    private fun sizeOf(line: Int) = lines.getOrNull(line)?.takeIf { it > 0 } ?: typical

    /** Works out where the thumb goes in a box [height] pixels tall; false if it isn't wanted (it all fits). */
    fun update(height: Int, thumbLength: Float, held: Boolean, scrolling: Boolean): Boolean {
        moved = false
        val count = measureLines()
        if (count == 0) return false
        // Lines not seen yet are taken to be like the commonest size seen.
        typical = sizeCounts.maxByOrNull { it.value }?.key ?: return false
        val (top, intoTop) = topLine() ?: return false
        var before = 0L
        for (i in 0 until top) before += sizeOf(i)
        var all = 0L
        for (i in 0 until count) all += sizeOf(i)
        val content = beforePadding + all + afterPadding
        if (content <= viewport) return false
        range = (content - viewport).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val offset = (before - intoTop).coerceIn(0, range.toLong()).toInt()
        trackTop = 0f
        trackHeight = (height - afterPadding - thumbLength).coerceAtLeast(0f)
        if (!held) {
            val fraction = when {
                atTop -> 0f
                atFoot -> 1f
                else -> (offset.toFloat() / range).coerceIn(0f, 1f)
            }
            thumbY = trackTop + trackHeight * fraction
            moved = scrolling && lastOffset >= 0 && offset != lastOffset
        }
        lastOffset = offset
        return true
    }

    /** How far along the shelf a thumb at [y] stands for, from 0 to 1. */
    fun fractionAt(y: Float): Float = if (trackHeight <= 0f) 0f else ((y - trackTop) / trackHeight).coerceIn(0f, 1f)

    /** Takes the shelf [fraction] of the way along. */
    suspend fun goTo(fraction: Float) {
        if (lines.isEmpty() || itemCount == 0) return
        // The ends exactly, whatever the lines not seen are like.
        if (fraction <= 0f) return scrollToItem(0)
        if (fraction >= 1f) return scrollToItem(itemCount - 1)
        val target = (fraction * range).roundToInt()
        var start = 0L
        for (i in lines.indices) {
            val size = sizeOf(i)
            if (start + size > target || i == lines.lastIndex) {
                scrollToLine(i, (target - start).toInt().coerceAtLeast(0))
                return
            }
            start += size
        }
    }
}

/** A grid's place, by its rows. */
private class GridPlace(private val state: LazyGridState) : ShelfPlace() {
    /** The first item of each row seen, where it's known. */
    private var rowStarts = IntArray(0)

    override val beforePadding get() = state.layoutInfo.beforeContentPadding
    override val afterPadding get() = state.layoutInfo.afterContentPadding
    override val viewport get() = state.layoutInfo.viewportSize.height
    override val atTop get() = !state.canScrollBackward
    override val atFoot get() = !state.canScrollForward
    override val itemCount get() = state.layoutInfo.totalItemsCount

    override suspend fun scrollToItem(index: Int) = state.scrollToItem(index)

    override fun measureLines(): Int {
        val info = state.layoutInfo
        val items = info.visibleItemsInfo
        val total = info.totalItemsCount
        if (total == 0 || items.isEmpty()) return 0
        val span = info.maxSpan.coerceAtLeast(1)
        // Rows from the last one seen to the end are taken to be full rows of single items.
        val last = items.last()
        val rows = (last.row + 1 + (total - 1 - last.index + span - 1) / span).coerceAtLeast(last.row + 1)
        if (rowStarts.size != rows) rowStarts = rowStarts.copyOf(rows).also { for (i in rowStarts.size until rows) it[i] = -1 }
        resize(rows)
        val spacing = info.mainAxisItemSpacing
        var row = -1
        var tallest = 0
        for (item in items) {
            if (item.row < 0) continue
            if (item.row != row) {
                if (row >= 0) record(row, tallest + spacing)
                row = item.row
                tallest = 0
                if (row in rowStarts.indices) rowStarts[row] = item.index
            }
            tallest = max(tallest, item.size.height)
        }
        if (row >= 0) record(row, tallest + spacing)
        return rows
    }

    override fun topLine(): Pair<Int, Int>? {
        val first = state.layoutInfo.visibleItemsInfo.firstOrNull { it.row >= 0 } ?: return null
        return first.row to first.offset.y
    }

    override suspend fun scrollToLine(line: Int, into: Int) {
        val info = state.layoutInfo
        if (info.totalItemsCount == 0) return
        val known = rowStarts.getOrNull(line)?.takeIf { it >= 0 }
        val index = known ?: run {
            // Counted on from the nearest row seen before it.
            val seen = (line downTo 0).firstOrNull { rowStarts.getOrNull(it)?.let { s -> s >= 0 } == true }
            if (seen == null) line * info.maxSpan else rowStarts[seen] + (line - seen) * info.maxSpan
        }
        state.scrollToItem(index.coerceIn(0, info.totalItemsCount - 1), into)
    }
}

/** A list's place, by its items. */
private class ListPlace(private val state: LazyListState) : ShelfPlace() {
    override val beforePadding get() = state.layoutInfo.beforeContentPadding
    override val afterPadding get() = state.layoutInfo.afterContentPadding
    override val viewport get() = state.layoutInfo.viewportSize.height
    override val atTop get() = !state.canScrollBackward
    override val atFoot get() = !state.canScrollForward
    override val itemCount get() = state.layoutInfo.totalItemsCount

    override suspend fun scrollToItem(index: Int) = state.scrollToItem(index)

    override fun measureLines(): Int {
        val info = state.layoutInfo
        val total = info.totalItemsCount
        if (total == 0 || info.visibleItemsInfo.isEmpty()) return 0
        resize(total)
        val spacing = info.mainAxisItemSpacing
        for (item in info.visibleItemsInfo) record(item.index, item.size + spacing)
        return total
    }

    override fun topLine(): Pair<Int, Int>? = state.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.index to it.offset }

    override suspend fun scrollToLine(line: Int, into: Int) {
        if (state.layoutInfo.totalItemsCount == 0) return
        state.scrollToItem(line.coerceIn(0, state.layoutInfo.totalItemsCount - 1), into)
    }
}
