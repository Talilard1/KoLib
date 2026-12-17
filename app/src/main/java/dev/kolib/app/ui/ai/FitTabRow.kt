package dev.kolib.app.ui.ai

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/**
 * A row of tabs that share its width by how long their names are, not in equal parts, so a long name ("Read ahead")
 * isn't cut short beside a short one ("Ask") on a phone. Room to spare is shared out equally. If there isn't room for
 * every name, each gives up room in proportion to its length, and its name ends in "…". A thin line runs along the
 * bottom, as under a TabRow; each tab underlines itself when chosen (see [tabUnderline]).
 */
@Composable
fun FitTabRow(modifier: Modifier = Modifier, tabs: @Composable () -> Unit) {
    val line = MaterialTheme.colorScheme.outlineVariant
    Layout(
        content = tabs,
        modifier = modifier.drawBehind {
            val thick = 1.dp.toPx()
            drawRect(line, topLeft = Offset(0f, size.height - thick), size = Size(size.width, thick))
        },
    ) { items, c ->
        if (items.isEmpty()) return@Layout layout(c.minWidth, c.minHeight) {}
        val wants = items.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val total = wants.sum()
        val room = if (c.hasBoundedWidth) c.maxWidth else total
        val widths = fitWidths(wants, room)
        val placed = items.mapIndexed { i, item -> item.measure(Constraints(widths[i], widths[i], 0, c.maxHeight)) }
        val height = (placed.maxOf { it.height }).coerceIn(c.minHeight, c.maxHeight)
        layout(room.coerceAtLeast(c.minWidth), height) {
            var x = 0
            placed.forEach { p -> p.placeRelative(x, (height - p.height) / 2); x += p.width }
        }
    }
}

/**
 * The widths of tabs that want [wants] in a row [room] wide: each gets what it wants and an equal share of the room
 * to spare, or, with too little room, its share of the room in proportion to what it wants. They always add up to
 * [room].
 */
internal fun fitWidths(wants: List<Int>, room: Int): List<Int> {
    if (wants.isEmpty()) return emptyList()
    val total = wants.sum()
    val widths = if (total <= room) {
        val each = (room - total) / wants.size
        wants.map { it + each }.toMutableList()
    } else {
        wants.map { (it.toLong() * room / total).toInt() }.toMutableList()
    }
    widths[widths.lastIndex] += room - widths.sum()
    return widths
}

/** The chosen tab's line along its bottom, fading in and out as the choice moves, as [FitTabRow]'s tabs show it. */
@Composable
fun Modifier.tabUnderline(chosen: Boolean): Modifier {
    val shown by animateFloatAsState(if (chosen) 1f else 0f, label = "tab underline")
    val color = MaterialTheme.colorScheme.primary
    return drawWithContent {
        drawContent()
        if (shown > 0f) {
            val thick = 3.dp.toPx()
            drawRect(color.copy(alpha = color.alpha * shown), topLeft = Offset(0f, size.height - thick), size = Size(size.width, thick))
        }
    }
}
