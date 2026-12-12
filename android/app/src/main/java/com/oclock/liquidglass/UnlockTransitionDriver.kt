package com.oclock.liquidglass

import android.view.Choreographer
import kotlin.math.abs

/**
 * Drives the lock -> home transition from one spring.
 *
 * Three inputs feed it: the finger (preview), the release (velocity handoff) and the
 * lock/screen-off path (animateTo). Every one of them samples [UnlockMotion], so a
 * reversed gesture swings the same scene backwards instead of restarting it.
 */
internal class UnlockTransitionDriver(
    private val onFrame: (UnlockFrame) -> Unit,
    private val onSettled: (Boolean) -> Unit,
    private val reduceMotion: () -> Boolean = { false }
) {
    private val spring = UnlockSpring(stiffness = 210f, damping = 29f, initialValue = 0f)
    private var lastNanos = 0L
    private var running = false
    private var dragging = false
    private var targetUnlocked = false

    var progress: Float = 0f
        private set
    val isRunning: Boolean get() = running
    val isDragging: Boolean get() = dragging

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastNanos == 0L) 0.016f
            else ((frameTimeNanos - lastNanos) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
            lastNanos = frameTimeNanos

            var next = spring.step(dt)
            if (next >= 1f) {
                spring.clampTo(1f)
                next = 1f
            } else if (next <= 0f) {
                spring.clampTo(0f)
                next = 0f
            }
            progress = next
            emit()

            // A clamped endpoint is already at rest; otherwise wait for the spring.
            val landed = (next >= 1f && targetUnlocked) || (next <= 0f && !targetUnlocked)
            if (landed || spring.atRest()) {
                finish(targetUnlocked)
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun emit() {
        onFrame(UnlockMotion.sample(progress, reduceMotion()))
    }

    private fun start() {
        if (!running) {
            running = true
            lastNanos = 0L
            Choreographer.getInstance().postFrameCallback(frameCallback)
        } else {
            // Keep the running frame callback; it already reads the new target.
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    private fun stopLoop() {
        if (running) {
            running = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
        lastNanos = 0L
    }

    private fun finish(unlocked: Boolean) {
        stopLoop()
        dragging = false
        progress = if (unlocked) 1f else 0f
        spring.adopt(progress, 0f)
        spring.retarget(progress)
        emit()
        onSettled(unlocked)
    }

    /** Live finger tracking. The scene follows the drag with zero added easing. */
    fun preview(value: Float) {
        stopLoop()
        dragging = true
        val clamped = value.coerceIn(0f, 1f)
        progress = clamped
        spring.adopt(clamped, 0f)
        targetUnlocked = clamped >= UnlockMotion.COMMIT_PROGRESS
        emit()
    }

    /**
     * @param velocityPxPerSecond screen velocity from the platform (negative = upward)
     * @param distancePx travel of the finger during the gesture
     */
    fun release(velocityPxPerSecond: Float, distancePx: Float, density: Float) {
        dragging = false
        val velocityDp = velocityPxPerSecond / density.coerceAtLeast(0.1f)
        val distanceDp = distancePx / density.coerceAtLeast(0.1f)
        targetUnlocked = UnlockMotion.commits(progress, velocityDp, distanceDp)
        spring.retarget(if (targetUnlocked) 1f else 0f)
        // Progress grows upward, so an upward (negative) swipe pushes it forward.
        spring.kick((-velocityPxPerSecond / (density.coerceAtLeast(0.1f) * 900f)).coerceIn(-3.2f, 3.2f))
        start()
    }

    /** Lock / screen-off / PIN exit: settle without a finger involved. */
    fun animateTo(target: Float, initialVelocity: Float = 0f) {
        dragging = false
        val goal = target.coerceIn(0f, 1f)
        targetUnlocked = goal >= 0.5f
        if (abs(goal - progress) < 0.002f) {
            finish(targetUnlocked)
            return
        }
        spring.adopt(progress, initialVelocity)
        spring.retarget(goal)
        start()
    }

    /** Immediate state, used for restore/relock without any motion. */
    fun snapTo(value: Float) {
        stopLoop()
        dragging = false
        progress = value.coerceIn(0f, 1f)
        targetUnlocked = progress >= 0.5f
        spring.adopt(progress, 0f)
        spring.retarget(progress)
        emit()
    }

    fun stop() {
        stopLoop()
        dragging = false
    }
}
