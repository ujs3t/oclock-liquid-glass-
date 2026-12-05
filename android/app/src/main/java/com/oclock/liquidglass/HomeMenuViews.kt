package com.oclock.liquidglass

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.min

/**
 * Home context menu vocabulary.
 *
 * Every action gets the same dark matte tile with the shared inner white light
 * and a hand-drawn white glyph — no emoji, no per-action tint soup, so the list
 * reads as one surface instead of a grid of unrelated badges.
 */
internal enum class MenuGlyph { FOLDER, PENCIL, TRASH, PAUSE, INFO, PLUS, SHIELD, RESIZE, CLOSE, BACK }

internal object MenuGlyphs {
    /** Glyph outline in a 24x24 design box, stroke-drawn with round joins. */
    fun path(glyph: MenuGlyph): Path {
        val p = Path()
        when (glyph) {
            MenuGlyph.FOLDER -> {
                p.moveTo(3.2f, 8.4f)
                p.lineTo(8.6f, 8.4f)
                p.lineTo(10.2f, 6.2f)
                p.lineTo(20.8f, 6.2f)
                p.lineTo(20.8f, 18.6f)
                p.lineTo(3.2f, 18.6f)
                p.close()
                p.moveTo(3.2f, 10.6f)
                p.lineTo(20.8f, 10.6f)
            }
            MenuGlyph.PENCIL -> {
                p.moveTo(4.4f, 19.6f)
                p.lineTo(5.6f, 15.3f)
                p.lineTo(15.4f, 5.5f)
                p.lineTo(18.5f, 8.6f)
                p.lineTo(8.7f, 18.4f)
                p.close()
                p.moveTo(13.6f, 7.3f)
                p.lineTo(16.7f, 10.4f)
            }
            MenuGlyph.TRASH -> {
                p.moveTo(4.4f, 6.8f)
                p.lineTo(19.6f, 6.8f)
                p.moveTo(9.4f, 6.8f)
                p.lineTo(9.4f, 4.4f)
                p.lineTo(14.6f, 4.4f)
                p.lineTo(14.6f, 6.8f)
                p.moveTo(6.4f, 6.8f)
                p.lineTo(7.5f, 19.8f)
                p.lineTo(16.5f, 19.8f)
                p.lineTo(17.6f, 6.8f)
                p.moveTo(10.4f, 10.2f)
                p.lineTo(10.8f, 16.6f)
                p.moveTo(13.6f, 10.2f)
                p.lineTo(13.2f, 16.6f)
            }
            MenuGlyph.PAUSE -> {
                p.moveTo(9.2f, 5.6f)
                p.lineTo(9.2f, 18.4f)
                p.moveTo(14.8f, 5.6f)
                p.lineTo(14.8f, 18.4f)
            }
            MenuGlyph.INFO -> {
                p.addCircle(12f, 12f, 8.6f, Path.Direction.CW)
                p.moveTo(12f, 10.8f)
                p.lineTo(12f, 17.2f)
                p.moveTo(12f, 7.2f)
                p.lineTo(12f, 7.35f)
            }
            MenuGlyph.PLUS -> {
                p.moveTo(12f, 4.8f)
                p.lineTo(12f, 19.2f)
                p.moveTo(4.8f, 12f)
                p.lineTo(19.2f, 12f)
            }
            MenuGlyph.SHIELD -> {
                p.moveTo(12f, 3.6f)
                p.lineTo(19.4f, 6.6f)
                p.lineTo(19.4f, 12.4f)
                p.quadTo(19.4f, 18.6f, 12f, 20.8f)
                p.quadTo(4.6f, 18.6f, 4.6f, 12.4f)
                p.lineTo(4.6f, 6.6f)
                p.close()
            }
            MenuGlyph.RESIZE -> {
                p.moveTo(3.6f, 12f)
                p.lineTo(9.6f, 12f)
                p.moveTo(6.6f, 8.8f)
                p.lineTo(3.4f, 12f)
                p.lineTo(6.6f, 15.2f)
                p.moveTo(20.4f, 12f)
                p.lineTo(14.4f, 12f)
                p.moveTo(17.4f, 8.8f)
                p.lineTo(20.6f, 12f)
                p.lineTo(17.4f, 15.2f)
            }
            MenuGlyph.CLOSE -> {
                p.moveTo(6.4f, 6.4f)
                p.lineTo(17.6f, 17.6f)
                p.moveTo(17.6f, 6.4f)
                p.lineTo(6.4f, 17.6f)
            }
            MenuGlyph.BACK -> {
                p.moveTo(9.4f, 5.8f)
                p.lineTo(15.6f, 12.0f)
                p.lineTo(9.4f, 18.2f)
            }
        }
        return p
    }
}

/** Unified dark matte badge with the shared inner white light and a white glyph. */
internal class MenuIconTile(context: Context, glyph: MenuGlyph) : View(context) {
    private val d = resources.displayMetrics.density
    private val radius = 9f * d
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = LinearGradient(0f, 0f, 30f * d * .7f, 30f * d, 0xff2b2d33.toInt(), 0xff121317.toInt(), Shader.TileMode.CLAMP)
    private var light: Bitmap? = null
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

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        light = HomeInnerLight.bitmap(w, h, radius, d)
        val s = (min(w, h) * .58f) / 24f
        stroke.strokeWidth = 2.15f * s
        matrix.reset(); matrix.setScale(s, s)
        matrix.postTranslate((w - 24f * s) * .5f, (h - 24f * s) * .5f)
        outline.set(source); outline.transform(matrix)
    }

    override fun onDraw(canvas: Canvas) {
        paint.shader = fill
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
        light?.let { canvas.drawBitmap(it, null, rect, paint) }
        canvas.drawPath(outline, stroke)
    }
}

/**
 * The menu panel itself is a rubbery surface: dragging it follows the finger
 * with resistance, springs back when released early, and dismisses past a third
 * of its height. Rows keep their own clicks because the gesture is only taken
 * over once the finger has actually moved.
 */
internal class MenuDragPanel(context: Context) : FrameLayout(context) {
    var onDismiss: () -> Unit = {}
    var allowDrag: Boolean = true
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startY = 0f
    private var dragY = 0f
    private var dragging = false
    private var baseY = 0f

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!allowDrag) { dragging = false; return false }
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
            signed * (limit + over * .32f / (1f + over / (limit * .8f + 1f)))
        }
    }

    private fun present(dy: Float) {
        val e = (dy / height.coerceAtLeast(1)).coerceIn(-.6f, .9f)
        translationY = baseY + dy
        val s = 1f - .05f * e.coerceAtLeast(0f)
        scaleX = s; scaleY = s
        alpha = (1f - .55f * e.coerceAtLeast(0f)).coerceIn(.35f, 1f)
        pivotX = width / 2f
        pivotY = 0f
    }

    private fun settle(restore: Boolean) {
        animate().cancel()
        if (restore) {
            animate().translationY(baseY).scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(240L)
                .setInterpolator(android.view.animation.OvershootInterpolator(.5f))
                .start()
        } else {
            animate().translationY(baseY + height * 1.05f).scaleX(.92f).scaleY(.92f).alpha(0f)
                .setDuration(180L)
                .setInterpolator(android.view.animation.AccelerateInterpolator(1.4f))
                .withEndAction { onDismiss() }
                .start()
        }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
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
                if (ev.actionMasked == MotionEvent.ACTION_UP && travelled > height * .34f) settle(false)
                else settle(true)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return true
    }
}
