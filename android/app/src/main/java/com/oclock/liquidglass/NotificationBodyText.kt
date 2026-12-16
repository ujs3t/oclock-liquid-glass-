package com.oclock.liquidglass

import android.content.res.Resources
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.widget.TextView
import kotlin.math.max
import kotlin.math.roundToInt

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
    /**
     * Lock-screen stack card ([NotificationCenterView.NotificationCardRow]).
     *
     * Compact by design: the collapsed lock-screen card is a small notification glance —
     * title plus two body lines — no matter how long the message is (the rest ends with an
     * ellipsis), so the card stays about the size of the music player and never grows into
     * the clock or the bottom shortcuts.
     */
    const val LOCK_SCREEN_LINES = 2

    /** Lock-screen card title size; shared with the fixed card box below. */
    const val LOCK_SCREEN_TITLE_SP = 14.5f

    /** Lock-screen card body size; shared with the fixed card box below. */
    const val LOCK_SCREEN_BODY_SP = 12.5f

    /**
     * Deterministic line advance (sp) for the lock-screen title and body. Every card uses the same
     * line boxes instead of letting each notification's script (Arabic fallback, emoji) resize the
     * card; long content simply stops at [LOCK_SCREEN_LINES] with an ellipsis.
     */
    const val LOCK_SCREEN_TITLE_LINE_SP = 21f
    const val LOCK_SCREEN_BODY_LINE_SP = 18f

    /** Top/bottom padding of a lock-screen card (11dp each). */
    const val LOCK_SCREEN_CARD_PADDING_V_DP = 11f

    /** Header row above the lock-screen deck (clear button + padding). */
    const val LOCK_SCREEN_HEADER_HEIGHT_DP = 40f

    /** Top padding of the lock-screen card list. */
    const val LOCK_SCREEN_LIST_TOP_PAD_DP = 6f

    /** Gap kept between the collapsed deck and the flashlight/camera shortcut row. */
    const val LOCK_SCREEN_STACK_CLEARANCE_DP = 4f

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

    /** Exact pixel advance of one lock-screen card line box. */
    fun lockScreenLinePx(resources: Resources, lineHeightSp: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, lineHeightSp, resources.displayMetrics
        ).roundToInt()

    private fun fontMetricsFor(
        resources: Resources,
        textSizeSp: Float,
        bold: Boolean
    ): Paint.FontMetricsInt {
        val paint = Paint()
        if (bold) paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        paint.textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, textSizeSp, resources.displayMetrics
        )
        return paint.fontMetricsInt
    }

    /**
     * Height a TextView reports for [lines] lines locked by [lockScreenLineBox]:
     * (lines - 1) × line advance plus the font's full top/bottom box (font padding stays on so
     * tall Arabic marks keep their headroom). The font box is never smaller than one line
     * advance, which also keeps the box deterministic when metrics are unavailable.
     */
    private fun lockedTextHeightPx(fm: Paint.FontMetricsInt, linePx: Int, lines: Int): Int =
        (lines - 1) * linePx + max(fm.bottom - fm.top, linePx)

    private fun lockedTextHeightPx(
        resources: Resources,
        lineHeightSp: Float,
        textSizeSp: Float,
        bold: Boolean,
        lines: Int
    ): Int = lockedTextHeightPx(
        fontMetricsFor(resources, textSizeSp, bold),
        lockScreenLinePx(resources, lineHeightSp),
        lines
    )

    /** Fixed pixel height of the lock-screen card title box (one line). */
    fun lockScreenTitleBoxPx(resources: Resources): Int =
        lockedTextHeightPx(resources, LOCK_SCREEN_TITLE_LINE_SP, LOCK_SCREEN_TITLE_SP, bold = true, lines = 1)

    /** Fixed pixel height of the lock-screen card body box ([LOCK_SCREEN_LINES] lines). */
    fun lockScreenBodyBoxPx(resources: Resources): Int =
        lockedTextHeightPx(resources, LOCK_SCREEN_BODY_LINE_SP, LOCK_SCREEN_BODY_SP, bold = false, lines = LOCK_SCREEN_LINES)

    /**
     * Fixed compact height of every lock-screen stack card in pixels: padding plus the title
     * and body boxes. Content never changes it — a one-line notification and a long message
     * are the same small card, and anything past the second line is cut with an ellipsis.
     */
    fun lockScreenCardHeightPx(resources: Resources): Int {
        val padding = (LOCK_SCREEN_CARD_PADDING_V_DP * resources.displayMetrics.density).roundToInt()
        return padding * 2 + lockScreenTitleBoxPx(resources) + lockScreenBodyBoxPx(resources)
    }

    /**
     * Lock a title/body view to a fixed line box and return the exact box height. Fallback line
     * spacing is turned off (API 28+) so a line never grows just because a notification contains
     * Arabic or an emoji, and the line spacing is pinned so lines stack at exactly
     * [lockScreenLinePx]. Font padding stays on for the font's top headroom, and the returned
     * height includes it so a full [lines]-line message never clips.
     */
    fun lockScreenLineBox(view: TextView, lineHeightSp: Float, lines: Int): Int {
        val linePx = lockScreenLinePx(view.resources, lineHeightSp)
        val fm = view.paint.fontMetricsInt
        val natural = fm.descent - fm.ascent
        view.setIncludeFontPadding(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) view.setFallbackLineSpacing(false)
        view.setLineSpacing((linePx - natural).toFloat(), 1f)
        return lockedTextHeightPx(fm, linePx, lines)
    }

    /**
     * Room reserved below the front card's bottom edge for the follower cards in the collapsed
     * stack, so the whole deck stays above the flashlight/camera shortcut row. Follower slots
     * mirror `NotificationCenterView.sampleDeckSlot`: each follower peeks [peek] dp below the
     * stack top and is scaled around a pivot at 35% of the card height, so its bottom edge sits
     * at `peek + 0.35h + 0.65h * scale` from the stack top.
     */
    private val LOCK_SCREEN_FOLLOWER_SLOTS = arrayOf(
        floatArrayOf(11f, 0.945f),
        floatArrayOf(20f, 0.89f),
        floatArrayOf(22f, 0.85f)
    )

    fun lockScreenPeekReservePx(resources: Resources, itemCount: Int): Int {
        if (itemCount <= 1) return 0
        val dens = resources.displayMetrics.density
        val cardH = lockScreenCardHeightPx(resources).toFloat()
        val visibleFollowers = minOf(itemCount - 1, LOCK_SCREEN_FOLLOWER_SLOTS.size)
        var reserve = 0f
        for (i in 0 until visibleFollowers) {
            val slot = LOCK_SCREEN_FOLLOWER_SLOTS[i]
            val bottom = slot[0] * dens + 0.35f * cardH + 0.65f * cardH * slot[1]
            reserve = max(reserve, bottom - cardH)
        }
        // Two dp of rounding slack on top of the tallest follower bottom.
        return (max(0f, reserve) + 2f * dens).roundToInt()
    }

    /**
     * Total height of the lock-screen deck when collapsed: header, list top padding, one fixed
     * card and the follower peek reserve. Shared by the lock-screen layout and the clock limits
     * so the stack can never be drawn over the flashlight/camera buttons.
     */
    fun lockScreenStackHeightPx(resources: Resources, itemCount: Int): Int {
        val dens = resources.displayMetrics.density
        val header = (LOCK_SCREEN_HEADER_HEIGHT_DP * dens).roundToInt()
        val listTop = (LOCK_SCREEN_LIST_TOP_PAD_DP * dens).roundToInt()
        val peek = lockScreenPeekReservePx(resources, itemCount)
        return header + listTop + lockScreenCardHeightPx(resources) + peek
    }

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
