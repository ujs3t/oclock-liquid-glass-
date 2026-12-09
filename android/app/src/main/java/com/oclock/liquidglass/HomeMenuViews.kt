package com.oclock.liquidglass

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.Looper
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared minimalist SF-Symbol-inspired monochrome vector glyphs used across the
 * iOS 26.2 Liquid Glass anchored context menu and the lock-screen-matched Home
 * settings bottom sheet.
 */
internal enum class MenuGlyph {
    FOLDER, PENCIL, TRASH, REMOVE, PAUSE, INFO, PLUS, SHIELD, RESIZE, CLOSE, BACK,
    PALETTE, WIDGET, ARRANGE, SEARCH, HOME, WALLPAPER, LOCK, APPS, BELL, PULSE
}

internal object MenuGlyphs {
    /** Stroke-drawn outline inside a 24x24 design box with crisp round joins/caps. */
    fun path(glyph: MenuGlyph): Path {
        val p = Path()
        when (glyph) {
            MenuGlyph.FOLDER -> {
                p.moveTo(3.2f, 8.2f)
                p.quadTo(3.2f, 6.2f, 5.2f, 6.2f)
                p.lineTo(9.1f, 6.2f)
                p.lineTo(10.9f, 8.2f)
                p.lineTo(18.8f, 8.2f)
                p.quadTo(20.8f, 8.2f, 20.8f, 10.2f)
                p.lineTo(20.8f, 16.8f)
                p.quadTo(20.8f, 18.8f, 18.8f, 18.8f)
                p.lineTo(5.2f, 18.8f)
                p.quadTo(3.2f, 18.8f, 3.2f, 16.8f)
                p.close()
                p.moveTo(3.4f, 10.8f)
                p.lineTo(20.6f, 10.8f)
            }
            MenuGlyph.PENCIL -> {
                // Minimalist iOS square.and.pencil silhouette.
                p.moveTo(12.2f, 5.2f)
                p.lineTo(6.2f, 5.2f)
                p.quadTo(4.2f, 5.2f, 4.2f, 7.2f)
                p.lineTo(4.2f, 17.8f)
                p.quadTo(4.2f, 19.8f, 6.2f, 19.8f)
                p.lineTo(16.8f, 19.8f)
                p.quadTo(18.8f, 19.8f, 18.8f, 17.8f)
                p.lineTo(18.8f, 11.8f)
                p.moveTo(10.0f, 14.0f)
                p.lineTo(10.8f, 11.0f)
                p.lineTo(17.7f, 4.1f)
                p.quadTo(18.6f, 3.2f, 19.5f, 4.1f)
                p.lineTo(19.9f, 4.5f)
                p.quadTo(20.8f, 5.4f, 19.9f, 6.3f)
                p.lineTo(13.0f, 13.2f)
                p.close()
            }
            MenuGlyph.TRASH -> {
                p.moveTo(4.2f, 6.8f)
                p.lineTo(19.8f, 6.8f)
                p.moveTo(9.0f, 6.8f)
                p.lineTo(9.0f, 4.9f)
                p.quadTo(9.0f, 3.9f, 10.0f, 3.9f)
                p.lineTo(14.0f, 3.9f)
                p.quadTo(15.0f, 3.9f, 15.0f, 4.9f)
                p.lineTo(15.0f, 6.8f)
                p.moveTo(6.4f, 6.8f)
                p.lineTo(7.4f, 18.4f)
                p.quadTo(7.6f, 20.0f, 9.2f, 20.0f)
                p.lineTo(14.8f, 20.0f)
                p.quadTo(16.4f, 20.0f, 16.6f, 18.4f)
                p.lineTo(17.6f, 6.8f)
                p.moveTo(10.2f, 10.4f)
                p.lineTo(10.5f, 16.4f)
                p.moveTo(13.8f, 10.4f)
                p.lineTo(13.5f, 16.4f)
            }
            MenuGlyph.REMOVE -> {
                p.addCircle(12f, 12f, 8.2f, Path.Direction.CW)
                p.moveTo(8.3f, 12f)
                p.lineTo(15.7f, 12f)
            }
            MenuGlyph.PAUSE -> {
                p.addCircle(12f, 12f, 8.2f, Path.Direction.CW)
                p.moveTo(9.8f, 8.8f)
                p.lineTo(9.8f, 15.2f)
                p.moveTo(14.2f, 8.8f)
                p.lineTo(14.2f, 15.2f)
            }
            MenuGlyph.INFO -> {
                p.addCircle(12f, 12f, 8.2f, Path.Direction.CW)
                p.moveTo(12f, 10.8f)
                p.lineTo(12f, 16.0f)
                p.moveTo(12f, 7.9f)
                p.lineTo(12.05f, 7.9f)
            }
            MenuGlyph.PLUS -> {
                p.moveTo(3.2f, 8.2f)
                p.quadTo(3.2f, 6.2f, 5.2f, 6.2f)
                p.lineTo(9.0f, 6.2f)
                p.lineTo(10.8f, 8.2f)
                p.lineTo(18.8f, 8.2f)
                p.quadTo(20.8f, 8.2f, 20.8f, 10.2f)
                p.lineTo(20.8f, 16.8f)
                p.quadTo(20.8f, 18.8f, 18.8f, 18.8f)
                p.lineTo(5.2f, 18.8f)
                p.quadTo(3.2f, 18.8f, 3.2f, 16.8f)
                p.close()
                p.moveTo(12f, 10.8f)
                p.lineTo(12f, 16.2f)
                p.moveTo(9.3f, 13.5f)
                p.lineTo(14.7f, 13.5f)
            }
            MenuGlyph.SHIELD -> {
                p.moveTo(12f, 3.6f)
                p.lineTo(19.0f, 6.4f)
                p.lineTo(19.0f, 11.8f)
                p.quadTo(19.0f, 17.2f, 12f, 20.4f)
                p.quadTo(5.0f, 17.2f, 5.0f, 11.8f)
                p.lineTo(5.0f, 6.4f)
                p.close()
                p.moveTo(9.1f, 12.1f)
                p.lineTo(11.1f, 14.1f)
                p.lineTo(15.2f, 9.8f)
            }
            MenuGlyph.RESIZE -> {
                p.moveTo(14.0f, 4.6f)
                p.lineTo(19.4f, 4.6f)
                p.lineTo(19.4f, 10.0f)
                p.moveTo(19.2f, 4.8f)
                p.lineTo(13.8f, 10.2f)
                p.moveTo(10.0f, 19.4f)
                p.lineTo(4.6f, 19.4f)
                p.lineTo(4.6f, 14.0f)
                p.moveTo(4.8f, 19.2f)
                p.lineTo(10.2f, 13.8f)
            }
            MenuGlyph.CLOSE -> {
                p.moveTo(6.6f, 6.6f)
                p.lineTo(17.4f, 17.4f)
                p.moveTo(17.4f, 6.6f)
                p.lineTo(6.6f, 17.4f)
            }
            MenuGlyph.BACK -> {
                p.moveTo(9.4f, 5.8f)
                p.lineTo(15.6f, 12.0f)
                p.lineTo(9.4f, 18.2f)
            }
            MenuGlyph.PALETTE -> {
                p.addCircle(12f, 12f, 8.2f, Path.Direction.CW)
                p.moveTo(12f, 3.8f)
                p.lineTo(12f, 20.2f)
                p.moveTo(12f, 8.2f)
                p.lineTo(16.6f, 8.2f)
                p.moveTo(12f, 12.0f)
                p.lineTo(19.8f, 12.0f)
                p.moveTo(12f, 15.8f)
                p.lineTo(16.6f, 15.8f)
            }
            MenuGlyph.WIDGET -> {
                p.addRoundRect(RectF(4.0f, 4.0f, 10.6f, 10.6f), 2.2f, 2.2f, Path.Direction.CW)
                p.addRoundRect(RectF(13.4f, 4.0f, 20.0f, 10.6f), 2.2f, 2.2f, Path.Direction.CW)
                p.addRoundRect(RectF(4.0f, 13.4f, 10.6f, 20.0f), 2.2f, 2.2f, Path.Direction.CW)
                p.addRoundRect(RectF(13.4f, 13.4f, 20.0f, 20.0f), 2.2f, 2.2f, Path.Direction.CW)
            }
            MenuGlyph.ARRANGE -> {
                p.moveTo(12f, 4.2f)
                p.lineTo(12f, 19.8f)
                p.moveTo(4.2f, 12f)
                p.lineTo(19.8f, 12f)
                p.moveTo(9.4f, 6.8f); p.lineTo(12f, 4.2f); p.lineTo(14.6f, 6.8f)
                p.moveTo(9.4f, 17.2f); p.lineTo(12f, 19.8f); p.lineTo(14.6f, 17.2f)
                p.moveTo(6.8f, 9.4f); p.lineTo(4.2f, 12f); p.lineTo(6.8f, 14.6f)
                p.moveTo(17.2f, 9.4f); p.lineTo(19.8f, 12f); p.lineTo(17.2f, 14.6f)
            }
            MenuGlyph.SEARCH -> {
                p.addCircle(10.6f, 10.6f, 6.2f, Path.Direction.CW)
                p.moveTo(15.2f, 15.2f)
                p.lineTo(19.8f, 19.8f)
            }
            MenuGlyph.HOME -> {
                p.moveTo(4.0f, 11.4f)
                p.lineTo(12.0f, 4.4f)
                p.lineTo(20.0f, 11.4f)
                p.moveTo(6.4f, 9.8f)
                p.lineTo(6.4f, 18.2f)
                p.quadTo(6.4f, 19.6f, 7.8f, 19.6f)
                p.lineTo(16.2f, 19.6f)
                p.quadTo(17.6f, 19.6f, 17.6f, 18.2f)
                p.lineTo(17.6f, 9.8f)
            }
            MenuGlyph.WALLPAPER -> {
                p.addRoundRect(RectF(3.6f, 4.8f, 20.4f, 19.2f), 2.8f, 2.8f, Path.Direction.CW)
                p.addCircle(8.4f, 9.4f, 1.5f, Path.Direction.CW)
                p.moveTo(4.2f, 17.2f)
                p.lineTo(9.2f, 12.6f)
                p.lineTo(12.6f, 15.6f)
                p.lineTo(15.6f, 12.2f)
                p.lineTo(20.0f, 16.8f)
            }
            MenuGlyph.LOCK -> {
                p.addRoundRect(RectF(5.2f, 10.6f, 18.8f, 19.8f), 2.8f, 2.8f, Path.Direction.CW)
                p.moveTo(8.2f, 10.6f)
                p.lineTo(8.2f, 7.6f)
                p.arcTo(RectF(8.2f, 4.0f, 15.8f, 11.4f), 180f, 180f, false)
                p.lineTo(15.8f, 10.6f)
                p.moveTo(12f, 14.2f)
                p.lineTo(12f, 16.4f)
            }
            MenuGlyph.APPS -> {
                p.addRoundRect(RectF(5.2f, 4.0f, 18.8f, 14.0f), 2.4f, 2.4f, Path.Direction.CW)
                p.moveTo(7.4f, 17.0f)
                p.lineTo(16.6f, 17.0f)
                p.moveTo(9.2f, 20.0f)
                p.lineTo(14.8f, 20.0f)
            }
            MenuGlyph.BELL -> {
                p.moveTo(12f, 3.4f)
                p.lineTo(12f, 4.8f)
                p.moveTo(6.6f, 15.2f)
                p.lineTo(6.6f, 10.6f)
                p.arcTo(RectF(6.6f, 4.8f, 17.4f, 16.0f), 180f, 180f, false)
                p.lineTo(17.4f, 15.2f)
                p.lineTo(19.2f, 17.4f)
                p.lineTo(4.8f, 17.4f)
                p.close()
                p.moveTo(9.8f, 19.2f)
                p.quadTo(12f, 21.0f, 14.2f, 19.2f)
            }
            MenuGlyph.PULSE -> {
                p.moveTo(2.8f, 12.6f)
                p.lineTo(6.8f, 12.6f)
                p.lineTo(9.4f, 6.2f)
                p.lineTo(13.0f, 17.8f)
                p.lineTo(15.8f, 10.6f)
                p.lineTo(17.6f, 12.6f)
                p.lineTo(21.2f, 12.6f)
            }
        }
        return p
    }
}

/**
 * Clean minimalist inline SF-Symbol vector icon (iOS 26.2 context menu style:
 * frameless monochrome stroke directly on the frosted Liquid Glass card).
 * Pass [framed] = true for compact pill-backed controls that reuse [HomeInnerLight].
 */
internal class MenuIconTile(
    context: Context,
    glyph: MenuGlyph,
    private val framed: Boolean = false
) : View(context) {
    private val d = resources.displayMetrics.density
    private val radius = 9f * d
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var light: Bitmap? = null
    private var badgeFillColor: Int = 0x1a000000
    private val source = MenuGlyphs.path(glyph)
    private val outline = Path()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xf4ffffff.toInt()
    }
    private val rect = RectF()
    private val matrix = Matrix()

    fun setGlyphTint(color: Int, badgeBg: Int = badgeFillColor) {
        if (stroke.color == color && badgeFillColor == badgeBg) return
        stroke.color = color
        badgeFillColor = badgeBg
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        light = if (framed && w > 0 && h > 0) HomeInnerLight.bitmap(w, h, radius, d) else null
        val scaleFactor = if (framed) 0.56f else 0.86f
        val s = (min(w, h) * scaleFactor) / 24f
        stroke.strokeWidth = (if (framed) 2.15f else 1.88f) * s
        matrix.reset()
        matrix.setScale(s, s)
        matrix.postTranslate((w - 24f * s) * 0.5f, (h - 24f * s) * 0.5f)
        outline.set(source)
        outline.transform(matrix)
    }

    override fun onDraw(canvas: Canvas) {
        if (framed) {
            paint.color = badgeFillColor
            canvas.drawRoundRect(rect, radius, radius, paint)
            light?.let { canvas.drawBitmap(it, null, rect, paint) }
        }
        canvas.drawPath(outline, stroke)
    }
}

/**
 * Exact 1:1 visual sibling of EditorSheetView.makeIconBadge: 28dp rounded-square
 * tinted translucent badge with delicate colored rim and crisp monochrome vector glyph.
 */
internal class SettingsIconBadge(
    context: Context,
    glyph: MenuGlyph,
    badgeTint: Int
) : View(context) {
    private val d = resources.displayMetrics.density
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(62, Color.red(badgeTint), Color.green(badgeTint), Color.blue(badgeTint))
    }
    private val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * d
        color = Color.argb(128, Color.red(badgeTint), Color.green(badgeTint), Color.blue(badgeTint))
    }
    private val glyphP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = badgeTint
    }
    private val source = MenuGlyphs.path(glyph)
    private val outline = Path()
    private val matrix = Matrix()
    private val rect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
        val s = (min(w, h) * 0.62f) / 24f
        glyphP.strokeWidth = max(1.45f * d, 2.0f * s)
        matrix.reset()
        matrix.setScale(s, s)
        matrix.postTranslate((w - 24f * s) * 0.5f, (h - 24f * s) * 0.5f)
        outline.set(source)
        outline.transform(matrix)
    }

    override fun onDraw(canvas: Canvas) {
        val r = 8.5f * d
        canvas.drawRoundRect(rect, r, r, fillP)
        canvas.drawRoundRect(rect, r, r, rimP)
        canvas.drawPath(outline, glyphP)
    }
}

/**
 * Shared sub-pixel helper mapping a view's top-left corner into the lock/home root shell.
 * Walks ancestors directly (honouring translation, scroll offset, and scale around pivot)
 * so scrolling sheets and animated overlays read exact live coordinates on the same frame
 * with zero window-location rounding lag. Falls back to [View.getLocationInWindow] if
 * [shell] is not an ancestor.
 */
internal fun computeRelativeOriginInto(
    view: View,
    shell: View,
    outXY: FloatArray,
    loc: IntArray,
    shellLoc: IntArray
) {
    var x = 0f
    var y = 0f
    var cur: View? = view
    var reachedShell = false
    while (cur != null) {
        if (cur === shell) {
            reachedShell = true
            break
        }
        val sx = cur.scaleX
        val sy = cur.scaleY
        if (sx != 1f || sy != 1f) {
            val px = cur.pivotX
            val py = cur.pivotY
            x = px + (x - px) * sx
            y = py + (y - py) * sy
        }
        x += cur.left + cur.translationX
        y += cur.top + cur.translationY
        val p = cur.parent as? View ?: break
        x -= p.scrollX
        y -= p.scrollY
        cur = p
    }
    if (reachedShell) {
        outXY[0] = x
        outXY[1] = y
    } else {
        view.getLocationInWindow(loc)
        shell.getLocationInWindow(shellLoc)
        outXY[0] = (loc[0] - shellLoc[0]).toFloat()
        outXY[1] = (loc[1] - shellLoc[1]).toFloat()
    }
}

/**
 * Lightweight per-view OnPreDraw tracker that keeps settings-sheet Liquid Glass refraction
 * locked to sub-pixel screen coordinates during scrolling, sheet open/close, drag-to-dismiss,
 * forward/back navigation, height morphing, and live wallpaper/zoom edits.
 * Zero redraws while settled; off-screen scrolled cards are skipped.
 */
internal class SettingsGlassOriginTracker(
    private val view: View,
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val shell: View,
    private val moveThresholdPx: Float = 0.25f
) {
    private val tmpXY = FloatArray(2)
    private val loc = IntArray(2)
    private val shellLoc = IntArray(2)
    private var lastOx = Float.NaN
    private var lastOy = Float.NaN
    private var lastW = -1
    private var lastH = -1
    private var lastWallLeft = Float.NaN
    private var lastWallTop = Float.NaN
    private var lastWallScaleX = Float.NaN
    private var lastShaderRef: Any? = null
    private var pendingRedraw = false
    private var lastSyncFrameMs = Long.MIN_VALUE
    private var attachedVto: android.view.ViewTreeObserver? = null

    private val preDraw = android.view.ViewTreeObserver.OnPreDrawListener {
        syncIfMoved(fromPreDraw = true)
        true
    }

    fun attach() {
        val vto = view.viewTreeObserver
        if (attachedVto === vto && vto.isAlive) return
        detach()
        if (vto.isAlive) {
            vto.addOnPreDrawListener(preDraw)
            attachedVto = vto
        }
    }

    fun detach() {
        val vto = attachedVto
        attachedVto = null
        if (vto != null && vto.isAlive) {
            vto.removeOnPreDrawListener(preDraw)
        }
        pendingRedraw = false
        lastSyncFrameMs = Long.MIN_VALUE
    }

    /** Returns true if an invalidate was issued for this frame. */
    fun syncIfMoved(fromPreDraw: Boolean = false): Boolean {
        if (pendingRedraw) return false
        val frameMs = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
        if (fromPreDraw && frameMs == lastSyncFrameMs) return false
        lastSyncFrameMs = frameMs
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0 || !view.isShown || view.alpha <= 0.01f) return false
        if (!isInsideVisibleScrollViewport()) return false
        computeRelativeOriginInto(view, shell, tmpXY, loc, shellLoc)
        val ox = tmpXY[0]
        val oy = tmpXY[1]
        val sw = shell.width.toFloat()
        val sh = shell.height.toFloat()
        if (sw > 0f && sh > 0f && (oy + h < -24f || oy > sh + 24f || ox + w < -24f || ox > sw + 24f)) {
            return false
        }
        val shaderRef: Any? = backdrop.blurredShader ?: backdrop.compositedShader ?: backdrop.wallShader
        val moved = lastOx.isNaN() ||
            abs(ox - lastOx) > moveThresholdPx ||
            abs(oy - lastOy) > moveThresholdPx ||
            w != lastW || h != lastH ||
            shaderRef !== lastShaderRef ||
            backdrop.wallLeft != lastWallLeft ||
            backdrop.wallTop != lastWallTop ||
            backdrop.wallScaleX != lastWallScaleX
        if (moved) {
            pendingRedraw = true
            view.invalidate()
            return true
        }
        return false
    }

    fun readAndCommitForDraw(outXY: FloatArray) {
        computeRelativeOriginInto(view, shell, outXY, loc, shellLoc)
        lastOx = outXY[0]
        lastOy = outXY[1]
        lastW = view.width
        lastH = view.height
        lastWallLeft = backdrop.wallLeft
        lastWallTop = backdrop.wallTop
        lastWallScaleX = backdrop.wallScaleX
        lastShaderRef = backdrop.blurredShader ?: backdrop.compositedShader ?: backdrop.wallShader
        pendingRedraw = false
    }

    private fun isInsideVisibleScrollViewport(): Boolean {
        var topInParent = view.top + view.translationY
        var bottomInParent = topInParent + view.height
        var p = view.parent as? View
        while (p != null && p !== shell) {
            if (p is android.widget.ScrollView) {
                val st = p.scrollY.toFloat()
                val sb = st + p.height.toFloat()
                if (bottomInParent < st - 24f || topInParent > sb + 24f) return false
            }
            val off = p.top + p.translationY - p.scrollY
            topInParent += off
            bottomInParent += off
            p = p.parent as? View
        }
        return true
    }
}

/** Recursively prompts any settings-sheet Liquid Glass descendants to sync live refraction immediately. */
internal fun syncSettingsGlassTree(root: View) {
    when (root) {
        is SettingsGlassSheetCard -> root.syncLiveRefraction()
        is SettingsGlassSectionCard -> root.syncLiveRefraction()
        is SettingsGlassPill -> root.syncLiveRefraction()
    }
    if (root is android.view.ViewGroup) {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child.visibility == View.VISIBLE) syncSettingsGlassTree(child)
        }
    }
}

/**
 * Lock-screen-identical floating bottom glass sheet (exact EditorSheetView.GlassSheetCard
 * LiquidGlassCardHelper optics: radius 30dp, bezel 24dp, thick 16dp, IOR 1.44, tint 198/12/14/22).
 */
internal class SettingsGlassSheetCard(
    context: Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    private val shell: View
) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private val glassHelper = LiquidGlassCardHelper(
        backdrop, perf, 30f, 24f, 16f, 1.44f, 0.24f, innerShadow = 0.16f, useBlurredBackdrop = true
    )
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(214, 12, 14, 22)
    }
    private val fallbackRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * d
        color = Color.argb(46, 255, 255, 255)
    }
    private val rect = RectF()
    private val drawOrigin = FloatArray(2)
    internal val originTracker = SettingsGlassOriginTracker(this, backdrop, shell, moveThresholdPx = 1.0f)
    /** Dynamic top inset matching EditorSheetView.GlassSheetCard for zero-relayout spring height morphing. */
    private var lastDrawnTopInsetPx: Float = Float.NaN
    var topInsetPx: Float = 0f
        set(value) {
            val changed = abs(field - value) >= 0.25f
            field = value
            if (changed) invalidate()
        }

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                val topY = topInsetPx.roundToInt().coerceIn(0, maxOf(0, v.height - 8))
                outline.setRoundRect(0, topY, v.width, v.height, 30f * d)
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && ev.y < topInsetPx) {
            return false
        }
        return super.dispatchTouchEvent(ev)
    }

    internal fun syncLiveRefraction(): Boolean {
        val moved = originTracker.syncIfMoved()
        val insetDirty = !lastDrawnTopInsetPx.isNaN() && abs(lastDrawnTopInsetPx - topInsetPx) >= 0.25f
        if (insetDirty) {
            invalidate()
            return true
        }
        return moved
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        originTracker.attach()
    }

    override fun onDetachedFromWindow() {
        originTracker.detach()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val topOff = topInsetPx.coerceIn(0f, maxOf(0f, height - 8f))
        lastDrawnTopInsetPx = topOff
        if (!canvas.isHardwareAccelerated) {
            rect.set(0.5f, topOff + 0.5f, width - 0.5f, height - 0.5f)
            canvas.drawRoundRect(rect, 30f * d, 30f * d, fallbackPaint)
            canvas.drawRoundRect(rect, 30f * d, 30f * d, fallbackRim)
            return
        }
        originTracker.readAndCommitForDraw(drawOrigin)
        glassHelper.draw(this, canvas, Color.argb(198, 12, 14, 22), drawOrigin[0], drawOrigin[1], drawTopOffsetPx = topOff)
    }
}

/**
 * Lightweight normal frosted-blur grouped section card inside Home settings sheets.
 * Draws the shared pre-blurred wallpaper shader with a crisp dark translucent plate & hairline
 * rim (zero nested AGSL Liquid Glass refraction/dispersion passes around or behind icons).
 */
internal class SettingsGlassSectionCard(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState,
    @Suppress("UNUSED_PARAMETER") perf: PerfMonitor,
    private val shell: View,
    padHdp: Float = 12f,
    padVdp: Float = 6f
) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(172, 17, 20, 31)
    }
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(182, 17, 20, 31)
    }
    private val fallbackRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.7f * d
        color = Color.argb(30, 255, 255, 255)
    }
    private val rect = RectF()
    private val drawOrigin = FloatArray(2)
    internal val originTracker = SettingsGlassOriginTracker(this, backdrop, shell, moveThresholdPx = 1.0f)

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, 20f * d)
            }
        }
        setPadding(
            (padHdp * d).roundToInt(),
            (padVdp * d).roundToInt(),
            (padHdp * d).roundToInt(),
            (padVdp * d).roundToInt()
        )
    }

    internal fun syncLiveRefraction(): Boolean = originTracker.syncIfMoved()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        originTracker.attach()
    }

    override fun onDetachedFromWindow() {
        originTracker.detach()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return
        val r = 20f * d
        if (!canvas.isHardwareAccelerated) {
            rect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
            canvas.drawRoundRect(rect, r, r, fallbackPaint)
            canvas.drawRoundRect(rect, r, r, fallbackRim)
            return
        }
        originTracker.readAndCommitForDraw(drawOrigin)
        val blurred = backdrop.blurredShader
        if (blurred != null) {
            blurPaint.shader = blurred
            val ox = drawOrigin[0]
            val oy = drawOrigin[1]
            canvas.save()
            canvas.translate(-ox, -oy)
            canvas.drawRect(ox, oy, ox + w, oy + h, blurPaint)
            canvas.restore()
            blurPaint.shader = null
        }
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, tintPaint)
        rect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
        canvas.drawRoundRect(rect, r, r, fallbackRim)
    }
}

/**
 * Lock-screen-identical capsule header/action button (exact EditorSheetView.GlassPillButton
 * LiquidGlassCardHelper optics + accent blue tint & rubbery 0.92x press bounce).
 */
@SuppressLint("ClickableViewAccessibility")
internal class SettingsGlassPill(
    context: Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    private val shell: View,
    label: String,
    private val isAccent: Boolean = false,
    minWidthDp: Float = 52f,
    private val isCrystal: Boolean = false,
    private val onClick: () -> Unit
) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private val glassHelper = LiquidGlassCardHelper(
        backdrop = backdrop,
        perf = perf,
        radiusDp = 999f,
        bezelDp = if (isCrystal) 11f else 12f,
        thickDp = if (isCrystal) 15f else 10f,
        ior = if (isCrystal) 1.50f else 1.44f,
        shadowInt = if (isCrystal) 0.14f else 0.22f,
        innerShadow = if (isCrystal) 0.06f else 0.14f,
        useBlurredBackdrop = !isCrystal,
        crystalGlassMode = isCrystal,
        clockInnerOp = ShortcutInnerLight.OPACITY,
        clockInnerThick = ShortcutInnerLight.THICKNESS,
        clockInnerAngleDeg = ShortcutInnerLight.ANGLE,
        clockInnerFade = ShortcutInnerLight.FADE
    )
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val drawOrigin = FloatArray(2)
    internal val originTracker = SettingsGlassOriginTracker(
        this, backdrop, shell, moveThresholdPx = if (isCrystal) 0.25f else 1.0f
    )
    val tv: TextView

    init {
        setWillNotDraw(false)
        isClickable = true
        isFocusable = true
        if (minWidthDp > 0f) minimumWidth = (minWidthDp * d).roundToInt()
        tv = TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            maxLines = 1
            isSingleLine = true
            setTextColor(when {
                isCrystal -> Color.WHITE
                isAccent -> 0xFFE0F2FE.toInt()
                else -> Color.argb(240, 255, 255, 255)
            })
            if (isCrystal) setShadowLayer(2.4f * d, 0f, 0.8f * d, 0x80000000.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding((14f * d).roundToInt(), (5f * d).roundToInt(), (14f * d).roundToInt(), (5f * d).roundToInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }
        addView(tv)
        setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    animate().cancel()
                    animate().scaleX(0.92f).scaleY(0.92f).setDuration(80L).start()
                    false
                }
                MotionEvent.ACTION_UP -> {
                    animate().cancel()
                    animate().scaleX(1f).scaleY(1f).setDuration(260L)
                        .setInterpolator(OvershootInterpolator(1.7f)).start()
                    false
                }
                MotionEvent.ACTION_CANCEL -> {
                    animate().cancel()
                    animate().scaleX(1f).scaleY(1f).setDuration(180L).start()
                    false
                }
                else -> false
            }
        }
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onClick()
        }
    }

    internal fun setLeadingGlyph(glyph: MenuGlyph, sizeDp: Float = 13.5f, gapDp: Float = 5.5f): MenuIconTile {
        removeView(tv)
        val icon = MenuIconTile(context, glyph).apply {
            setGlyphTint(tv.currentTextColor)
        }
        tv.setPadding(0, (4f * d).roundToInt(), 0, (4f * d).roundToInt())
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_RTL
            setPadding((12f * d).roundToInt(), 0, (12f * d).roundToInt(), 0)
            val sz = (sizeDp * d).roundToInt()
            addView(icon, LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (gapDp * d).roundToInt() })
            addView(tv, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        return icon
    }

    internal fun syncLiveRefraction(): Boolean = originTracker.syncIfMoved()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        originTracker.attach()
    }

    override fun onDetachedFromWindow() {
        originTracker.detach()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val bg = when {
            isCrystal -> Color.argb(56, 20, 24, 34)
            isAccent -> Color.argb(166, 26, 86, 146)
            else -> Color.argb(148, 26, 30, 44)
        }
        if (!canvas.isHardwareAccelerated) {
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            val r = height * 0.5f
            fallbackPaint.color = bg
            canvas.drawRoundRect(rect, r, r, fallbackPaint)
            if (width > 2 && height > 2) {
                HomeInnerLight.bitmap(width, height, r, d)?.let { canvas.drawBitmap(it, null, rect, null) }
            }
            return
        }
        originTracker.readAndCommitForDraw(drawOrigin)
        val sh = when {
            isCrystal -> 0.14f
            isAccent -> 0.34f
            else -> 0.22f
        }
        val inn = when {
            isCrystal -> 0.06f
            isAccent -> 0.28f
            else -> 0.17f
        }
        glassHelper.draw(this, canvas, bg, drawOrigin[0], drawOrigin[1], shadowOverride = sh, innerOverride = inn)
    }
}

/**
 * iOS 26.2 Beta 3 Liquid Glass anchored context menu panel:
 * - Translucent frosted crystal card refracting the cached workspace bokeh snapshot directly
 *   behind it (keeping the surrounding wallpaper sharp & vibrant).
 * - Single-spring interruptible 5-stage droplet morph:
 *   metaball bud -> organic pear/teardrop with misty blurred bands -> convex spherical
 *   barrel-lens edge distortion bending top/bottom rows & icons -> crisp settled 28dp card.
 * - API 33+ uses live AGSL [MENU_GLASS_AGSL] + transient [MENU_CONTENT_AGSL] RenderEffect
 *   (cleared to null at rest for 100% native subpixel-sharp typography and zero idle cost);
 *   API 26-32 draws a smooth cubic-Bezier teardrop clip with frosted BitmapShader & inner rim.
 * - Supports rubbery vertical drag-to-dismiss when [allowDrag] is true.
 */
@SuppressLint("ClickableViewAccessibility")
internal class MenuDragPanel(context: Context) : FrameLayout(context) {
    var onDismiss: () -> Unit = {}
    var allowDrag: Boolean = true
    var isLightGlass: Boolean = false; private set
    /** Exact base surface color requested for the anchored Liquid Glass popup menu (#1D1E20). */
    val baseSurfaceColor: Int = MENU_SURFACE_COLOR
    /** Current spring progress: 0 = collapsed bud inside tapped icon/folder, 1 = settled Liquid Glass menu. */
    var morphProgress: Float = 1f; private set

    private val d = resources.displayMetrics.density
    private val cornerRadiusPx = 28f * d
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startY = 0f
    private var dragY = 0f
    private var dragging = false
    private var baseY = 0f

    // Cached blurred workspace+wallpaper snapshot for live screen-space refraction.
    private var snapBitmap: Bitmap? = null
    private var snapShader: BitmapShader? = null
    private var snapScreenW = 1f
    private var snapScreenH = 1f
    private val snapMatrix = Matrix()
    private val localMatrix = Matrix()
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val panelRect = RectF()
    private val dropPath = Path()

    // Anchor metadata: +1 = anchor icon is below menu (grows upward), -1 = anchor is above menu.
    private var anchorSide = 1f
    private var anchorU = 0f
    private var contentTarget: View? = null
    // Physical icon/folder origin so the droplet emerges straight from the tapped tile (not midair).
    private var hasAnchorTravel = false
    private var travelActive = false
    var restTranslationX: Float = 0f; private set
    var restTranslationY: Float = 0f; private set
    var anchorCenterX: Float = 0f; private set
    var anchorCenterY: Float = 0f; private set
    private var travelPanelW = 0
    private var travelPanelH = 0
    private var anchorTileW = 0f
    private var anchorTileH = 0f
    /** Live morph progress callback (progress, isClosing) used to drive gooey anchor stretch & bridge in lockstep. */
    var onMorphProgress: ((progress: Float, closing: Boolean) -> Unit)? = null

    // Shared main-thread AGSL RuntimeShaders (compiled once per app lifetime for zero long-press stutter).
    private val glassShader: RuntimeShader?
        get() = acquireMenuGlassShader()
    private val contentShader: RuntimeShader?
        get() = acquireMenuContentShader()

    // Tuned spring driving sticky circular icon stretch -> metaball pinch-off -> elastic snap-back.
    private val openSpring = UnlockSpring(stiffness = 198f, damping = 20.0f, initialValue = 1f)
    private val closeSpring = UnlockSpring(stiffness = 305f, damping = 26.0f, initialValue = 1f)
    private var activeSpring: UnlockSpring = openSpring
    private var closing = false
    private var closeDone: (() -> Unit)? = null
    private var springRunning = false
    private var lastFrameNs = 0L

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!springRunning) return
            val dt = if (lastFrameNs == 0L) 0.016f
            else ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceIn(0.002f, 0.032f)
            lastFrameNs = frameTimeNanos
            val v = activeSpring.step(dt)
            applyMorphProgress(v)
            if (closing && v <= 0.045f) {
                stopMorphSpring()
                applyMorphProgress(0f)
                val cb = closeDone; closeDone = null
                cb?.invoke()
            } else if (!closing && activeSpring.atRest(0.0025f, 0.018f)) {
                stopMorphSpring()
                applyMorphProgress(1f)
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                val p = morphProgress.coerceIn(0f, 1f)
                if (p > 0.92f) {
                    outline.setRoundRect(0, 0, v.width, v.height, min(cornerRadiusPx, min(v.width, v.height) * 0.5f))
                } else {
                    outline.setEmpty()
                }
            }
        }
        clipToOutline = false
    }

    fun setGlassBackdrop(bmp: Bitmap?, screenW: Int, screenH: Int, lightGlass: Boolean) {
        isLightGlass = lightGlass
        snapBitmap = bmp
        snapScreenW = screenW.coerceAtLeast(1).toFloat()
        snapScreenH = screenH.coerceAtLeast(1).toFloat()
        if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
            snapShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            snapMatrix.setScale(snapScreenW / bmp.width.toFloat(), snapScreenH / bmp.height.toFloat())
        } else {
            snapShader = null
        }
        invalidate()
    }

    fun setMorphAnchor(anchorAbovePanel: Boolean, normalizedOffsetX: Float) {
        anchorSide = if (anchorAbovePanel) -1f else 1f
        anchorU = normalizedOffsetX.coerceIn(-1f, 1f)
        invalidate()
    }

    /**
     * Binds the physical center of the tapped app icon or folder tile so the popup
     * literally emerges from (and collapses back into) that exact tile instead of thin air.
     */
    fun setAnchorTravel(
        restX: Float,
        restY: Float,
        anchorCx: Float,
        anchorCy: Float,
        panelW: Int,
        panelH: Int
    ) {
        restTranslationX = restX
        restTranslationY = restY
        anchorCenterX = anchorCx
        anchorCenterY = anchorCy
        travelPanelW = panelW
        travelPanelH = panelH
        hasAnchorTravel = true
    }

    /** Matches the initial merged droplet silhouette to the actual tapped app icon / folder tile bounds. */
    fun setAnchorTileSize(tileW: Float, tileH: Float) {
        anchorTileW = tileW.coerceAtLeast(0f)
        anchorTileH = tileH.coerceAtLeast(0f)
    }

    private fun effectiveAnchorSize(wf: Float, hf: Float): Pair<Float, Float> {
        val rawW = if (anchorTileW > 1f) anchorTileW else 60f * d
        val rawH = if (anchorTileH > 1f) anchorTileH else 58f * d
        val loW = min(48f * d, wf)
        val hiW = max(loW, min(wf * 0.58f, 118f * d))
        val loH = min(44f * d, hf)
        val hiH = max(loH, min(hf * 0.44f, 88f * d))
        return rawW.coerceIn(loW, hiW) to rawH.coerceIn(loH, hiH)
    }

    fun updateRestPosition(restX: Float, restY: Float) {
        restTranslationX = restX
        restTranslationY = restY
    }

    fun setMorphContentTarget(view: View) {
        contentTarget = view
        syncContentRenderEffect()
    }

    /** Launch the elastic fused icon-expansion -> metaball -> teardrop spring straight out of the icon/folder. */
    fun animateLiquidOpen() {
        closing = false
        closeDone = null
        travelActive = hasAnchorTravel
        activeSpring = openSpring
        activeSpring.adopt(0f, 1.32f)
        activeSpring.retarget(1f)
        applyMorphProgress(0f)
        startMorphSpring()
    }

    /** Interruptible reverse liquid spring collapsing back into the tapped icon/folder center. */
    fun animateLiquidClose(onDone: () -> Unit) {
        if (closing) return
        closing = true
        closeDone = onDone
        if (hasAnchorTravel && abs(1f - morphProgress) < 0.08f) {
            restTranslationX = translationX
            restTranslationY = translationY
        }
        travelActive = hasAnchorTravel
        activeSpring = closeSpring
        val current = morphProgress.coerceIn(0.05f, 1.06f)
        activeSpring.adopt(current, -1.85f)
        activeSpring.retarget(0f)
        applyMorphProgress(current)
        startMorphSpring()
    }

    /** Gentle transient barrel-lens ripple when morphing inline between menu & folder editor. */
    fun pulseContentMorph() {
        if (closing) return
        // Keep the card anchored cleanly at its live ySpring position during in-place height morph.
        travelActive = false
        activeSpring = openSpring
        activeSpring.adopt(0.84f, 0.9f)
        activeSpring.retarget(1f)
        applyMorphProgress(0.84f)
        startMorphSpring()
    }

    fun stopMorphSpring() {
        springRunning = false
        lastFrameNs = 0L
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    private fun startMorphSpring() {
        if (springRunning) return
        springRunning = true
        lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    fun applyMorphProgress(raw: Float) {
        morphProgress = raw.coerceIn(0f, 1.09f)
        val settled = abs(1f - morphProgress) < 0.008f
        if (travelActive && hasAnchorTravel && !dragging) {
            val pw = (if (width > 0) width else travelPanelW).coerceAtLeast(1).toFloat()
            val ph = (if (height > 0) height else travelPanelH).coerceAtLeast(1).toFloat()
            val (_, minH) = effectiveAnchorSize(pw, ph)
            val budX = pw * (0.5f + anchorU * 0.40f)
            val budY = if (anchorSide > 0f) ph - minH * 0.5f else minH * 0.5f
            val startX = anchorCenterX - budX
            val startY = anchorCenterY - budY
            val p = morphProgress.coerceIn(0f, 1f)
            val over = max(0f, morphProgress - 1f)
            // Keep the droplet fused over the expanding icon/folder tile first, then pull smoothly out.
            val travel = if (settled) 1f else (smoothstep(0.10f, 0.90f, p) + over * 0.05f)
            super.setTranslationX(startX + (restTranslationX - startX) * travel)
            super.setTranslationY(startY + (restTranslationY - startY) * travel)
            if (settled) travelActive = false
        }
        elevation = if (settled) 24f * d else max(2f * d, 24f * d * smoothstep(0.42f, 1f, morphProgress))
        if (settled != clipToOutline) {
            clipToOutline = settled
            invalidateOutline()
        }
        onMorphProgress?.invoke(morphProgress, closing)
        syncContentRenderEffect()
        invalidate()
    }

    private fun syncContentRenderEffect() {
        val target = contentTarget ?: return
        val settled = abs(1f - morphProgress) < 0.008f
        val wf = width.toFloat()
        val hf = height.toFloat()
        if (Build.VERSION.SDK_INT >= 33 && !settled && wf > 1f && hf > 1f && isHardwareAccelerated) {
            val cs = contentShader
            if (cs != null) {
                val (aw, ah) = effectiveAnchorSize(wf, hf)
                cs.setFloatUniform("uSize", wf, hf)
                cs.setFloatUniform("uRadius", min(cornerRadiusPx, min(wf, hf) * 0.5f))
                cs.setFloatUniform("uDensity", d)
                cs.setFloatUniform("uProgress", morphProgress)
                cs.setFloatUniform("uAnchorSide", anchorSide)
                cs.setFloatUniform("uAnchorU", anchorU)
                cs.setFloatUniform("uAnchorSize", aw, ah)
                target.setRenderEffect(RenderEffect.createRuntimeShaderEffect(cs, "uContent"))
                target.alpha = 1f
                target.scaleX = 1f
                target.scaleY = 1f
                target.translationY = 0f
                return
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            target.setRenderEffect(null)
        }
        if (settled) {
            target.alpha = 1f
            target.scaleX = 1f
            target.scaleY = 1f
            target.translationX = 0f
            target.translationY = 0f
        } else {
            val p = morphProgress.coerceIn(0f, 1f)
            val contentA = smoothstep(0.18f, 0.72f, p)
            val s = 0.62f + 0.38f * smoothstep(0f, 1f, p)
            target.alpha = contentA
            target.pivotX = wf * (0.5f + anchorU * 0.25f * (1f - p))
            target.pivotY = if (anchorSide > 0f) hf else 0f
            target.scaleX = s
            target.scaleY = s
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        panelRect.set(0f, 0f, w.toFloat(), h.toFloat())
        syncContentRenderEffect()
    }

    override fun setTranslationX(translationX: Float) {
        super.setTranslationX(translationX)
        invalidate()
    }

    override fun setTranslationY(translationY: Float) {
        super.setTranslationY(translationY)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val wf = width.toFloat()
        val hf = height.toFloat()
        if (wf <= 1f || hf <= 1f || morphProgress <= 0.005f) return
        val r = min(cornerRadiusPx, min(wf, hf) * 0.5f)
        val bmp = snapBitmap?.takeIf { !it.isRecycled }
        val sh = snapShader
        val sx = if (scaleX > 0.02f) scaleX else 1f
        val sy = if (scaleY > 0.02f) scaleY else 1f
        val visLeft = left + translationX + pivotX * (1f - sx)
        val visTop = top + translationY + pivotY * (1f - sy)

        if (Build.VERSION.SDK_INT >= 33 && bmp != null && sh != null && canvas.isHardwareAccelerated) {
            val mat = glassShader
            if (mat != null) {
                val (aw, ah) = effectiveAnchorSize(wf, hf)
                sh.setLocalMatrix(snapMatrix)
                mat.setInputShader("uSnap", sh)
                mat.setFloatUniform("uOrigin", visLeft, visTop)
                mat.setFloatUniform("uSize", wf, hf)
                mat.setFloatUniform("uScale", sx, sy)
                mat.setFloatUniform("uRadius", r)
                mat.setFloatUniform("uDensity", d)
                mat.setFloatUniform("uProgress", morphProgress)
                mat.setFloatUniform("uAnchorSide", anchorSide)
                mat.setFloatUniform("uAnchorU", anchorU)
                mat.setFloatUniform("uAnchorSize", aw, ah)
                mat.setFloatUniform("uLightMode", if (isLightGlass) 1f else 0f)
                mat.setFloatUniform("uLightDir", LIGHT_DIR_X, LIGHT_DIR_Y)
                glassPaint.shader = mat
                glassPaint.alpha = 255
                panelRect.set(0f, 0f, wf, hf)
                canvas.drawRect(panelRect, glassPaint)
                glassPaint.shader = null
                return
            }
        }

        // API 26-32 / software canvas fallback: organic cubic-Bezier teardrop morph + frosted shader.
        val morphFade = smoothstep(0f, 0.18f, morphProgress.coerceIn(0f, 1f))
        if (morphFade <= 0.004f) return
        buildTeardropPath(dropPath, wf, hf, r, morphProgress)
        if (morphProgress < 0.94f) {
            shadowPaint.color = Color.argb((34f * morphProgress.coerceIn(0f, 1f) * morphFade).roundToInt(), 0, 0, 0)
            canvas.save()
            canvas.translate(0f, 4f * d)
            canvas.drawPath(dropPath, shadowPaint)
            canvas.restore()
        }
        val save = canvas.save()
        canvas.clipPath(dropPath)
        if (bmp != null && sh != null) {
            val bx = snapScreenW / bmp.width.toFloat()
            val by = snapScreenH / bmp.height.toFloat()
            localMatrix.reset()
            localMatrix.setScale(bx / sx, by / sy)
            localMatrix.postTranslate(-visLeft / sx, -visTop / sy)
            sh.setLocalMatrix(localMatrix)
            glassPaint.shader = sh
            glassPaint.alpha = (248f * morphFade).roundToInt()
            glassPaint.colorFilter = if (isLightGlass) null else DARK_DESAT_FILTER
            canvas.drawRect(0f, 0f, wf, hf, glassPaint)
            glassPaint.shader = null
            glassPaint.colorFilter = null
        }
        tintPaint.alpha = (255f * morphFade).roundToInt()
        tintPaint.shader = LinearGradient(
            0f, 0f, 0f, hf,
            if (isLightGlass) intArrayOf(0x9cfdfdff.toInt(), 0x8af6f7fb.toInt(), 0x94eef0f6.toInt())
            else intArrayOf(0xeb222326.toInt(), 0xe91d1e20.toInt(), 0xee1a1b1d.toInt()),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, wf, hf, tintPaint)
        tintPaint.shader = null
        canvas.restoreToCount(save)

        // Thin sharp directional white specular inner rim.
        rimPaint.alpha = (255f * morphFade).roundToInt()
        rimPaint.strokeWidth = 1.15f * d
        rimPaint.shader = LinearGradient(
            wf * 0.32f, 0f, wf * 0.68f, hf,
            if (isLightGlass) intArrayOf(0xf2ffffff.toInt(), 0x26ffffff, 0x22ffffff, 0xd8ffffff.toInt())
            else intArrayOf(0x9effffff.toInt(), 0x10ffffff, 0x10ffffff, 0x7affffff),
            floatArrayOf(0f, 0.24f, 0.76f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(dropPath, rimPaint)
        rimPaint.shader = null
    }

    override fun dispatchDraw(canvas: Canvas) {
        val settled = abs(1f - morphProgress) < 0.008f
        if (!settled && (Build.VERSION.SDK_INT < 33 || !isHardwareAccelerated || contentShader == null)) {
            val wf = width.toFloat(); val hf = height.toFloat()
            if (wf > 1f && hf > 1f) {
                buildTeardropPath(dropPath, wf, hf, min(cornerRadiusPx, min(wf, hf) * 0.5f), morphProgress)
                val save = canvas.save()
                canvas.clipPath(dropPath)
                super.dispatchDraw(canvas)
                canvas.restoreToCount(save)
                return
            }
        }
        super.dispatchDraw(canvas)
    }

    /** Organic cubic-Bezier pear/teardrop outline matching the AGSL SDF on API 26-32. */
    private fun buildTeardropPath(out: Path, wf: Float, hf: Float, baseR: Float, rawP: Float) {
        out.reset()
        val p = rawP.coerceIn(0f, 1f)
        val over = max(0f, rawP - 1f)
        if (abs(1f - rawP) < 0.008f) {
            panelRect.set(0f, 0f, wf, hf)
            out.addRoundRect(panelRect, baseR, baseR, Path.Direction.CW)
            return
        }
        val (minW, minH) = effectiveAnchorSize(wf, hf)
        val easeH = lerp(smoothstep(0.06f, 0.96f, p), 1f - (1f - p).pow(1.85f), 0.35f)
        val easeW = lerp(smoothstep(0.14f, 0.98f, p), 1f - (1f - p).pow(1.55f), 0.25f)
        val curH = lerp(minH, hf, easeH) * (1f + over * 0.24f)
        val curW = lerp(minW, wf, easeW) * (1f - over * 0.10f)
        val anchorX = wf * (0.5f + anchorU * 0.40f)
        val cx = lerp(anchorX, wf * 0.5f, smoothstep(0.08f, 0.78f, p))
        val dropPhase = sin((p / 0.90f).coerceIn(0f, 1f) * PI).toFloat() * (1f - smoothstep(0.60f, 0.96f, p))
        val baseHalfW = curW * 0.5f * lerp(1f, 0.48f, dropPhase * 0.88f)
        val tipHalfW = curW * 0.5f * lerp(1f, 1.04f, dropPhase * 0.65f)
        if (dropPhase < 0.06f) {
            val yTop = if (anchorSide > 0f) hf - curH else 0f
            val yBot = yTop + curH
            val rr = lerp(min(curW, curH) * 0.5f, min(baseR, min(curW, curH) * 0.5f), smoothstep(0f, 1f, p))
            panelRect.set(cx - curW * 0.5f, yTop, cx + curW * 0.5f, yBot)
            out.addRoundRect(panelRect, rr, rr, Path.Direction.CW)
            return
        }
        val yBase = if (anchorSide > 0f) hf else 0f
        val yTip = if (anchorSide > 0f) hf - curH else curH
        val yMid = lerp(yBase, yTip, 0.62f)
        out.moveTo(cx, yTip)
        out.cubicTo(cx + tipHalfW * 0.92f, yTip, cx + tipHalfW, lerp(yTip, yMid, 0.45f), cx + tipHalfW, yMid)
        out.cubicTo(cx + tipHalfW, lerp(yMid, yBase, 0.65f), cx + baseHalfW * 0.92f, yBase, cx, yBase)
        out.cubicTo(cx - baseHalfW * 0.92f, yBase, cx - tipHalfW, lerp(yMid, yBase, 0.65f), cx - tipHalfW, yMid)
        out.cubicTo(cx - tipHalfW, lerp(yTip, yMid, 0.45f), cx - tipHalfW * 0.92f, yTip, cx, yTip)
        out.close()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!allowDrag || closing) { dragging = false; return false }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startY = ev.rawY; dragY = 0f; dragging = false; baseY = translationY
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(ev.rawY - startY) > slop) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
        }
        return dragging
    }

    /** Sub-linear travel: the panel keeps following the finger, then resists. */
    private fun rubber(raw: Float): Float {
        val limit = height.coerceAtLeast(1) * 1.15f
        return if (abs(raw) <= limit) raw else {
            val over = abs(raw) - limit
            val signed = if (raw < 0f) -1f else 1f
            signed * (limit + over * 0.32f / (1f + over / (limit * 0.8f + 1f)))
        }
    }

    private fun present(dy: Float) {
        val e = (dy / height.coerceAtLeast(1)).coerceIn(-0.6f, 0.9f)
        translationY = baseY + dy
        val s = 1f - 0.045f * e.coerceAtLeast(0f)
        scaleX = s; scaleY = s
        alpha = (1f - 0.48f * e.coerceAtLeast(0f)).coerceIn(0.42f, 1f)
        pivotX = width * 0.5f
        pivotY = if (anchorSide > 0f) height.toFloat() else 0f
        invalidate()
    }

    private fun settle(restore: Boolean) {
        animate().cancel()
        if (restore) {
            animate().translationY(baseY).scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(240L)
                .setInterpolator(OvershootInterpolator(0.55f))
                .setUpdateListener { invalidate() }
                .withEndAction { animate().setUpdateListener(null); invalidate() }
                .start()
        } else {
            onDismiss()
        }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (closing) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startY = ev.rawY; dragY = 0f; baseY = translationY
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                dragY = rubber(ev.rawY - startY)
                present(dragY)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val travelled = ev.rawY - startY
                if (ev.actionMasked == MotionEvent.ACTION_UP && travelled > height * 0.32f) settle(false)
                else settle(true)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return true
    }

    /** Release and recycle the transient blurred menu backdrop snapshot to prevent native heap creep. */
    fun releaseBackdrop() {
        val old = snapBitmap
        snapBitmap = null
        snapShader = null
        if (old != null && !old.isRecycled) old.recycle()
    }

    override fun onDetachedFromWindow() {
        stopMorphSpring()
        if (Build.VERSION.SDK_INT >= 31) contentTarget?.setRenderEffect(null)
        releaseBackdrop()
        super.onDetachedFromWindow()
    }

    /** Current anchor-facing outer Y coordinate of the morphing droplet in parent overlay space. */
    fun currentDropletAnchorEdgeY(): Float {
        val ph = (if (height > 0) height else travelPanelH).coerceAtLeast(1).toFloat()
        val localY = if (anchorSide > 0f) ph else 0f
        return top + translationY + pivotY + (localY - pivotY) * scaleY
    }

    /** Current anchor-aligned X center of the morphing droplet base in parent overlay space. */
    fun currentDropletAnchorX(): Float {
        val pw = (if (width > 0) width else travelPanelW).coerceAtLeast(1).toFloat()
        val p = morphProgress.coerceIn(0f, 1f)
        val ax = pw * (0.5f + anchorU * 0.40f)
        val localX = lerp(ax, lerp(ax, pw * 0.5f, 0.35f), smoothstep(0.10f, 0.65f, p))
        return left + translationX + pivotX + (localX - pivotX) * scaleX
    }

    /** Current horizontal width of the morphing droplet in px. */
    fun currentDropletWidth(): Float {
        val pw = (if (width > 0) width else travelPanelW).coerceAtLeast(1).toFloat()
        val ph = (if (height > 0) height else travelPanelH).coerceAtLeast(1).toFloat()
        val (minW, _) = effectiveAnchorSize(pw, ph)
        val p = morphProgress.coerceIn(0f, 1f)
        val easeW = lerp(smoothstep(0.14f, 0.98f, p), 1f - (1f - p).pow(1.55f), 0.25f)
        return lerp(minW, pw, easeW)
    }

    companion object {
        const val MENU_SURFACE_COLOR: Int = 0xFF1D1E20.toInt()
        /** Normalized morph progress where the sticky liquid neck pinches free & snaps back elastically. */
        const val GOO_SNAP_PROGRESS: Float = 0.56f
        private val LIGHT_RAD = Math.toRadians(ShortcutInnerLight.ANGLE.toDouble())
        private val LIGHT_DIR_X = cos(LIGHT_RAD).toFloat()
        private val LIGHT_DIR_Y = sin(LIGHT_RAD).toFloat()
        private var sharedGlassShader: RuntimeShader? = null
        private var sharedContentShader: RuntimeShader? = null
        private var sharedAnchorGooShader: RuntimeShader? = null

        private fun acquireMenuGlassShader(): RuntimeShader? {
            if (Build.VERSION.SDK_INT < 33) return null
            if (Looper.myLooper() == Looper.getMainLooper()) {
                return sharedGlassShader ?: runCatching { RuntimeShader(MENU_GLASS_AGSL) }.getOrNull()
                    ?.also { sharedGlassShader = it }
            }
            return runCatching { RuntimeShader(MENU_GLASS_AGSL) }.getOrNull()
        }

        private fun acquireMenuContentShader(): RuntimeShader? {
            if (Build.VERSION.SDK_INT < 33) return null
            if (Looper.myLooper() == Looper.getMainLooper()) {
                return sharedContentShader ?: runCatching { RuntimeShader(MENU_CONTENT_AGSL) }.getOrNull()
                    ?.also { sharedContentShader = it }
            }
            return runCatching { RuntimeShader(MENU_CONTENT_AGSL) }.getOrNull()
        }

        internal fun acquireAnchorGooShader(): RuntimeShader? {
            if (Build.VERSION.SDK_INT < 33) return null
            if (Looper.myLooper() == Looper.getMainLooper()) {
                return sharedAnchorGooShader ?: runCatching { RuntimeShader(ANCHOR_GOO_AGSL) }.getOrNull()
                    ?.also { sharedAnchorGooShader = it }
            }
            return runCatching { RuntimeShader(ANCHOR_GOO_AGSL) }.getOrNull()
        }

        private val DARK_DESAT_FILTER = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0.05f) })
        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
        private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
            val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        /**
         * Immutable snapshot of the 3-phase sticky liquid adhesion state between the pressed
         * app icon / folder tile and the emerging popup menu (for tests & debugging).
         */
        data class GooState(
            val bulge: Float,
            val neck: Float,
            val waist: Float,
            val retract: Float,
            val anchorScale: Float
        )

        /**
         * Zero-allocation evaluator writing `[bulge, neck, waist, retract, anchorScale]` into [out]:
         * - Open adhered (`0 .. 0.56`): circular downward droplet bulge pulls out of the icon edge
         *   (`bulge: 0 -> +1`) while `neck` stays fused and `waist` thins smoothly under tension.
         * - Open snap-back (`0.56 .. 1.0`): `neck` pinches to `0`, `retract` whips the separated
         *   droplet tips back inside, and `bulge` rebounds via a damped rubber cosine wave
         *   (`+1.0 -> -0.15 squash -> +0.02 -> 0.0`).
         * - Close (`1.0 -> 0.0`): icon bottom gently reaches out & re-fuses (`neck > 0`) to swallow
         *   the returning menu back into the tile.
         */
        fun computeGooState(progress: Float, closing: Boolean, isWidget: Boolean, out: FloatArray) {
            val p = progress.coerceIn(0f, 1f)
            val gain = if (isWidget) 0.36f else 1f
            if (p <= 0.002f || (!closing && p >= 0.992f)) {
                out[0] = 0f; out[1] = 0f; out[2] = 0f; out[3] = 0f; out[4] = 1f
                return
            }
            if (!closing) {
                if (p < GOO_SNAP_PROGRESS) {
                    val stretch = smoothstep(0.01f, 0.48f, p)
                    val tension = smoothstep(0.14f, GOO_SNAP_PROGRESS, p)
                    val neckIn = smoothstep(0.01f, 0.11f, p)
                    out[0] = stretch * gain
                    out[1] = neckIn * lerp(1f, 0.24f, tension * tension)
                    out[2] = lerp(0.86f, 0.11f, tension)
                    out[3] = 0f
                    out[4] = 1f + stretch * (if (isWidget) 0.045f else 0.12f)
                } else {
                    val u = ((p - GOO_SNAP_PROGRESS) / (1f - GOO_SNAP_PROGRESS)).coerceIn(0f, 1f)
                    val damp = exp(-4.8f * u) * (1f - smoothstep(0.86f, 1f, u))
                    val osc = cos(u * 2.55f * PI).toFloat()
                    out[0] = (damp * osc) * gain
                    out[1] = 0f
                    out[2] = 0f
                    out[3] = (1f - smoothstep(GOO_SNAP_PROGRESS, 0.84f, p)).pow(1.65f) * gain
                    val scaleDecay = exp(-5.4f * u) * cos(u * 2.1f * PI).toFloat() * (1f - smoothstep(0.85f, 1f, u))
                    out[4] = 1f + scaleDecay * (if (isWidget) 0.045f else 0.12f)
                }
            } else {
                val reach = (1f - smoothstep(0.22f, 0.56f, p)) * smoothstep(0.01f, 0.20f, p)
                val neckActive = (1f - smoothstep(0.26f, 0.54f, p)) * smoothstep(0.015f, 0.14f, p)
                val tension = smoothstep(0.18f, 0.54f, p)
                out[0] = reach * 0.64f * gain
                out[1] = neckActive
                out[2] = lerp(0.84f, 0.14f, tension)
                out[3] = if (p in 0.54f..0.68f) (1f - smoothstep(0.54f, 0.68f, p)) * 0.45f * gain else 0f
                out[4] = 1f + reach * (if (isWidget) 0.045f else 0.11f)
            }
        }

        fun computeGooState(progress: Float, closing: Boolean, isWidget: Boolean): GooState {
            val buf = FloatArray(5)
            computeGooState(progress, closing, isWidget, buf)
            return GooState(buf[0], buf[1], buf[2], buf[3], buf[4])
        }

        /** Apply or clear the transient API 33+ circular bottom droplet AGSL RenderEffect on the pressed tile. */
        fun applyAnchorGooRenderEffect(tile: View, bulge: Float, menuBelowAnchor: Boolean, density: Float) {
            if (Build.VERSION.SDK_INT < 33) return
            val w = tile.width.toFloat()
            val h = tile.height.toFloat()
            if (abs(bulge) < 0.004f || w <= 1f || h <= 1f || !tile.isHardwareAccelerated) {
                tile.setRenderEffect(null)
                return
            }
            val sh = acquireAnchorGooShader() ?: return
            sh.setFloatUniform("uSize", w, h)
            sh.setFloatUniform("uBulge", bulge.coerceIn(-0.35f, 1f))
            sh.setFloatUniform("uDir", if (menuBelowAnchor) 1f else -1f)
            sh.setFloatUniform("uDensity", max(1f, density))
            tile.setRenderEffect(RenderEffect.createRuntimeShaderEffect(sh, "uContent"))
        }

        fun clearAnchorGooRenderEffect(tile: View?) {
            if (Build.VERSION.SDK_INT >= 31) tile?.setRenderEffect(null)
        }

        /**
         * Synchronized anchor tile scale coupled to [MenuDragPanel.morphProgress]:
         * combines gentle core tile swell with the elastic adhesion stretch toward the menu.
         */
        fun computeAnchorScale(progress: Float, closing: Boolean, isWidget: Boolean): Float {
            val p = progress.coerceIn(0f, 1f)
            if (p <= 0.002f || (!closing && p >= 0.992f)) return 1f
            val peakBoost = if (isWidget) 0.085f else 0.24f
            return if (!closing) {
                val rise = smoothstep(0f, 0.30f, p)
                val fall = 1f - smoothstep(0.30f, 0.78f, p)
                val swell = rise * fall * peakBoost
                val dipPhase = smoothstep(0.64f, 0.82f, p) * (1f - smoothstep(0.82f, 0.992f, p))
                val dip = dipPhase * (if (isWidget) 0.010f else 0.026f)
                1f + swell - dip
            } else {
                val catchGain = peakBoost * 0.55f
                val rise = 1f - smoothstep(0.18f, 0.46f, p)
                val settle = smoothstep(0f, 0.18f, p)
                1f + rise * settle * catchGain
            }
        }

        /**
         * API 33+ transient circular droplet deformation shader applied strictly while the
         * pressed app icon or folder tile is adhered to / snapping back from the popup menu.
         * Rounds the lower (or upper) edge into a liquid bulge, pinches cheeks to preserve area,
         * and dimples/recoils inward like rubber right after pinch-off.
         */
        private const val ANCHOR_GOO_AGSL = """
            uniform shader uContent;
            uniform float2 uSize;
            uniform float uBulge;
            uniform float uDir;
            uniform float uDensity;

            half4 main(float2 fragCoord) {
                float2 sz = max(uSize, float2(1.0));
                float b = clamp(uBulge, -0.35, 1.0);
                if (abs(b) < 0.002) return uContent.eval(fragCoord);

                // sY = 0 along the menu-facing edge (bottom when uDir > 0), 1 at opposite edge.
                float sY = (uDir > 0.0) ? ((sz.y - fragCoord.y) / sz.y) : (fragCoord.y / sz.y);
                float nx = (fragCoord.x - sz.x * 0.5) / max(1.0, sz.x * 0.5);

                // Circular Gaussian droplet dome pulling out of the edge center (or squashing in when b < 0).
                float r2 = nx * nx * 0.88 + sY * sY * 1.40;
                float dome = exp(-r2 * 2.10);
                float edgeMask = 1.0 - smoothstep(0.0, 0.86, sY);

                float pullY = b * (0.28 * sz.y) * dome;
                float srcY = fragCoord.y - uDir * pullY;

                // Volume-preserving horizontal circular waist pinch during pull; soft cheek flare on recoil.
                float pinch = b * 0.26 * edgeMask * exp(-sY * 2.45) * (1.0 - 0.30 * nx * nx);
                float srcX = sz.x * 0.5 + (fragCoord.x - sz.x * 0.5) * (1.0 + pinch);

                float2 clamped = clamp(float2(srcX, srcY), float2(0.0), sz - float2(0.5));
                half4 col = uContent.eval(clamped);

                // Trim lower corners into a smooth circular droplet curve as the bottom stretches out.
                float inX = smoothstep(-0.015, 0.02, srcX / sz.x) * smoothstep(-0.015, 0.02, 1.0 - srcX / sz.x);
                float inY = smoothstep(-0.015, 0.02, srcY / sz.y) * smoothstep(-0.015, 0.02, 1.0 - srcY / sz.y);
                float cornerRound = max(0.0, b) * edgeMask * smoothstep(0.28, 0.98, abs(nx)) * (1.0 - smoothstep(0.0, 0.46, sY));
                float radMask = 1.0 - smoothstep(0.50, 0.92, cornerRound * 1.50);
                col *= half(inX * inY * radMask);

                // Delicate glossy meniscus highlight along the circular stretched edge.
                float sheen = max(0.0, b) * exp(-sY * 7.2) * exp(-nx * nx * 2.2) * 0.16 * float(col.a);
                col.rgb = clamp(col.rgb + half3(sheen), half3(0.0), half3(col.a));
                return col;
            }
        """

        private const val SHARED_DROPLET_SDF = """
            float sdRoundBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + r;
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            float4 dropletMetrics(float2 sz, float dens, float progress, float anchorU) {
                float p = clamp(progress, 0.0, 1.0);
                float invP = max(0.0001, 1.0 - p);
                float over = max(0.0, progress - 1.0);
                float powH = (p >= 0.9995) ? 1.0 : (1.0 - pow(invP, 1.85));
                float powW = (p >= 0.9995) ? 1.0 : (1.0 - pow(invP, 1.55));
                float easeH = mix(smoothstep(0.06, 0.96, p), powH, 0.35);
                float easeW = mix(smoothstep(0.14, 0.98, p), powW, 0.25);
                float loW = min(48.0 * dens, sz.x);
                float hiW = max(loW, min(sz.x * 0.58, 118.0 * dens));
                float loH = min(44.0 * dens, sz.y);
                float hiH = max(loH, min(sz.y * 0.44, 88.0 * dens));
                float minW = clamp(uAnchorSize.x, loW, hiW);
                float minH = clamp(uAnchorSize.y, loH, hiH);
                float curH = mix(minH, sz.y, easeH) * (1.0 + over * 0.24);
                float curW = mix(minW, sz.x, easeW) * (1.0 - over * 0.10);
                float anchorX = sz.x * (0.5 + anchorU * 0.40);
                float cx = mix(anchorX, sz.x * 0.5, smoothstep(0.08, 0.78, p));
                return float4(cx, curW, curH, anchorX);
            }

            float sdTeardropMorph(float2 fc, float2 sz, float baseR, float dens, float progress, float anchorSide, float anchorU) {
                float p = clamp(progress, 0.0, 1.0);
                float invP = max(0.0001, 1.0 - p);
                float4 m = dropletMetrics(sz, dens, progress, anchorU);
                float cx = m.x;
                float curW = m.y;
                float curH = m.z;
                float anchorX = m.w;
                float sY = (anchorSide > 0.0) ? (sz.y - fc.y) : fc.y;
                // Pear / teardrop silhouette peaks mid-bloom while separating from the expanded icon/folder tile.
                float dropPhase = sin(clamp(p / 0.90, 0.0, 1.0) * 3.14159265) * (1.0 - smoothstep(0.60, 0.94, p));
                float t = clamp(sY / max(1.0, curH), 0.0, 1.0);
                float pear = mix(0.50, 1.06, smoothstep(0.0, 0.68, t));
                float halfW = max(7.0 * dens, curW * 0.5 * mix(1.0, pear, dropPhase * 0.86));
                float halfH = max(7.0 * dens, curH * 0.5);
                float rMax = min(halfW, halfH);
                float rTarget = min(baseR, rMax);
                float roundPow = (p >= 0.9995) ? 0.0 : pow(invP, 1.45);
                float roundness = clamp(roundPow * 0.65 + dropPhase * 0.48, 0.0, 1.0);
                float r = mix(rTarget, rMax, roundness);
                float dDrop = sdRoundBox(float2(fc.x - cx, sY - halfH), float2(halfW, halfH), r);
                // Extended metaball smooth-minimum neck keeping the menu visually fused to the expanded tile.
                float bud = 1.0 - smoothstep(0.06, 0.56, p);
                if (bud > 0.001) {
                    float pillW = mix(min(sz.x * 0.42, max(uAnchorSize.x * 0.52, 32.0 * dens)), curW * 0.22, smoothstep(0.0, 0.56, p));
                    float pillH = mix(15.0 * dens, 9.0 * dens, smoothstep(0.0, 0.56, p));
                    float dAnchor = sdRoundBox(float2(fc.x - anchorX, sY - pillH * 0.72), float2(pillW, pillH), pillH);
                    float k = 24.0 * dens * bud;
                    float h = clamp(0.5 + 0.5 * (dAnchor - dDrop) / max(0.001, k), 0.0, 1.0);
                    dDrop = mix(dAnchor, dDrop, h) - k * h * (1.0 - h);
                }
                return dDrop;
            }
        """

        /** Live translucent iOS 26.2 frosted Liquid Glass card + metaball teardrop refraction (X-free). */
        private const val MENU_GLASS_AGSL = """
            uniform shader uSnap;
            uniform float2 uOrigin;
            uniform float2 uSize;
            uniform float2 uScale;
            uniform float uRadius;
            uniform float uDensity;
            uniform float uProgress;
            uniform float uAnchorSide;
            uniform float uAnchorU;
            uniform float2 uAnchorSize;
            uniform float uLightMode;
            uniform float2 uLightDir;
        """ + SHARED_DROPLET_SDF + """
            half4 main(float2 fragCoord) {
                float dens = max(1.0, uDensity);
                float dd = sdTeardropMorph(fragCoord, uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU);
                if (dd > 1.4) return half4(0.0);

                // 4x RGSS smooth outer contour anti-aliasing.
                float maskA = 1.0;
                float mSum = 4.0;
                float d0 = dd; float d1 = dd; float d2 = dd; float d3 = dd;
                float m0 = 1.0; float m1 = 1.0; float m2 = 1.0; float m3 = 1.0;
                bool nearEdge = dd > -2.6;
                if (nearEdge) {
                    d0 = sdTeardropMorph(fragCoord + float2( 0.375,  0.125), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU);
                    d1 = sdTeardropMorph(fragCoord + float2(-0.375, -0.125), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU);
                    d2 = sdTeardropMorph(fragCoord + float2( 0.125, -0.375), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU);
                    d3 = sdTeardropMorph(fragCoord + float2(-0.125,  0.375), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU);
                    m0 = smoothstep(0.65, -0.65, d0);
                    m1 = smoothstep(0.65, -0.65, d1);
                    m2 = smoothstep(0.65, -0.65, d2);
                    m3 = smoothstep(0.65, -0.65, d3);
                    mSum = m0 + m1 + m2 + m3;
                    maskA = mSum * 0.25;
                    if (maskA <= 0.0005) return half4(0.0);
                }

                float depthPx = max(0.0, -dd);
                float p = clamp(uProgress, 0.0, 1.0);
                float4 met = dropletMetrics(uSize, dens, uProgress, uAnchorU);
                float rSafe = min(uRadius, min(met.y, met.z) * 0.5);
                // Stronger bulbous crystal bezel mid-morph, calm thin optical bevel at rest.
                float bezelDp = mix(20.0, 12.5, smoothstep(0.15, 1.0, p));
                float uBezel = min(bezelDp * dens, max(3.0 * dens, rSafe * 0.85));
                float2 n = float2(0.0, -1.0);
                float disp = 0.0;
                if (depthPx < uBezel + 1.5) {
                    float e = 1.15;
                    float gx = sdTeardropMorph(fragCoord + float2(e, 0.0), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU)
                             - sdTeardropMorph(fragCoord - float2(e, 0.0), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU);
                    float gy = sdTeardropMorph(fragCoord + float2(0.0, e), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU)
                             - sdTeardropMorph(fragCoord - float2(0.0, e), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU);
                    float gl = max(0.0001, length(float2(gx, gy)));
                    n = float2(gx / gl, gy / gl);
                }
                if (depthPx < uBezel) {
                    float u = clamp(depthPx / max(1.0, uBezel), 0.0, 0.996);
                    float omU = 1.0 - u;
                    float omU3 = omU * omU * omU;
                    float base4 = max(0.0001, 1.0 - omU3 * omU);
                    float uThick = mix(22.0, 15.5, p) * dens;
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
                    disp *= (1.0 - smoothstep(uBezel * 0.54, uBezel, depthPx));
                }

                // C-infinity continuous radial interior magnification (zero X crease at any scale).
                float centerY = (uAnchorSide > 0.0) ? (uSize.y - met.z * 0.5) : (met.z * 0.5);
                float2 relP = fragCoord - float2(met.x, centerY);
                float swellGain = mix(0.09, 0.018, smoothstep(0.0, 0.95, p));
                float2 bevelVec = -n * (disp * mix(2.15, 1.45, p));
                float2 samplePos = uOrigin + (fragCoord + bevelVec - relP * swellGain) * uScale;
                float2 prism = bevelVec * mix(0.11, 0.055, p) * mix(0.24, 1.0, uLightMode) * uScale;
                float3 sharpCol = float3(
                    uSnap.eval(samplePos + prism).r,
                    uSnap.eval(samplePos).g,
                    uSnap.eval(samplePos - prism).b
                );
                // Creamy isotropic 8-tap rotated circular bokeh frost so optical glass depth stays alive.
                float2 blurPos = uOrigin + (fragCoord + bevelVec * 0.42 - relP * (swellGain * 0.5)) * uScale;
                float bRad = mix(11.0, 7.6, p) * dens * max(uScale.x, uScale.y);
                float c1 = 0.9239 * bRad;
                float s1 = 0.3827 * bRad;
                float3 blurCol = uSnap.eval(blurPos).rgb * 0.24
                    + (uSnap.eval(blurPos + float2( c1,  s1)).rgb
                     + uSnap.eval(blurPos + float2(-c1, -s1)).rgb
                     + uSnap.eval(blurPos + float2(-s1,  c1)).rgb
                     + uSnap.eval(blurPos + float2( s1, -c1)).rgb
                     + uSnap.eval(blurPos + float2( s1,  c1)).rgb
                     + uSnap.eval(blurPos + float2(-s1, -c1)).rgb
                     + uSnap.eval(blurPos + float2(-c1,  s1)).rgb
                     + uSnap.eval(blurPos + float2( c1, -s1)).rgb) * 0.095;
                float3 col = mix(sharpCol, blurCol, 0.58);

                float lum = dot(col, float3(0.2126, 0.7152, 0.0722));
                float uvY = clamp(fragCoord.y / max(1.0, uSize.y), 0.0, 1.0);
                float topSheen = pow(max(0.0001, 1.0 - clamp(uvY * 1.25, 0.0, 1.0)), 1.65) * 0.11;
                if (uLightMode > 0.5) {
                    // Light milky-crystal Liquid Glass tone preserving vibrant wallpaper translucency.
                    col = clamp(lum + (col - lum) * 1.24, 0.0, 1.0);
                    col = mix(col, float3(0.985, 0.988, 0.996), 0.46 + topSheen * 0.55);
                } else {
                    // True neutral #1D1E20 (rgb 29, 30, 32) smoked Liquid Glass: desaturate refracted
                    // wallpaper so warm/amber wallpapers never shift the panel orange or brown.
                    float3 base1D = float3(29.0 / 255.0, 30.0 / 255.0, 32.0 / 255.0);
                    float edgeRefract = smoothstep(uBezel * 1.15, 0.0, depthPx);
                    float neutralSat = mix(0.04, 0.10, edgeRefract);
                    float3 neutralCol = clamp(float3(lum * 0.34) + (col - float3(lum)) * neutralSat, 0.0, 0.36);
                    float tintMix = mix(0.91, 0.79, edgeRefract);
                    col = mix(neutralCol, base1D, tintMix);
                    col = mix(col, float3(1.0), topSheen * 0.22);
                }

                // Thin sharp directional white specular inner rim matching lock-screen shortcuts.
                float fallLimit = max(0.85 * dens, mix(3.2, 1.85, p) * dens);
                if (depthPx < fallLimit + 0.8) {
                    float expDec = mix(2.45, 1.75, uLightMode * 0.4);
                    float decay;
                    if (nearEdge) {
                        float dec0 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d0) / fallLimit, 0.0, 1.0)), expDec) * m0;
                        float dec1 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d1) / fallLimit, 0.0, 1.0)), expDec) * m1;
                        float dec2 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d2) / fallLimit, 0.0, 1.0)), expDec) * m2;
                        float dec3 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d3) / fallLimit, 0.0, 1.0)), expDec) * m3;
                        decay = (dec0 + dec1 + dec2 + dec3) / max(0.001, mSum);
                    } else {
                        decay = pow(max(0.0001, 1.0 - clamp(depthPx / fallLimit, 0.0, 1.0)), expDec);
                    }
                    float k = abs(dot(n, uLightDir));
                    float lit = mix(pow(max(0.0001, clamp((k - 0.16) / 0.84, 0.0, 1.0)), 1.55), 0.78 + 0.22 * k, 1.0 - p);
                    float darkRimGain = mix(0.82, 0.56, p);
                    float rimA = clamp(lit * decay * mix(darkRimGain, 0.96, uLightMode), 0.0, 0.94);
                    col = mix(col, float3(1.0), rimA);
                }

                float fadeIn = smoothstep(0.0, 0.18, p);
                float outA = maskA * fadeIn;
                return half4(half3(col * outA), half(outA));
            }
        """

        /**
         * Transient iOS 26.2 Beta 3 content barrel-lens refraction + misty teardrop frost shader.
         * Applied as a RenderEffect ONLY while morphing (cleared at rest for crisp native text).
         */
        private const val MENU_CONTENT_AGSL = """
            uniform shader uContent;
            uniform float2 uSize;
            uniform float uRadius;
            uniform float uDensity;
            uniform float uProgress;
            uniform float uAnchorSide;
            uniform float uAnchorU;
            uniform float2 uAnchorSize;
        """ + SHARED_DROPLET_SDF + """
            half4 main(float2 fragCoord) {
                float dens = max(1.0, uDensity);
                float dd = sdTeardropMorph(fragCoord, uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU);
                if (dd > 1.0) return half4(0.0);
                float maskA = smoothstep(0.75, -0.75, dd);
                float p = clamp(uProgress, 0.0, 1.0);
                float contentVis = smoothstep(0.24, 0.64, p);
                if (contentVis <= 0.001) return half4(0.0);

                float4 met = dropletMetrics(uSize, dens, uProgress, uAnchorU);
                float cx = met.x;
                float curW = max(1.0, met.y);
                float curH = max(1.0, met.z);
                float centerY = (uAnchorSide > 0.0) ? (uSize.y - curH * 0.5) : (curH * 0.5);

                // Normalized droplet position in [-1, 1], mapped smoothly back to full menu layout.
                float2 norm = float2((fragCoord.x - cx) / (curW * 0.5), (fragCoord.y - centerY) / (curH * 0.5));
                float r2 = dot(norm, norm);
                float invP = max(0.0001, 1.0 - p);
                float morphAmt = (p >= 0.9995) ? 0.0 : pow(invP, 1.08);
                // Convex spherical barrel-lens pull along the curved droplet border (exact frame 2 warp).
                float depthPx = max(0.0, -dd);
                float rimSpan = mix(34.0, 14.0, p) * dens;
                float edgeBand = smoothstep(rimSpan, 0.0, depthPx);
                float2 edgePull = float2(0.0);
                if (edgeBand > 0.001 && morphAmt > 0.002) {
                    float e = 1.4;
                    float gx = sdTeardropMorph(fragCoord + float2(e, 0.0), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU)
                             - sdTeardropMorph(fragCoord - float2(e, 0.0), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU);
                    float gy = sdTeardropMorph(fragCoord + float2(0.0, e), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU)
                             - sdTeardropMorph(fragCoord - float2(0.0, e), uSize, uRadius, dens, uProgress, uAnchorSide, uAnchorU);
                    float gl = max(0.0001, length(float2(gx, gy)));
                    float2 gN = float2(gx / gl, gy / gl);
                    // Stretch top/bottom labels and outer icons radially as they emerge past the bevel.
                    edgePull = -gN * (edgeBand * edgeBand * 22.0 * dens * morphAmt);
                }
                // Gentle spherical magnification in the center keeping middle rows legible early.
                float barrel = 1.0 + morphAmt * (0.28 * clamp(r2, 0.0, 1.4));
                float2 mappedNorm = norm * barrel;
                float2 srcPos = float2(
                    uSize.x * 0.5 + mappedNorm.x * (uSize.x * 0.5),
                    uSize.y * 0.5 + mappedNorm.y * (uSize.y * 0.5)
                ) + edgePull;

                // Early misty frost blur turning text into soft horizontal streaks inside the teardrop (frame 3).
                float blurPow = (p >= 0.9995) ? 0.0 : pow(invP, 1.55);
                float blurPx = (10.5 * dens) * blurPow + edgeBand * (3.2 * dens) * morphAmt;
                half4 acc;
                if (blurPx > 0.45) {
                    float c1 = 0.9239 * blurPx;
                    float s1 = 0.3827 * blurPx;
                    acc = uContent.eval(srcPos) * half(0.24)
                        + (uContent.eval(srcPos + float2( c1,  s1))
                         + uContent.eval(srcPos + float2(-c1, -s1))
                         + uContent.eval(srcPos + float2(-s1,  c1))
                         + uContent.eval(srcPos + float2( s1, -c1))
                         + uContent.eval(srcPos + float2( s1,  c1))
                         + uContent.eval(srcPos + float2(-s1, -c1))
                         + uContent.eval(srcPos + float2(-c1,  s1))
                         + uContent.eval(srcPos + float2( c1, -s1))) * half(0.095);
                } else {
                    acc = uContent.eval(srcPos);
                }
                float clipIn = step(0.0, srcPos.x) * step(srcPos.x, uSize.x)
                             * step(0.0, srcPos.y) * step(srcPos.y, uSize.y);
                float k = maskA * contentVis * clipIn;
                return acc * half(k);
            }
        """
    }
}

/**
 * Transient concave metaball sticky bridge + elastic retracting droplet buds drawn inside the
 * `menuSpring` overlay between the pressed app icon/folder edge and [MenuDragPanel]:
 * - Adhered phase (`neck > 0`): renders a seamless round-curved hourglass liquid neck connecting
 *   the icon's stretched bottom (tinted subtly from the icon's own bottom edge color) straight into
 *   the `#1D1E20` Liquid Glass menu with delicate specular white flank catchlights.
 * - Post-snap phase (`retract > 0`): splits cleanly into two rounded liquid buds whipping
 *   elastically back into the icon edge (with rubber oscillation) and the menu card edge.
 * - At rest: sets itself `GONE` for zero ongoing draw cost.
 */
internal class MenuGooBridgeView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.15f * d
    }
    private val neckPath = Path()
    private val leftEdgePath = Path()
    private val rightEdgePath = Path()
    private val budPath = Path()

    private var iconCx = 0f
    private var iconEdgeY = 0f
    private var iconBaseW = 0f
    private var menuCx = 0f
    private var menuEdgeY = 0f
    private var menuBaseW = 0f
    private var menuBelow = true
    private var bulge = 0f
    private var neck = 0f
    private var waist = 0f
    private var retract = 0f
    private var iconEdgeColor = MenuDragPanel.MENU_SURFACE_COLOR

    private var gradColors = intArrayOf(MenuDragPanel.MENU_SURFACE_COLOR, MenuDragPanel.MENU_SURFACE_COLOR)

    init {
        tag = "menuGooBridge"
        visibility = GONE
        isClickable = false
        isFocusable = false
    }

    fun setEdgeColors(iconSampleColor: Int) {
        // Blend sampled icon bottom edge color softly with #1D1E20 so the liquid neck merges naturally.
        val r = (Color.red(iconSampleColor) * 0.56f + 29f * 0.44f).roundToInt().coerceIn(0, 255)
        val g = (Color.green(iconSampleColor) * 0.56f + 30f * 0.44f).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(iconSampleColor) * 0.56f + 32f * 0.44f).roundToInt().coerceIn(0, 255)
        iconEdgeColor = Color.argb(238, r, g, b)
        gradColors = intArrayOf(iconEdgeColor, 0xEC1D1E20.toInt())
    }

    fun updateGeometry(
        icx: Float,
        iEdgeY: Float,
        iWidth: Float,
        mcx: Float,
        mEdgeY: Float,
        mWidth: Float,
        isMenuBelow: Boolean,
        bulgeAmt: Float,
        neckAmt: Float,
        waistFrac: Float,
        retractAmt: Float
    ) {
        val active = neckAmt > 0.008f || retractAmt > 0.008f || bulgeAmt > 0.06f
        // The bridge is a tiny local connection, never a screen-wide streak.
        // A layout/animation interruption can temporarily produce stale endpoints;
        // do not draw those (or any non-finite geometry) until they line up again.
        val finite = icx.isFinite() && iEdgeY.isFinite() && iWidth.isFinite() &&
            mcx.isFinite() && mEdgeY.isFinite() && mWidth.isFinite() &&
            bulgeAmt.isFinite() && neckAmt.isFinite() && waistFrac.isFinite() && retractAmt.isFinite()
        val closeEnough = finite && iWidth > 1f && mWidth > 1f &&
            abs(mcx - icx) <= max(48f * d, iWidth * 1.25f) &&
            abs(mEdgeY - iEdgeY) <= max(80f * d, iWidth * 1.5f)
        if (!active || !closeEnough) {
            if (visibility != GONE) visibility = GONE
            return
        }
        iconCx = icx
        iconEdgeY = iEdgeY
        iconBaseW = iWidth
        menuCx = mcx
        menuEdgeY = mEdgeY
        menuBaseW = mWidth
        menuBelow = isMenuBelow
        bulge = bulgeAmt
        neck = neckAmt
        waist = waistFrac
        retract = retractAmt
        if (visibility != VISIBLE) visibility = VISIBLE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 1 || height <= 1) return
        val pad = max(iconBaseW, menuBaseW.coerceAtMost(iconBaseW * 1.5f)) * 0.65f + 8f * d
        val save = canvas.save()
        canvas.clipRect(min(iconCx, menuCx) - pad, min(iconEdgeY, menuEdgeY) - pad,
            max(iconCx, menuCx) + pad, max(iconEdgeY, menuEdgeY) + pad)
        drawLocalBridge(canvas)
        canvas.restoreToCount(save)
    }

    private fun drawLocalBridge(canvas: Canvas) {
        val dir = if (menuBelow) 1f else -1f
        val overlapIcon = 7.5f * d
        val overlapMenu = 9f * d
        val y0 = iconEdgeY - dir * overlapIcon
        val y1 = menuEdgeY + dir * overlapMenu
        val span = (y1 - y0) * dir

        if (neck > 0.008f && span > 2f * d) {
            val iHalf = (iconBaseW * 0.37f * (0.76f + 0.24f * neck)).coerceIn(10f * d, 42f * d)
            val mHalf = (min(menuBaseW * 0.34f, iconBaseW * 0.46f) * (0.72f + 0.28f * neck)).coerceIn(12f * d, 52f * d)
            val wHalf = (min(iHalf, mHalf) * waist.coerceIn(0.08f, 0.90f)).coerceAtLeast(2.2f * d)
            val midY = y0 + (y1 - y0) * 0.47f
            val midCx = iconCx + (menuCx - iconCx) * 0.46f
            val ctrlOff = (y1 - y0) * 0.29f

            neckPath.reset()
            neckPath.moveTo(iconCx - iHalf, y0)
            // Left concave hyperbolic flank: icon -> narrow waist -> menu.
            neckPath.cubicTo(
                iconCx - iHalf * 0.92f, y0 + ctrlOff,
                midCx - wHalf, midY - ctrlOff * 0.55f,
                midCx - wHalf, midY
            )
            neckPath.cubicTo(
                midCx - wHalf, midY + ctrlOff * 0.55f,
                menuCx - mHalf * 0.92f, y1 - ctrlOff,
                menuCx - mHalf, y1
            )
            neckPath.lineTo(menuCx + mHalf, y1)
            // Right concave hyperbolic flank: menu -> narrow waist -> icon.
            neckPath.cubicTo(
                menuCx + mHalf * 0.92f, y1 - ctrlOff,
                midCx + wHalf, midY + ctrlOff * 0.55f,
                midCx + wHalf, midY
            )
            neckPath.cubicTo(
                midCx + wHalf, midY - ctrlOff * 0.55f,
                iconCx + iHalf * 0.92f, y0 + ctrlOff,
                iconCx + iHalf, y0
            )
            neckPath.close()

            val alpha = (neck.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            fillPaint.alpha = alpha
            fillPaint.shader = LinearGradient(iconCx, y0, menuCx, y1, gradColors, null, Shader.TileMode.CLAMP)
            canvas.drawPath(neckPath, fillPaint)
            fillPaint.shader = null

            // Glossy curved Liquid Glass highlights strictly along the two taut concave waist flanks.
            leftEdgePath.reset()
            leftEdgePath.moveTo(iconCx - iHalf, y0)
            leftEdgePath.cubicTo(
                iconCx - iHalf * 0.92f, y0 + ctrlOff,
                midCx - wHalf, midY - ctrlOff * 0.55f,
                midCx - wHalf, midY
            )
            leftEdgePath.cubicTo(
                midCx - wHalf, midY + ctrlOff * 0.55f,
                menuCx - mHalf * 0.92f, y1 - ctrlOff,
                menuCx - mHalf, y1
            )
            rightEdgePath.reset()
            rightEdgePath.moveTo(iconCx + iHalf, y0)
            rightEdgePath.cubicTo(
                iconCx + iHalf * 0.92f, y0 + ctrlOff,
                midCx + wHalf, midY - ctrlOff * 0.55f,
                midCx + wHalf, midY
            )
            rightEdgePath.cubicTo(
                midCx + wHalf, midY + ctrlOff * 0.55f,
                menuCx + mHalf * 0.92f, y1 - ctrlOff,
                menuCx + mHalf, y1
            )
            val rimAlpha = (neck * 128f).roundToInt().coerceIn(0, 128)
            rimPaint.shader = LinearGradient(
                0f, y0, 0f, y1,
                intArrayOf(0x00ffffff, Color.argb(rimAlpha, 255, 255, 255), 0x00ffffff),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(leftEdgePath, rimPaint)
            canvas.drawPath(rightEdgePath, rimPaint)
            rimPaint.shader = null
            return
        }

        // Post-snap elastic rubber retraction: two smooth circular tear buds snapping back home.
        if (retract > 0.008f) {
            val iconBudH = max(0f, (11.5f * d) * retract * (0.72f + 0.45f * max(0f, bulge)))
            val iconBudW = (iconBaseW * 0.30f * (0.55f + 0.45f * retract)).coerceIn(8f * d, 28f * d)
            if (iconBudH > 0.8f * d) {
                drawRetractingBud(canvas, iconCx, iconEdgeY - dir * 3f * d, iconBudW, iconBudH, dir, iconEdgeColor, retract)
            }
            val menuBudH = (9.5f * d) * retract
            val menuBudW = (min(menuBaseW * 0.24f, iconBaseW * 0.32f) * (0.5f + 0.5f * retract)).coerceIn(8f * d, 30f * d)
            if (menuBudH > 0.8f * d) {
                drawRetractingBud(canvas, menuCx, menuEdgeY + dir * 3f * d, menuBudW, menuBudH, -dir, 0xEC1D1E20.toInt(), retract)
            }
        }
    }

    private fun drawRetractingBud(
        canvas: Canvas,
        cx: Float,
        baseY: Float,
        halfW: Float,
        heightPx: Float,
        dir: Float,
        color: Int,
        strength: Float
    ) {
        val tipY = baseY + dir * heightPx
        budPath.reset()
        budPath.moveTo(cx - halfW, baseY)
        budPath.cubicTo(
            cx - halfW * 0.42f, baseY + dir * heightPx * 0.15f,
            cx - halfW * 0.44f, tipY,
            cx, tipY
        )
        budPath.cubicTo(
            cx + halfW * 0.44f, tipY,
            cx + halfW * 0.42f, baseY + dir * heightPx * 0.15f,
            cx + halfW, baseY
        )
        budPath.close()
        fillPaint.shader = null
        fillPaint.color = color
        fillPaint.alpha = (Color.alpha(color) * strength.coerceIn(0f, 1f)).roundToInt().coerceIn(0, 255)
        canvas.drawPath(budPath, fillPaint)
    }
}
