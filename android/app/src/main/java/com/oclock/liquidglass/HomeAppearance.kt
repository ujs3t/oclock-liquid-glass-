package com.oclock.liquidglass

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.max
import kotlin.math.min

internal enum class HomeIconMode(val storage: String) {
    DARK("dark"), ORIGINAL("original");
    companion object {
        fun restore(value: String?) = entries.firstOrNull { it.storage == value } ?: DARK
    }
}

/** Per-app optional custom icon colors (`0` = inherit global/default). */
internal data class HomeIconColorOverride(
    val glyphColor: Int = 0,
    val tileColor: Int = 0
) {
    val isEmpty: Boolean get() = glyphColor == 0 && tileColor == 0
}

/** Per-widget optional free-form color override (`0` = default theme appearance). */
internal data class HomeWidgetColorOverride(
    val contentColor: Int = 0,
    val backgroundColor: Int = 0
) {
    val isEmpty: Boolean get() = contentColor == 0 && backgroundColor == 0
}

/** Resolved effective visual colors for rendering one home/dock/folder/search app icon. */
internal data class ResolvedIconStyle(
    val glyphColor: Int,
    val tileColor: Int,
    val useMatteTile: Boolean,
    val useMonochromeGlyph: Boolean
)

/**
 * Pure color math & ColorFilter builders for free-form Home icon color customization
 * (global and per-app), supporting both DARK monochrome tiles and ORIGINAL color artwork.
 */
internal object HomeIconTint {
    fun resolve(
        mode: HomeIconMode,
        globalGlyph: Int,
        globalTile: Int,
        override: HomeIconColorOverride? = null
    ): ResolvedIconStyle {
        val glyph = (override?.glyphColor?.takeIf { it != 0 } ?: globalGlyph)
            .let { if (it != 0) (it or 0xFF000000.toInt()) else 0 }
        val tile = (override?.tileColor?.takeIf { it != 0 } ?: globalTile)
            .let { if (it != 0) (it or 0xFF000000.toInt()) else 0 }
        val useMatte = mode == HomeIconMode.DARK || tile != 0
        val useMono = mode == HomeIconMode.DARK || (tile != 0 && glyph != 0)
        return ResolvedIconStyle(
            glyphColor = glyph,
            tileColor = tile,
            useMatteTile = useMatte,
            useMonochromeGlyph = useMono
        )
    }

    /** Create subtle top/bottom shading gradient stops from one user-selected base tile color. */
    fun tileGradientColors(baseColor: Int): Pair<Int, Int> {
        if (baseColor == 0) return 0xff252628.toInt() to 0xff101113.toInt()
        val top = shiftLuminance(baseColor, +0.13f)
        val bottom = shiftLuminance(baseColor, -0.22f)
        return top to bottom
    }

    fun shiftLuminance(color: Int, delta: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        if (delta >= 0f) {
            hsv[2] = (hsv[2] + (1f - hsv[2]) * delta).coerceIn(0f, 1f)
            hsv[1] = (hsv[1] * (1f - delta * 0.25f)).coerceIn(0f, 1f)
        } else {
            hsv[2] = (hsv[2] * (1f + delta)).coerceIn(0f, 1f)
        }
        return Color.HSVToColor(255, hsv)
    }

    /**
     * Build the exact [ColorFilter] for an app icon ImageView:
     * - Monochrome glyph (DARK mode or custom tile + glyph): razor-sharp `SRC_IN`.
     * - Full-color ORIGINAL icon with custom glyph tint and no tile override:
     *   luminance-preserving duotone `ColorMatrix` so every logo highlight & detail stays crisp.
     */
    private val filterCache = android.util.LruCache<Long, ColorFilter>(48)

    fun glyphFilterFor(style: ResolvedIconStyle): ColorFilter? {
        val c = style.glyphColor
        if (c == 0) return null
        val key = (c.toLong() shl 1) or (if (style.useMonochromeGlyph) 1L else 0L)
        filterCache.get(key)?.let { return it }
        if (style.useMonochromeGlyph) {
            return PorterDuffColorFilter(c, PorterDuff.Mode.SRC_IN).also { filterCache.put(key, it) }
        }
        val tr = Color.red(c) / 255f
        val tg = Color.green(c) / 255f
        val tb = Color.blue(c) / 255f
        // Map perceptual luminance into rich tinted range [0.16*tint .. min(1, 1.18*tint)]
        val rGain = (tr * 1.08f).coerceAtMost(1.35f)
        val gGain = (tg * 1.08f).coerceAtMost(1.35f)
        val bGain = (tb * 1.08f).coerceAtMost(1.35f)
        val rBias = tr * 28f
        val gBias = tg * 28f
        val bBias = tb * 28f
        val m = floatArrayOf(
            0.299f * rGain, 0.587f * rGain, 0.114f * rGain, 0f, rBias,
            0.299f * gGain, 0.587f * gGain, 0.114f * gGain, 0f, gBias,
            0.299f * bGain, 0.587f * bGain, 0.114f * bGain, 0f, bBias,
            0f, 0f, 0f, 1f, 0f
        )
        return ColorMatrixColorFilter(ColorMatrix(m)).also { filterCache.put(key, it) }
    }

    fun clearFilterCache() {
        filterCache.evictAll()
    }
}

/** Fixed matte surface: deliberately has no wallpaper, shader input or refraction dependency. */
internal class HomeSurfaceFrame(context: Context, radiusDp: Float = 22f, private var matte: Boolean = true) : FrameLayout(context) {
    private val d=resources.displayMetrics.density
    private val radius=radiusDp*d
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect=RectF()
    private val softSrcRect=RectF()
    private val softMatrix=Matrix()
    private val softwareClipPath = Path()
    private var fill: Shader?=null
    private var fillPlate: Bitmap?=null
    private var light: Bitmap?=null
    private var customColor: Int = 0
    private val drawsSurface: Boolean get() = matte || customColor != 0
    init {
        setWillNotDraw(!matte); clipChildren=true; clipToOutline=true
        outlineProvider=object: android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0,0,view.width,view.height,radius) }
        }
    }
    /** Toggle base matte tile state when previewing mode switches in place. */
    fun setMatteEnabled(enabled: Boolean): Boolean {
        if (matte == enabled) return false
        matte = enabled
        setWillNotDraw(!drawsSurface)
        fill = null
        fillPlate = null
        if (drawsSurface && width > 0 && height > 0) {
            rebuildFill(width, height)
            if (light == null && (!HomeInnerLight.usesGpuShader() || (width <= 384 && height <= 384))) {
                light = HomeInnerLight.bitmap(width, height, radius, d)
            }
        }
        (parent as? HomeEditItemView)?.invalidateAppSprite()
        invalidate()
        return true
    }
    /** Apply a free-form custom background color (`0` restores default matte/transparent state). */
    fun setCustomFillColor(color: Int): Boolean {
        val normalized = if (color != 0) (color or 0xFF000000.toInt()) else 0
        if (customColor == normalized) return false
        customColor = normalized
        setWillNotDraw(!drawsSurface)
        fill = null
        fillPlate = null
        if (drawsSurface && width > 0 && height > 0) {
            rebuildFill(width, height)
            if (light == null && (!HomeInnerLight.usesGpuShader() || (width <= 384 && height <= 384))) {
                light = HomeInnerLight.bitmap(width, height, radius, d)
            }
        }
        (parent as? HomeEditItemView)?.invalidateAppSprite()
        invalidate()
        return true
    }
    private fun rebuildFill(w: Int, h: Int) {
        if (w <= 384 && h <= 384) {
            fillPlate = sharedMattePlate(w, h, radius, customColor)
            fill = null
        } else {
            fillPlate = null
            val (top, bottom) = HomeIconTint.tileGradientColors(customColor)
            fill = LinearGradient(0f, 0f, w * .65f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        }
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        rect.set(0f,0f,w.toFloat(),h.toFloat())
        softwareClipPath.reset()
        softwareClipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
        if(drawsSurface) {
            rebuildFill(w, h)
            light = if (!HomeInnerLight.usesGpuShader() || (w <= 384 && h <= 384)) {
                HomeInnerLight.bitmap(w, h, radius, d)
            } else {
                null
            }
        }
    }
    /** Build the fixed matte fill and shared inner-light sprite before first reveal. */
    fun prewarm() {
        if(!drawsSurface || width<=0 || height<=0) return
        if(fill==null && fillPlate==null) rebuildFill(width, height)
        if (HomeInnerLight.usesGpuShader()) {
            HomeInnerLight.prewarmGpuShader()
            if (width <= 384 && height <= 384 && light == null) {
                light = HomeInnerLight.bitmap(width, height, radius, d)
            }
        } else if (light == null) {
            light = HomeInnerLight.bitmap(width, height, radius, d)
        }
    }
    override fun onDraw(canvas: Canvas) {
        if(!drawsSurface) return
        if(fill==null && fillPlate==null && width>0 && height>0) rebuildFill(width, height)
        val plate = fillPlate
        if (plate != null && !plate.isRecycled) {
            canvas.drawBitmap(plate, null, rect, paint)
            return
        }
        paint.shader=fill; canvas.drawRoundRect(rect,radius,radius,paint); paint.shader=null
    }
    override fun dispatchDraw(canvas: Canvas) {
        if (!drawsSurface && !canvas.isHardwareAccelerated && childCount == 1 && width > 0 && height > 0) {
            val iv = getChildAt(0) as? android.widget.ImageView
            val bd = iv?.drawable as? android.graphics.drawable.BitmapDrawable
            val src = bd?.bitmap?.takeIf {
                !it.isRecycled && it.width > 0 && it.height > 0 &&
                    !(android.os.Build.VERSION.SDK_INT >= 26 && it.config == Bitmap.Config.HARDWARE)
            }
            if (src != null && iv.paddingLeft == 0 && iv.paddingTop == 0 && iv.paddingRight == 0 && iv.paddingBottom == 0) {
                // Smooth anti-aliased rounded-rect crop matching hardware clipToOutline = true when baking sprites.
                val sh = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                softSrcRect.set(0f, 0f, src.width.toFloat(), src.height.toFloat())
                softMatrix.setRectToRect(softSrcRect, rect, Matrix.ScaleToFit.CENTER)
                sh.setLocalMatrix(softMatrix)
                paint.shader = sh
                paint.colorFilter = iv.colorFilter
                canvas.drawRoundRect(rect, radius, radius, paint)
                paint.shader = null
                paint.colorFilter = null
                return
            }
        }
        // Hardware outline clipping is not applied to a software Canvas used by drag shadows.
        // Clip the actual photo/widget child too, so its rectangular pixels cannot leak at corners.
        val softwareSave = if (!canvas.isHardwareAccelerated && clipToOutline && width > 0 && height > 0) {
            canvas.save().also { canvas.clipPath(softwareClipPath) }
        } else -1
        super.dispatchDraw(canvas)
        if (softwareSave >= 0) canvas.restoreToCount(softwareSave)
        if(drawsSurface && width > 0 && height > 0) {
            val cached = light
            if (cached != null && !cached.isRecycled) {
                canvas.drawBitmap(cached, null, rect, paint)
            } else if (!HomeInnerLight.draw(canvas, rect, radius, d, paint)) {
                HomeInnerLight.bitmap(width, height, radius, d)?.let {
                    light = it
                    canvas.drawBitmap(it, null, rect, paint)
                }
            }
        }
    }
    companion object {
        private val mattePlateCache = object : android.util.LruCache<String, Bitmap>(4 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
        }
        internal fun clearMattePlateCache() {
            mattePlateCache.evictAll()
        }
        internal fun sharedMattePlate(w: Int, h: Int, radius: Float, customColor: Int): Bitmap? {
            if (w <= 0 || h <= 0) return null
            val key = "$w:$h:${(radius * 10f).toInt()}:$customColor"
            mattePlateCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
            return runCatching {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                val (top, bottom) = HomeIconTint.tileGradientColors(customColor)
                val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
                p.shader = LinearGradient(0f, 0f, w * .65f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
                c.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, p)
                bmp.prepareToDraw()
                mattePlateCache.put(key, bmp)
                bmp
            }.getOrNull()
        }
    }
}

/**
 * Transparent host wrapper for third-party Android AppWidgets (e.g. Google Search bar):
 * deliberately draws NO opaque dark matte background behind the widget, strips excess
 * default host padding, detects the tightest visible child pill/card bounds, and applies
 * a soft fading directional 76° white inner light ([HomeInnerLight]) directly onto the widget.
 * (No shader/backdrop dependencies so home material isolation remains intact.)
 */
internal class ExternalWidgetGlassFrame(context: Context) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val contentRect = RectF()
    private val tmpRect = Rect()
    private var cachedRadius = -1f
    private var cachedW = -1
    private var cachedH = -1
    private var boundsDirty = true
    private var cachedLightBmp: Bitmap? = null
    private var cachedLightKey = ""
    private var customTintColor: Int = 0
    private var customBgColor: Int = 0
    private var cachedBgShader: LinearGradient? = null
    private var cachedBgShaderKey: String = ""
    private val tintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tintOverlayPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val touchSlopPx = android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressMs = android.view.ViewConfiguration.getLongPressTimeout().toLong().coerceAtLeast(350L)
    private var lpDownX = 0f
    private var lpDownY = 0f
    private var lpPending = false
    private var lpTriggered = false
    private val lpRunnable = Runnable {
        if (!lpPending) return@Runnable
        lpPending = false
        lpTriggered = true
        (parent as? android.view.View)?.performLongClick()
    }

    override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                lpTriggered = false
                lpDownX = ev.x
                lpDownY = ev.y
                lpPending = true
                removeCallbacks(lpRunnable)
                postDelayed(lpRunnable, longPressMs)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (lpPending) {
                    val dx = kotlin.math.abs(ev.x - lpDownX)
                    val dy = kotlin.math.abs(ev.y - lpDownY)
                    if (dx > touchSlopPx || dy > touchSlopPx) {
                        lpPending = false
                        removeCallbacks(lpRunnable)
                    }
                }
            }
            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL -> {
                lpPending = false
                removeCallbacks(lpRunnable)
                if (lpTriggered) {
                    lpTriggered = false
                    return true
                }
            }
        }
        return lpTriggered
    }

    override fun onDetachedFromWindow() {
        lpPending = false
        lpTriggered = false
        removeCallbacks(lpRunnable)
        super.onDetachedFromWindow()
    }

    /** Apply optional free-form background & accent tint while keeping the directional white inner light intact. */
    fun setCustomColors(contentColor: Int, backgroundColor: Int) {
        val c = if (contentColor != 0) (contentColor or 0xFF000000.toInt()) else 0
        val b = if (backgroundColor != 0) (backgroundColor or 0xFF000000.toInt()) else 0
        if (customTintColor == c && customBgColor == b) return
        customTintColor = c
        customBgColor = b
        cachedBgShader = null
        cachedBgShaderKey = ""
        invalidate()
    }

    init {
        setWillNotDraw(true)
        clipChildren = false
        clipToPadding = false
        setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        boundsDirty = true
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        boundsDirty = true
    }

    override fun onViewAdded(child: View?) {
        super.onViewAdded(child)
        boundsDirty = true
    }

    override fun onViewRemoved(child: View?) {
        super.onViewRemoved(child)
        boundsDirty = true
        cachedLightBmp = null
        cachedLightKey = ""
    }

    override fun requestLayout() {
        boundsDirty = true
        super.requestLayout()
    }

    /** Detect tightest visible inner widget surface (e.g. pill bar inside AppWidgetHostView). */
    internal fun resolveVisualBounds(out: RectF): Float {
        out.set(0f, 0f, width.toFloat(), height.toFloat())
        var detectedRadius = -1f
        val root = getChildAt(0)
        if (root is android.view.ViewGroup && root.width > 4 && root.height > 4) {
            val surface = findPrimarySurfaceView(root)
            if (surface != null && surface.width > 8 && surface.height > 8) {
                tmpRect.set(0, 0, surface.width, surface.height)
                runCatching { offsetDescendantRectToMyCoords(surface, tmpRect) }
                val l = tmpRect.left.toFloat().coerceIn(0f, width.toFloat())
                val t = tmpRect.top.toFloat().coerceIn(0f, height.toFloat())
                val r = tmpRect.right.toFloat().coerceIn(l, width.toFloat())
                val b = tmpRect.bottom.toFloat().coerceIn(t, height.toFloat())
                if (r - l >= width * 0.45f && b - t >= 22f * d) {
                    out.set(l, t, r, b)
                    detectedRadius = extractCornerRadius(surface.background, r - l, b - t)
                }
            }
        }
        val bw = out.width().coerceAtLeast(1f)
        val bh = out.height().coerceAtLeast(1f)
        val maxR = min(bw, bh) * 0.5f
        return when {
            detectedRadius > 0.5f -> min(detectedRadius, maxR)
            // Wide horizontal bars like Google Search default to a seamless pill contour.
            bw > bh * 2.15f && bh <= 80f * d -> maxR
            else -> min(24f * d, min(bw, bh) * 0.36f)
        }
    }

    private fun findPrimarySurfaceView(group: android.view.ViewGroup): View? {
        var best: View? = null
        var bestScore = -1f
        val queue = ArrayDeque<Pair<View, Int>>()
        queue.add(group to 0)
        while (queue.isNotEmpty()) {
            val (v, depth) = queue.removeFirst()
            if (v.visibility != VISIBLE || v.alpha <= 0.05f || v.width <= 4 || v.height <= 4) continue
            val area = v.width.toFloat() * v.height.toFloat()
            val hasDrawable = depth > 0 && v.background != null
            val isFullImage = depth > 0 && v is android.widget.ImageView && v.drawable != null && v.width >= width * 0.6f
            if (hasDrawable || isFullImage) {
                // Prefer the outermost prominent background container (e.g. Google search pill).
                val score = area - depth * 120f
                if (score > bestScore && v.width >= width * 0.45f && v.height >= 22f * d) {
                    bestScore = score
                    best = v
                }
            }
            if (v is android.view.ViewGroup && depth < 4) {
                for (i in 0 until v.childCount) queue.add(v.getChildAt(i) to (depth + 1))
            }
        }
        return best
    }

    private fun extractCornerRadius(bg: android.graphics.drawable.Drawable?, bw: Float, bh: Float): Float {
        if (bg == null) return -1f
        val gd = unwrapGradientDrawable(bg) ?: return -1f
        val maxR = min(bw, bh) * 0.5f
        if (gd.shape == android.graphics.drawable.GradientDrawable.OVAL) return maxR
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            val r = runCatching { gd.cornerRadius }.getOrDefault(0f)
            if (r > 0.5f) return min(r, maxR)
            val radii = runCatching { gd.cornerRadii }.getOrNull()
            if (radii != null && radii.size >= 8) {
                val avg = (radii[0] + radii[2] + radii[4] + radii[6]) * 0.25f
                if (avg > 0.5f) return min(avg, maxR)
            }
        }
        return -1f
    }

    private fun unwrapGradientDrawable(dr: android.graphics.drawable.Drawable): android.graphics.drawable.GradientDrawable? {
        if (dr is android.graphics.drawable.GradientDrawable) return dr
        if (dr is android.graphics.drawable.LayerDrawable) {
            for (i in 0 until dr.numberOfLayers) {
                val found = unwrapGradientDrawable(dr.getDrawable(i) ?: continue)
                if (found != null) return found
            }
        }
        if (dr is android.graphics.drawable.DrawableWrapper) {
            dr.drawable?.let { return unwrapGradientDrawable(it) }
        }
        return null
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (width > 4 && height > 4 && (boundsDirty || cachedW != width || cachedH != height || cachedRadius < 0f)) {
            cachedRadius = resolveVisualBounds(contentRect)
            cachedW = width
            cachedH = height
            boundsDirty = false
        }
        val hasBounds = width > 4 && height > 4 && contentRect.width() > 4f && contentRect.height() > 4f
        if (hasBounds && customBgColor != 0) {
            val sKey = "$customBgColor:${contentRect.left.toInt()}:${contentRect.top.toInt()}:${contentRect.right.toInt()}:${contentRect.bottom.toInt()}"
            val sh = if (cachedBgShaderKey == sKey && cachedBgShader != null) {
                cachedBgShader
            } else {
                val (topC, botC) = HomeIconTint.tileGradientColors(customBgColor)
                LinearGradient(
                    contentRect.left, contentRect.top,
                    contentRect.left + contentRect.width() * 0.65f, contentRect.bottom,
                    (topC and 0x00FFFFFF) or 0xCC000000.toInt(),
                    (botC and 0x00FFFFFF) or 0xD8000000.toInt(),
                    Shader.TileMode.CLAMP
                ).also {
                    cachedBgShader = it
                    cachedBgShaderKey = sKey
                }
            }
            tintBgPaint.shader = sh
            canvas.drawRoundRect(contentRect, cachedRadius, cachedRadius, tintBgPaint)
            tintBgPaint.shader = null
        }
        super.dispatchDraw(canvas)
        if (!hasBounds) return
        val radius = cachedRadius
        val bw = contentRect.width().toInt()
        val bh = contentRect.height().toInt()
        if (customTintColor != 0) {
            tintOverlayPaint.color = (customTintColor and 0x00FFFFFF) or 0x4A000000
            canvas.drawRoundRect(contentRect, radius, radius, tintOverlayPaint)
        }
        if (HomeInnerLight.draw(canvas, contentRect, radius, d, glowPaint, alpha = 235)) return
        val key = "$bw:$bh:${(radius * 10f).toInt()}"
        val lightBmp = if (cachedLightKey == key && cachedLightBmp?.isRecycled == false) {
            cachedLightBmp
        } else {
            HomeInnerLight.bitmap(bw, bh, radius, d).also {
                cachedLightBmp = it
                cachedLightKey = key
            }
        } ?: return
        glowPaint.alpha = 235
        canvas.drawBitmap(lightBmp, null, contentRect, glowPaint)
    }
}

/**
 * Interactive 2D Saturation × Brightness (`SV`) color pad for free-form icon coloring,
 * letting the user drag smoothly anywhere across the full 16.7M color space with a
 * live floating Liquid Glass reticle.
 */
internal class FreeColorSvPadView(
    context: Context,
    private val onColorChanged: (sat: Float, value: Float, committed: Boolean) -> Unit
) : View(context) {
    private val d = resources.displayMetrics.density
    private val radius = 16f * d
    private val rect = RectF()
    private val satPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val valPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * d
        color = Color.WHITE
        setShadowLayer(4f * d, 0f, 1.5f * d, 0x88000000.toInt())
    }
    private val thumbInner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * d
        color = 0x55000000
    }
    private var hue = 210f
    private var sat = 0.8f
    private var value = 0.95f
    private var lastHueBuilt = -1f

    init {
        isClickable = true
        isFocusable = true
        layoutDirection = LAYOUT_DIRECTION_LTR
    }

    fun setHsv(h: Float, s: Float, v: Float) {
        val nh = ((h % 360f) + 360f) % 360f
        val ns = s.coerceIn(0f, 1f)
        val nv = v.coerceIn(0f, 1f)
        val hueChanged = nh != hue
        hue = nh; sat = ns; value = nv
        if (hueChanged && width > 0) rebuildSatShader()
        invalidate()
    }

    private fun rebuildSatShader() {
        lastHueBuilt = hue
        val pure = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
        satPaint.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, Color.WHITE, pure, Shader.TileMode.CLAMP)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        rebuildSatShader()
        valPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 1 || height <= 1) return
        if (lastHueBuilt != hue) rebuildSatShader()
        canvas.drawRoundRect(rect, radius, radius, satPaint)
        canvas.drawRoundRect(rect, radius, radius, valPaint)
        HomeInnerLight.bitmap(width, height, radius, d)?.let { canvas.drawBitmap(it, null, rect, null) }
        val rThumb = 10.5f * d
        val pad = rThumb * 0.65f
        val tx = (sat * width).coerceIn(pad, max(pad, width - pad))
        val ty = ((1f - value) * height).coerceIn(pad, max(pad, height - pad))
        thumbFill.color = Color.HSVToColor(floatArrayOf(hue, sat, value))
        canvas.drawCircle(tx, ty, rThumb - 1.4f * d, thumbFill)
        canvas.drawCircle(tx, ty, rThumb - 2.3f * d, thumbInner)
        canvas.drawCircle(tx, ty, rThumb, thumbRing)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width <= 0 || height <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE)
                sat = (event.x / width.toFloat()).coerceIn(0f, 1f)
                value = (1f - event.y / height.toFloat()).coerceIn(0f, 1f)
                invalidate()
                val committed = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
                onColorChanged(sat, value, committed)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

/** Interactive 360° rainbow Hue spectrum bar matching the lock-screen clock color editor. */
internal class FreeColorHueBarView(
    context: Context,
    private val onHueChanged: (hue: Float, committed: Boolean) -> Unit
) : View(context) {
    private val d = resources.displayMetrics.density
    private val rect = RectF()
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * d
        color = Color.WHITE
        setShadowLayer(3.5f * d, 0f, 1.2f * d, 0x88000000.toInt())
    }
    private var hue = 210f

    init {
        isClickable = true
        isFocusable = true
        layoutDirection = LAYOUT_DIRECTION_LTR
    }

    fun setHue(h: Float) {
        hue = ((h % 360f) + 360f) % 360f
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val pad = min(h * 0.5f, 12f * d)
        val barH = 14f * d
        val top = (h - barH) * 0.5f
        rect.set(pad, top, max(pad + 1f, w - pad), top + barH)
        barPaint.shader = LinearGradient(
            rect.left, 0f, rect.right, 0f,
            intArrayOf(
                0xFFFF0000.toInt(),
                0xFFFFFF00.toInt(),
                0xFF00FF00.toInt(),
                0xFF00FFFF.toInt(),
                0xFF0000FF.toInt(),
                0xFFFF00FF.toInt(),
                0xFFFF0000.toInt()
            ),
            null,
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 1 || height <= 1) return
        val r = rect.height() * 0.5f
        canvas.drawRoundRect(rect, r, r, barPaint)
        val frac = (hue / 360f).coerceIn(0f, 1f)
        val tx = rect.left + frac * rect.width()
        val ty = height * 0.5f
        val rt = 10.5f * d
        thumbFill.color = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
        canvas.drawCircle(tx, ty, rt - 1.4f * d, thumbFill)
        canvas.drawCircle(tx, ty, rt, thumbRing)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (rect.width() <= 1f) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE)
                val frac = ((event.x - rect.left) / rect.width()).coerceIn(0f, 1f)
                hue = (frac * 360f).coerceIn(0f, 360f)
                invalidate()
                val committed = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
                onHueChanged(hue, committed)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
