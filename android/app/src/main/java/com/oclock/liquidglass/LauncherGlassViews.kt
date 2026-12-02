package com.oclock.liquidglass

import android.content.Context
import android.graphics.*
import android.os.Build
import android.view.View
import android.widget.FrameLayout

/** Reuses the real wallpaper backdrop, with a cheap sampled-blur path on older Android. */
internal open class HomeGlassFrame(context: Context, private val backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor, private val shell: View, private val radiusDp: Float = 26f) : FrameLayout(context) {
    private val glass = LiquidGlassCardHelper(backdrop, perf, radiusDp, 9f, 6f, 1.31f, 0.12f, useBlurredBackdrop = true)
    private val loc = IntArray(2); private val root = IntArray(2)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = Path(); private val rect = RectF(); private val source = Rect()
    init { setWillNotDraw(false); clipChildren = true; clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0, 0, view.width, view.height, radiusDp * resources.displayMetrics.density) }
        }
    }
    override fun onDraw(canvas: Canvas) {
        getLocationInWindow(loc); shell.getLocationInWindow(root)
        val x = (loc[0] - root[0]).toFloat(); val y = (loc[1] - root[1]).toFloat()
        if (Build.VERSION.SDK_INT >= 33) glass.draw(this, canvas, 0x386e7c91, x, y)
        else {
            val r = radiusDp * resources.displayMetrics.density
            rect.set(0f, 0f, width.toFloat(), height.toFloat()); clip.reset(); clip.addRoundRect(rect, r, r, Path.Direction.CW)
            canvas.save(); canvas.clipPath(clip)
            backdrop.blurredBitmap?.let { bmp ->
                source.set((x / shell.width.coerceAtLeast(1) * bmp.width).toInt().coerceIn(0, bmp.width - 1),
                    (y / shell.height.coerceAtLeast(1) * bmp.height).toInt().coerceIn(0, bmp.height - 1),
                    ((x + width) / shell.width.coerceAtLeast(1) * bmp.width).toInt().coerceIn(1, bmp.width),
                    ((y + height) / shell.height.coerceAtLeast(1) * bmp.height).toInt().coerceIn(1, bmp.height))
                if (source.width() > 0 && source.height() > 0) canvas.drawBitmap(bmp, source, rect, paint)
            }
            canvas.drawColor(0x385e687b)
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), 0x35ffffff, 0x0affffff, Shader.TileMode.CLAMP)
            canvas.drawRect(rect, paint); paint.shader = null; canvas.restore()
            paint.style = Paint.Style.STROKE; paint.strokeWidth = resources.displayMetrics.density
            paint.color = 0x65ffffff; rect.inset(paint.strokeWidth / 2, paint.strokeWidth / 2)
            canvas.drawRoundRect(rect, r, r, paint); paint.style = Paint.Style.FILL
        }
    }
}
