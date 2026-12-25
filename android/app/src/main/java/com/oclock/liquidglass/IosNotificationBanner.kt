package com.oclock.liquidglass

import android.annotation.SuppressLint
import android.app.Dialog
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
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.ContextThemeWrapper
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
import androidx.annotation.RequiresApi
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure filtering, preference, deduplication, clock-origin geometry, and 3-tier title-splitting
 * policy for the iOS 27 beta Liquid Glass top notification banner (both in-app on OClock Home
 * and floating over opened third-party apps via SYSTEM_ALERT_WINDOW).
 */
internal object IosNotificationBannerPolicy {
    const val PREFS_NAME = "oclock_notifs"
    const val KEY_BANNER_ENABLED = "ios_banner_enabled"
    const val KEY_BANNER_LIGHT_GLASS = "ios_banner_light_glass"
    private const val KEY_MUTED_PKGS = "muted_pkgs"
    const val CONNECT_GRACE_MS = 1_200L
    const val DEDUPE_WINDOW_MS = 3_000L
    const val STALE_ARRIVAL_MS = 20_000L

    /** Horizontal pivot fraction right under the status-bar clock (LTR top-left, RTL top-right). */
    const val CLOCK_PIVOT_LTR = 0.13f
    const val CLOCK_PIVOT_RTL = 0.87f

    /** Perceptual luminance threshold above which clear transparent Liquid Glass flips to dark ink. */
    const val DARK_INK_LUMINANCE_THRESHOLD = 0.54f

    /** Sleek compact banner width margins & cap (dp). */
    const val HORIZONTAL_MARGIN_DP = 19f
    const val MAX_WIDTH_DP = 364f
    const val MIN_WIDTH_DP = 240f
    const val CORNER_RADIUS_DP = 21f

    /** Flat dark iOS-style notification material (v1.9.75): solid surface, no glass sampling. */
    const val NOTIFICATION_FLAT_DARK_MATERIAL = true

    /** Steady drop-shadow elevation for the flat banner (v1.9.78): constant through animations. */
    const val FLAT_ELEVATION_DP = 3.5f
    const val ICON_SIZE_DP = 34f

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

    /** True (default) = clear transparent Liquid Glass with light blur & adaptive ink. */
    fun isLightGlass(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BANNER_LIGHT_GLASS, true)

    fun setLightGlass(context: Context, light: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BANNER_LIGHT_GLASS, light)
            .apply()
    }

    fun clockOriginPivotFraction(isRtl: Boolean): Float =
        if (isRtl) CLOCK_PIVOT_RTL else CLOCK_PIVOT_LTR

    fun computeBannerWidthPx(screenWidthPx: Int, density: Float): Int {
        val marginPx = (HORIZONTAL_MARGIN_DP * 2f * density).roundToInt()
        // v1.9.82: on wide/landscape screens the portrait 364dp cap leaves the
        // banner stranded narrow in the middle; widen to ~66% of the screen
        // (system heads-up proportion) while portrait stays exactly as before.
        val maxPx = if (density > 0f && screenWidthPx / density > 480f) {
            (screenWidthPx * 0.66f).roundToInt()
        } else {
            (MAX_WIDTH_DP * density).roundToInt()
        }
        val minPx = (MIN_WIDTH_DP * density).roundToInt()
        return min(screenWidthPx - marginPx, maxPx).coerceAtLeast(minPx)
    }

    fun usesDarkInkForLuminance(lightGlass: Boolean, backdropLum: Float): Boolean =
        lightGlass && backdropLum >= DARK_INK_LUMINANCE_THRESHOLD

    /**
     * Sample mean perceptual luminance (0..1) inside the banner's resting screen rect on [snap]
     * so transparent non-milky Liquid Glass automatically selects crisp white ink over dark
     * widgets/wallpapers and crisp dark ink over bright backgrounds.
     */
    fun sampleBackdropLuminance(
        snap: Bitmap?,
        leftPx: Float,
        topPx: Float,
        widthPx: Float,
        heightPx: Float,
        screenW: Float,
        screenH: Float
    ): Float {
        if (snap == null || snap.isRecycled || snap.width <= 0 || snap.height <= 0) return 0.22f
        if (screenW <= 1f || screenH <= 1f || widthPx <= 1f || heightPx <= 1f) return 0.22f
        if (Build.VERSION.SDK_INT >= 26 && snap.config == Bitmap.Config.HARDWARE) return 0.22f
        val cols = 10
        val rows = 4
        var sum = 0f
        var count = 0
        val bw = snap.width - 1
        val bh = snap.height - 1
        for (r in 0 until rows) {
            val fy = (topPx + heightPx * ((r + 0.5f) / rows)) / screenH
            val py = (fy * bh).roundToInt().coerceIn(0, bh)
            for (c in 0 until cols) {
                val fx = (leftPx + widthPx * ((c + 0.5f) / cols)) / screenW
                val px = (fx * bw).roundToInt().coerceIn(0, bw)
                val color = snap.getPixel(px, py)
                val rl = Color.red(color) / 255f
                val gl = Color.green(color) / 255f
                val bl = Color.blue(color) / 255f
                sum += 0.2126f * rl + 0.7152f * gl + 0.0722f * bl
                count++
            }
        }
        return if (count > 0) (sum / count).coerceIn(0f, 1f) else 0.22f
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
        // Don't replay old/stale notifications as "new" banners (boot/reconnect flood).
        if (item.timestampMs > 0L && (nowMs - item.timestampMs) > STALE_ARRIVAL_MS) return false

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
     * Split notification metadata into the iconic 3-tier iOS 27 banner hierarchy:
     * (bold title line, optional semibold subtitle line, trailing relative time e.g. "الآن").
     * Example: appName="Test", title="Test • from @BetaProfiles" -> ("Test", "from @BetaProfiles", "الآن").
     */
    fun splitDisplayParts(item: LockNotification): Triple<String, String?, String> {
        val timeText = NotificationHub.formatRelativeTime(item.timestampMs)
        val app = item.appName.trim()
        val raw = item.title.trim()
        val prefix = "$app • "
        return when {
            app.isNotEmpty() && raw.startsWith(prefix) -> {
                val sub = raw.removePrefix(prefix).trim().takeIf { it.isNotEmpty() && !it.equals(app, ignoreCase = true) }
                Triple(app, sub, timeText)
            }
            raw.isEmpty() || raw.equals(app, ignoreCase = true) -> {
                Triple(app.ifEmpty { raw }, null, timeText)
            }
            app.isNotEmpty() -> {
                Triple(raw, app, timeText)
            }
            else -> Triple(raw, null, timeText)
        }
    }

    fun resetForTest() {
        synchronized(recentLock) {
            recentFingerprints.clear()
        }
    }
}

/**
 * iOS 27 beta luminous frosted Liquid Glass capsule surface:
 * - On API 33+ inside OClock Home, executes [BANNER_GLASS_AGSL] over a live workspace bokeh
 *   snapshot (wallpaper + actual top-row colorful app icons) mapped in true screen space so each
 *   icon's vibrant color glow stays locked underneath as the banner unfolds horizontally from
 *   underneath the status-bar clock, with optically uniform non-squished rounded corners at every
 *   intermediate `scaleX`/`scaleY`.
 * - Supports luminous milky-crystal light mode (default — exact iOS 27 beta look with double
 *   white specular inner rim + fine dark outer crystal hairline) and optional neutral `#1D1E20`
 *   desaturated smoked glass mode.
 * - On API 26–32 and cross-app `WindowManager` overlays, draws an aspect-compensated translucent
 *   frosted capsule with crisp specular rims and zero OEM cross-window blur artifacts. When no
 *   approved screen capture exists it samples the wallpaper frost fallback backdrop (and, with
 *   no bitmap source at all, a synthetic frost fill) so the banner never renders empty — see
 *   [FrostedGlassFallback].
 */
@SuppressLint("ViewConstructor")
internal class IosNotificationBannerCard(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState? = null,
    private val shell: View? = null,
    /**
     * Soft blurred wallpaper backdrop sampled over other apps when no approved
     * screen capture exists. Unlike [backdrop] it never enables lock-screen
     * glass mode; it only keeps the banner frosted instead of empty when
     * Android/OEM behind-window blur is unavailable. See [FrostedGlassFallback].
     */
    private val frostFallbackBackdrop: LiquidGlassShaders.BackdropState? = null
) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private val cornerPx = IosNotificationBannerPolicy.CORNER_RADIUS_DP * d
    private val flatDarkMaterial = IosNotificationBannerPolicy.NOTIFICATION_FLAT_DARK_MATERIAL
    private val flatDarkStops = intArrayOf(
        FrostedGlassFallback.FLAT_SURFACE_COLOR,
        FrostedGlassFallback.FLAT_SURFACE_COLOR,
        FrostedGlassFallback.FLAT_SURFACE_COLOR
    )
    private val rect = RectF()
    private val rimRect = RectF()
    private val clipPath = android.graphics.Path()
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    // White inner shadow (v1.9.79): same HomeInnerLight GPU shader instance
    // pattern as the dock/search capsules — never a stroke.
    private val innerLightPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val innerLightShader: Any? = if (Build.VERSION.SDK_INT >= 33) HomeInnerLight.createGpuShader() else null
    private var innerLightBmp: Bitmap? = null
    private var innerLightBmpW = 0
    private var innerLightBmpH = 0
    private var innerLightBmpR = 0
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val snapMatrix = Matrix()
    private val localMatrix = Matrix()
    private val loc = IntArray(2)
    private val rootLoc = IntArray(2)

    private var customSnap: Bitmap? = null
    private var ownsCustomSnap: Boolean = true
    private var customSnapW: Float = 0f
    private var customSnapH: Float = 0f
    private var customSnapValidFracY: Float = 1f
    private var cachedBmp: Bitmap? = null
    private var cachedGenId: Int = Int.MIN_VALUE
    private var cachedShader: BitmapShader? = null
    internal var perf: PerfMonitor? = null

    /**
     * When true (in-app unlocked Home with live [backdrop]), renders the exact crisp
     * lock-screen notification Liquid Glass ([NotificationCenterView.NotificationCardRow]
     * parameters: radius 24dp, bezel 20dp, thick 16dp, IOR 1.48, sharp white directional
     * inner glow) directly from full-resolution GPU backdrop shaders with zero software
     * snapshot pixelation and zero per-frame `bannerLiveCapture` CPU overhead.
     */
    internal var useLockScreenGlass: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateOutline()
                invalidate()
            }
        }

    /** Matches lock-screen `cols.glassBg` applied to NotificationCenterView. */
    internal var lockScreenGlassBg: Int = Color.argb(26, 18, 22, 30)
        set(value) {
            if (field != value) {
                field = value
                if (useLockScreenGlass) invalidate()
            }
        }

    private val lockRadiusPx = 24f * d
    private var lockGlassHelper: LiquidGlassCardHelper? = null
    private var fallbackPerf: PerfMonitor? = null
    /** Opaque handle to API 33+ [RenderNode] recorded by the host shell (everything behind the banner). */
    private var liveSceneNode: Any? = null
    private var liveSceneW: Int = 0
    private var liveSceneH: Int = 0
    /** Opaque handle to API 33+ [LiveSceneGlassRenderer] so API 26–32 never resolves RenderNode. */
    private var liveSceneRenderer: Any? = null
    internal var liveSceneDirtyPending: Boolean = false
    internal var liveSceneGen: Int = 0
    internal var liveSceneDrawCount: Int = 0
        private set

    internal fun hasLiveSceneNode(): Boolean = liveSceneNode != null && liveSceneW > 0 && liveSceneH > 0

    internal fun setLiveSceneNode(node: Any?, width: Int, height: Int) {
        if (liveSceneNode !== node || liveSceneW != width.coerceAtLeast(0) || liveSceneH != height.coerceAtLeast(0)) {
            liveSceneGen++
        }
        liveSceneNode = node
        liveSceneW = width.coerceAtLeast(0)
        liveSceneH = height.coerceAtLeast(0)
        if (node == null && Build.VERSION.SDK_INT >= 33) {
            (liveSceneRenderer as? LiveSceneGlassRenderer)?.release()
        }
    }

    internal fun setLiveSceneGeneration(gen: Int) {
        liveSceneGen = gen
    }

    internal fun clearLiveSceneNode() {
        liveSceneNode = null
        liveSceneW = 0
        liveSceneH = 0
        liveSceneGen = 0
        liveSceneDirtyPending = false
        if (Build.VERSION.SDK_INT >= 33) {
            (liveSceneRenderer as? LiveSceneGlassRenderer)?.release()
        }
    }

    internal fun computeScreenBandY(outTopBottom: FloatArray): Boolean {
        val hf = height.toFloat()
        if (hf <= 1f || visibility != VISIBLE) return false
        val sx = if (scaleX > 0.04f) scaleX else 0.04f
        val sy = if (scaleY > 0.04f) scaleY else 0.04f
        val (_, visTop) = computeOriginInShell(sx, sy)
        outTopBottom[0] = visTop
        outTopBottom[1] = visTop + hf * sy
        return true
    }

    private fun acquireLockGlassHelper(): LiquidGlassCardHelper? {
        val bd = backdrop ?: return null
        val existing = lockGlassHelper
        if (existing != null) return existing
        val pMon = perf ?: fallbackPerf ?: PerfMonitor(context).also { fallbackPerf = it }
        return LiquidGlassCardHelper(
            backdrop = bd,
            perf = pMon,
            radiusDp = 24f,
            bezelDp = 20f,
            thickDp = 16f,
            ior = 1.48f,
            shadowInt = 0f,
            innerShadow = 0f,
            useBlurredBackdrop = false,
            crystalGlassMode = false,
            clockInnerOp = 1f,
            clockInnerThick = 0.3f,
            clockInnerAngleDeg = 76f,
            clockInnerFade = 1f,
            clockInnerColor = Color.WHITE
        ).also { lockGlassHelper = it }
    }

    private fun activeCornerPx(): Float = if (useLockScreenGlass) lockRadiusPx else cornerPx

    private fun acquireBannerShader(): RuntimeShader? {
        if (Build.VERSION.SDK_INT < 33) return null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return sharedBannerShader ?: try {
                RuntimeShader(BANNER_GLASS_AGSL).also { sharedBannerShader = it }
            } catch (_: Throwable) { null }
        }
        return try { RuntimeShader(BANNER_GLASS_AGSL) } catch (_: Throwable) { null }
    }

    var isLightGlass: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isUsingDarkInk: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    val baseSurfaceColor: Int
        get() = if (flatDarkMaterial) FrostedGlassFallback.FLAT_SURFACE_COLOR else if (isLightGlass) IOS27_LIGHT_SURFACE_COLOR else MenuDragPanel.MENU_SURFACE_COLOR

    private fun activeBackdropBitmap(): Bitmap? =
        customSnap?.takeIf { !it.isRecycled }
            ?: (backdrop?.compositedBitmap ?: backdrop?.wallBitmap ?: backdrop?.blurredBitmap)?.takeIf { !it.isRecycled }
            ?: (frostFallbackBackdrop?.compositedBitmap ?: frostFallbackBackdrop?.wallBitmap
                ?: frostFallbackBackdrop?.blurredBitmap)?.takeIf { !it.isRecycled }

    init {
        setWillNotDraw(false)
        elevation = if (flatDarkMaterial) IosNotificationBannerPolicy.FLAT_ELEVATION_DP * d else 12f * d
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, min(activeCornerPx(), min(v.width, v.height) * 0.5f))
                outline.alpha = when {
                    flatDarkMaterial -> 0.4f
                    useLockScreenGlass -> 0.22f
                    activeBackdropBitmap() != null -> 0.85f
                    else -> 0.28f
                }
            }
        }
    }

    fun setWorkspaceSnapshot(
        bmp: Bitmap?,
        screenW: Int,
        screenH: Int,
        owned: Boolean = true,
        validBandFractionY: Float = 1f
    ) {
        val old = customSnap
        val oldOwned = ownsCustomSnap
        customSnap = bmp
        ownsCustomSnap = owned
        customSnapW = screenW.coerceAtLeast(1).toFloat()
        customSnapH = screenH.coerceAtLeast(1).toFloat()
        customSnapValidFracY = validBandFractionY.coerceIn(0.20f, 1f)
        if (old !== bmp) {
            cachedBmp = null
            cachedGenId = Int.MIN_VALUE
            cachedShader = null
            if (oldOwned && old != null && !old.isRecycled &&
                old !== backdrop?.blurredBitmap &&
                old !== backdrop?.compositedBitmap &&
                old !== backdrop?.wallBitmap
            ) {
                old.recycle()
            }
            if (old == null || bmp == null) invalidateOutline()
        } else if (bmp != null && !bmp.isRecycled) {
            // In-place live refresh on a reused buffer: bump shader if pixels changed.
            val gen = bmp.generationId
            if (gen != cachedGenId) {
                cachedGenId = gen
                cachedShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
        }
        invalidate()
    }

    fun clearWorkspaceSnapshot() {
        setWorkspaceSnapshot(null, 1, 1, owned = true)
    }

    fun syncOutlineClipping(settled: Boolean, morphFraction: Float) {
        if (flatDarkMaterial) {
            // v1.9.78: steady elevation + outline clipping for the entire
            // pop-in/pop-out — no elevation morphing and no clip toggling,
            // so no dark square slab appears behind the card and the shadow
            // never shifts mid-animation.
            val flatElev = IosNotificationBannerPolicy.FLAT_ELEVATION_DP * d
            if (elevation != flatElev) elevation = flatElev
            if (!clipToOutline) {
                clipToOutline = true
                invalidateOutline()
            }
            return
        }
        val maxElev = if (useLockScreenGlass) 4f * d else 12f * d
        elevation = if (settled) maxElev else max(1f * d, maxElev * morphFraction.coerceIn(0f, 1f))
        if (clipToOutline != settled) {
            clipToOutline = settled
            invalidateOutline()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
    }

    /** Exact physical top-left of local (0, 0) in [shell] coordinates (matches edge-to-edge capture 1:1). */
    private fun computeOriginInShell(sx: Float, sy: Float): Pair<Float, Float> {
        val root = shell
        var px = 0f
        var py = 0f
        var v: View? = this
        while (v != null && v !== root) {
            val vsx = if (v === this) sx else v.scaleX
            val vsy = if (v === this) sy else v.scaleY
            px = (px - v.pivotX) * vsx + v.pivotX + v.left + v.translationX
            py = (py - v.pivotY) * vsy + v.pivotY + v.top + v.translationY
            val p = v.parent as? View
            if (p != null) {
                px -= p.scrollX
                py -= p.scrollY
            }
            v = p
        }
        if (root != null && v === root) return px to py
        if (root != null && root.width > 0 && isAttachedToWindow) {
            getLocationInWindow(loc)
            root.getLocationInWindow(rootLoc)
            return (loc[0] - rootLoc[0]).toFloat() to (loc[1] - rootLoc[1]).toFloat()
        }
        return (left + translationX + pivotX * (1f - sx)) to (top + translationY + pivotY * (1f - sy))
    }

    override fun onDraw(canvas: Canvas) {
        liveSceneDirtyPending = false
        val pMon = perf
        val timing = pMon != null && pMon.isSamplingActive
        val t0 = if (timing) SystemClock.elapsedRealtimeNanos() else 0L
        val wf = width.toFloat()
        val hf = height.toFloat()
        if (wf <= 1f || hf <= 1f) return
        val sx = if (scaleX > 0.04f) scaleX else 0.04f
        val sy = if (scaleY > 0.04f) scaleY else 0.04f
        val root = shell
        val bmp = activeBackdropBitmap()
        val usingCustom = customSnap != null && !customSnap!!.isRecycled && bmp === customSnap
        val scrW = when {
            usingCustom && customSnapW > 1f -> customSnapW
            root != null && root.width > 0 -> root.width.toFloat()
            else -> resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(1f)
        }
        val scrH = when {
            usingCustom && customSnapH > 1f -> customSnapH
            root != null && root.height > 0 -> root.height.toFloat()
            else -> resources.displayMetrics.heightPixels.toFloat().coerceAtLeast(1f)
        }
        val validMaxY = if (usingCustom) max(hf + 12f, scrH * customSnapValidFracY) else scrH
        if (bmp != null) {
            val gen = bmp.generationId
            if (cachedBmp !== bmp || cachedGenId != gen) {
                cachedBmp = bmp
                cachedGenId = gen
                cachedShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
        }
        val sh = if (bmp != null) cachedShader else null

        // Physical shell-space origin of local (0, 0) under active pivot/scale/translation.
        val (visLeft, visTop) = computeOriginInShell(sx, sy)

        // Exact lock-screen notification Liquid Glass (full-resolution 1:1 GPU optics, zero pixelation,
        // zero software snapshot capture) while preserving smooth aspect-accurate bloom scaling.
        // On API 33+ unlocked Home, refracts the live GPU RenderNode scene of EVERYTHING behind the
        // banner (apps, widgets, folders, status bar, open sheets, wallpaper) with zero CPU draw copies.
        if (!flatDarkMaterial && useLockScreenGlass && customSnap == null && backdrop != null) {
            val bgTint = if (isLightGlass) lockScreenGlassBg else Color.argb(204, 29, 30, 32)
            val physW = wf * sx
            val physH = hf * sy
            if (physW > 2f && physH > 2f) {
                val isScaled = abs(sx - 1f) > 0.001f || abs(sy - 1f) > 0.001f
                val rPhys: Float
                val bezelPhys: Float
                val thickPhys: Float
                if (isScaled) {
                    val minScale = min(sx, sy)
                    val radScale = (0.44f + 0.56f * ((minScale - 0.10f) / 0.75f).coerceIn(0f, 1f))
                    rPhys = min(lockRadiusPx * radScale, min(physW, physH) * 0.49f)
                    bezelPhys = min(20f * d, min(physW, physH) * 0.48f)
                    thickPhys = min(16f * d, min(physW, physH) * 0.42f)
                } else {
                    rPhys = min(lockRadiusPx, min(wf, hf) * 0.5f)
                    bezelPhys = 20f * d
                    thickPhys = 16f * d
                }
                val sceneRef = liveSceneNode
                if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated &&
                    sceneRef != null && liveSceneW > 0 && liveSceneH > 0
                ) {
                    val renderer = (liveSceneRenderer as? LiveSceneGlassRenderer)
                        ?: LiveSceneGlassRenderer().also { liveSceneRenderer = it }
                    val drewLive = renderer.draw(
                        canvas = canvas,
                        sceneAny = sceneRef,
                        sceneW = liveSceneW,
                        sceneH = liveSceneH,
                        sceneGen = liveSceneGen,
                        visLeft = visLeft,
                        visTop = visTop,
                        physW = physW,
                        physH = physH,
                        radiusPx = rPhys,
                        bezelPx = bezelPhys,
                        thickPx = thickPhys,
                        ior = 1.48f,
                        glassBgColor = bgTint,
                        density = d,
                        isScaled = isScaled,
                        scaleX = sx,
                        scaleY = sy
                    )
                    if (drewLive) {
                        liveSceneDrawCount++
                        if (timing) {
                            pMon?.recordWork("home.bannerDraw", (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
                        }
                        return
                    }
                }
                val helper = acquireLockGlassHelper()
                val hasSource = backdrop.compositedShader != null || backdrop.wallShader != null ||
                    backdrop.compositedBitmap != null || backdrop.wallBitmap != null
                if (helper != null && hasSource) {
                    if (isScaled) {
                        val sv = canvas.save()
                        canvas.scale(1f / sx, 1f / sy)
                        helper.drawRect(
                            view = this,
                            canvas = canvas,
                            glassBgColor = bgTint,
                            localLeft = 0f,
                            localTop = 0f,
                            localW = physW,
                            localH = physH,
                            radiusPx = rPhys,
                            originX = visLeft,
                            originY = visTop,
                            bezelPxOverride = bezelPhys,
                            thickPxOverride = thickPhys
                        )
                        canvas.restoreToCount(sv)
                    } else {
                        helper.drawRect(
                            view = this,
                            canvas = canvas,
                            glassBgColor = bgTint,
                            localLeft = 0f,
                            localTop = 0f,
                            localW = wf,
                            localH = hf,
                            radiusPx = rPhys,
                            originX = visLeft,
                            originY = visTop
                        )
                    }
                    if (timing) {
                        pMon?.recordWork("home.bannerDraw", (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
                    }
                    return
                }
            }
        }

        if (Build.VERSION.SDK_INT >= 33 && bmp != null && sh != null && !flatDarkMaterial && canvas.isHardwareAccelerated) {
            val mat = acquireBannerShader()
            if (mat != null) {
                snapMatrix.reset()
                if (!usingCustom && backdrop != null && bmp === backdrop.wallBitmap && backdrop.wallScaleX > 0.001f) {
                    snapMatrix.setScale(backdrop.wallScaleX, backdrop.wallScaleY)
                    snapMatrix.postTranslate(backdrop.wallLeft, backdrop.wallTop)
                } else {
                    snapMatrix.setScale(scrW / bmp.width.toFloat(), scrH / bmp.height.toFloat())
                }
                sh.setLocalMatrix(snapMatrix)
                mat.setInputShader("uSnap", sh)
                mat.setFloatUniform("uOrigin", visLeft, visTop)
                mat.setFloatUniform("uSize", wf, hf)
                mat.setFloatUniform("uScale", sx, sy)
                mat.setFloatUniform("uRadius", min(cornerPx, min(wf, hf) * 0.5f))
                mat.setFloatUniform("uDensity", d)
                mat.setFloatUniform("uLightMode", if (isLightGlass) 1f else 0f)
                mat.setFloatUniform("uLightDir", LIGHT_DIR_X, LIGHT_DIR_Y)
                mat.setFloatUniform("uSnapBounds", scrW, validMaxY)
                glassPaint.shader = mat
                glassPaint.colorFilter = null
                // Real snapshots stay opaque; the wallpaper frost fallback blends
                // slightly (~88%) so live app pixels/system blur still show through.
                glassPaint.alpha = if (usingCustom) 255 else FrostedGlassFallback.BANNER_FALLBACK_ALPHA
                rect.set(0f, 0f, wf, hf)
                canvas.drawRect(rect, glassPaint)
                glassPaint.shader = null
                if (timing) {
                    pMon?.recordWork("home.bannerDraw", (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
                }
                return
            }
        }

        // Aspect-compensated rounded corners so horizontal stretch (scaleX < scaleY) keeps sleek
        // uniform iOS 27 beta curves instead of squished needle corners.
        val physW = wf * sx
        val physH = hf * sy
        val minScale = min(sx, sy)
        val radScale = (0.44f + 0.56f * ((minScale - 0.10f) / 0.75f).coerceIn(0f, 1f))
        val rPhys = min(cornerPx * radScale, min(physW, physH) * 0.49f)
        val rx = (rPhys / sx).coerceAtMost(wf * 0.5f)
        val ry = (rPhys / sy).coerceAtMost(hf * 0.5f)
        rect.set(0f, 0f, wf, hf)

        if (!clipToOutline) {
            shadowPaint.color = Color.argb((26f * minScale.coerceIn(0f, 1f)).roundToInt(), 0, 0, 0)
            canvas.save()
            canvas.translate(0f, 2.5f * d / sy)
            canvas.drawRoundRect(rect, rx, ry, shadowPaint)
            canvas.restore()
        }

        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rect, rx, ry, android.graphics.Path.Direction.CW)
        canvas.clipPath(clipPath)

        val hasLiveSnap = bmp != null && sh != null && !flatDarkMaterial
        if (hasLiveSnap && bmp != null && sh != null) {
            val dx: Float
            val dy: Float
            if (root != null && root.width > 0 && isAttachedToWindow) {
                getLocationInWindow(loc)
                root.getLocationInWindow(rootLoc)
                dx = (loc[0] - rootLoc[0]).toFloat()
                dy = (loc[1] - rootLoc[1]).toFloat()
            } else {
                dx = visLeft
                dy = visTop
            }
            localMatrix.reset()
            localMatrix.setScale(scrW / bmp.width / sx, scrH / bmp.height / sy)
            localMatrix.postTranslate(-dx / sx, -dy / sy)
            sh.setLocalMatrix(localMatrix)
            glassPaint.shader = sh
            glassPaint.alpha = 248
            glassPaint.colorFilter = if (isLightGlass) LIGHT_VIBRANT_FILTER else DARK_DESAT_FILTER
            canvas.drawRect(rect, glassPaint)
            glassPaint.shader = null
            glassPaint.colorFilter = null
        }

        // Flat material (v1.9.80): PLAIN SOLID #212223 — one solid fill, no
        // gradient shader and NO top sheen, so the surface is one uniform
        // color edge-to-edge (the v1.9.79 sheen lightened the top toward the
        // bottom). Also allocation-free per frame: no LinearGradient objects
        // are created while the banner blooms, exits or is swiped. The white
        // HomeInnerLight shadow below is unchanged.
        if (flatDarkMaterial) {
            fillPaint.shader = null
            fillPaint.color = FrostedGlassFallback.FLAT_SURFACE_COLOR
            canvas.drawRect(rect, fillPaint)
        } else if (isLightGlass) {
            // Clear transparent Liquid Glass surface (never opaque milky white).
            fillPaint.shader = LinearGradient(
                0f, 0f, 0f, hf,
                if (flatDarkMaterial) {
                    flatDarkStops
                } else if (hasLiveSnap) {
                    intArrayOf(0x28ffffff, 0x16f3f6fc, 0x20eef2f8)
                } else {
                    // No bitmap to sample at all: guaranteed-present smoked frost
                    // (stronger alpha floor so the banner never reads as empty
                    // over bright apps). See FrostedGlassFallback.
                    FrostedGlassFallback.bannerSyntheticLightFill()
                },
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(rect, fillPaint)
            fillPaint.shader = null

            // Delicate top convex Liquid Glass highlight sheen.
            sheenPaint.shader = LinearGradient(
                0f, 0f, 0f, hf * 0.54f,
                intArrayOf(0x32ffffff, 0x0effffff, 0x00ffffff),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, wf, hf * 0.54f, sheenPaint)
            sheenPaint.shader = null
        } else {
            // Optional smoked neutral #1D1E20 transparent Liquid Glass (zero warm/orange tint).
            fillPaint.shader = LinearGradient(
                0f, 0f, 0f, hf,
                if (flatDarkMaterial) {
                    flatDarkStops
                } else if (hasLiveSnap) {
                    intArrayOf(0x9e222326.toInt(), 0x941d1e20.toInt(), 0x9c18191b.toInt())
                } else {
                    FrostedGlassFallback.bannerSyntheticDarkFill()
                },
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(rect, fillPaint)
            fillPaint.shader = null

            sheenPaint.shader = LinearGradient(
                0f, 0f, 0f, hf * 0.44f,
                intArrayOf(0x22ffffff, 0x07ffffff, 0x00ffffff),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, wf, hf * 0.44f, sheenPaint)
            sheenPaint.shader = null
        }

        canvas.restoreToCount(save)

        // White inner shadow (v1.9.79): EXACTLY how every other shape in the
        // app draws it — icon mattes, widgets, dock and search capsules all
        // use HomeInnerLight (ShortcutInnerLight profile: THICKNESS 0.3,
        // 76° key light, exponential decay, zero closed stroke), via the GPU
        // RuntimeShader on API 33+ and the cached bitmap sprite below it.
        // The v1.9.76-1.9.78 hand-rolled rim-gradient strokes (4.2dp/1.45dp
        // bands, switched in only while unsettled) are gone: the profile is
        // now identical settled, blooming, exiting and swiping.
        // Evaluated in physical pixels — counter-scaled exactly like the
        // fill corners above (rx/ry) and the lock-glass branch — so the
        // thickness stays constant in dp through the anisotropic bloom
        // instead of compressing with scaleX/scaleY.
        val innerSave = canvas.save()
        canvas.clipPath(clipPath)
        canvas.scale(1f / sx, 1f / sy)
        val innerW = physW.roundToInt().coerceAtLeast(1)
        val innerH = physH.roundToInt().coerceAtLeast(1)
        rimRect.set(0f, 0f, physW, physH)
        val drewInnerGpu = if (Build.VERSION.SDK_INT >= 33) {
            HomeInnerLight.drawWithShader(
                canvas, rimRect, rPhys, d, innerLightPaint, 255,
                innerLightShader as? RuntimeShader
            )
        } else false
        if (!drewInnerGpu) {
            val radiusKey = rPhys.roundToInt()
            val bmp = if (innerLightBmp != null && innerLightBmpW == innerW &&
                innerLightBmpH == innerH && innerLightBmpR == radiusKey
            ) {
                innerLightBmp
            } else {
                HomeInnerLight.bitmap(innerW, innerH, rPhys, d).also {
                    innerLightBmp = it
                    innerLightBmpW = innerW
                    innerLightBmpH = innerH
                    innerLightBmpR = radiusKey
                }
            }
            if (bmp != null && !bmp.isRecycled) {
                canvas.drawBitmap(bmp, null, rimRect, innerLightPaint)
            }
        }
        canvas.restoreToCount(innerSave)
    }

    private fun sqrtScale(sx: Float, sy: Float): Float =
        kotlin.math.sqrt(max(0.02f, sx * sy))

    override fun onDetachedFromWindow() {
        clearWorkspaceSnapshot()
        super.onDetachedFromWindow()
    }

    companion object {
        const val IOS27_LIGHT_SURFACE_COLOR: Int = 0x26F4F7FC
        private var sharedBannerShader: RuntimeShader? = null
        private val LIGHT_ANGLE_RAD = Math.toRadians(ShortcutInnerLight.ANGLE.toDouble())
        private val LIGHT_DIR_X = cos(LIGHT_ANGLE_RAD).toFloat()
        private val LIGHT_DIR_Y = sin(LIGHT_ANGLE_RAD).toFloat()
        private val DARK_DESAT_FILTER = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0.06f) })
        private val LIGHT_VIBRANT_FILTER = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1.16f) })

        /**
         * API 33+ AGSL clear transparent Liquid Glass notification shader (matching the launcher
         * dock & glass folder optics with a light, airy crystal blur — never thick milky fog):
         * - Evaluates rounded-rect SDF in physical scaled pixel space so anisotropic clock-corner
         *   bloom (`scaleX < scaleY`) keeps perfectly uniform, non-squished rounded glass corners.
         * - Samples live crisp workspace snapshot in exact screen coordinates (`uOrigin + physP`)
         *   with bold Snell bevel refraction (`ior = 1.50`), subtle center convex lens magnification,
         *   and delicate RGB chromatic dispersion confined to the bent rim.
         * - Applies a **light** 8-tap rotated circular blur (`bRad = 2.8 * dens`) in the glass
         *   interior while preserving crisp jewel-like refraction along the outer bevel.
         * - Uses only minimal translucent crystal tint (`0.085..0.145`) plus opposing `76°` white
         *   specular rim catchlights (`ShortcutInnerLight` profile) so dark widgets and bright
         *   colorful icons shine right through like true clear Liquid Glass.
         */
        private const val BANNER_GLASS_AGSL = """
            uniform shader uSnap;
            uniform float2 uOrigin;
            uniform float2 uSize;
            uniform float2 uScale;
            uniform float uRadius;
            uniform float uDensity;
            uniform float uLightMode;
            uniform float2 uLightDir;
            uniform float2 uSnapBounds;

            float sdRoundBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }

            half4 main(float2 fragCoord) {
                float dens = max(1.0, uDensity);
                float2 pScale = max(uScale, float2(0.04));
                float2 physSize = uSize * pScale;
                float2 physP = fragCoord * pScale;
                float minScale = min(pScale.x, pScale.y);
                float radGain = mix(0.42, 1.0, smoothstep(0.10, 0.85, minScale));
                float rPhys = min(uRadius * radGain, min(physSize.x, physSize.y) * 0.49);
                float2 halfBox = max(float2(0.5), physSize * 0.5 - float2(rPhys));
                float2 relC = physP - physSize * 0.5;
                float dd = sdRoundBox(relC, halfBox, rPhys);
                if (dd > 1.4) return half4(0.0);

                // 4x RGSS smooth outer contour anti-aliasing.
                float maskA = 1.0;
                if (dd > -2.2) {
                    float m0 = smoothstep(0.65, -0.65, sdRoundBox(relC + float2( 0.375,  0.125), halfBox, rPhys));
                    float m1 = smoothstep(0.65, -0.65, sdRoundBox(relC + float2(-0.375, -0.125), halfBox, rPhys));
                    float m2 = smoothstep(0.65, -0.65, sdRoundBox(relC + float2( 0.125, -0.375), halfBox, rPhys));
                    float m3 = smoothstep(0.65, -0.65, sdRoundBox(relC + float2(-0.125,  0.375), halfBox, rPhys));
                    maskA = (m0 + m1 + m2 + m3) * 0.25;
                    if (maskA <= 0.0005) return half4(0.0);
                }

                float depthPx = max(0.0, -dd);
                float uBezel = min(13.5 * dens, max(3.0 * dens, rPhys * 0.72));
                float2 n = float2(0.0, -1.0);
                float disp = 0.0;
                if (depthPx < uBezel + 1.5) {
                    float e = 1.05;
                    float gx = sdRoundBox(relC + float2(e, 0.0), halfBox, rPhys)
                             - sdRoundBox(relC - float2(e, 0.0), halfBox, rPhys);
                    float gy = sdRoundBox(relC + float2(0.0, e), halfBox, rPhys)
                             - sdRoundBox(relC - float2(0.0, e), halfBox, rPhys);
                    float gl = max(0.0001, length(float2(gx, gy)));
                    n = float2(gx / gl, gy / gl);
                }
                if (depthPx < uBezel) {
                    float u = clamp(depthPx / max(1.0, uBezel), 0.0, 0.996);
                    float omU = 1.0 - u;
                    float omU3 = omU * omU * omU;
                    float base4 = max(0.0001, 1.0 - omU3 * omU);
                    float uThick = 16.5 * dens;
                    float hVal = pow(base4, 0.25) * uThick;
                    float slope = (omU3 / pow(base4, 0.75)) * uThick / max(1.0, uBezel);
                    float sl = length(float2(-slope, 1.0));
                    float snx = -slope / sl;
                    float snz = 1.0 / sl;
                    float eta = 1.0 / 1.50;
                    float sin2 = eta * eta * (1.0 - snz * snz);
                    if (sin2 <= 1.0) {
                        float fac = eta * snz - sqrt(1.0 - sin2);
                        float tx = fac * snx;
                        float ty = -eta + fac * snz;
                        if (abs(ty) > 0.0001) disp = (-hVal / ty) * tx;
                    }
                    disp *= (1.0 - smoothstep(uBezel * 0.62, uBezel, depthPx));
                }

                float edgeBand = 1.0 - smoothstep(0.0, uBezel, depthPx);
                float2 centerWarp = relC * (0.026 * (1.0 - edgeBand));
                float2 bevelVec = -n * (disp * 1.18);
                float2 maxBound = max(float2(2.0), uSnapBounds - float2(1.5));
                float2 samplePos = clamp(uOrigin + physP + bevelVec + centerWarp, float2(1.0), maxBound);

                // Crisp optical RGB chromatic dispersion strictly inside the curved Liquid Glass rim.
                float ca = (0.52 + 0.022 * abs(disp)) * dens * edgeBand * mix(0.35, 1.0, uLightMode);
                float3 sharpCol = float3(
                    uSnap.eval(clamp(samplePos + n * ca, float2(1.0), maxBound)).r,
                    uSnap.eval(samplePos).g,
                    uSnap.eval(clamp(samplePos - n * ca, float2(1.0), maxBound)).b
                );

                // Light, airy 8-tap crystal blur (never heavy opaque fog) so underlying widgets,
                // wallpaper warmth, and icons remain recognizably translucent behind the glass.
                float2 blurPos = clamp(uOrigin + physP + bevelVec * 0.45 + centerWarp, float2(1.0), maxBound);
                float bRad = 2.8 * dens;
                float c1 = 0.9239 * bRad;
                float s1 = 0.3827 * bRad;
                float3 blurCol = uSnap.eval(blurPos).rgb * 0.24
                    + (uSnap.eval(clamp(blurPos + float2( c1,  s1), float2(1.0), maxBound)).rgb
                     + uSnap.eval(clamp(blurPos + float2(-c1, -s1), float2(1.0), maxBound)).rgb
                     + uSnap.eval(clamp(blurPos + float2(-s1,  c1), float2(1.0), maxBound)).rgb
                     + uSnap.eval(clamp(blurPos + float2( s1, -c1), float2(1.0), maxBound)).rgb
                     + uSnap.eval(clamp(blurPos + float2( s1,  c1), float2(1.0), maxBound)).rgb
                     + uSnap.eval(clamp(blurPos + float2(-s1, -c1), float2(1.0), maxBound)).rgb
                     + uSnap.eval(clamp(blurPos + float2(-c1,  s1), float2(1.0), maxBound)).rgb
                     + uSnap.eval(clamp(blurPos + float2( c1, -s1), float2(1.0), maxBound)).rgb) * 0.095;
                // Keep the outer refracting lens rim crisper than the gently blurred core.
                float blurMix = mix(0.46, 0.14, edgeBand);
                float3 col = mix(sharpCol, blurCol, blurMix);

                float lum = dot(col, float3(0.2126, 0.7152, 0.0722));
                float uvY = clamp(physP.y / max(1.0, physSize.y), 0.0, 1.0);
                float topSheen = pow(max(0.0001, 1.0 - clamp(uvY * 1.65, 0.0, 1.0)), 2.2) * 0.105;
                float bottomShade = smoothstep(0.55, 1.0, uvY);

                if (uLightMode > 0.5) {
                    // True clear transparent Liquid Glass — minimal crystal veil (zero milky cast).
                    col = clamp(float3(lum) + (col - float3(lum)) * 1.18, 0.0, 1.0);
                    float glassTint = mix(0.085, 0.145, smoothstep(0.10, 0.78, lum));
                    glassTint = clamp(glassTint - edgeBand * 0.035, 0.04, 0.18);
                    col = mix(col, float3(0.95, 0.97, 1.0), glassTint);
                    col = mix(col, float3(1.0), topSheen);
                    col *= (1.0 - 0.065 * bottomShade);
                } else {
                    // Optional transparent neutral smoked #1D1E20 Liquid Glass (zero orange cast).
                    float3 base1D = float3(29.0 / 255.0, 30.0 / 255.0, 32.0 / 255.0);
                    float neutralSat = mix(0.06, 0.16, edgeBand);
                    float3 neutralCol = clamp(float3(lum * 0.58) + (col - float3(lum)) * neutralSat, 0.0, 0.58);
                    col = mix(neutralCol, base1D, mix(0.60, 0.44, edgeBand));
                    col = mix(col, float3(1.0), topSheen * 0.55);
                }

                // Soft fading directional 76° white inner light & feather shadow (ZERO closed stroke!).
                // Follows ShortcutInnerLight: fades completely to 0.0 along side edges (k <= 0.24).
                float kDir = abs(dot(n, normalize(uLightDir)));
                float litCore = pow(max(0.0001, clamp((kDir - 0.24) / 0.76, 0.0, 1.0)), 1.85)
                              * step(0.2401, kDir);
                float rimW = 3.2 * dens;
                if (depthPx < rimW && litCore > 0.001) {
                    float rimDecay = pow(max(0.0001, 1.0 - clamp(depthPx / rimW, 0.0, 1.0)), 2.55);
                    float rimStr = litCore * rimDecay * mix(0.66, 0.90, uLightMode);
                    col = mix(col, float3(1.0), clamp(rimStr, 0.0, 0.88));
                }
                // Soft inward white shadow/glow bloom dissolving smoothly into the transparent glass.
                float featherW = min(7.8 * dens, uBezel);
                if (depthPx < featherW && kDir > 0.32) {
                    float litF = pow(max(0.0001, clamp((kDir - 0.32) / 0.68, 0.0, 1.0)), 2.1);
                    float decF = pow(max(0.0001, 1.0 - clamp(depthPx / featherW, 0.0, 1.0)), 3.0);
                    col = mix(col, float3(1.0), clamp(litF * decF * mix(0.14, 0.24, uLightMode), 0.0, 0.24));
                }

                return half4(half3(col * maskA), half(maskA));
            }
        """
    }
}

/**
 * iOS 27 beta top-of-screen Liquid Glass notification banner:
 * - **Entrance animation** matches the iOS 27 beta clock-corner bloom frame-for-frame:
 *   spawns as a tiny miniature card (`scaleX = 0.11, scaleY = 0.15`) tucked directly beneath
 *   the status-bar clock (`pivotX = 13%` in LTR / `87%` in RTL Arabic right under the clock),
 *   drops down vertically quickly (`scaleY` + `translationY` faster springs) while unfolding
 *   horizontally across the screen (`scaleX` softer elastic spring -> passes through the iconic
 *   tall narrow mid-unroll silhouette with transient API 31+ directional motion blur on text &
 *   icon), then settles with a silky overshoot into razor-sharp flat material (`setRenderEffect(null)`
 *   at rest). The resting slot itself (v1.9.83) sits just below the visible status bar in both
 *   orientations, and watch-mode suppression (immersive fullscreen) still applies over other apps.
 * - **Exit animation** collapses gracefully right back into that miniature pill under the clock.
 * - **Layout** reproduces the clean seamless iOS 27 3-tier banner (no cluttered bottom grabber):
 *   centered `42dp` rounded-square app icon, bold title + trailing `"الآن"`, optional semibold
 *   subtitle line, and 2-line body expanding to 6 lines on elastic pull-down peek.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class IosNotificationBannerView(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState? = null,
    private val shell: View? = null,
    private val snapshotProvider: (() -> Bitmap?)? = null,
    private val liveSnapshotProvider: (() -> Bitmap?)? = null,
    private val onOpen: (LockNotification) -> Unit = {},
    private val onDismissed: (LockNotification, Boolean) -> Unit = { _, _ -> },
    private val onFullyHidden: () -> Unit = {},
    private val perf: PerfMonitor? = null,
    /** Frost fallback sampled over other apps when no screen capture exists; never enables lock-screen glass. */
    private val frostFallbackBackdrop: LiquidGlassShaders.BackdropState? = null
) : FrameLayout(context) {

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * d).roundToInt()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    internal val card = IosNotificationBannerCard(context, backdrop, shell, frostFallbackBackdrop).also {
        it.perf = perf
        it.useLockScreenGlass = (backdrop != null)
    }
    internal var useLockScreenGlass: Boolean
        get() = card.useLockScreenGlass
        set(value) { card.useLockScreenGlass = value }
    private var hasLockScreenTheme = false
    private var lockScreenDarkInk = false

    /** Synchronizes banner tint and ink polarity with lock-screen NotificationCenterView. */
    fun applyLockScreenTheme(uiInk: Int, uiDim: Int, glassBg: Int) {
        hasLockScreenTheme = true
        lockScreenDarkInk = (Color.red(uiInk) * 299 + Color.green(uiInk) * 587 + Color.blue(uiInk) * 114) < 128000
        card.lockScreenGlassBg = glassBg
        if (useLockScreenGlass && showing && visibility == VISIBLE) {
            val lightPref = IosNotificationBannerPolicy.isLightGlass(context)
            applyGlassStyle(lightPref, useDarkInk = lightPref && lockScreenDarkInk)
            card.invalidate()
        }
        // Keep unused parameter referenced cleanly for signature parity with NotificationCenterView.applyTheme.
        @Suppress("UNUSED_EXPRESSION")
        uiDim
    }
    private fun backdropWidthPx(): Int =
        (shell?.width?.takeIf { it > 0 } ?: width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).coerceAtLeast(1)
    private fun backdropHeightPx(): Int =
        (shell?.height?.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).coerceAtLeast(1)
    private val contentRow = LinearLayout(context)
    private val iconView = ImageView(context)
    private val iconBg = GradientDrawable()
    private val countBadge = TextView(context)
    private val badgeBg = GradientDrawable()
    private val titleView = TextView(context)
    private val subtitleView = TextView(context)
    private val metaView = TextView(context)
    private val bodyView = TextView(context)

    private var activeItem: LockNotification? = null
    private var showing = false
    private var expanded = false
    private var dragging = false
    private var dragMode = 0 // 0=none, 1=vertical, 2=horizontal
    private var downRawX = 0f
    private var downRawY = 0f
    private var velocityTracker: VelocityTracker? = null
    internal fun setLiveSceneNode(node: Any?, width: Int, height: Int) {
        card.setLiveSceneNode(node, width, height)
    }

    internal fun setLiveSceneGeneration(gen: Int) {
        card.setLiveSceneGeneration(gen)
    }

    internal fun clearLiveSceneNode() {
        card.clearLiveSceneNode()
    }

    internal fun hasLiveSceneNode(): Boolean = card.hasLiveSceneNode()

    internal fun isLiveSceneRefreshPending(): Boolean = card.liveSceneDirtyPending

    /** Schedule at most one GPU banner refraction redraw for the current frame (zero software capture). */
    internal fun noteLiveSceneDirty() {
        if (visibility != VISIBLE || !useLockScreenGlass || card.liveSceneDirtyPending) return
        card.liveSceneDirtyPending = true
        card.invalidate()
    }

    internal fun getCardScreenBandY(outTopBottom: FloatArray): Boolean {
        if (visibility != VISIBLE) return false
        return card.computeScreenBandY(outTopBottom)
    }

    private var topInsetPx = 0
    private var hasMotionBlur = false
    private var lastMotionBlurX = -1f
    private var lastMotionBlurY = -1f

    private val queue = ArrayDeque<Pair<LockNotification, Bitmap?>>(6)
    private val activeSprings = ArrayList<SpringAnimation>(4)
    private var autoHideRunnable: Runnable? = null
    private var lastLiveSnapMs = 0L
    private var liveSnapScheduled = false
    private var liveSnapPendingForce = false
    private var liveSnapUpdateInk = false
    internal var liveBackdropRefreshCount = 0
        private set
    private val liveSnapFrame = Choreographer.FrameCallback {
        liveSnapScheduled = false
        val force = liveSnapPendingForce
        val updateInk = liveSnapUpdateInk
        liveSnapPendingForce = false
        liveSnapUpdateInk = false
        performLiveBackdropRefresh(force = force, updateAdaptiveInk = updateInk)
    }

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
        val iconRadiusPx = 9.5f * d
        val iconPx = dp(IosNotificationBannerPolicy.ICON_SIZE_DP)
        iconBg.apply {
            cornerRadius = iconRadiusPx
            setColor(0x28ffffff)
        }
        iconView.apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            // v1.9.82: NO elevation — it raised the icon above the count
            // badge in z-order, leaving a strange red badge corner peeking
            // out from behind the app icon.
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, iconRadiusPx)
                }
            }
            background = iconBg
        }
        iconWrap.addView(iconView, LayoutParams(iconPx, iconPx, Gravity.CENTER))

        badgeBg.apply {
            cornerRadius = 999f
            setColor(0xffff3b30.toInt()) // Authentic iOS notification badge red
        }
        countBadge.apply {
            visibility = GONE
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            includeFontPadding = false
            gravity = Gravity.CENTER
            minWidth = dp(15f)
            setPadding(dp(3.5f), 0, dp(3.5f), 0)
            background = badgeBg
            // v1.9.82: the badge must render fully ON TOP of the app icon
            // (iOS-style overlapping corner badge), never behind it.
            elevation = 1f * d
        }
        iconWrap.addView(
            countBadge,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(15f), Gravity.TOP or Gravity.END).apply {
                topMargin = -dp(3f)
                marginEnd = -dp(3f)
            }
        )

        titleView.apply {
            tag = "iosBannerTitle"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            textDirection = View.TEXT_DIRECTION_LOCALE
        }
        subtitleView.apply {
            tag = "iosBannerSubtitle"
            visibility = GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.START
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            textDirection = View.TEXT_DIRECTION_LOCALE
        }
        metaView.apply {
            tag = "iosBannerMeta"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            includeFontPadding = false
            maxLines = 1
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(6f), 0, 0, 0)
        }
        bodyView.apply {
            tag = "iosBannerBody"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            includeFontPadding = false
            maxLines = NotificationBodyText.BANNER_LINES
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0.5f * d, 0.98f)
            gravity = Gravity.START
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            textDirection = View.TEXT_DIRECTION_LOCALE
        }

        val headerLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_LOCALE
            gravity = Gravity.CENTER_VERTICAL
            addView(titleView, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(metaView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LOCALE
            addView(headerLine, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(subtitleView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(0.5f)
            })
            addView(bodyView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(1f)
            })
        }

        contentRow.apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_LOCALE
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11.5f), dp(8.5f), dp(11.5f), dp(8.5f))
            addView(iconWrap, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply {
                marginEnd = dp(9.5f)
            })
            addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }

        card.addView(contentRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.isClickable = true
        card.isFocusable = true
        card.setOnTouchListener { _, ev -> handleCardTouch(ev) }

        applyGlassStyle(IosNotificationBannerPolicy.isLightGlass(context), useDarkInk = false)

        val maxW = IosNotificationBannerPolicy.computeBannerWidthPx(resources.displayMetrics.widthPixels, d)
        addView(
            card,
            LayoutParams(maxW, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(6f)
                bottomMargin = dp(18f)
            }
        )
    }

    fun applyGlassStyle(light: Boolean, useDarkInk: Boolean = false) {
        // Flat dark iOS-style material (v1.9.75): always dark surface + light ink.
        val effLight = if (IosNotificationBannerPolicy.NOTIFICATION_FLAT_DARK_MATERIAL) false else light
        val darkInk = effLight && useDarkInk
        card.isLightGlass = effLight
        card.isUsingDarkInk = darkInk
        if (darkInk) {
            titleView.setTextColor(0xff0e1015.toInt())
            subtitleView.setTextColor(0xe614171e.toInt())
            bodyView.setTextColor(0xdc181b22.toInt())
            metaView.setTextColor(0x96181b22.toInt())
            titleView.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            subtitleView.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            bodyView.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            metaView.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            iconBg.setColor(0x38ffffff)
            badgeBg.setStroke(max(1, dp(1f)), 0xdcf4f6fa.toInt())
        } else {
            titleView.setTextColor(Color.WHITE)
            subtitleView.setTextColor(0xf0f4f7fc.toInt())
            bodyView.setTextColor(0xe4edf1f8.toInt())
            metaView.setTextColor(0xb0f2f4fa.toInt())
            titleView.setShadowLayer(2.2f * d, 0f, 0.7f * d, 0x72000000)
            subtitleView.setShadowLayer(1.9f * d, 0f, 0.6f * d, 0x64000000)
            bodyView.setShadowLayer(1.9f * d, 0f, 0.6f * d, 0x64000000)
            metaView.setShadowLayer(1.6f * d, 0f, 0.5f * d, 0x5c000000)
            iconBg.setColor(0x28ffffff)
            badgeBg.setStroke(max(1, dp(1f)), 0xb01b1d22.toInt())
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // v1.9.82: the card width was fixed once at construction from the
        // then-current display width, so rotating (or landscape use) left
        // it at portrait size. Recompute from the live view width.
        if (w > 0) {
            val newW = IosNotificationBannerPolicy.computeBannerWidthPx(w, d)
            val lp = card.layoutParams as? LayoutParams ?: return
            if (lp.width != newW) {
                lp.width = newW
                card.layoutParams = lp
            }
        }
        // v1.9.83: entering watch mode (rotating into a fullscreen video)
        // removes a showing overlay banner instead of leaving it on screen.
        if (overlayHost && showing) {
            postDelayed({
                if (overlayHost && showing && IosNotificationBannerOverlay.isForegroundImmersive(context)) {
                    dismiss(animated = true, clearedByUser = false)
                }
            }, 600L)
        }
    }

    fun applyTopInset(safeTopPx: Int) {
        topInsetPx = max(0, safeTopPx)
        val lp = card.layoutParams as LayoutParams
        // Keep enough top room so the clock-tuck enter/exit animation (-16dp) never clips above screen.
        val desired = max(topInsetPx + dp(6f), dp(24f))
        if (lp.topMargin != desired) {
            lp.topMargin = desired
            card.layoutParams = lp
        }
    }

    fun refreshGlass() {
        if (visibility == VISIBLE) {
            if (useLockScreenGlass) {
                card.invalidate()
            } else if (showing && (liveSnapshotProvider != null || snapshotProvider != null)) {
                notifyBackdropChanged(forceImmediate = true)
            } else {
                card.invalidate()
            }
        }
    }

    /**
     * Request a live Liquid Glass refraction refresh as the user swipes Home pages, drags icons,
     * pulls Spotlight search, or opens/closes sheets while this banner is displayed.
     * In lock-screen glass mode ([useLockScreenGlass]), the banner samples the full-resolution
     * GPU wallpaper backdrop directly with zero software snapshot captures.
     */
    fun notifyBackdropChanged(forceImmediate: Boolean = false) {
        if (!showing || visibility != VISIBLE) return
        if (useLockScreenGlass) {
            if (forceImmediate) card.invalidate()
            return
        }
        if (liveSnapshotProvider == null && snapshotProvider == null) return
        if (forceImmediate) {
            liveSnapPendingForce = false
            liveSnapUpdateInk = false
            if (liveSnapScheduled) {
                liveSnapScheduled = false
                Choreographer.getInstance().removeFrameCallback(liveSnapFrame)
            }
            performLiveBackdropRefresh(force = true, updateAdaptiveInk = true)
            return
        }
        val now = SystemClock.uptimeMillis()
        val liveInterval = maxOf(LIVE_REFRESH_MIN_INTERVAL_MS, LIVE_SWIPE_STEP_MS)
        if (now - lastLiveSnapMs < liveInterval) {
            if (!liveSnapScheduled) {
                liveSnapScheduled = true
                Choreographer.getInstance().postFrameCallback(liveSnapFrame)
            }
            return
        }
        if (!liveSnapScheduled) {
            liveSnapScheduled = true
            Choreographer.getInstance().postFrameCallback(liveSnapFrame)
        }
    }

    private fun cancelScheduledLiveRefresh() {
        if (liveSnapScheduled) {
            liveSnapScheduled = false
            liveSnapPendingForce = false
            liveSnapUpdateInk = false
            Choreographer.getInstance().removeFrameCallback(liveSnapFrame)
        }
    }

    private fun performLiveBackdropRefresh(force: Boolean, updateAdaptiveInk: Boolean) {
        if (!showing || visibility != VISIBLE) return
        val liveProv = liveSnapshotProvider
        val fallbackProv = snapshotProvider
        if (liveProv == null && fallbackProv == null) return
        val now = SystemClock.uptimeMillis()
        val liveInterval = maxOf(LIVE_REFRESH_MIN_INTERVAL_MS, LIVE_SWIPE_STEP_MS)
        if (!force && now - lastLiveSnapMs < liveInterval) {
            if (!liveSnapScheduled) {
                liveSnapScheduled = true
                Choreographer.getInstance().postFrameCallback(liveSnapFrame)
            }
            return
        }
        lastLiveSnapMs = now
        val usingSharedBuffer = liveProv != null
        val snap = try {
            if (liveProv != null) liveProv.invoke() else fallbackProv?.invoke()
        } catch (_: Throwable) {
            null
        } ?: return
        val screenW = backdropWidthPx()
        val screenH = backdropHeightPx()
        liveBackdropRefreshCount++
        card.setWorkspaceSnapshot(
            snap,
            screenW,
            screenH,
            owned = !usingSharedBuffer,
            validBandFractionY = BANNER_CAPTURE_BAND_FRACTION
        )
        if (force) perf?.recordInteraction("banner_refresh", "settled")
        if (updateAdaptiveInk) {
            val lightPref = IosNotificationBannerPolicy.isLightGlass(context)
            val lp = card.layoutParams as LayoutParams
            val targetW = (if (card.width > 0) card.width else lp.width.takeIf { it > 0 }
                ?: IosNotificationBannerPolicy.computeBannerWidthPx(screenW, d)).toFloat()
            val estLeft = (screenW - targetW) * 0.5f
            val estTop = lp.topMargin.toFloat()
            val estH = (if (card.height > 0) card.height else dp(64f)).toFloat()
            val lum = IosNotificationBannerPolicy.sampleBackdropLuminance(
                snap, estLeft, estTop, targetW, estH, screenW.toFloat(), screenH.toFloat()
            )
            val darkInk = IosNotificationBannerPolicy.usesDarkInkForLuminance(lightPref, lum)
            if (darkInk != card.isUsingDarkInk || lightPref != card.isLightGlass) {
                applyGlassStyle(lightPref, useDarkInk = darkInk)
            }
        }
    }

    /** True only for the over-other-apps overlay host (watch-mode suppression applies there). */
    internal var overlayHost: Boolean = false

    private fun isClockOnRight(): Boolean =
        resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

    private fun computeClockPivotX(cardWidth: Float): Float =
        cardWidth * IosNotificationBannerPolicy.clockOriginPivotFraction(isClockOnRight())

    /**
     * Present an iOS 27 beta notification banner blooming out from directly beneath the
     * status-bar clock (`scaleX = 0.11, scaleY = 0.15` -> fast vertical drop + elastic horizontal
     * unroll across the top of the screen with soft transient directional motion blur).
     */
    fun show(item: LockNotification, iconBmp: Bitmap?, durationMs: Long = AUTO_HIDE_MS) {
        val isBusy = showing || (visibility == VISIBLE && activeItem != null)
        if (isBusy) {
            // Same notification already on screen: refresh content in place.
            if (showing && activeItem?.id == item.id && !dragging) {
                activeItem = item
                bindContent(item, iconBmp, animateSwap = true)
                scheduleAutoHide(durationMs)
                return
            }
            // Queue so notifications arrive one-by-one with full animation (no overlap/replace).
            queue.removeAll { it.first.id == item.id }
            if (queue.size >= 8) queue.removeFirst()
            queue.addLast(item to iconBmp)
            return
        }
        val wasShowing = showing && visibility == VISIBLE && activeItem != null
        val lightPref = IosNotificationBannerPolicy.isLightGlass(context)
        activeItem = item
        showing = true
        expanded = false
        NotificationBodyText.setLines(bodyView, NotificationBodyText.BANNER_LINES)
        bindContent(item, iconBmp, animateSwap = wasShowing)
        scheduleAutoHide(durationMs)

        val screenW = backdropWidthPx()
        val screenH = backdropHeightPx()
        val lp = card.layoutParams as LayoutParams
        val targetW = IosNotificationBannerPolicy.computeBannerWidthPx(screenW, d)
        if (lp.width != targetW) {
            lp.width = targetW
            card.layoutParams = lp
        }

        var freshSnap: Bitmap? = null
        if (useLockScreenGlass) {
            // Sample full-resolution lock-screen backdrop directly on GPU: zero pixelation & zero capture stall.
            card.clearWorkspaceSnapshot()
        } else {
            val liveProv = liveSnapshotProvider
            if (liveProv != null || snapshotProvider != null) {
                val prevVis = visibility
                visibility = INVISIBLE
                val useShared = liveProv != null
                freshSnap = try {
                    if (liveProv != null) liveProv.invoke() else snapshotProvider?.invoke()
                } catch (_: Throwable) { null }
                visibility = prevVis
                if (freshSnap != null) {
                    lastLiveSnapMs = SystemClock.uptimeMillis()
                    card.setWorkspaceSnapshot(
                        freshSnap,
                        screenW,
                        screenH,
                        owned = !useShared,
                        validBandFractionY = BANNER_CAPTURE_BAND_FRACTION
                    )
                }
            }
        }
        perf?.setBannerVisibleContext(true)
        perf?.recordInteraction("banner_show", item.appName)
        val adaptiveDarkInk = if (useLockScreenGlass && hasLockScreenTheme) {
            lightPref && lockScreenDarkInk
        } else {
            val sampleBmp = freshSnap
                ?: if (!wasShowing) {
                    (backdrop?.compositedBitmap ?: backdrop?.wallBitmap
                        ?: frostFallbackBackdrop?.compositedBitmap ?: frostFallbackBackdrop?.wallBitmap
                        ?: frostFallbackBackdrop?.blurredBitmap)?.takeIf { !it.isRecycled }
                } else null
            val estLeft = (screenW - targetW) * 0.5f
            val estTop = lp.topMargin.toFloat()
            val estH = dp(64f).toFloat()
            val lum = IosNotificationBannerPolicy.sampleBackdropLuminance(
                sampleBmp,
                estLeft,
                estTop,
                targetW.toFloat(),
                estH,
                screenW.toFloat(),
                screenH.toFloat()
            )
            if (sampleBmp != null) {
                IosNotificationBannerPolicy.usesDarkInkForLuminance(lightPref, lum)
            } else if (wasShowing) {
                card.isUsingDarkInk && lightPref
            } else {
                false
            }
        }
        applyGlassStyle(lightPref, useDarkInk = adaptiveDarkInk)

        val pivotW = (if (card.width > 0) card.width else targetW).toFloat()
        card.pivotX = computeClockPivotX(pivotW)
        card.pivotY = 0f

        if (wasShowing) {
            // Smooth rubbery horizontal/vertical breath in place for consecutive incoming alerts.
            cancelSprings()
            card.animate().setUpdateListener(null).cancel()
            card.alpha = 1f
            card.translationX = 0f
            card.translationY = -dp(8f).toFloat()
            card.scaleX = 0.90f
            card.scaleY = 0.92f
            (parent as? View)?.invalidate()
            syncVisualMotionState()
            launchSpring(card, DynamicAnimation.TRANSLATION_Y, 0f, 390f, 0.68f, startVelocity = 140f * d)
            launchSpring(card, DynamicAnimation.SCALE_X, 1f, 270f, 0.64f)
            launchSpring(card, DynamicAnimation.SCALE_Y, 1f, 410f, 0.68f)
            card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            return
        }

        // Keyframe 1 -> 2 -> 3 -> 4 (iOS 27 beta clock-corner rubber bloom):
        // Tiny miniature banner spawns directly below the status-bar clock, dives down vertically
        // quickly while unrolling horizontally across the full width of the screen.
        // (v1.9.84: the beloved old bloom is restored on top of the corrected
        // resting slot — the -16dp tuck always fits inside the >=24dp top
        // margin, so the miniature never clips at the top edge.)
        cancelSprings()
        card.animate().setUpdateListener(null).cancel()
        visibility = VISIBLE
        (parent as? View)?.invalidate()
        card.translationX = 0f
        card.translationY = -dp(16f).toFloat()
        card.scaleX = ORIGIN_SCALE_X
        card.scaleY = ORIGIN_SCALE_Y
        card.alpha = 0f
        syncVisualMotionState()

        card.animate()
            .alpha(1f)
            .setDuration(68L)
            .start()
        // Vertical drop & height expansion lead (stiffer), horizontal width unfolds elastically behind!
        launchSpring(card, DynamicAnimation.TRANSLATION_Y, 0f, 430f, 0.68f, startVelocity = 290f * d)
        launchSpring(card, DynamicAnimation.SCALE_Y, 1f, 470f, 0.72f, startVelocity = 1.4f)
        launchSpring(card, DynamicAnimation.SCALE_X, 1f, 225f, 0.70f, startVelocity = 0.45f)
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
            cancelScheduledLiveRefresh()
            cancelSprings()
            card.animate().setUpdateListener(null).cancel()
            clearContentMotionBlur()
            card.clearWorkspaceSnapshot()
            card.clearLiveSceneNode()
            queue.clear()
            showing = false
            expanded = false
            NotificationBodyText.setLines(bodyView, NotificationBodyText.BANNER_LINES)
            dragging = false
            activeItem = null
            visibility = GONE
            card.translationX = 0f
            card.translationY = 0f
            card.scaleX = 1f
            card.scaleY = 1f
            card.alpha = 1f
            card.syncOutlineClipping(settled = true, morphFraction = 1f)
            perf?.setBannerVisibleContext(false)
            perf?.recordInteraction("banner_hide", if (clearedByUser) "cleared" else "immediate")
            if (old != null) onDismissed(old, clearedByUser)
            onFullyHidden()
            return
        }

        showing = false
        dragging = false
        cancelScheduledLiveRefresh()
        cancelSprings()
        card.animate().setUpdateListener(null).cancel()
        val w = (if (card.width > 0) card.width else card.measuredWidth).coerceAtLeast(dp(260f)).toFloat()
        card.pivotX = computeClockPivotX(w)
        card.pivotY = 0f

        val finishAction = {
            if (!showing) {
                activeItem = null
                expanded = false
                // Fold the peeked body back before measuring the next arrival; a stale six-line
                // cap would leave the following banner taller than the slot reserved for it.
                NotificationBodyText.setLines(bodyView, NotificationBodyText.BANNER_LINES)
                clearContentMotionBlur()
                if (old != null) onDismissed(old, clearedByUser)
                val next = queue.pollFirst()
                if (next != null) {
                    show(next.first, next.second)
                } else {
                    card.clearWorkspaceSnapshot()
                    card.clearLiveSceneNode()
                    visibility = GONE
                    card.translationX = 0f
                    card.translationY = 0f
                    card.scaleX = 1f
                    card.scaleY = 1f
                    card.alpha = 1f
                    card.syncOutlineClipping(settled = true, morphFraction = 1f)
                    perf?.setBannerVisibleContext(false)
                    perf?.recordInteraction("banner_hide", if (clearedByUser) "cleared" else "auto")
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
                .setDuration(200L)
                .setUpdateListener { noteLiveSceneDirty() }
                .withEndAction {
                    card.animate().setUpdateListener(null)
                    finishAction()
                }
                .start()
        } else {
            // Reverse iOS 27 clock-corner collapse: fold smoothly back into the miniature card
            // right beneath the status-bar clock.
            card.animate()
                .alpha(0f)
                .setStartDelay(55L)
                .setDuration(155L)
                .start()
            val sxSpring = launchSpring(card, DynamicAnimation.SCALE_X, ORIGIN_SCALE_X, 390f, 0.90f)
            launchSpring(card, DynamicAnimation.SCALE_Y, ORIGIN_SCALE_Y, 320f, 0.90f)
            launchSpring(card, DynamicAnimation.TRANSLATION_Y, -dp(16f).toFloat(), 350f, 0.90f)
            sxSpring.addEndListener { _, canceled, _, _ ->
                if (!canceled) finishAction()
            }
        }
    }

    private fun bindContent(item: LockNotification, iconBmp: Bitmap?, animateSwap: Boolean) {
        val (title, subtitle, timeText) = IosNotificationBannerPolicy.splitDisplayParts(item)
        // Content and line cap change together: a recycled banner must never inherit the
        // previous notification's peek height (or keep six lines of a message it no longer shows).
        expanded = false
        NotificationBodyText.setLines(bodyView, NotificationBodyText.BANNER_LINES)
        val apply = {
            titleView.text = title
            if (!subtitle.isNullOrBlank()) {
                subtitleView.text = subtitle
                subtitleView.visibility = VISIBLE
            } else {
                subtitleView.text = ""
                subtitleView.visibility = GONE
            }
            metaView.text = timeText
            bodyView.text = item.text
            if (iconBmp != null && !iconBmp.isRecycled) {
                iconView.setImageBitmap(iconBmp)
            } else {
                iconView.setImageBitmap(NotificationHub.loadPackageIcon(context, item.packageName, dp(IosNotificationBannerPolicy.ICON_SIZE_DP)))
            }
            if (item.count > 1) {
                countBadge.visibility = VISIBLE
                countBadge.text = if (item.count > 99) "99+" else item.count.toString()
            } else {
                countBadge.visibility = GONE
            }
            contentDescription = if (subtitle != null) "$title — $subtitle: ${item.text}" else "$title: ${item.text}"
        }
        if (animateSwap) {
            contentRow.animate().cancel()
            contentRow.alpha = 0.25f
            contentRow.translationY = -dp(3f).toFloat()
            apply()
            contentRow.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(185L)
                .start()
        } else {
            contentRow.animate().cancel()
            contentRow.alpha = 1f
            contentRow.translationY = 0f
            apply()
        }
    }

    /**
     * Sync aspect-aware outline clipping and subtle API 31+ directional horizontal motion blur
     * while the card unfolds across the screen; clears RenderEffect completely at rest for
     * razor-sharp native text rendering.
     */
    private fun syncVisualMotionState() {
        val dx = abs(1f - card.scaleX)
        val dy = abs(1f - card.scaleY)
        val settled = dx < 0.015f && dy < 0.015f && !dragging
        card.syncOutlineClipping(settled, min(card.scaleX, card.scaleY))
        if (Build.VERSION.SDK_INT >= 31 && contentRow.isHardwareAccelerated) {
            if (!settled && (dx > 0.028f || dy > 0.028f)) {
                val bx = ((1f - card.scaleX).coerceIn(0f, 0.88f) * 5.2f * d).coerceAtMost(14f * d)
                val by = ((1f - card.scaleY).coerceIn(0f, 0.88f) * 1.6f * d).coerceAtMost(4.5f * d)
                if (bx > 0.4f || by > 0.4f) {
                    if (!hasMotionBlur || abs(bx - lastMotionBlurX) >= 0.25f || abs(by - lastMotionBlurY) >= 0.25f) {
                        contentRow.setRenderEffect(
                            RenderEffect.createBlurEffect(max(0.1f, bx), max(0.1f, by), Shader.TileMode.CLAMP)
                        )
                        lastMotionBlurX = bx
                        lastMotionBlurY = by
                        hasMotionBlur = true
                    }
                } else {
                    clearContentMotionBlur()
                }
            } else {
                clearContentMotionBlur()
            }
        }
        if (!card.liveSceneDirtyPending) {
            card.liveSceneDirtyPending = true
            card.invalidate()
        }
    }

    private fun clearContentMotionBlur() {
        if (hasMotionBlur && Build.VERSION.SDK_INT >= 31) {
            contentRow.setRenderEffect(null)
        }
        hasMotionBlur = false
        lastMotionBlurX = -1f
        lastMotionBlurY = -1f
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
                val w = (if (card.width > 0) card.width else card.measuredWidth).coerceAtLeast(1).toFloat()
                card.pivotX = w * 0.5f
                card.pivotY = card.height * 0.5f
                launchSpring(card, DynamicAnimation.SCALE_X, 0.976f, 540f, 0.78f)
                launchSpring(card, DynamicAnimation.SCALE_Y, 0.976f, 540f, 0.78f)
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
                    val w = (if (card.width > 0) card.width else card.measuredWidth).coerceAtLeast(1).toFloat()
                    card.pivotX = computeClockPivotX(w)
                    card.pivotY = 0f
                }
                if (dragMode == 1) {
                    if (dy < 0f) {
                        // Pulling up pulls gently back toward the clock corner like iOS 27 beta.
                        card.translationY = dy * 0.85f
                        val upFrac = (-dy / dp(110f).toFloat()).coerceIn(0f, 1f)
                        card.scaleX = 1f - upFrac * 0.34f
                        card.scaleY = 1f - upFrac * 0.22f
                        card.alpha = 1f - upFrac * 0.25f
                    } else {
                        // Rubber-band pull-down peek to read full message cleanly.
                        val damped = dy * 0.34f / (1f + dy / (180f * d))
                        card.translationY = damped
                        val stretch = (damped / dp(46f).toFloat()).coerceIn(0f, 1f)
                        card.scaleX = 1f + stretch * 0.022f
                        card.scaleY = 1f + stretch * 0.028f
                        card.alpha = 1f
                        if (!expanded && dy > dp(34f)) {
                            expanded = true
                            // Raise the cap AND re-measure: the card grows downward from its
                            // fixed top inset, so layout height must change before the next
                            // transform pass samples it.
                            NotificationBodyText.setLines(bodyView, NotificationBodyText.BANNER_PEEK_LINES)
                            card.requestLayout()
                            card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                    syncVisualMotionState()
                } else if (dragMode == 2) {
                    card.translationX = dx * 0.92f
                    val frac = (abs(dx) / (card.width.coerceAtLeast(1) * 0.65f)).coerceIn(0f, 1f)
                    card.alpha = 1f - frac * 0.45f
                    card.scaleX = 1f - frac * 0.04f
                    card.scaleY = 1f - frac * 0.04f
                    syncVisualMotionState()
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

                if (!canceled && mode == 1 && (dy < -dp(26f) || vy < -600f * d)) {
                    dismiss(animated = true, clearedByUser = false)
                    return true
                }
                if (!canceled && mode == 2 && (abs(dx) > card.width * 0.30f || abs(vx) > 850f * d)) {
                    dismiss(animated = true, clearedByUser = true, horizontalDir = if (dx >= 0f) 1f else -1f)
                    return true
                }

                // Elastic snap back to full resting banner.
                card.animate().alpha(1f).setDuration(140L).start()
                launchSpring(card, DynamicAnimation.TRANSLATION_X, 0f, 360f, 0.68f, startVelocity = vx * 0.25f)
                launchSpring(card, DynamicAnimation.TRANSLATION_Y, 0f, 380f, 0.66f, startVelocity = vy * 0.25f)
                launchSpring(card, DynamicAnimation.SCALE_X, 1f, 310f, 0.68f)
                launchSpring(card, DynamicAnimation.SCALE_Y, 1f, 390f, 0.70f)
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
        spring.addUpdateListener { _, _, _ -> syncVisualMotionState() }
        spring.addEndListener { _, _, _, _ ->
            activeSprings.remove(spring)
            if (activeSprings.isEmpty()) syncVisualMotionState()
        }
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
        cancelScheduledLiveRefresh()
        cancelSprings()
        card.animate().setUpdateListener(null).cancel()
        card.clearLiveSceneNode()
        clearContentMotionBlur()
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }

    companion object {
        const val ORIGIN_SCALE_X = 0.11f
        const val ORIGIN_SCALE_Y = 0.15f
        const val AUTO_HIDE_MS = 4_800L
        const val EXPANDED_HIDE_MS = 7_500L
        /** Cap live swipe refraction refreshes at ~60fps for smooth motion with minimal CPU load. */
        const val LIVE_REFRESH_MIN_INTERVAL_MS = 16L
        /** Smooth ~30fps live backdrop recapture during continuous paging; forceImmediate refreshes stay instant. */
        const val LIVE_SWIPE_STEP_MS = 32L
        /** Top fraction of the screen rendered inside the fast live/one-shot banner capture strip. */
        const val BANNER_CAPTURE_BAND_FRACTION = 0.46f
    }
}

/**
 * Floating WindowManager host displaying the exact same iOS 27 beta Liquid Glass notification
 * banner at the top of the screen while ANY third-party app is open (requires SYSTEM_ALERT_WINDOW).
 * Automatically detaches its overlay window immediately after the elastic exit completes so
 * zero idle overlay window remains on screen.
 */
internal object IosNotificationBannerOverlay {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var attachedView: IosNotificationBannerView? = null
    private var attachedWm: WindowManager? = null
    private var attachedDialog: Dialog? = null
    private var captureFrozenByBanner = false
    private var immersiveRetry: Runnable? = null

    /**
     * v1.9.83 watch-mode detection: true when the foreground app is in
     * immersive fullscreen (both system bars hidden, e.g. video playback),
     * where a pop-up banner over the picture is pure annoyance. Best
     * public signal: system-bar visibility from window metrics / the
     * attached overlay's root insets.
     */
    internal fun isForegroundImmersive(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        fun bothHidden(ins: WindowInsets?): Boolean =
            ins != null && !ins.isVisible(WindowInsets.Type.statusBars()) &&
                !ins.isVisible(WindowInsets.Type.navigationBars())
        if (bothHidden(runCatching { wm.currentWindowMetrics.windowInsets }.getOrNull())) return true
        val view = attachedView
        if (view != null && bothHidden(runCatching { view.rootWindowInsets }.getOrNull())) return true
        return false
    }

    private fun scheduleImmersiveRetry(appCtx: Context, item: LockNotification, iconBmp: Bitmap?) {
        immersiveRetry?.let { mainHandler.removeCallbacks(it) }
        var attempts = 0
        val retry = object : Runnable {
            override fun run() {
                attempts++
                if (attempts > 12) {
                    immersiveRetry = null
                    return
                }
                if (isForegroundImmersive(appCtx)) {
                    mainHandler.postDelayed(this, 1500L)
                } else {
                    immersiveRetry = null
                    show(appCtx, item, iconBmp)
                }
            }
        }
        immersiveRetry = retry
        mainHandler.postDelayed(retry, 1500L)
    }

    fun show(context: Context, item: LockNotification, iconBmp: Bitmap? = null, forcePreview: Boolean = false): Boolean {
        val appCtx = context.applicationContext
        if (!IosNotificationBannerPolicy.canDrawOverlays(appCtx)) return false
        if (!forcePreview && !isScreenUnlockedAndInteractive(appCtx)) return false

        val run: () -> Unit = {
            try {
                val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                if (wm != null) {
                    // v1.9.83 watch mode: never pop over immersive fullscreen.
                    // Retry briefly in case the user exits it right away; the
                    // notification remains available in the shade regardless.
                    if (isForegroundImmersive(appCtx)) {
                        scheduleImmersiveRetry(appCtx, item, iconBmp)
                    } else {
                        val view = ensureAttached(appCtx, wm)
                        if (view != null) {
                            view.applyTopInset(resolveStatusBarTopInset(appCtx, wm))
                            if (!view.isBannerVisible && ScreenCaptureService.isRunning && ScreenCaptureBackdrop.snapshot() != null) {
                                ScreenCaptureBackdrop.freeze()
                                captureFrozenByBanner = true
                            }
                            val icon = iconBmp ?: NotificationHub.loadPackageIcon(
                                appCtx,
                                item.packageName,
                                (IosNotificationBannerPolicy.ICON_SIZE_DP * appCtx.resources.displayMetrics.density).roundToInt()
                            )
                            view.show(item, icon)
                        }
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
        val run: () -> Unit = {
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
            snapshotProvider = null,
            liveSnapshotProvider = { ScreenCaptureBackdrop.snapshot()?.bitmap },
            // No capture consent (or OEM ignores blur-behind): frost over the
            // soft blurred wallpaper backdrop so the banner is never empty.
            // A live approved capture still wins via liveSnapshotProvider above.
            frostFallbackBackdrop = OverlayRuntimeState.backdrop,
            onOpen = { item ->
                OClockNotificationListenerService.sendContentIntent(appCtx, item.id, item.packageName)
            },
            onDismissed = { item, cleared ->
                if (cleared && item.isSystem && item.isDismissible) {
                    OClockNotificationListenerService.cancelById(item.id)
                }
            },
            onFullyHidden = {
                releaseCaptureFreeze()
                detachImmediate()
            },
            perf = PerfMonitor.shared(appCtx)
        )
        view.overlayHost = true
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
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
        // Prefer a translucent Dialog window: with the flat dark material
        // (v1.9.75) no OS blur is requested, keeping the surface light; the
        // Dialog host is retained. Any failure falls back to the plain
        // WindowManager window.
        try {
            val dialog = Dialog(ContextThemeWrapper(appCtx, android.R.style.Theme_Translucent_NoTitleBar))
            dialog.setContentView(view)
            dialog.setCancelable(false)
            dialog.setCanceledOnTouchOutside(false)
            val win = dialog.window
            if (win != null) {
                win.attributes = lp
                win.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                win.setDimAmount(0f)
                // v1.9.81: the translucent theme paints its window background
                // across the whole MATCH_PARENT window — a black rectangle
                // behind the card (visible over other apps). Clear it so
                // only the banner itself is drawn.
                win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                view.layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                dialog.show()
                attachedDialog = dialog
                attachedView = view
                attachedWm = wm
                return view
            }
        } catch (_: Throwable) {
            attachedDialog = null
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

    private fun releaseCaptureFreeze() {
        if (!captureFrozenByBanner) return
        captureFrozenByBanner = false
        ScreenCaptureBackdrop.unfreeze()
    }

    private fun detachImmediate() {
        immersiveRetry?.let { mainHandler.removeCallbacks(it) }
        immersiveRetry = null
        releaseCaptureFreeze()
        val dialog = attachedDialog
        val v = attachedView
        val wm = attachedWm
        attachedView = null
        attachedWm = null
        attachedDialog = null
        if (dialog != null) {
            try { dialog.dismiss() } catch (_: Throwable) {}
            return
        }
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

/**
 * Pure GPU API 33+ live-scene refraction renderer for the unlocked notification banner.
 * Clips the shell's shared [RenderNode] strictly to the banner's physical rectangle and applies
 * [LiquidGlassShaders.LIVE_CARD_AGSL] via [RenderEffect.createRuntimeShaderEffect], caching the
 * [RenderEffect] whenever card geometry/tint stays unchanged (e.g. scrolling pages behind a settled banner).
 */
@RequiresApi(33)
private class LiveSceneGlassRenderer {
    private val lensNode = RenderNode("OClockBannerLiveLens")
    private var lastPhysW = Float.NaN
    private var lastPhysH = Float.NaN
    private var lastMinX = Float.NaN
    private var lastMinY = Float.NaN
    private var lastMaxX = Float.NaN
    private var lastMaxY = Float.NaN
    private var lastRadius = Float.NaN
    private var lastBezel = Float.NaN
    private var lastThick = Float.NaN
    private var lastBg = 0
    private var lastDensity = Float.NaN
    private var hasEffect = false
    private var lastSceneRef: RenderNode? = null
    private var lastSceneGen = Int.MIN_VALUE
    private var lastVisLeft = Float.NaN
    private var lastVisTop = Float.NaN
    private var lastBufW = 0
    private var lastBufH = 0

    fun draw(
        canvas: Canvas,
        sceneAny: Any,
        sceneW: Int,
        sceneH: Int,
        sceneGen: Int,
        visLeft: Float,
        visTop: Float,
        physW: Float,
        physH: Float,
        radiusPx: Float,
        bezelPx: Float,
        thickPx: Float,
        ior: Float,
        glassBgColor: Int,
        density: Float,
        isScaled: Boolean,
        scaleX: Float,
        scaleY: Float
    ): Boolean {
        val scene = sceneAny as? RenderNode ?: return false
        if (!scene.hasDisplayList() || sceneW <= 0 || sceneH <= 0) return false
        if (physW <= 2f || physH <= 2f) return false
        // Completely off-screen (e.g. end of horizontal/vertical swipe dismiss): nothing to draw.
        if (visLeft + physW <= 1f || visLeft >= sceneW - 1f || visTop + physH <= 1f || visTop >= sceneH - 1f) {
            return true
        }
        val bufW = ceil(physW).toInt().coerceAtLeast(2)
        val bufH = ceil(physH).toInt().coerceAtLeast(2)
        val minX = max(0.5f, -visLeft + 0.5f).coerceAtMost(physW - 0.5f)
        val minY = max(0.5f, -visTop + 0.5f).coerceAtMost(physH - 0.5f)
        val maxX = min(physW - 0.5f, sceneW - visLeft - 0.5f).coerceAtLeast(minX)
        val maxY = min(physH - 0.5f, sceneH - visTop - 0.5f).coerceAtLeast(minY)

        val uniformsChanged = !hasEffect ||
            abs(physW - lastPhysW) > 0.05f || abs(physH - lastPhysH) > 0.05f ||
            abs(minX - lastMinX) > 0.05f || abs(minY - lastMinY) > 0.05f ||
            abs(maxX - lastMaxX) > 0.05f || abs(maxY - lastMaxY) > 0.05f ||
            abs(radiusPx - lastRadius) > 0.05f || abs(bezelPx - lastBezel) > 0.05f ||
            abs(thickPx - lastThick) > 0.05f || glassBgColor != lastBg ||
            density != lastDensity
        if (uniformsChanged) {
            val sh = try {
                LiquidGlassShaders.acquireLiveCardShader()
            } catch (_: Throwable) {
                return false
            }
            LiquidGlassShaders.configureLiveCardShader(
                shader = sh,
                cardW = physW,
                cardH = physH,
                clampMinX = minX,
                clampMinY = minY,
                clampMaxX = maxX,
                clampMaxY = maxY,
                radiusPx = radiusPx,
                bezelPx = bezelPx,
                thickPx = thickPx,
                ior = ior,
                glassBg = glassBgColor,
                density = density
            )
            lensNode.setRenderEffect(RenderEffect.createRuntimeShaderEffect(sh, "uBackdrop"))
            lastPhysW = physW
            lastPhysH = physH
            lastMinX = minX
            lastMinY = minY
            lastMaxX = maxX
            lastMaxY = maxY
            lastRadius = radiusPx
            lastBezel = bezelPx
            lastThick = thickPx
            lastBg = glassBgColor
            lastDensity = density
            hasEffect = true
        }

        val needRecord = uniformsChanged ||
            !lensNode.hasDisplayList() ||
            scene !== lastSceneRef ||
            sceneGen != lastSceneGen ||
            bufW != lastBufW || bufH != lastBufH ||
            abs(visLeft - lastVisLeft) > 0.05f ||
            abs(visTop - lastVisTop) > 0.05f
        if (needRecord) {
            lensNode.setPosition(0, 0, bufW, bufH)
            lensNode.setClipToBounds(true)
            val rec = lensNode.beginRecording(bufW, bufH)
            try {
                // Explicit clipRect lets Skia quick-reject off-band Home views during RenderEffect FBO replay.
                rec.clipRect(0f, 0f, bufW.toFloat(), bufH.toFloat())
                rec.translate(-visLeft, -visTop)
                rec.drawRenderNode(scene)
            } finally {
                lensNode.endRecording()
            }
            lastSceneRef = scene
            lastSceneGen = sceneGen
            lastVisLeft = visLeft
            lastVisTop = visTop
            lastBufW = bufW
            lastBufH = bufH
        }

        if (isScaled) {
            val sv = canvas.save()
            canvas.scale(1f / scaleX, 1f / scaleY)
            canvas.drawRenderNode(lensNode)
            canvas.restoreToCount(sv)
        } else {
            canvas.drawRenderNode(lensNode)
        }
        return true
    }

    fun release() {
        if (hasEffect) {
            lensNode.setRenderEffect(null)
            hasEffect = false
        }
        lensNode.discardDisplayList()
        lastSceneRef = null
        lastSceneGen = Int.MIN_VALUE
        lastVisLeft = Float.NaN
        lastVisTop = Float.NaN
        lastBufW = 0
        lastBufH = 0
        lastPhysW = Float.NaN
        lastPhysH = Float.NaN
    }
}
