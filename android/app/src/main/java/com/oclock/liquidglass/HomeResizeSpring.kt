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
    private var releaseStarted=0L
    private var lastViewW=0f; private var lastViewH=0f; private var presentedW=0f; private var presentedH=0f
    var onSettled: () -> Unit = {}
    fun target(width:Float,height:Float,release:Boolean=false) {
        cancelled=false
        tw=width.coerceAtLeast(1f); th=height.coerceAtLeast(1f)
        if(release) {
            // Continue from the exact presented size. The release target is a
            // spring destination, never a snap to the reserved grid rectangle.
            val currentW=view.width*view.scaleX.coerceAtLeast(.01f)
            val currentH=view.height*view.scaleY.coerceAtLeast(.01f)
            w=currentW.coerceAtLeast(1f); h=currentH.coerceAtLeast(1f)
            vx=0f; vy=0f; releaseStarted=System.nanoTime()
        }
        released=release
        if(!scheduled) { scheduled=true; last=0L; Choreographer.getInstance().postFrameCallback(this) }
        apply()
    }
    fun apply() {
        if(cancelled || view.width<=0 || view.height<=0) return
        // Keep the integrator at the actual visible bounds when a reservation/viewport shrinks.
        // Otherwise a later growth would expose hidden spring state as a sudden size jump.
        val newViewW=view.width.toFloat(); val newViewH=view.height.toFloat()
        val reservedW=maxOf(view.width,view.layoutParams?.width ?: view.width).toFloat().coerceAtLeast(1f)
        val reservedH=maxOf(view.height,view.layoutParams?.height ?: view.height).toFloat().coerceAtLeast(1f)
        // A finger can pull the rubber a little past the last reserved cell;
        // the small overshoot is visual only and never enters layout/persistence.
        val targetMaxW=if(released) view.width*1.06f else reservedW*1.08f
        val targetMaxH=if(released) view.height*1.06f else reservedH*1.08f
        tw=min(tw,targetMaxW); th=min(th,targetMaxH)
        if(lastViewW>0f && (abs(newViewW-lastViewW)>.5f || abs(newViewH-lastViewH)>.5f)) {
            // The grid reservation may grow/shrink while the spring is moving.
            // Keep the on-screen size continuous across that layout transaction.
            if(presentedW>0f) w=presentedW
            if(presentedH>0f) h=presentedH
        }
        lastViewW=newViewW; lastViewH=newViewH
        // While dragging stay strictly inside the reserved cells. Once released,
        // the damped spring may breathe just past its destination for a rubbery
        // landing, then settle exactly on the grid.
        val maxW=if(released) view.width*1.06f else reservedW*1.08f
        val maxH=if(released) view.height*1.06f else reservedH*1.08f
        w=w.coerceIn(1f,maxW); h=h.coerceIn(1f,maxH)
        view.pivotX=0f; view.pivotY=0f
        view.scaleX=(w/view.width).coerceIn(.05f,1.08f)
        view.scaleY=(h/view.height).coerceIn(.05f,1.08f)
        presentedW=view.width*view.scaleX; presentedH=view.height*view.scaleY
    }
    override fun doFrame(time:Long) {
        if(cancelled) return
        val dt=if(last==0L) 1f/60f else min(.032f,(time-last)/1_000_000_000f)
        last=time
        // Substeps keep the spring stable on a missed frame and on 60/90/120 Hz displays.
        repeat(4) {
            val step=dt/4
            if(released) {
                vx+=((tw-w)*300f-vx*26f)*step; vy+=((th-h)*300f-vy*26f)*step
            } else {
                vx+=((tw-w)*460f-vx*33f)*step; vy+=((th-h)*460f-vy*33f)*step
            }
            w+=vx*step; h+=vy*step
        }
        apply()
        val elapsed=if(released) (System.nanoTime()-releaseStarted)/1e9f else 0f
        if(abs(w-tw)+abs(h-th)+abs(vx)+abs(vy)<.6f || (released && elapsed>1.2f)) {
            w=tw; h=th; vx=0f; vy=0f; apply(); scheduled=false
            if(released) { cancel(); onSettled() }
        } else Choreographer.getInstance().postFrameCallback(this)
    }
    fun cancel() {
        Choreographer.getInstance().removeFrameCallback(this); scheduled=false; cancelled=true
        view.scaleX=1f; view.scaleY=1f; view.pivotX=view.width/2f; view.pivotY=view.height/2f
    }
}
