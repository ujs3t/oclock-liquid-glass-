package com.oclock.liquidglass

import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.min

/** One continuous, retargetable damped spring. No animator restart or grid-sized jumps per MOVE. */
internal class HomeResizeSpring(private val view:View) : Choreographer.FrameCallback {
    private var w=view.width.toFloat(); private var h=view.height.toFloat()
    private var tw=w; private var th=h; private var vx=0f; private var vy=0f
    private var last=0L; private var scheduled=false; private var released=false; private var cancelled=false
    var onSettled: () -> Unit = {}
    fun target(width:Float,height:Float,release:Boolean=false) {
        cancelled=false
        tw=width.coerceAtLeast(1f); th=height.coerceAtLeast(1f); released=release
        if(!scheduled) { scheduled=true; last=0L; Choreographer.getInstance().postFrameCallback(this) }
        apply()
    }
    fun apply() {
        if(cancelled || view.width<=0 || view.height<=0) return
        // Keep the integrator at the actual visible bounds when a reservation/viewport shrinks.
        // Otherwise a later growth would expose hidden spring state as a sudden size jump.
        val reservedW=maxOf(view.width,view.layoutParams?.width ?: view.width).toFloat().coerceAtLeast(1f)
        val reservedH=maxOf(view.height,view.layoutParams?.height ?: view.height).toFloat().coerceAtLeast(1f)
        tw=min(tw,reservedW); th=min(th,reservedH)
        w=w.coerceIn(1f,view.width.toFloat()); h=h.coerceIn(1f,view.height.toFloat())
        view.pivotX=0f; view.pivotY=0f
        // Stay within the occupied logical rectangle, even when the spring overshoots.
        view.scaleX=(w/view.width).coerceIn(.05f,1f); view.scaleY=(h/view.height).coerceIn(.05f,1f)
    }
    override fun doFrame(time:Long) {
        if(cancelled) return
        val dt=if(last==0L) 1f/60f else min(.032f,(time-last)/1_000_000_000f)
        last=time
        // Substeps keep the spring stable on a missed frame and on 60/90/120 Hz displays.
        repeat(4) {
            val step=dt/4
            vx+=((tw-w)*460f-vx*33f)*step; vy+=((th-h)*460f-vy*33f)*step
            w+=vx*step; h+=vy*step
        }
        apply()
        if(abs(w-tw)+abs(h-th)+abs(vx)+abs(vy)<.6f) {
            w=tw; h=th; vx=0f; vy=0f; apply(); scheduled=false
            if(released) { cancel(); onSettled() }
        } else Choreographer.getInstance().postFrameCallback(this)
    }
    fun cancel() {
        Choreographer.getInstance().removeFrameCallback(this); scheduled=false; cancelled=true
        view.scaleX=1f; view.scaleY=1f; view.pivotX=view.width/2f; view.pivotY=view.height/2f
    }
}
