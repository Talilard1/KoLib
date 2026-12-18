package dev.kolib.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp

/**
 * A book's window where there's no room for the shelf beside it: a swipe left or right shows the next book on the shelf,
 * or the one before, in the shelf's order. It goes over as the tabs do, after a fifth of the way across (or a quick flick),
 * the book going back a little and fading as the next comes up, and the book shown follows along ([onShow]), so Back is
 * the shelf with that book there. Past the first or the last book, a swipe goes no further (the tabs don't change).
 * A book not on the shelf (opened from elsewhere), or the only one, is shown on its own.
 */
@Composable
fun <T> BookPages(
    books: List<T>,
    key: (T) -> Any,
    shown: T,
    onShow: (T) -> Unit,
    modifier: Modifier = Modifier.fillMaxSize(),
    page: @Composable (T) -> Unit,
) {
    val shownKey = key(shown)
    val index = books.indexOfFirst { key(it) == shownKey }
    if (index < 0 || books.size < 2) {
        Box(modifier) { page(shown) }
        return
    }
    val latestBooks by rememberUpdatedState(books)
    // Not kept when the tab is left (as rememberPagerState would): coming back to it, the shelf may be in another
    // order, and a page number kept from before would show another book. It starts at the book shown.
    val pager = remember { PagerState(currentPage = index) { latestBooks.size } }
    val latestShown by rememberUpdatedState(shownKey)
    val latestOnShow by rememberUpdatedState(onShow)
    // The book swiped to is the one shown.
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { p ->
            latestBooks.getOrNull(p)?.let { if (key(it) != latestShown) latestOnShow(it) }
        }
    }
    // Another book shown from elsewhere, or the shelf changing round it: straight there.
    LaunchedEffect(index) { if (pager.currentPage != index && !pager.isScrollInProgress) pager.scrollToPage(index) }
    val fling = PagerDefaults.flingBehavior(state = pager, pagerSnapDistance = PagerSnapDistance.atMost(1), snapPositionalThreshold = TAB_SWIPE_SHARE)
    val tabShowing = LocalTabShowing.current
    val stops = remember { StopsAtTheEnds() }
    HorizontalPager(
        pager,
        modifier.nestedScroll(stops).testTag("book-pages"),
        pageSpacing = 16.dp,
        verticalAlignment = Alignment.Top,
        key = { key(books[it]) },
        flingBehavior = fling,
    ) { p ->
        // Only the book settled on answers Back; the one coming up beside it is only drawn.
        CompositionLocalProvider(LocalTabShowing provides (tabShowing && p == pager.settledPage)) {
            Box(Modifier.fillMaxSize().pageMotion(pager, p)) { page(books[p]) }
        }
    }
}

/** What's left of a sideways swipe or fling past the first or last book: kept here, so it isn't the tabs'. */
private class StopsAtTheEnds : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = Offset(available.x, 0f)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = Velocity(available.x, 0f)
}
