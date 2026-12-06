package com.oclock.liquidglass

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure filtering, preference, deduplication, and title-splitting policy for the
 * iPhone-style top-of-screen Liquid Glass notification banner (both in-app on
 * OClock Home and floating over opened third-party apps via SYSTEM_ALERT_WINDOW).
 */
internal object IosNotificationBannerPolicy {
    const val PREFS_NAME = "oclock_notifs"
    const val KEY_BANNER_ENABLED = "ios_banner_enabled"
    private const val KEY_MUTED_PKGS = "muted_pkgs"
    const val CONNECT_GRACE_MS = 1_200L
    const val DEDUPE_WINDOW_MS = 3_000L

    private val recentLock = Any()
    private val recentFingerprints = LinkedHashMap<String, Long>(16, 0.75f, true)

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BANNER_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BANNER_ENABLED, enabled)
            .apply()
    }

    fun isPackageMuted(context: Context, packageName: String): Boolean {
        val set = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_MUTED_PKGS, emptySet())
        return set?.contains(packageName) == true
    }

    fun canDrawOverlays(context: Context): Boolean = try {
        Settings.canDrawOverlays(context)
    } catch (_: Throwable) {
        false
    }

    fun openOverlaySettings(context: Context): Boolean = try {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    } catch (_: Throwable) {
        try {
            val fallback = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun statusSummary(context: Context, hasNotificationAccess: Boolean): String = when {
        !isEnabled(context) -> "متوقفة"
        !hasNotificationAccess -> "فعّل صلاحية الإشعارات"
        !canDrawOverlays(context) -> "فعّل الظهور فوق التطبيقات"
        else -> "مفعّلة فوق التطبيقات"
    }

    /**
     * Returns true when a freshly posted system notification should pop up as a top banner.
     * Suppresses disabled state, muted apps, own package, ongoing progress, silent/low-importance
     * alerts, initial listener-connect snapshot bursts, and rapid identical reposts.
     */
    fun shouldPresent(
        enabled: Boolean,
        item: LockNotification,
        selfPackage: String,
        muted: Boolean,
        isOngoing: Boolean,
        importance: Int,
        nowMs: Long,
        listenerConnectedAtMs: Long
    ): Boolean {
        if (!enabled) return false
        if (item.packageName.isBlank() || item.packageName == selfPackage) return false
        if (muted) return false
        if (isOngoing) return false
        if (importance in 0 until NotificationManager.IMPORTANCE_DEFAULT) return false
        if (listenerConnectedAtMs > 0L && (nowMs - listenerConnectedAtMs) < CONNECT_GRACE_MS) return false

        val fp = "${item.id}|${item.title}|${item.text}"
        synchronized(recentLock) {
            val prev = recentFingerprints[fp]
            if (prev != null && (nowMs - prev) in 0L until DEDUPE_WINDOW_MS) {
                return false
            }
            recentFingerprints[fp] = nowMs
            while (recentFingerprints.size > 48) {
                val oldestKey = recentFingerprints.entries.firstOrNull()?.key ?: break
                recentFingerprints.remove(oldestKey)
            }
        }
        return true
    }

    /**
     * NotificationHub stores "$appName • $sender" inside [LockNotification.title].
     * Split cleanly so the iPhone banner shows a bold sender/headline and a clean
     * "الآن" or "الآن · appName" meta line without duplicating the app name.
     */
    fun splitDisplayTitle(item: LockNotification): Pair<String, String> {
        val prefix = "${item.appName} • "
        val headline = if (item.title.startsWith(prefix)) {
            item.title.removePrefix(prefix).trim().ifEmpty { item.appName }
        } else {
            item.title.trim().ifEmpty { item.appName }
        }
        val timeText = NotificationHub.formatRelativeTime(item.timestampMs)
        val meta = if (headline.equals(item.appName, ignoreCase = true)) {
            timeText
        } else {
            "$timeText · ${item.appName}"
        }
        return headline to meta
    }

    fun resetForTest() {
        synchronized(recentLock) {
            recentFingerprints.clear()
        }
    }
}

/**
 * Neutral #1D1E20 smoked Liquid Glass surface matching MenuDragPanel's exact tone and
 * thin directional 76° white inner specular rim — never shifts orange over warm wallpapers.
 * When attached inside MainActivity with a [backdrop], refracts a desaturated live wallpaper
 * snapshot; when floating over third-party apps via WindowManager overlay, draws a layered
 * translucent #1D1E20 frosted Liquid Glass capsule free of OEM cross-window blur artifacts.
 */
@SuppressLint("ViewConstructor")
internal class IosNotificationBannerCard(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState? = null,
    private val shell: View? = null
) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private val cornerPx = 26f * d
    private val rect = RectF()
    private val clipPath = android.graphics.Path()
    private val snapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0.06f) })
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val matrix = Matrix()
    private val loc = IntArray(2)
    private val rootLoc = IntArray(2)
    private var cachedBmp: Bitmap? = null
    private var cachedShader: BitmapShader? = null

    val baseSurfaceColor: Int = MenuDragPanel.MENU_SURFACE_COLOR

    init {
        setWillNotDraw(false)
        elevation = 20f * d
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, min(cornerPx, min(v.width, v.height) * 0.5f))
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        val r = min(cornerPx, min(w, h) * 0.5f)
        clipPath.reset()
        clipPath.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val wf = width.toFloat()
        val hf = height.toFloat()
        if (wf <= 1f || hf <= 1f) return
        val r = min(cornerPx, min(wf, hf) * 0.5f)
        rect.set(0f, 0f, wf, hf)

        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW)
        canvas.clipPath(clipPath)

        val bmp = (backdrop?.blurredBitmap ?: backdrop?.compositedBitmap ?: backdrop?.wallBitmap)?.takeIf { !it.isRecycled }
        val root = shell
        val hasLiveSnap = bmp != null && root != null && root.width > 0 && root.height > 0
        if (hasLiveSnap && bmp != null && root != null) {
            if (cachedBmp !== bmp) {
                cachedBmp = bmp
                cachedShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            cachedShader?.let { sh ->
                getLocationInWindow(loc)
                root.getLocationInWindow(rootLoc)
                val sx = if (scaleX > 0.05f) scaleX else 1f
                val sy = if (scaleY > 0.05f) scaleY else 1f
                val dx = (loc[0] - rootLoc[0]).toFloat()
                val dy = (loc[1] - rootLoc[1]).toFloat()
                matrix.reset()
                matrix.setScale(root.width.toFloat() / bmp.width / sx, root.height.toFloat() / bmp.height / sy)
                matrix.postTranslate(-dx / sx, -dy / sy)
                sh.setLocalMatrix(matrix)
                snapPaint.shader = sh
                snapPaint.alpha = 240
                canvas.drawRect(rect, snapPaint)
                snapPaint.shader = null
            }
        }

        // Neutral #1D1E20 smoked Liquid Glass body (no amber/orange color cast).
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, hf,
            if (hasLiveSnap) {
                intArrayOf(0xe8242528.toInt(), 0xe61d1e20.toInt(), 0xec191a1c.toInt())
            } else {
                intArrayOf(0xf2252629.toInt(), 0xee1d1e20.toInt(), 0xf418191b.toInt())
            },
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(rect, fillPaint)
        fillPaint.shader = null

        // Subtle curved top caustic sheen for authentic iOS 26 Liquid Glass depth.
        sheenPaint.shader = LinearGradient(
            0f, 0f, 0f, hf * 0.44f,
            intArrayOf(0x1effffff, 0x06ffffff, 0x00ffffff),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, wf, hf * 0.44f, sheenPaint)
        sheenPaint.shader = null

        canvas.restoreToCount(save)

        // Thin directional 76° white specular inner rim matching lock-screen & popup glass.
        val inset = 0.65f * d
        val rimRect = RectF(inset, inset, wf - inset, hf - inset)
        val ang = Math.toRadians(ShortcutInnerLight.ANGLE.toDouble())
        val lx = cos(ang).toFloat()
        val ly = sin(ang).toFloat()
        rimPaint.strokeWidth = 1.15f * d
        rimPaint.shader = LinearGradient(
            wf * (0.5f - lx * 0.55f), hf * (0.5f - ly * 0.55f),
            wf * (0.5f + lx * 0.55f), hf * (0.5f + ly * 0.55f),
            intArrayOf(0xa8ffffff.toInt(), 0x18ffffff, 0x14ffffff, 0x72ffffff),
            floatArrayOf(0f, 0.25f, 0.75f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rimRect, max(1f, r - inset), max(1f, r - inset), rimPaint)
        rimPaint.shader = null
    }
}

/**
 * Top-of-screen iPhone Liquid Glass notification banner with smooth rubbery SpringAnimation
 * expansion out of the top camera/status bar edge, interactive swipe-up-to-dismiss, rubber-band
 * pull-down peek to read full message text, horizontal swipe-to-clear, queued alert morphing,
 * and tap-to-open.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class IosNotificationBannerView(
    context: Context,
    backdrop: LiquidGlassShaders.BackdropState? = null,
    shell: View? = null,
    private val onOpen: (LockNotification) -> Unit = {},
    private val onDismissed: (LockNotification, Boolean) -> Unit = { _, _ -> },
    private val onFullyHidden: () -> Unit = {}
) : FrameLayout(context) {

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * d).roundToInt()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    internal val card = IosNotificationBannerCard(context, backdrop, shell)
    private val contentRow = LinearLayout(context)
    private val iconView = ImageView(context)
    private val countBadge = TextView(context)
    private val titleView = TextView(context)
    private val metaView = TextView(context)
    private val bodyView = TextView(context)
    private val grabber = View(context)

    private var activeItem: LockNotification? = null
    private var showing = false
    private var expanded = false
    private var dragging = false
    private var dragMode = 0 // 0=none, 1=vertical, 2=horizontal
    private var downRawX = 0f
    private var downRawY = 0f
    private var velocityTracker: VelocityTracker? = null
    private var topInsetPx = 0

    private val queue = ArrayDeque<Pair<LockNotification, Bitmap?>>(6)
    private val activeSprings = ArrayList<SpringAnimation>(4)
    private var autoHideRunnable: Runnable? = null

    val isBannerVisible: Boolean get() = showing
    val currentNotificationId: String? get() = activeItem?.id
    val isExpandedPeek: Boolean get() = expanded

    init {
        tag = "iosNotifBanner"
        clipChildren = false
        clipToPadding = false
        visibility = GONE
        isClickable = false
        isFocusable = false

        val iconWrap = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        iconView.apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, 10.5f * d)
                }
            }
            background = GradientDrawable().apply {
                cornerRadius = 10.5f * d
                setColor(0x26ffffff)
                setStroke(max(1, dp(0.7f)), 0x33ffffff)
            }
        }
        iconWrap.addView(iconView, LayoutParams(dp(40f), dp(40f), Gravity.CENTER))

        countBadge.apply {
            visibility = GONE
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = dp(17f)
            setPadding(dp(4f), 0, dp(4f), 0)
            background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor(0xff0a84ff.toInt())
                setStroke(max(1, dp(1f)), 0xff1d1e20.toInt())
            }
        }
        iconWrap.addView(
            countBadge,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(17f), Gravity.TOP or Gravity.START).apply {
                topMargin = -dp(3f)
                marginStart = -dp(3f)
            }
        )

        titleView.apply {
            tag = "iosBannerTitle"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            textDirection = View.TEXT_DIRECTION_LOCALE
        }
        metaView.apply {
            tag = "iosBannerMeta"
            setTextColor(0x9ef2f2f7.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8f), 0, dp(8f), 0)
        }
        bodyView.apply {
            tag = "iosBannerBody"
            setTextColor(0xeaf0f2f7.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(1.5f * d, 1.0f)
            textDirection = View.TEXT_DIRECTION_LOCALE
        }

        val headerLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(titleView, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(metaView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(headerLine, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(bodyView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(1.5f)
            })
        }

        contentRow.apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(13f), dp(11f), dp(13f), dp(8f))
            addView(iconWrap, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply {
                marginEnd = dp(11f)
            })
            addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }

        grabber.apply {
            background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor(0x42ffffff)
            }
        }

        val innerCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(contentRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(grabber, LinearLayout.LayoutParams(dp(34f), dp(3.5f)).apply {
                bottomMargin = dp(6f)
            })
        }

        card.addView(innerCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.isClickable = true
        card.isFocusable = true
        card.setOnTouchListener { _, ev -> handleCardTouch(ev) }

        val maxW = min(resources.displayMetrics.widthPixels - dp(20f), dp(420f)).coerceAtLeast(dp(260f))
        addView(
            card,
            LayoutParams(maxW, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(8f)
                bottomMargin = dp(24f)
            }
        )
    }

    fun applyTopInset(safeTopPx: Int) {
        topInsetPx = max(0, safeTopPx)
        val lp = card.layoutParams as LayoutParams
        val desired = topInsetPx + dp(8f)
        if (lp.topMargin != desired) {
            lp.topMargin = desired
            card.layoutParams = lp
        }
    }

    fun refreshGlass() {
        if (visibility == VISIBLE) card.invalidate()
    }

    /**
     * Present an iPhone-style top notification banner with elastic Dynamic-Island-like
     * expansion from the top-center edge. If another banner is already visible, smoothly
     * morph-pulses to the new alert in place.
     */
    fun show(item: LockNotification, iconBmp: Bitmap?, durationMs: Long = AUTO_HIDE_MS) {
        if (showing && dragging) {
            queue.removeAll { it.first.id == item.id }
            if (queue.size >= 4) queue.removeFirst()
            queue.addLast(item to iconBmp)
            return
        }
        val wasShowing = showing && visibility == VISIBLE && activeItem != null
        activeItem = item
        showing = true
        expanded = false
        bodyView.maxLines = 2
        bindContent(item, iconBmp, animateSwap = wasShowing)
        scheduleAutoHide(durationMs)

        val screenW = resources.displayMetrics.widthPixels
        val lp = card.layoutParams as LayoutParams
        val targetW = min(screenW - dp(20f), dp(420f)).coerceAtLeast(dp(260f))
        if (lp.width != targetW) {
            lp.width = targetW
            card.layoutParams = lp
        }

        if (wasShowing) {
            // Smooth rubbery morph-pulse in place for consecutive incoming alerts.
            cancelSprings()
            card.animate().cancel()
            card.pivotX = (if (card.width > 0) card.width else targetW) * 0.5f
            card.pivotY = 0f
            card.alpha = 1f
            card.translationX = 0f
            card.translationY = -dp(12f).toFloat()
            card.scaleX = 0.90f
            card.scaleY = 0.86f
            launchSpring(card, DynamicAnimation.TRANSLATION_Y, 0f, 340f, 0.60f, startVelocity = 140f * d)
            launchSpring(card, DynamicAnimation.SCALE_X, 1f, 320f, 0.58f)
            launchSpring(card, DynamicAnimation.SCALE_Y, 1f, 370f, 0.62f)
            card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            card.invalidate()
            return
        }

        // First entrance: bloom elastically downward from a compact capsule right at the top edge.
        cancelSprings()
        card.animate().cancel()
        visibility = VISIBLE
        card.measure(
            MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        val estH = card.measuredHeight.coerceAtLeast(dp(72f))
        val startOffsetY = -(estH + topInsetPx + dp(26f)).toFloat()
        card.pivotX = targetW * 0.5f
        card.pivotY = 0f
        card.translationX = 0f
        card.translationY = startOffsetY
        card.scaleX = 0.56f
        card.scaleY = 0.42f
        card.alpha = 0f
        card.invalidate()

        card.animate()
            .alpha(1f)
            .setDuration(145L)
            .start()
        launchSpring(card, DynamicAnimation.TRANSLATION_Y, 0f, 330f, 0.65f, startVelocity = 260f * d)
        launchSpring(card, DynamicAnimation.SCALE_X, 1f, 305f, 0.63f)
        launchSpring(card, DynamicAnimation.SCALE_Y, 1f, 365f, 0.68f)
        card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun dismissIfMatches(id: String, animated: Boolean = true) {
        queue.removeAll { it.first.id == id }
        if (showing && activeItem?.id == id) {
            dismiss(animated = animated, clearedByUser = false)
        }
    }

    fun dismiss(animated: Boolean = true, clearedByUser: Boolean = false, horizontalDir: Float = 0f) {
        cancelAutoHide()
        val old = activeItem
        if (!showing && visibility != VISIBLE) return
        if (!animated) {
            cancelSprings()
            card.animate().cancel()
            queue.clear()
            showing = false
            expanded = false
            dragging = false
            activeItem = null
            visibility = GONE
            card.translationX = 0f
            card.translationY = 0f
            card.scaleX = 1f
            card.scaleY = 1f
            card.alpha = 1f
            if (old != null) onDismissed(old, clearedByUser)
            onFullyHidden()
            return
        }

        showing = false
        dragging = false
        cancelSprings()
        card.animate().cancel()
        val w = (if (card.width > 0) card.width else card.measuredWidth).coerceAtLeast(dp(260f)).toFloat()
        val h = (if (card.height > 0) card.height else card.measuredHeight).coerceAtLeast(dp(72f)).toFloat()
        card.pivotX = w * 0.5f
        card.pivotY = 0f

        val finishAction = {
            if (!showing) {
                activeItem = null
                expanded = false
                if (old != null) onDismissed(old, clearedByUser)
                val next = queue.pollFirst()
                if (next != null) {
                    show(next.first, next.second)
                } else {
                    visibility = GONE
                    card.translationX = 0f
                    card.translationY = 0f
                    card.scaleX = 1f
                    card.scaleY = 1f
                    card.alpha = 1f
                    onFullyHidden()
                }
            }
        }

        if (abs(horizontalDir) > 0.1f) {
            val exitX = horizontalDir * (w + dp(48f))
            card.animate()
                .translationX(exitX)
                .scaleX(0.88f)
                .scaleY(0.88f)
                .alpha(0f)
                .setDuration(210L)
                .withEndAction { finishAction() }
                .start()
        } else {
            val exitY = -(h + topInsetPx + dp(32f))
            card.animate()
                .alpha(0f)
                .setDuration(175L)
                .start()
            val ySpring = launchSpring(card, DynamicAnimation.TRANSLATION_Y, exitY, 440f, 0.88f)
            launchSpring(card, DynamicAnimation.SCALE_X, 0.58f, 440f, 0.90f)
            launchSpring(card, DynamicAnimation.SCALE_Y, 0.44f, 460f, 0.90f)
            ySpring.addEndListener { _, canceled, _, _ ->
                if (!canceled) finishAction()
            }
        }
    }

    private fun bindContent(item: LockNotification, iconBmp: Bitmap?, animateSwap: Boolean) {
        val (headline, meta) = IosNotificationBannerPolicy.splitDisplayTitle(item)
        val apply = {
            titleView.text = headline
            metaView.text = meta
            bodyView.text = item.text
            if (iconBmp != null && !iconBmp.isRecycled) {
                iconView.setImageBitmap(iconBmp)
            } else {
                iconView.setImageBitmap(NotificationHub.loadPackageIcon(context, item.packageName, dp(40f)))
            }
            if (item.count > 1) {
                countBadge.visibility = VISIBLE
                countBadge.text = if (item.count > 99) "99+" else item.count.toString()
            } else {
                countBadge.visibility = GONE
            }
            contentDescription = "$headline: ${item.text}"
        }
        if (animateSwap) {
            contentRow.animate().cancel()
            contentRow.alpha = 0.25f
            contentRow.translationY = -dp(4f).toFloat()
            apply()
            contentRow.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(190L)
                .start()
        } else {
            contentRow.animate().cancel()
            contentRow.alpha = 1f
            contentRow.translationY = 0f
            apply()
        }
    }

    private fun handleCardTouch(ev: MotionEvent): Boolean {
        if (!showing) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelAutoHide()
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragging = false
                dragMode = 0
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
                card.animate().cancel()
                launchSpring(card, DynamicAnimation.SCALE_X, 0.972f, 520f, 0.78f)
                launchSpring(card, DynamicAnimation.SCALE_Y, 0.972f, 520f, 0.78f)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (dragMode == 0 && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    dragging = true
                    dragMode = if (abs(dy) >= abs(dx) * 0.85f) 1 else 2
                    cancelSprings()
                }
                if (dragMode == 1) {
                    if (dy < 0f) {
                        // Dragging up toward top edge: 1:1 follow with subtle Dynamic-Island squeeze.
                        card.translationY = dy
                        val upFrac = (-dy / dp(96f).toFloat()).coerceIn(0f, 1f)
                        card.scaleX = 1f - upFrac * 0.14f
                        card.scaleY = 1f - upFrac * 0.10f
                        card.alpha = 1f - upFrac * 0.25f
                    } else {
                        // Rubber-band pull-down peek to read full message cleanly.
                        val damped = dy * 0.34f / (1f + dy / (180f * d))
                        card.translationY = damped
                        val stretch = (damped / dp(46f).toFloat()).coerceIn(0f, 1f)
                        card.scaleX = 1f + stretch * 0.025f
                        card.scaleY = 1f + stretch * 0.03f
                        card.alpha = 1f
                        if (!expanded && dy > dp(34f)) {
                            expanded = true
                            bodyView.maxLines = 6
                            card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                    card.invalidate()
                } else if (dragMode == 2) {
                    card.translationX = dx * 0.92f
                    val frac = (abs(dx) / (card.width.coerceAtLeast(1) * 0.65f)).coerceIn(0f, 1f)
                    card.alpha = 1f - frac * 0.45f
                    card.scaleX = 1f - frac * 0.05f
                    card.scaleY = 1f - frac * 0.05f
                    card.invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.addMovement(ev)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                val vy = velocityTracker?.yVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                val canceled = ev.actionMasked == MotionEvent.ACTION_CANCEL
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                val wasDragging = dragging
                val mode = dragMode
                dragging = false
                dragMode = 0

                if (!canceled && !wasDragging && abs(dx) <= touchSlop && abs(dy) <= touchSlop) {
                    val tapped = activeItem
                    card.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    dismiss(animated = true, clearedByUser = false)
                    if (tapped != null) onOpen(tapped)
                    return true
                }

                if (!canceled && mode == 1 && (dy < -dp(28f) || vy < -650f * d)) {
                    dismiss(animated = true, clearedByUser = false)
                    return true
                }
                if (!canceled && mode == 2 && (abs(dx) > card.width * 0.30f || abs(vx) > 850f * d)) {
                    dismiss(animated = true, clearedByUser = true, horizontalDir = if (dx >= 0f) 1f else -1f)
                    return true
                }

                // Elastic snap back to resting top position.
                card.animate().alpha(1f).setDuration(140L).start()
                launchSpring(card, DynamicAnimation.TRANSLATION_X, 0f, 360f, 0.66f, startVelocity = vx * 0.25f)
                launchSpring(card, DynamicAnimation.TRANSLATION_Y, 0f, 340f, 0.64f, startVelocity = vy * 0.25f)
                launchSpring(card, DynamicAnimation.SCALE_X, 1f, 340f, 0.66f)
                launchSpring(card, DynamicAnimation.SCALE_Y, 1f, 360f, 0.68f)
                scheduleAutoHide(if (expanded) EXPANDED_HIDE_MS else AUTO_HIDE_MS)
                return true
            }
        }
        return false
    }

    private fun launchSpring(
        target: View,
        prop: DynamicAnimation.ViewProperty,
        finalPos: Float,
        stiffness: Float,
        damping: Float,
        startVelocity: Float = 0f
    ): SpringAnimation {
        val spring = SpringAnimation(target, prop).apply {
            spring = SpringForce(finalPos).apply {
                this.stiffness = stiffness
                this.dampingRatio = damping
            }
            if (startVelocity != 0f) setStartVelocity(startVelocity)
        }
        activeSprings.add(spring)
        spring.addUpdateListener { _, _, _ -> target.invalidate() }
        spring.addEndListener { _, _, _, _ -> activeSprings.remove(spring) }
        spring.animateToFinalPosition(finalPos)
        return spring
    }

    private fun cancelSprings() {
        val copy = ArrayList(activeSprings)
        activeSprings.clear()
        copy.forEach { it.cancel() }
    }

    private fun scheduleAutoHide(delayMs: Long) {
        cancelAutoHide()
        val r = Runnable { dismiss(animated = true, clearedByUser = false) }
        autoHideRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelAutoHide() {
        autoHideRunnable?.let { mainHandler.removeCallbacks(it) }
        autoHideRunnable = null
    }

    override fun onDetachedFromWindow() {
        cancelAutoHide()
        cancelSprings()
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }

    companion object {
        const val AUTO_HIDE_MS = 4_600L
        const val EXPANDED_HIDE_MS = 7_500L
    }
}

/**
 * Floating WindowManager host displaying the exact same iPhone Liquid Glass notification
 * banner at the top of the screen while ANY third-party app is open (requires SYSTEM_ALERT_WINDOW).
 * Automatically detaches its overlay window immediately after the elastic exit completes so
 * zero idle overlay window remains on screen.
 */
internal object IosNotificationBannerOverlay {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var attachedView: IosNotificationBannerView? = null
    private var attachedWm: WindowManager? = null

    fun show(context: Context, item: LockNotification, iconBmp: Bitmap? = null, forcePreview: Boolean = false): Boolean {
        val appCtx = context.applicationContext
        if (!IosNotificationBannerPolicy.canDrawOverlays(appCtx)) return false
        if (!forcePreview && !isScreenUnlockedAndInteractive(appCtx)) return false

        val run = {
            try {
                val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                if (wm != null) {
                    val view = ensureAttached(appCtx, wm)
                    if (view != null) {
                        view.applyTopInset(resolveStatusBarTopInset(appCtx, wm))
                        val icon = iconBmp ?: NotificationHub.loadPackageIcon(
                            appCtx,
                            item.packageName,
                            (40f * appCtx.resources.displayMetrics.density).roundToInt()
                        )
                        view.show(item, icon)
                    }
                }
            } catch (_: Throwable) {
                detachImmediate()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else mainHandler.post(run)
        return true
    }

    fun dismissIfShowing(id: String) {
        val run: () -> Unit = {
            attachedView?.dismissIfMatches(id, animated = true)
            Unit
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else mainHandler.post(run)
    }

    fun hideAll(animated: Boolean = false) {
        val run = {
            val v = attachedView
            if (v != null) {
                v.dismiss(animated = animated, clearedByUser = false)
                if (!animated) detachImmediate()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else mainHandler.post(run)
    }

    private fun ensureAttached(appCtx: Context, wm: WindowManager): IosNotificationBannerView? {
        attachedView?.let { if (it.isAttachedToWindow) return it }
        detachImmediate()
        val view = IosNotificationBannerView(
            context = appCtx,
            backdrop = null,
            shell = null,
            onOpen = { item ->
                OClockNotificationListenerService.sendContentIntent(appCtx, item.id, item.packageName)
            },
            onDismissed = { item, cleared ->
                if (cleared && item.isSystem && item.isDismissible) {
                    OClockNotificationListenerService.cancelById(item.id)
                }
            },
            onFullyHidden = {
                detachImmediate()
            }
        )
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = 0
            title = "OClockIosNotificationBanner"
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        return try {
            wm.addView(view, lp)
            attachedView = view
            attachedWm = wm
            view
        } catch (_: Throwable) {
            attachedView = null
            attachedWm = null
            null
        }
    }

    private fun detachImmediate() {
        val v = attachedView
        val wm = attachedWm
        attachedView = null
        attachedWm = null
        if (v != null && wm != null) {
            try {
                if (v.isAttachedToWindow) wm.removeViewImmediate(v)
            } catch (_: Throwable) {
                try { wm.removeView(v) } catch (_: Throwable) {}
            }
        }
    }

    private fun isScreenUnlockedAndInteractive(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) return false
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km != null && km.isKeyguardLocked) return false
        return true
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun resolveStatusBarTopInset(context: Context, wm: WindowManager): Int {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val ins = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
                )
                if (ins.top > 0) return ins.top
            } catch (_: Throwable) {}
        }
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val fallback = (28f * context.resources.displayMetrics.density).roundToInt()
        return if (resId > 0) context.resources.getDimensionPixelSize(resId).coerceAtLeast(fallback) else fallback
    }
}
