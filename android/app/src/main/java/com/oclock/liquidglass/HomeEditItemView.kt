package com.oclock.liquidglass

import android.content.Context
import android.graphics.*
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/** Same remove badge / curved lower-right grip / direct drag vocabulary as Control Center. */
/** Finger-driven pull-open for a folder: start(), live progress, then commit. */
internal interface FolderDragCallbacks {
    fun onStart(): Boolean
    fun onProgress(dy: Float)
    fun onEnd(commit: Boolean)
}

internal class HomeEditItemView(context: Context, private val editing: () -> Boolean, private val widget: Boolean,
    private val beginResize: () -> Unit, private val resize: (Float, Float) -> Unit,
    private val endResize: (Boolean) -> Unit, private val remove: () -> Unit,
    private val dragOpen: FolderDragCallbacks? = null) : FrameLayout(context) {
    private val d=resources.displayMetrics.density
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect=RectF()
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    private var x0=0f; private var y0=0f; private var resizing=false; private var deleting=false; private var dragging=false; private var cancelled=false
    private var gripPulse=0f
    private var resizeCaption=""
    /** Called by the grid preview with the elastic size, e.g. "٢ × ٢". */
    fun setResizeCaption(value:String) {
        if(resizeCaption==value) return
        resizeCaption=value
        invalidate()
    }
    init { clipChildren=false; isClickable=true }
    override fun onInterceptTouchEvent(event: MotionEvent) = editing() || super.onInterceptTouchEvent(event)
    /** @return true when the pull-open owns this gesture. */
    private fun handlePullOpen(event: MotionEvent): Boolean {
        val callback=dragOpen ?: return false
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0=event.rawX; y0=event.rawY; pulling=false
                // Press feedback: the tile squishes under the finger before the
                // folder window exists, so the first contact already reacts.
                body()?.let { it.animate().cancel(); it.animate().scaleX(.94f).scaleY(.94f).setDuration(90L).start() }
            }
            MotionEvent.ACTION_MOVE -> {
                val dy=event.rawY-y0
                if(!pulling && abs(dy)>slop && abs(dy)>abs(event.rawX-x0)) {
                    if(callback.onStart()) {
                        pulling=true
                        body()?.let { it.animate().cancel(); it.animate().scaleX(1f).scaleY(1f).setDuration(110L).start() }
                        parent?.requestDisallowInterceptTouchEvent(true)
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                }
                if(pulling) { callback.onProgress(dy); return true }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if(pulling) {
                    pulling=false
                    callback.onEnd(event.actionMasked==MotionEvent.ACTION_UP)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                body()?.animate()?.cancel()
                body()?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(260L)
                    ?.setInterpolator(android.view.animation.OvershootInterpolator(2.2f))?.start()
            }
        }
        return false
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if(!editing()) return if(handlePullOpen(event)) true else super.onTouchEvent(event)
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0=event.rawX; y0=event.rawY; dragging=false; cancelled=false
                deleting=event.x<36*d && event.y<36*d
                resizing=widget && !deleting && event.x>=width-56*d && event.y>=height-56*d
                parent?.requestDisallowInterceptTouchEvent(true)
                if(resizing) {
                    gripPulse=1f
                    invalidate()
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    beginResize()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if(cancelled) return true
                val dx=event.rawX-x0; val dy=event.rawY-y0
                if(resizing) {
                    resize(dx,dy)
                    // A soft tactile tick when the finger crosses a grid step.
                    val steps=((dx+dy)/(48*d)).toInt()
                    if(steps!=lastSteps) { lastSteps=steps; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                }
                else if(!deleting && !dragging && (abs(dx)>slop || abs(dy)>slop)) { dragging=true; performLongClick() }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val commit=event.actionMasked==MotionEvent.ACTION_UP && !cancelled
                if(resizing) { resizing=false; gripPulse=0f; resizeCaption=""; invalidate(); endResize(commit); if(commit) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                else if(commit && !dragging) { if(deleting) remove() else performClick() }
                deleting=false; dragging=false; cancelled=false; lastSteps=0; parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelled=true
                if(resizing) { resizing=false; gripPulse=0f; resizeCaption=""; invalidate(); endResize(false) }
            }
        }
        return true
    }
    private var lastSteps=0
    private var pulling=false
    private var blockedAt=Long.MIN_VALUE
    /** The visual body of the cell: icon disc, folder tile or widget card. */
    private fun body(): View? = if(childCount>0) getChildAt(0) else null
    /**
     * Elastic "no space left" feedback: the frame pushes out along the resize
     * axis and springs back, so a refused growth is felt, not just ignored.
     */
    fun bounceBlocked() {
        val now=System.currentTimeMillis()
        if(now-blockedAt<220L) return
        blockedAt=now
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val card=body() ?: return
        card.animate().cancel()
        card.animate().scaleX(1.035f).scaleY(.985f).setDuration(80L)
            .withEndAction {
                card.animate().scaleX(1f).scaleY(1f).setDuration(300L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(2.4f)).start()
            }.start()
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if(!editing()) return
        // Delete badge.
        val br=11*d; val bx=br+4*d; val by=br+4*d
        paint.style=Paint.Style.FILL; paint.color=0xe6e2e8f0.toInt(); canvas.drawCircle(bx,by,br,paint)
        paint.color=0xff181c24.toInt(); canvas.drawRoundRect(bx-5*d,by-1.3f*d,bx+5*d,by+1.3f*d,2*d,2*d,paint)
        if(widget) {
            if(resizing) {
                // Elastic frame: a single translucent rounded outline shows the
                // exact stretched bounds rather than scaling the whole card.
                paint.style=Paint.Style.STROKE; paint.strokeWidth=1.5f*d
                paint.color=0x66ffffff
                rect.set(1.5f*d,1.5f*d,width-1.5f*d,height-1.5f*d)
                canvas.drawRoundRect(rect,24*d,24*d,paint)
            }
            // Soft luminous target under the curved grip.
            if(gripPulse>0f) {
                paint.style=Paint.Style.FILL
                paint.shader=RadialGradient(width.toFloat(),height.toFloat(),34*d,
                    intArrayOf(0x38ffffff,0x00ffffff),floatArrayOf(0f,1f),Shader.TileMode.CLAMP)
                canvas.drawCircle(width-8*d,height-8*d,34*d,paint)
                paint.shader=null
            }
            // The curved elastic handle is a thick bright arc with a soft
            // contact dot: it reads as a liquid-glass grabber, not a line.
            paint.style=Paint.Style.STROKE; paint.strokeWidth=(if(gripPulse>0f) 5.2f else 4.2f)*d
            paint.strokeCap=Paint.Cap.ROUND; paint.color=0xebffffff.toInt()
            val arcR=20*d; val inset=5*d
            rect.set(width-arcR*2-inset,height-arcR*2-inset,width-inset,height-inset)
            canvas.drawArc(rect,10f,70f,false,paint)
            paint.style=Paint.Style.FILL; paint.color=0xb8ffffff.toInt()
            canvas.drawCircle(width-inset-2*d,height-inset-2*d,2.4f*d,paint)
            if(resizing && resizeCaption.isNotEmpty()) {
                val label=resizeCaption
                paint.textSize=12f*d
                paint.textAlign=Paint.Align.CENTER
                paint.typeface=android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF,android.graphics.Typeface.BOLD)
                val tw=paint.measureText(label)
                val pad=9*d; val pillW=tw+pad*2; val pillH=25*d
                val cx=width/2f; val top=10*d
                paint.style=Paint.Style.FILL; paint.color=0xb8101820.toInt()
                rect.set(cx-pillW/2,top,cx+pillW/2,top+pillH)
                canvas.drawRoundRect(rect,pillH/2,pillH/2,paint)
                paint.style=Paint.Style.STROKE; paint.strokeWidth=d; paint.color=0x40ffffff
                canvas.drawRoundRect(rect,pillH/2,pillH/2,paint)
                paint.style=Paint.Style.FILL; paint.color=Color.WHITE
                canvas.drawText(label,cx,top+pillH*.69f,paint)
                paint.typeface=null
            }
        }
    }
}
