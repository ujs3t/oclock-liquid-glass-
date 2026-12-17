package com.oclock.liquidglass

import kotlin.math.abs

/** Claims only a deliberate upward swipe from the bottom gesture band for Android's native Recents. */
internal class HomeRecentsGesture(
    private val slopPx: Float,
    private val minimumTravelPx: Float
) {
    enum class State { IDLE, TRACKING, DRAGGING }

    var state: State = State.IDLE
        private set
    private var startX = 0f
    private var startY = 0f

    fun down(x: Float, y: Float, width: Int, height: Int, edgeBandPx: Float, enabled: Boolean): Boolean {
        cancel()
        if (!enabled || width <= 0 || height <= 0 || edgeBandPx <= 0f ||
            x < width * 0.04f || x > width * 0.96f || y <= height - edgeBandPx || y > height
        ) return false
        startX = x
        startY = y
        state = State.TRACKING
        return true
    }

    /** Returns true once the parent should take ownership of this upward gesture. */
    fun move(x: Float, y: Float): Boolean {
        if (state == State.IDLE) return false
        val dx = x - startX
        val up = startY - y
        if (state == State.TRACKING) {
            if (up < -slopPx || (abs(dx) > slopPx && abs(dx) > abs(up) * 1.15f)) {
                cancel()
                return false
            }
            if (up <= slopPx || up <= abs(dx) * 1.15f) return false
            state = State.DRAGGING
        }
        return state == State.DRAGGING
    }

    fun release(x: Float, y: Float): Boolean {
        val shouldOpen = state == State.DRAGGING && startY - y >= minimumTravelPx
        cancel()
        return shouldOpen
    }

    fun cancel() {
        state = State.IDLE
        startX = 0f
        startY = 0f
    }
}
