package com.oclock.liquidglass

import android.content.Context
import android.graphics.*
import android.os.Build
import kotlin.math.max
import android.view.View
import android.widget.FrameLayout

/** Sharp wallpaper refraction, NOT a sampled blurred rectangle. Same optics on icons/dock/widgets. */
internal open class HomeGlassFrame(context: Context, private val backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor, private val shell: View, private val radiusDp: Float = 26f) : FrameLayout(context) {
    // AGSL crystal optics on newer devices; a cached geometry lens below API 33.
    // Inner illumination is explicit on BOTH paths, without dark CPU shadow.
    private val glass = LiquidGlassCardHelper(backdrop, perf, radiusDp, 13f, 11f, 1.46f, 0f,
        innerShadow = 0f, useBlurredBackdrop = false, crystalGlassMode = true, crystalBlur = 0f)
    private val loc = IntArray(2); private val root = IntArray(2)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val d = resources.displayMetrics.density
    private val lens = HomeLensFallback(backdrop,shell)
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
        lens.resize(w,h,radiusDp*d,d)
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
        if(Build.VERSION.SDK_INT>=33) glass.draw(this, canvas, 0x08ffffff, x, y)
        else lens.draw(canvas,x,y)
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

/** Pre-33 GPU bitmap lens. Geometry is cached; never rasterize a whole card with JNI per frame. */
private class HomeLensFallback(private val backdrop: LiquidGlassShaders.BackdropState, private val shell: View) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val base=Matrix(); private val refracted=Matrix()
    private val rect=RectF(); private val outer=RectF(); private val inner=RectF()
    private val rings=Array(6) { Path() }
    private var bitmap: Bitmap?=null; private var shader: BitmapShader?=null
    private var w=0f; private var h=0f; private var radius=0f
    fun resize(width:Int,height:Int,r:Float,density:Float) {
        w=width.toFloat(); h=height.toFloat(); radius=r
        rect.set(0f,0f,w,h)
        for(i in rings.indices) {
            val a=i*1.35f*density; val b=(i+1)*1.35f*density
            outer.set(a,a,w-a,h-a); inner.set(b,b,w-b,h-b)
            rings[i].reset(); rings[i].fillType=Path.FillType.EVEN_ODD
            rings[i].addRoundRect(outer,(r-a).coerceAtLeast(0f),(r-a).coerceAtLeast(0f),Path.Direction.CW)
            if(inner.width()>0 && inner.height()>0) rings[i].addRoundRect(inner,(r-b).coerceAtLeast(0f),(r-b).coerceAtLeast(0f),Path.Direction.CW)
        }
    }
    fun draw(canvas:Canvas,x:Float,y:Float) {
        val wall=backdrop.wallBitmap ?: return
        val source=backdrop.compositedBitmap ?: wall
        if(bitmap!==source) { bitmap=source; shader=BitmapShader(source,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP) }
        val cover=max(shell.width.toFloat()/wall.width,shell.height.toFloat()/wall.height).coerceAtLeast(.001f)
        val zoom=backdrop.wallScaleX/cover
        val sx:Float; val sy:Float; val left:Float; val top:Float
        if(source!==wall) {
            sx=shell.width.toFloat()/source.width*zoom; sy=shell.height.toFloat()/source.height*zoom
            left=(shell.width-source.width*sx)/2; top=(shell.height-source.height*sy)/2
        } else { sx=backdrop.wallScaleX; sy=backdrop.wallScaleY; left=backdrop.wallLeft; top=backdrop.wallTop }
        base.reset(); base.setScale(sx,sy); base.postTranslate(left-x,top-y)
        val material=shader ?: return
        material.setLocalMatrix(base); paint.shader=material
        canvas.drawRoundRect(rect,radius,radius,paint)
        for(i in rings.indices) {
            refracted.set(base)
            val magnification=1f+(6-i)*.018f
            refracted.postScale(magnification,magnification,w/2,h/2)
            material.setLocalMatrix(refracted)
            canvas.drawPath(rings[i],paint)
        }
        paint.shader=null
    }
}
