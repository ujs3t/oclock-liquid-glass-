package com.oclock.liquidglass

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.PathInterpolator

/** Visible even on OEMs that ignore ActivityOptions; never pretends to draw the other app's content. */
internal class HomeAppLaunchView(context: Context, private val backdrop: LiquidGlassShaders.BackdropState) : View(context) {
    private val from=RectF(); private val current=RectF()
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glyphRect=Rect()
    private val innerRect=RectF()
    private val settle=Runnable { cancel() }
    private var glyph: Drawable?=null
    private var animator: ValueAnimator?=null
    private var progress=0f
    private var generation=0
    val running get()=visibility==VISIBLE
    init { visibility=GONE; isClickable=true; importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    fun start(bounds: RectF, icon: Drawable?, launch: () -> Boolean) {
        if(running) return
        val token=++generation; from.set(bounds); glyph=icon?.constantState?.newDrawable()?.mutate(); progress=0f; visibility=VISIBLE
        animator=ValueAnimator.ofFloat(0f,1f).apply {
            duration=250L; interpolator=PathInterpolator(.20f,.82f,.22f,1f)
            addUpdateListener { progress=it.animatedValue as Float; invalidate() }
            addListener(object: AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if(token==generation) { animator=null; if(!launch()) cancel() else postDelayed(settle,900L) }
                }
            })
            start()
        }
    }
    override fun onDraw(canvas: Canvas) {
        val p=progress
        current.set(from.left*(1-p),from.top*(1-p),from.right+(width-from.right)*p,from.bottom+(height-from.bottom)*p)
        val radius=(19f+15f*p)*resources.displayMetrics.density
        paint.style=Paint.Style.FILL; paint.alpha=255
        paint.shader=backdrop.compositedShader ?: backdrop.wallShader
        if(paint.shader==null) paint.color=0xff242b38.toInt()
        canvas.drawRoundRect(current,radius,radius,paint); paint.shader=null
        paint.color=Color.argb((30+100*p).toInt(),235,240,249)
        canvas.drawRoundRect(current,radius,radius,paint)
        paint.style=Paint.Style.STROKE
        for(i in 5 downTo 0) {
            paint.color=Color.argb(if(i==0) 220 else (6-i)*9,255,255,255)
            paint.strokeWidth=resources.displayMetrics.density*(1+i*.3f)
            val inset=(i*.7f+.6f)*resources.displayMetrics.density
            val r=innerRect.apply { set(current); inset(inset,inset) }
            canvas.drawRoundRect(r,(radius-inset).coerceAtLeast(0f),(radius-inset).coerceAtLeast(0f),paint)
        }
        val size=(from.width()*(.80f+.30f*p)).coerceAtMost(100f*resources.displayMetrics.density)
        glyphRect.set((current.centerX()-size/2).toInt(),(current.centerY()-size/2).toInt(),(current.centerX()+size/2).toInt(),(current.centerY()+size/2).toInt())
        glyph?.let { it.bounds=glyphRect; it.alpha=255; it.draw(canvas) }
    }
    fun cancel() { generation++; removeCallbacks(settle); animator?.cancel(); animator=null; glyph=null; visibility=GONE }
    override fun onDetachedFromWindow() { cancel(); super.onDetachedFromWindow() }
}
