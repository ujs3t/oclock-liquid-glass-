package com.oclock.liquidglass

import kotlin.math.abs

/** Owns only a deliberate upward swipe from the lower Home area; horizontal paging stays untouched. */
internal class HomeAppDrawerGesture(private val slop: Float, private val distance: Float) {
    enum class State { IDLE, TRACKING, DRAGGING }
    var state = State.IDLE
        private set
    var progress = 0f
        private set
    private var x0 = 0f
    private var y0 = 0f
    fun down(x: Float, y: Float, width: Int, height: Int, bottomInset: Int, eligible: Boolean) {
        cancel()
        if (!eligible || width <= 0 || height <= 0 || x < width * .06f || x > width * .94f ||
            y < height * .60f || y > height - bottomInset) return
        x0 = x; y0 = y; state = State.TRACKING
    }
    fun move(x: Float, y: Float): Boolean {
        if (state == State.IDLE) return false
        val dx = x - x0; val dy = y0 - y
        if (state == State.TRACKING) {
            if (dy < -slop || (abs(dx) > slop && abs(dx) > abs(dy))) { cancel(); return false }
            if (dy > slop && dy > abs(dx) * 1.2f) state = State.DRAGGING
        }
        if (state != State.DRAGGING) return false
        progress = (dy / distance.coerceAtLeast(1f)).coerceIn(0f, 1f)
        return true
    }
    fun release(velocityY: Float): Boolean {
        val open = state == State.DRAGGING && (progress >= .32f || (progress >= .12f && velocityY < -850f))
        cancel()
        return open
    }
    fun cancel() { state = State.IDLE; progress = 0f }
}
