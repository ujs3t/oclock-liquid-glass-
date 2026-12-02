package com.oclock.liquidglass

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/** Same remove badge / curved lower-right grip / direct drag vocabulary as Control Center. */
internal class HomeEditItemView(context: Context, private val editing: () -> Boolean, private val widget: Boolean,
    private val beginResize: () -> Unit, private val resize: (Float, Float) -> Unit,
    private val endResize: (Boolean) -> Unit, private val remove: () -> Unit) : FrameLayout(context) {
    private val d=resources.displayMetrics.density
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect=RectF()
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    private var x0=0f; private var y0=0f; private var resizing=false; private var deleting=false; private var dragging=false; private var cancelled=false
    init { clipChildren=false; isClickable=true }
    override fun onInterceptTouchEvent(event: MotionEvent) = editing() || super.onInterceptTouchEvent(event)
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if(!editing()) return super.onTouchEvent(event)
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0=event.rawX; y0=event.rawY; dragging=false; cancelled=false
                deleting=event.x<32*d && event.y<32*d
                resizing=widget && !deleting && event.x>=width-44*d && event.y>=height-44*d
                parent?.requestDisallowInterceptTouchEvent(true)
                if(resizing) beginResize()
            }
            MotionEvent.ACTION_MOVE -> {
                if(cancelled) return true
                val dx=event.rawX-x0; val dy=event.rawY-y0
                if(resizing) resize(dx,dy)
                else if(!deleting && !dragging && (abs(dx)>slop || abs(dy)>slop)) { dragging=true; performLongClick() }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val commit=event.actionMasked==MotionEvent.ACTION_UP && !cancelled
                if(resizing) { resizing=false; endResize(commit) }
                else if(commit && !dragging) { if(deleting) remove() else performClick() }
                deleting=false; dragging=false; cancelled=false; parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelled=true
                if(resizing) { resizing=false; endResize(false) }
            }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if(!editing()) return
        val br=11*d; val bx=br+4*d; val by=br+4*d
        paint.style=Paint.Style.FILL; paint.color=0xe6e2e8f0.toInt(); canvas.drawCircle(bx,by,br,paint)
        paint.color=0xff181c24.toInt(); canvas.drawRoundRect(bx-5*d,by-1.3f*d,bx+5*d,by+1.3f*d,2*d,2*d,paint)
        if(widget) {
            paint.style=Paint.Style.STROKE; paint.strokeWidth=3.4f*d; paint.strokeCap=Paint.Cap.ROUND; paint.color=0xebffffff.toInt()
            val arcR=20*d; val inset=5*d
            rect.set(width-arcR*2-inset,height-arcR*2-inset,width-inset,height-inset)
            canvas.drawArc(rect,10f,70f,false,paint)
        }
    }
}
