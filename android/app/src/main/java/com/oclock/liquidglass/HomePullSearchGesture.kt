package com.oclock.liquidglass

import kotlin.math.abs
import kotlin.math.min

/**
 * Pull-down-from-top-center gesture for launcher search.
 *
 * Kept independent from Android views so the gesture contract can be tested:
 * horizontal pager motion is never stolen, a downward pull owns the touch only
 * after slop, and the release decision includes a little elastic forgiveness.
 */
internal class HomePullSearchGesture(
    private val touchSlop: Float,
    private val openDistance: Float
) {
    enum class State { IDLE, TRACKING, PULLING }

    var state: State = State.IDLE
        private set
    var progress: Float = 0f
        private set
    var rawDistance: Float = 0f
        private set

    private var downX = 0f
    private var downY = 0f

    fun down(
        x: Float,
        y: Float,
        width: Int,
        topLimit: Float,
        eligible: Boolean,
        edgeMarginFraction: Float = 0.20f
    ) {
        reset()
        if (!eligible || width <= 0 || topLimit <= 0f) return
        val edge = edgeMarginFraction.coerceIn(0f, 0.40f)
        // Side edges remain available for system back/navigation gestures.
        if (x < width * edge || x > width * (1f - edge)) return
        if (y < 0f || y > topLimit) return
        downX = x
        downY = y
        state = State.TRACKING
    }

    /** Returns true only while this gesture should own the touch stream. */
    fun move(x: Float, y: Float): Boolean {
        if (state == State.IDLE) return false
        val dx = x - downX
        val dy = y - downY
        if (state == State.TRACKING) {
            if (dy < -touchSlop) {
                cancel()
                return false
            }
            if (abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                cancel()
                return false
            }
            if (dy > touchSlop && dy > abs(dx) * 1.15f) state = State.PULLING
        }
        if (state != State.PULLING) return false
        rawDistance = dy.coerceAtLeast(0f)
        val span = rawDistance / openDistance.coerceAtLeast(1f)
        val direct = min(1f, span)
        val extra = (span - 1f).coerceAtLeast(0f)
        // Direct until the opening point, then a soft elastic stretch.
        progress = direct + extra * .22f / (1f + extra)
        return true
    }

    /** Returns true when release should open search. Resets automatically. */
    fun release(): Boolean {
        val open = state == State.PULLING && (progress >= .72f || rawDistance >= openDistance * .82f)
        reset()
        return open
    }

    fun cancel() = reset()

    private fun reset() {
        state = State.IDLE
        progress = 0f
        rawDistance = 0f
        downX = 0f
        downY = 0f
    }
}