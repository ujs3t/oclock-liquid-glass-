package com.oclock.liquidglass

import android.content.Context
import android.graphics.*
import android.view.View
import android.widget.FrameLayout

internal enum class HomeIconMode(val storage: String) {
    DARK("dark"), ORIGINAL("original");
    companion object {
        fun restore(value: String?) = entries.firstOrNull { it.storage == value } ?: DARK
    }
}

/** Fixed matte surface: deliberately has no wallpaper, shader input or refraction dependency. */
internal class HomeSurfaceFrame(context: Context, radiusDp: Float = 22f, private val matte: Boolean = true) : FrameLayout(context) {
    private val d=resources.displayMetrics.density
    private val radius=radiusDp*d
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect=RectF()
    private var fill: Shader?=null
    private var light: Bitmap?=null
    init {
        setWillNotDraw(!matte); clipChildren=true; clipToOutline=true
        outlineProvider=object: android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0,0,view.width,view.height,radius) }
        }
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        rect.set(0f,0f,w.toFloat(),h.toFloat())
        if(matte) {
            fill=LinearGradient(0f,0f,w*.65f,h.toFloat(),0xff252628.toInt(),0xff101113.toInt(),Shader.TileMode.CLAMP)
            light=HomeInnerLight.bitmap(w,h,radius,d)
        }
    }
    /** Build the fixed matte fill and shared inner-light sprite before first reveal. */
    fun prewarm() {
        if(!matte || width<=0 || height<=0) return
        if(fill==null) fill=LinearGradient(0f,0f,width*.65f,height.toFloat(),0xff252628.toInt(),0xff101113.toInt(),Shader.TileMode.CLAMP)
        if(light==null) light=HomeInnerLight.bitmap(width,height,radius,d)
    }
    override fun onDraw(canvas: Canvas) {
        if(!matte) return
        paint.shader=fill; canvas.drawRoundRect(rect,radius,radius,paint); paint.shader=null
    }
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if(matte) light?.let { canvas.drawBitmap(it,null,rect,paint) }
    }
}
