package com.oclock.liquidglass

import android.content.Context
import android.graphics.*
import android.view.View
import android.widget.FrameLayout

/** Sharp wallpaper refraction, NOT a sampled blurred rectangle. Same optics on icons/dock/widgets. */
internal open class HomeGlassFrame(context: Context, private val backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor, private val shell: View, private val radiusDp: Float = 26f) : FrameLayout(context) {
    // CPU renderer is used below API 33; AGSL crystal renderer on newer devices.
    // Inner illumination is drawn explicitly below on BOTH paths, without dark CPU shadow.
    private val glass = LiquidGlassCardHelper(backdrop, perf, radiusDp, 13f, 11f, 1.46f, 0f,
        innerShadow = 0f, useBlurredBackdrop = false, crystalGlassMode = true, crystalBlur = 0f)
    private val loc = IntArray(2); private val root = IntArray(2)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val d = resources.displayMetrics.density
    private var sheen: Shader? = null
    private var rim: Shader? = null
    init {
        setWillNotDraw(false); clipChildren = true; clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radiusDp * d)
            }
        }
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        sheen = LinearGradient(0f, 0f, w * 0.8f, h.toFloat(),
            intArrayOf(0x2effffff, 0x0affffff, 0x04ffffff, 0x17ffffff), floatArrayOf(0f,.32f,.70f,1f), Shader.TileMode.CLAMP)
        rim = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(0xf0ffffff.toInt(), 0x48ffffff, 0x28ffffff, 0xacffffff.toInt()),
            floatArrayOf(0f,.38f,.63f,1f), Shader.TileMode.CLAMP)
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        getLocationInWindow(loc); shell.getLocationInWindow(root)
        val x = (loc[0] - root[0]).toFloat(); val y = (loc[1] - root[1]).toFloat()
        glass.draw(this, canvas, 0x08ffffff, x, y)
        rect.set(0f,0f,width.toFloat(),height.toFloat())
        paint.style = Paint.Style.FILL; paint.shader = sheen
        canvas.drawRoundRect(rect, radiusDp*d, radiusDp*d, paint); paint.shader = null
    }
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // Bounded inset strokes approximate the soft internal white shadow. No
        // blur filter, offscreen saveLayer, per-frame bitmap or exterior halo.
        paint.style = Paint.Style.STROKE; paint.shader = rim
        for (i in 6 downTo 0) {
            val inset = (0.55f + i * 0.62f) * d
            rect.set(inset, inset, width-inset, height-inset)
            paint.strokeWidth = if (i == 0) 0.85f*d else 1.35f*d
            paint.alpha = if (i == 0) 210 else ((7-i)*4)
            val r = (radiusDp*d-inset).coerceAtLeast(0f)
            canvas.drawRoundRect(rect,r,r,paint)
        }
        paint.alpha=255; paint.shader=null; paint.style=Paint.Style.FILL
    }
}
