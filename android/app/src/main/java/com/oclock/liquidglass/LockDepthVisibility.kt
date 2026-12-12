package com.oclock.liquidglass

/** A foreground character belongs to the lock screen, never to Home. */
internal object LockDepthVisibility {
    fun alphaForHomeReveal(homeAlpha: Float): Float = 1f - homeAlpha.coerceIn(0f, 1f)
}
