package com.oclock.liquidglass

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Critically-damped, frame-rate independent spring shared by the unlock transition.
 *
 * The lock screen already animates everything through springs; the unlock-to-home
 * path used a one-shot ValueAnimator, which is why it felt disconnected. This is the
 * same physical language, expressed as a deterministic integrator so the behaviour is
 * unit-tested instead of guessed on a device.
 */
internal class UnlockSpring(
    private val stiffness: Float = 230f,
    private val damping: Float = 30f,
    initialValue: Float = 0f
) {
    var value: Float = initialValue
        private set
    var velocity: Float = 0f
        private set
    var target: Float = initialValue
        private set

    fun retarget(next: Float) {
        target = next
    }

    /** Adopt an externally dragged value without injecting artificial momentum. */
    fun adopt(next: Float, nextVelocity: Float = 0f) {
        value = next
        velocity = nextVelocity
    }

    /**
     * Hand the finger's release velocity to the spring so the motion never restarts
     * from zero. Bounded so a pathological platform velocity cannot fling the scene.
     */
    fun kick(nextVelocity: Float) {
        velocity = nextVelocity.coerceIn(-40f, 40f)
    }

    /** Two semi-implicit sub-steps keep the integration stable at low frame rates. */
    fun step(dtSeconds: Float): Float {
        val dt = dtSeconds.coerceIn(0.001f, 0.040f)
        val sub = 2
        val h = dt / sub
        repeat(sub) {
            val acceleration = (target - value) * stiffness - velocity * damping
            velocity += acceleration * h
            value += velocity * h
        }
        return value
    }

    fun clampTo(next: Float) {
        value = next
        velocity = 0f
    }

    fun atRest(positionEpsilon: Float = 0.0006f, velocityEpsilon: Float = 0.02f): Boolean =
        abs(target - value) < positionEpsilon && abs(velocity) < velocityEpsilon
}

/**
 * Everything the unlock frame needs, in one immutable value.
 *
 * 0f = the lock screen exactly as it was, 1f = the home screen at rest.
 * The mapping is intentionally boring arithmetic: it can be sampled by a unit test,
 * by the drag gesture and by the settle spring with no branch duplication.
 */
internal data class UnlockFrame(
    val progress: Float,
    val wallZoomDelta: Float,
    val lockLiftDp: Float,
    val lockScale: Float,
    val lockAlpha: Float,
    val chromeAlpha: Float,
    val homeAlpha: Float,
    val homeScale: Float,
    val homeRadiusDp: Float,
    val homeLiftDp: Float,
    val iconCascade: Float,
    val dockCascade: Float,
    val dim: Float
)

internal object UnlockMotion {
    /** Radius the home screen emerges from, matching the launcher card radius language. */
    const val HOME_RADIUS_DP = 46f
    /**
     * Wallpaper push-in while the home card expands. It must stay positive:
     * the wallpaper is a CENTER_CROP ImageView, so zooming below 1 would expose
     * bare edges instead of a continuous photographic surface.
     */
    const val WALL_PUSH = 0.035f
    /** Progress at which a released drag commits to the home screen. */
    const val COMMIT_PROGRESS = 0.36f
    /** Upward release speed (dp/s) that commits even from a short drag. */
    const val COMMIT_VELOCITY_DP = 520f

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x < edge0) 0f else 1f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Accessibility: reduced motion keeps the same cross-dissolve and drops the
     * geometric expansion, so unlocking never becomes a hard cut.
     */
    fun sample(progress: Float, reduceMotion: Boolean = false): UnlockFrame {
        val p = progress.coerceIn(0f, 1f)
        if (reduceMotion) {
            val a = smoothstep(0.12f, 0.88f, p)
            return UnlockFrame(
                progress = p,
                wallZoomDelta = 0f,
                lockLiftDp = 0f,
                lockScale = 1f,
                lockAlpha = 1f - a,
                chromeAlpha = 1f - a,
                homeAlpha = a,
                homeScale = 1f,
                homeRadiusDp = 0f,
                homeLiftDp = 0f,
                iconCascade = a,
                dockCascade = a,
                dim = 0f
            )
        }

        // The lock chrome leaves first, the wallpaper recedes continuously, and the
        // home card expands over it from a rounded, slightly smaller stage.
        val lockT = smoothstep(0f, 0.70f, p)
        val chromeT = smoothstep(0f, 0.46f, p)
        val homeT = smoothstep(0.14f, 1f, p)
        val radiusT = smoothstep(0.42f, 1f, p)
        val dimT = 1f - smoothstep(0.50f, 1f, p)

        return UnlockFrame(
            progress = p,
            wallZoomDelta = WALL_PUSH * smoothstep(0f, 1f, p),
            lockLiftDp = -30f * lockT,
            lockScale = 1f - 0.09f * lockT,
            lockAlpha = (1f - lockT).pow(1.35f),
            chromeAlpha = (1f - chromeT).pow(1.5f),
            homeAlpha = homeT,
            homeScale = 0.902f + 0.098f * homeT,
            homeRadiusDp = HOME_RADIUS_DP * (1f - radiusT),
            homeLiftDp = 30f * (1f - homeT),
            iconCascade = smoothstep(0.22f, 1f, p),
            dockCascade = smoothstep(0.12f, 0.96f, p),
            dim = 0.18f * dimT
        )
    }

    /** True when a released drag should finish the unlock instead of snapping back. */
    fun commits(progress: Float, velocityDpPerSecond: Float, distanceDp: Float): Boolean =
        progress >= COMMIT_PROGRESS ||
            velocityDpPerSecond <= -COMMIT_VELOCITY_DP ||
            distanceDp >= 120f
}

/**
 * Pure cascade timing for the home entrance. One shared curve keeps icons, widgets,
 * folder cards and the dock on the same physical language as the lock screen.
 */
internal object HomeEntrance {
    const val DURATION_MS = 520f
    const val BASE_DELAY_MS = 24f
    const val STAGGER_MS = 190f
    /** Fraction of the cascade that a drag may pre-reveal; the settle owns the rest. */
    const val PREVIEW_LIMIT = 0.94f

    private const val ZETA = 0.78f
    private const val OMEGA = 11.5f
    private const val INV_SQRT2 = 0.70710678f

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x < edge0) 0f else 1f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Normalised step response of a slightly under-damped spring (≈2% overshoot). */
    fun ease(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        if (x >= 0.999f) return 1f
        val wd = OMEGA * sqrt(1f - ZETA * ZETA)
        val decay = exp(-ZETA * OMEGA * x)
        val value = 1f - decay * (cos(wd * x) + (ZETA * OMEGA / wd) * sin(wd * x))
        return value.coerceIn(0f, 1.06f)
    }

    fun alpha(t: Float): Float = smoothstep(0f, 0.52f, t)

    fun scale(t: Float): Float = 0.88f + 0.12f * ease(cappedForScale(t))

    private fun cappedForScale(t: Float) = t.coerceIn(0f, 1f)

    fun liftDp(t: Float): Float = 24f * (1f - ease(t))

    /**
     * Distance weight 0..1 from the unlock gesture origin. A missing origin falls back
     * to a calm top-left sweep so the cascade still reads as intentional.
     */
    fun weight(x: Float, y: Float, originX: Float, originY: Float, spanX: Float, spanY: Float): Float {
        val sx = if (spanX <= 0f) 1f else spanX
        val sy = if (spanY <= 0f) 1f else spanY
        val cx = (x / sx).coerceIn(0f, 1f)
        val cy = (y / sy).coerceIn(0f, 1f)
        if (originX < 0f || originY < 0f) return (cy * 0.58f + cx * 0.42f).coerceIn(0f, 1f)
        val dx = (x - originX) / sx
        val dy = (y - originY) / sy
        return (sqrt(dx * dx + dy * dy) * INV_SQRT2).coerceIn(0f, 1f)
    }

    fun delayMs(weight: Float): Float = BASE_DELAY_MS + STAGGER_MS * weight.coerceIn(0f, 1f)

    /** 0..1 local progress for one view, given the elapsed time and its cascade weight. */
    fun progress(elapsedMs: Float, weight: Float): Float =
        ((elapsedMs - delayMs(weight)) / DURATION_MS).coerceIn(0f, 1f)

    /** Drag-time reveal: deliberately stops short of the resting state. */
    fun previewLocal(cascade: Float, weight: Float): Float {
        val start = 0.45f * weight.coerceIn(0f, 1f)
        return ((cascade - start) / (1f - start)).coerceIn(0f, 1f)
    }

    fun previewAlpha(local: Float): Float =
        (smoothstep(0f, 0.42f, local) * PREVIEW_LIMIT).coerceIn(0f, 1f)

    fun previewScale(local: Float): Float = 0.90f + 0.07f * local.coerceIn(0f, 1f)

    fun previewLiftDp(local: Float): Float = 20f * (1f - local.coerceIn(0f, 1f))
}
