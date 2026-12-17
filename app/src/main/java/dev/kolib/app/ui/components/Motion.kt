package dev.kolib.app.ui.components

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * How KoLib moves: a few curves, lengths and springs used everywhere, so that everything that slides, fades or settles
 * feels of a piece (Material's emphasised motion). Android's own setting for animation speed (and turning animations
 * off) slows, speeds or stops all of it.
 */
object Motion {
    /** Material's emphasised curve: off quickly, then a long gentle settle. For things moving on the screen. */
    val Emphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** For what comes in: it arrives quickly and eases to a stop. */
    val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** For what goes: it eases off and leaves quickly. */
    val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** Small things: a fade, a colour, a button changing. */
    const val SHORT = 150

    /** Most things: a window coming in, a screen changing. */
    const val MEDIUM = 300

    /** Big things crossing the whole screen. */
    const val LONG = 450

    /**
     * Things gliding to new places (covers when the shelf narrows, the shelf scrolling with them): no bounce, the same
     * spring the lists' own glides use, so the two move together.
     */
    fun <T> glide(visibilityThreshold: T? = null) = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow, visibilityThreshold = visibilityThreshold)

    /** A touch answered at once: quick, with the slightest give. */
    fun <T> snappy(visibilityThreshold: T? = null) = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium, visibilityThreshold = visibilityThreshold)

    /** A screen coming in over another (a settings page, an editor): from a little to the side, fading in. */
    fun screenIn(): EnterTransition =
        slideInHorizontally(tween(MEDIUM, easing = EmphasizedDecelerate)) { it / 12 } + fadeIn(tween(MEDIUM - 60, easing = EmphasizedDecelerate))

    /** The screen under it, as one comes in: it fades back a little, quickly. */
    fun screenOutUnder(): ExitTransition = fadeOut(tween(SHORT, easing = EmphasizedAccelerate))

    /** A screen going back the way it came. */
    fun screenOut(): ExitTransition =
        slideOutHorizontally(tween(MEDIUM - 100, easing = EmphasizedAccelerate)) { it / 12 } + fadeOut(tween(MEDIUM - 120, easing = EmphasizedAccelerate))

    /** The screen under it coming back. */
    fun screenInUnder(): EnterTransition = fadeIn(tween(MEDIUM - 60, delayMillis = 40, easing = EmphasizedDecelerate))

    /** One tab's screen through to another's: the old one gone quickly, the new one rising slightly as it fades in. */
    fun fadeThroughIn(): EnterTransition =
        fadeIn(tween(210, delayMillis = 70, easing = EmphasizedDecelerate)) + scaleIn(tween(210, delayMillis = 70, easing = EmphasizedDecelerate), initialScale = 0.97f)

    fun fadeThroughOut(): ExitTransition = fadeOut(tween(70, easing = EmphasizedAccelerate))

    /** A book's page opening from the shelf: growing a little into place as it fades in. */
    fun pageIn(): EnterTransition =
        fadeIn(tween(MEDIUM - 80, easing = EmphasizedDecelerate)) + scaleIn(tween(MEDIUM, easing = EmphasizedDecelerate), initialScale = 0.94f)

    fun pageOut(): ExitTransition =
        fadeOut(tween(SHORT, easing = EmphasizedAccelerate)) + scaleOut(tween(SHORT + 30, easing = EmphasizedAccelerate), targetScale = 0.96f)

    /** The shelf coming back as a book's page closes. */
    fun shelfIn(): EnterTransition =
        fadeIn(tween(MEDIUM - 60, delayMillis = 30, easing = EmphasizedDecelerate)) + scaleIn(tween(MEDIUM, delayMillis = 30, easing = EmphasizedDecelerate), initialScale = 1.03f)

    fun shelfOut(): ExitTransition = fadeOut(tween(SHORT - 30, easing = EmphasizedAccelerate))
}

/**
 * Shrinks a little while pressed and springs back when let go, as a cover or a card does when it's touched. Goes by
 * [presses] (give the same source to its clickable), so a touch that turns into a scroll doesn't shrink it.
 */
fun Modifier.pressScale(presses: InteractionSource, pressed: Float = 0.96f): Modifier = composed {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(presses) {
        presses.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> launch { scale.animateTo(pressed, spring(dampingRatio = 1f, stiffness = 1400f)) }
                is PressInteraction.Release, is PressInteraction.Cancel -> launch { scale.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 600f)) }
            }
        }
    }
    graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

/**
 * Comes in once, when first shown: sliding [from] the side (a negative distance from the left) as it fades in. For a
 * pane opening beside the shelf, or a book's details changing in it.
 */
fun Modifier.arrives(from: Dp = 28.dp, millis: Int = Motion.MEDIUM): Modifier = composed {
    val shown = remember { Animatable(0f) }
    val distance = with(LocalDensity.current) { from.toPx() }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(millis, easing = Motion.EmphasizedDecelerate)) }
    graphicsLayer {
        val p = shown.value
        translationX = (1f - p) * distance
        alpha = (0.15f + 0.85f * p).coerceIn(0f, 1f)
    }
}

/**
 * Pops into view once, when first shown: from slightly smaller, fading in. For windows (dialogs) as they open, so they
 * grow into place rather than appear all at once.
 */
fun Modifier.popsIn(from: Float = 0.92f, millis: Int = 260): Modifier = composed {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(millis, easing = Motion.EmphasizedDecelerate)) }
    graphicsLayer {
        val p = shown.value
        val s = from + (1f - from) * p
        scaleX = s
        scaleY = s
        alpha = (p * 1.6f).coerceIn(0f, 1f)
        transformOrigin = TransformOrigin.Center
    }
}

/**
 * A page of a sideways pager of books, as it's swiped: the one leaving sinks back a little and dims while the next comes
 * up to full size, so the swipe reads as cards passing rather than a flat slide.
 */
fun Modifier.pageMotion(state: PagerState, page: Int): Modifier = graphicsLayer {
    val off = abs((state.currentPage - page) + state.currentPageOffsetFraction).coerceIn(0f, 1f)
    val s = 1f - 0.06f * off
    scaleX = s
    scaleY = s
    alpha = 1f - 0.45f * off
}
