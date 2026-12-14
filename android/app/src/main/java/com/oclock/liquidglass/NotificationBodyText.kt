package com.oclock.liquidglass

import android.text.TextUtils
import android.widget.TextView

/**
 * One policy for every notification body renderer.
 *
 * The three notification surfaces (lock-screen card, shade card, in-app top banner) used to
 * hard-code their own `maxLines` and flip it at runtime without invalidating the previous
 * measurement. That produced both silently cut-off messages and stale card heights — the
 * vertical jump/blank gap that appears while swiping between notifications, because every
 * follower's slot is derived from the front card's measured height.
 *
 * Keep the caps here, and change them through [setLines] so a relayout is always requested
 * before the next transform pass reads the card geometry.
 */
internal object NotificationBodyText {
    /** Lock-screen stack card ([NotificationCenterView.NotificationCardRow]). */
    const val LOCK_SCREEN_LINES = 5

    /** Shade card ([NotificationShadeOverlayView.ShadeNotificationCard]) at rest. */
    const val SHADE_LINES = 3

    /** Shade card while tapped open — the same message, revealed instead of truncated. */
    const val SHADE_EXPANDED_LINES = 6

    /** In-app top banner ([IosNotificationBannerView]) at rest. */
    const val BANNER_LINES = 4

    /** In-app top banner while the user pulls down to peek at the whole message. */
    const val BANNER_PEEK_LINES = 8

    /** Expanded glass modal ([NotificationShadeOverlayView.ExpandedGlassCard]). */
    const val EXPANDED_CARD_LINES = 10

    fun configure(view: TextView, lines: Int) {
        view.maxLines = lines
        view.ellipsize = TextUtils.TruncateAt.END
    }

    /**
     * Swap the visible line cap and immediately invalidate the previous measurement.
     * Returns true when the cap actually changed, so callers can skip redundant work.
     */
    fun setLines(view: TextView, lines: Int): Boolean {
        if (view.maxLines == lines) return false
        view.maxLines = lines
        view.requestLayout()
        return true
    }

    /** Single-line height in pixels, used to estimate how much taller an expanded body gets. */
    fun bodyLineHeightPx(view: TextView): Float =
        view.lineHeight.takeIf { it > 0 }?.toFloat() ?: (view.textSize * 1.35f)
}
