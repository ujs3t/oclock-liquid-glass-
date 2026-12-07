package com.oclock.liquidglass

import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.min

/**
 * One continuous, retargetable elastic spring for widget resizing.
 *
 * Dragging uses a stiff, critically damped follow so the widget feels attached
 * to the finger. Releasing preserves the exact presented bounds, hands the
 * measured finger velocity to a softer spring, and settles into the reserved
 * grid rectangle without a second snap animation.
 */
internal class HomeResizeSpring(private val view:View) : Choreographer.FrameCallback {
    private var w=view.width.toFloat(); private var h=view.height.toFloat()
    private var tw=w; private var th=h; private var vx=0f; private var vy=0f
    private var last=0L; private var scheduled=false; private var released=false; private var cancelled=false
    private var releaseStarted=0L
    private var lastViewW=0f; private var lastViewH=0f; private var presentedW=0f; private var presentedH=0f
    private var previousPresentedW=0f; private var previousPresentedH=0f
    private var lastCallbackSx = Float.NaN; private var lastCallbackSy = Float.NaN
    private var lastCallbackVw = -1; private var lastCallbackVh = -1
    var onSettled: () -> Unit = {}
    /**
     * Applies the elastic frame scale while the host keeps the widget content
     * at its natural size. The content is clipped by the glass card, so the
     * gesture reads as a liquid frame revealing/covering a stable widget rather
     * than stretching the widget itself.
     */
    var onPresentation: (Float, Float) -> Unit = { _, _ -> }

    fun target(width:Float,height:Float,release:Boolean=false,releaseVelocityX:Float=0f,releaseVelocityY:Float=0f) {
        cancelled=false
        tw=width.coerceAtLeast(1f); th=height.coerceAtLeast(1f)
        if(release) {
            // Start release from the exact pixels currently on screen, including
            // any sub-cell rubber stretch or reservation growth.
            val currentW=if(presentedW>0f) presentedW else view.width*view.scaleX.coerceAtLeast(.01f)
            val currentH=if(presentedH>0f) presentedH else view.height*view.scaleY.coerceAtLeast(.01f)
            w=currentW.coerceAtLeast(1f); h=currentH.coerceAtLeast(1f)
            vx=releaseVelocityX.coerceIn(-1800f,1800f)
            vy=releaseVelocityY.coerceIn(-1800f,1800f)
            releaseStarted=System.nanoTime()
        }
        released=release
        if(!scheduled) { scheduled=true; last=0L; Choreographer.getInstance().postFrameCallback(this) }
        apply()
    }

    /** Velocity estimate in pixels/second from the current elastic presentation. */
    fun releaseVelocity(): Pair<Float,Float> {
        if(previousPresentedW<=0f || previousPresentedH<=0f) return 0f to 0f
        val dt=1f/60f
        return ((presentedW-previousPresentedW)/dt) to ((presentedH-previousPresentedH)/dt)
    }

    fun apply() {
        if(cancelled || view.width<=0 || view.height<=0) return
        val newViewW=view.width.toFloat(); val newViewH=view.height.toFloat()
        val reservedW=maxOf(view.width,view.layoutParams?.width ?: view.width).toFloat().coerceAtLeast(1f)
        val reservedH=maxOf(view.height,view.layoutParams?.height ?: view.height).toFloat().coerceAtLeast(1f)
        // A finger can pull the rubber a little past the last reserved cell;
        // the small overshoot is visual only and never enters persistence.
        // While dragging, the rubber target stays near the reserved cells.
        // On release the target is the exact final grid rectangle, so it must
        // never be clamped to a stale pre-layout view width.
        val targetMaxW=if(released) Float.MAX_VALUE else reservedW*1.36f
        val targetMaxH=if(released) Float.MAX_VALUE else reservedH*1.36f
        tw=min(tw,targetMaxW); th=min(th,targetMaxH)
        if(lastViewW>0f && (abs(newViewW-lastViewW)>.5f || abs(newViewH-lastViewH)>.5f)) {
            // Keep on-screen size continuous when the grid reservation changes.
            if(presentedW>0f) w=presentedW
            if(presentedH>0f) h=presentedH
        }
        lastViewW=newViewW; lastViewH=newViewH
        // Release must begin at the exact presented bounds even when the
        // finger stretched beyond the final grid reservation. Clamping to the
        // new layout size here would be the visible snap we are removing.
        val maxW=if(released) maxOf(view.width*1.06f,presentedW,tw) else reservedW*1.36f
        val maxH=if(released) maxOf(view.height*1.06f,presentedH,th) else reservedH*1.36f
        w=w.coerceIn(1f,maxW); h=h.coerceIn(1f,maxH)
        view.pivotX=0f; view.pivotY=0f
        val scaleCap=if(released) 4f else 1.36f
        val nextSx=(w/view.width).coerceIn(.05f,scaleCap)
        val nextSy=(h/view.height).coerceIn(.05f,scaleCap)
        if(view.scaleX!=nextSx) view.scaleX=nextSx
        if(view.scaleY!=nextSy) view.scaleY=nextSy
        previousPresentedW=presentedW; previousPresentedH=presentedH
        presentedW=view.width*view.scaleX; presentedH=view.height*view.scaleY
        if(lastCallbackVw!=view.width || lastCallbackVh!=view.height ||
            abs(view.scaleX-lastCallbackSx)>0.0005f || abs(view.scaleY-lastCallbackSy)>0.0005f) {
            lastCallbackVw=view.width; lastCallbackVh=view.height
            lastCallbackSx=view.scaleX; lastCallbackSy=view.scaleY
            onPresentation(view.scaleX,view.scaleY)
        }
    }

    override fun doFrame(time:Long) {
        if(cancelled) return
        val dt=if(last==0L) 1f/60f else min(.032f,(time-last)/1_000_000_000f)
        last=time
        // Substeps keep the spring stable on a missed frame and on 60/90/120 Hz displays.
        repeat(4) {
            val step=dt/4
            if(released) {
                // Release settle = the Control Center open spring (ω 15.2, ζ 0.78).
                vx+=((tw-w)*231f-vx*24f)*step; vy+=((th-h)*231f-vy*24f)*step
            } else {
                // Control Center numbers (ω 20, ζ 0.88): the frame follows the
                // finger with the same weight as a Control Center tile.
                vx+=((tw-w)*400f-vx*35f)*step; vy+=((th-h)*400f-vy*35f)*step
            }
            w+=vx*step; h+=vy*step
        }
        apply()
        val elapsed=if(released) (System.nanoTime()-releaseStarted)/1e9f else 0f
        if(abs(w-tw)+abs(h-th)+abs(vx)+abs(vy)<.6f || (released && elapsed>1.6f)) {
            w=tw; h=th; vx=0f; vy=0f; apply(); scheduled=false
            if(released) { cancel(); onSettled() }
        } else Choreographer.getInstance().postFrameCallback(this)
    }

    fun cancel() {
        Choreographer.getInstance().removeFrameCallback(this); scheduled=false; cancelled=true
        lastCallbackVw=-1; lastCallbackVh=-1; lastCallbackSx=Float.NaN; lastCallbackSy=Float.NaN
        view.scaleX=1f; view.scaleY=1f; view.pivotX=view.width/2f; view.pivotY=view.height/2f
        onPresentation(1f,1f)
    }
}
