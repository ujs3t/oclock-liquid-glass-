package com.oclock.liquidglass

import android.graphics.RectF
import android.view.Choreographer
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

/**
 * FLIP bounds: capture the current presentation, lay out once, then run the
 * neighbours into their new cells on one retargetable spring.
 *
 * The previous version was a fixed 220 ms `PathInterpolator` animator, which is
 * why moving icons under a resizing widget read as a linear slide rather than as
 * the Control Center settle. The spring below uses the Control Center panel's
 * own numbers (ω 15.2, ζ 0.78), so home edit gestures and the Control Center
 * share one feel. Pending bounds survive several MOVE events before a
 * traversal, and retargeting never snaps back to an old end.
 *
 * Optional [jellyStretch] enables velocity-coupled anisotropic squash/stretch
 * along the travel axis for the dragged item's live target-slot ghost.
 */
internal class HomeReflowMotion(
    private val omega: Float = 15.2f,
    private val zeta: Float = .78f,
    private val jellyStretch: Float = 0f,
    private val maxOvershoot: Float = 1.09f,
    private val onStep: ((View) -> Unit)? = null
) {
    private val pending=linkedMapOf<View,RectF>()
    private var tracks=emptyMap<View,RectF>()
    private var targets=emptyMap<View,RectF>()
    private val loc=IntArray(2)
    private var t=0f; private var v=0f; private var running=false; private var lastNs=0L
    val isRunning get()=running

    /**
     * Un-rotated window bounds: avoids allocating an IntArray per icon and ensures
     * edit-mode jiggle rotation (±2.25°) never shifts stationary icons by 1–3px into bogus springs.
     */
    private fun bounds(view:View): RectF {
        if (view.rotation != 0f) {
            val p = view.parent as? View
            if (p != null) {
                p.getLocationInWindow(loc)
                val lx = view.left + view.translationX + view.pivotX * (1f - view.scaleX) - p.scrollX
                val ty = view.top + view.translationY + view.pivotY * (1f - view.scaleY) - p.scrollY
                val x = loc[0] + lx
                val y = loc[1] + ty
                return RectF(x, y, x + view.width * view.scaleX, y + view.height * view.scaleY)
            }
        }
        view.getLocationInWindow(loc)
        return RectF(loc[0].toFloat(),loc[1].toFloat(),loc[0]+view.width*view.scaleX,loc[1]+view.height*view.scaleY)
    }
    private fun reset(view:View) {
        if (view.translationX != 0f) view.translationX=0f
        if (view.translationY != 0f) view.translationY=0f
        if (view.scaleX != 1f) view.scaleX=1f
        if (view.scaleY != 1f) view.scaleY=1f
        val px = view.width * 0.5f
        val py = view.height * 0.5f
        if (view.rotation == 0f) {
            if (view.pivotX != px) view.pivotX=px
            if (view.pivotY != py) view.pivotY=py
        }
        onStep?.invoke(view)
    }
    private fun present(progress:Float) {
        for((view,old) in tracks) {
            val target=targets[view] ?: continue
            if(view.width<=0 || view.height<=0) continue
            if(jellyStretch>0f) {
                val dx=target.centerX()-old.centerX()
                val dy=target.centerY()-old.centerY()
                val dist=hypot(dx.toDouble(),dy.toDouble()).toFloat()
                val ax=if(dist>1f) abs(dx)/dist else 0f
                val ay=if(dist>1f) abs(dy)/dist else 0f
                val clamped=progress.coerceIn(0f,1f)
                val over=(progress-1f).coerceAtLeast(0f)
                val env=sin(clamped*PI).toFloat().coerceIn(0f,1f)
                val stretch=(abs(v)*0.017f*env).coerceIn(0f,jellyStretch)
                // Soft rubbery rebound squash perpendicular to motion past 1.0.
                val landSquash=(over*0.42f).coerceIn(0f,0.08f)
                view.pivotX=view.width*0.5f; view.pivotY=view.height*0.5f
                view.translationX=-dx*(1f-progress)
                view.translationY=-dy*(1f-progress)
                view.scaleX=1f+stretch*(ax-ay*0.46f)+landSquash*(ay-ax*0.5f)
                view.scaleY=1f+stretch*(ay-ax*0.46f)+landSquash*(ax-ay*0.5f)
            } else {
                val sameSize = abs(old.width() - view.width) < 0.25f && abs(old.height() - view.height) < 0.25f
                if (!sameSize) {
                    view.pivotX=0f; view.pivotY=0f
                    view.scaleX=1f+(old.width()/view.width-1f)*(1f-progress)
                    view.scaleY=1f+(old.height()/view.height-1f)*(1f-progress)
                } else {
                    if (view.scaleX != 1f) view.scaleX=1f
                    if (view.scaleY != 1f) view.scaleY=1f
                }
                view.translationX=(old.left-target.left)*(1f-progress)
                view.translationY=(old.top-target.top)*(1f-progress)
            }
            onStep?.invoke(view)
        }
    }
    private fun integrate(dt:Float) {
        repeat(3) {
            val step=dt/3f
            val force=(1f-t)*(omega*omega)-v*(2f*zeta*omega)
            v+=force*step; t+=v*step
        }
        present(t.coerceIn(0f,maxOvershoot))
    }
    private fun settleIfDone(): Boolean {
        if(abs(1f-t)>=.0025f || abs(v)>=.015f) return false
        t=1f; v=0f; present(1f); running=false; lastNs=0L
        tracks.keys.forEach { reset(it) }; tracks=emptyMap()
        return true
    }
    /** Deterministic clock for the JVM contract test; production uses the Choreographer. */
    internal fun advanceForTest(seconds:Float) {
        if(!running) return
        var remaining=seconds.coerceAtLeast(0f)
        while(remaining>0f) {
            val step=minOf(remaining,1f/60f)
            integrate(step)
            remaining-=step
            if(settleIfDone()) return
        }
    }
    private val spring=object:Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos:Long) {
            if(!running) return
            val dt=if(lastNs==0L) 1f/60f else ((frameTimeNanos-lastNs)/1_000_000_000f).coerceIn(.004f,.032f)
            lastNs=frameTimeNanos
            integrate(dt)
            if(!settleIfDone()) Choreographer.getInstance().postFrameCallback(this)
        }
    }
    fun capture(views:List<View>) {
        for(view in views) if(view.width>0 && view.height>0 && view !in pending) pending[view]=bounds(view)
        stopSpring()
        tracks.keys.forEach { reset(it) }; tracks=emptyMap()
        views.forEach { reset(it) }
    }
    fun afterLayout() {
        if(pending.isEmpty()) return
        val starts=pending.toMap(); pending.clear()
        targets=starts.keys.filter { it.parent!=null && it.width>0 && it.height>0 }.associateWith { bounds(it) }
        tracks=starts.filter { (view,old) ->
            val target=targets[view]
            target!=null && abs(old.left-target.left)+abs(old.top-target.top)+abs(old.width()-target.width())+abs(old.height()-target.height())>.5f
        }
        if(tracks.isEmpty()) return
        // capture() recorded the bounds that are on screen right now, so the
        // fresh spring starts at 0 = current presentation, never at a stale end.
        t=0f; v=0f
        // Put the start state on screen immediately: the next frame is a spring
        // step, not a delayed jump from the finished layout.
        present(0f)
        running=true; lastNs=0L
        Choreographer.getInstance().postFrameCallback(spring)
    }
    private fun stopSpring() {
        if(running) Choreographer.getInstance().removeFrameCallback(spring)
        running=false; lastNs=0L; t=0f; v=0f
    }
    fun finish() {
        stopSpring()
        (tracks.keys+pending.keys).forEach { reset(it) }; tracks=emptyMap(); targets=emptyMap(); pending.clear()
    }
}
