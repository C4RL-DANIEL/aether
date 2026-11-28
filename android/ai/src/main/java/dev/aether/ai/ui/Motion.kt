package dev.aether.ai.ui

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween

/**
 * One motion vocabulary for the Aether AI app.
 *
 * Every animation in the app picks a spec from here instead of inventing a
 * tween. The reason is not tidiness: ad-hoc durations drift, so a press felt
 * snappier than a page change for no designed reason, and two screens opening
 * felt like different apps. Each curve carries a different job —
 *
 *  - [press] is fast and heavily damped. A finger expects the surface to give
 *    immediately and to stop moving as soon as it stops.
 *  - [settle] is for anything that arrives or changes position. A little
 *    overshoot is what makes a list feel physical rather than switched on.
 *  - [page] is heavier and softer, because large surfaces moving at press speed
 *    read as a glitch.
 *  - [snap] follows a finger or a toggle. Overshoot there reads as a bug.
 *  - [meter] moves a number that is supposed to be true. It glides, but it
 *    never passes the value it is animating towards, because a gauge that
 *    overshoots is a gauge that lies.
 *
 * Alpha is the exception: a spring on opacity spends most of its time in the
 * last few percent and looks smeared, so fades stay short and eased.
 *
 * Durations stay under ~400ms: the AI app streams tokens continuously, and a
 * motion longer than that starts colliding with its own next refresh.
 */
object Motion {

    /* --------------------------------------------------------------- springs */

    private const val PRESS_DAMPING = 0.55f
    private const val PRESS_STIFFNESS = 900f
    private const val SETTLE_DAMPING = 0.82f
    private const val SETTLE_STIFFNESS = 420f
    private const val PAGE_DAMPING = 0.9f
    private const val PAGE_STIFFNESS = 260f
    private const val SNAP_DAMPING = 1f
    private const val SNAP_STIFFNESS = 1400f
    private const val METER_DAMPING = 1f
    private const val METER_STIFFNESS = 320f

    /** How far a surface gives under a finger, and how much it dims. */
    const val PRESS_SCALE = 0.96f
    const val PRESS_ALPHA = 0.92f

    /** List rows arrive one after another rather than all at once. */
    const val STAGGER_MS = 45L
    const val LIST_ENTER_FADE_MS = 320

    /** Ambient loops. Slower than anything the user drives. */
    const val GRID_MS = 9_000
    const val PULSE_MS = 1_100
    const val GLOW_MS = 2_200
    const val TYPING_MS = 600
    const val TYPING_STAGGER_MS = 160
    const val CARET_MS = 520

    /** Press feedback. Damped enough that nothing visibly wobbles. */
    fun <T> press(): FiniteAnimationSpec<T> = spring(PRESS_DAMPING, PRESS_STIFFNESS)

    /** Entrances and position changes, with a touch of overshoot. */
    fun <T> settle(): FiniteAnimationSpec<T> = spring(SETTLE_DAMPING, SETTLE_STIFFNESS)

    /** Pages and sheets: slower, softer, no bounce. */
    fun <T> page(): FiniteAnimationSpec<T> = spring(PAGE_DAMPING, PAGE_STIFFNESS)

    /** Sliders, switches, anything tracking a finger. No overshoot. */
    fun <T> snap(): FiniteAnimationSpec<T> = spring(SNAP_DAMPING, SNAP_STIFFNESS)

    /** Gauges and progress fills: quick, but never past the real value. */
    fun <T> meter(): FiniteAnimationSpec<T> = spring(METER_DAMPING, METER_STIFFNESS)

    /* ----------------------------------------------------------------- fades */

    private val ease = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    fun fadeInSpec(duration: Int = 220): FiniteAnimationSpec<Float> = tween(duration, easing = ease)

    fun fadeOutSpec(duration: Int = 180): FiniteAnimationSpec<Float> = tween(duration, easing = ease)

    /* ----------------------------------------------------------- transitions */

    /** A sheet rising from the bottom edge. */
    fun sheetIn(): EnterTransition =
        slideInVertically(page()) { it / 3 } + fadeIn(fadeInSpec())

    fun sheetOut(): ExitTransition =
        slideOutVertically(settle()) { it / 4 } + fadeOut(fadeOutSpec())

    /** A page pushed in from the trailing edge. */
    fun pushIn(): EnterTransition =
        slideInHorizontally(page()) { it / 4 } + fadeIn(fadeInSpec(200))

    fun pushOut(): ExitTransition =
        slideOutHorizontally(page()) { it / 6 } + fadeOut(fadeOutSpec(200))

    /**
     * A page change between siblings, where [forward] is true when the new page
     * sits to the right of the old one. The outgoing page leaves the opposite
     * way, so the two never travel over each other.
     */
    fun pageChange(forward: Boolean): ContentTransform {
        val enter = slideInHorizontally(page()) { width ->
            if (forward) width / 3 else -width / 3
        } + fadeIn(fadeInSpec(200))
        val exit = slideOutHorizontally(page()) { width ->
            if (forward) -width / 8 else width / 8
        } + fadeOut(fadeOutSpec(160))
        return enter togetherWith exit
    }

    /** A transient bar dropping in from the top. */
    fun dropIn(): EnterTransition =
        slideInVertically(settle()) { -it } + fadeIn(fadeInSpec(180))

    fun dropOut(): ExitTransition =
        slideOutVertically(settle()) { -it } + fadeOut(fadeOutSpec(140))

    /** A list row, a reply or a card arriving: fade plus a short rise. */
    fun riseIn(): EnterTransition =
        slideInVertically(settle()) { it / 5 } + fadeIn(fadeInSpec())

    /** Small, quiet swaps: a toast appearing, a button changing role. */
    fun softIn(): EnterTransition = fadeIn(fadeInSpec(180))

    fun softOut(): ExitTransition = fadeOut(fadeOutSpec(160))
}
