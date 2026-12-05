package com.oclock.liquidglass

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.RectF
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.abs

/** FLIP bounds: capture current presentation, lay out once, then animate on RenderThread properties.
 * Pending bounds survive several MOVE events before a traversal. Retargeting never snaps to an old end.
 */
internal class HomeReflowMotion {
    private val pending=linkedMapOf<View,RectF>()
    private var animation: ValueAnimator?=null
    private var tracks=emptyMap<View,RectF>()
    val isRunning get()=animation?.isRunning==true
    private fun bounds(view:View): RectF {
        val location=IntArray(2); view.getLocationInWindow(location)
        return RectF(location[0].toFloat(),location[1].toFloat(),location[0]+view.width*view.scaleX,location[1]+view.height*view.scaleY)
    }
    private fun reset(view:View) {
        view.translationX=0f; view.translationY=0f; view.scaleX=1f; view.scaleY=1f
        view.pivotX=view.width/2f; view.pivotY=view.height/2f
    }
    fun capture(views:List<View>) {
        for(view in views) if(view.width>0 && view.height>0 && view !in pending) pending[view]=bounds(view)
        animation?.removeAllListeners(); animation?.removeAllUpdateListeners(); animation?.cancel(); animation=null
        tracks.keys.forEach { reset(it) }; tracks=emptyMap()
        views.forEach { reset(it) }
    }
    fun afterLayout() {
        if(pending.isEmpty()) return
        val starts=pending.toMap(); pending.clear()
        val targets=starts.keys.filter { it.parent!=null && it.width>0 && it.height>0 }.associateWith { bounds(it) }
        tracks=starts.filter { (view,old) ->
            val target=targets[view]
            target!=null && abs(old.left-target.left)+abs(old.top-target.top)+abs(old.width()-target.width())+abs(old.height()-target.height())>.5f
        }
        if(tracks.isEmpty()) return
        fun present(t:Float) {
            for((view,old) in tracks) {
                val target=targets.getValue(view)
                view.pivotX=0f; view.pivotY=0f
                view.translationX=(old.left-target.left)*(1-t)
                view.translationY=(old.top-target.top)*(1-t)
                view.scaleX=1f+(old.width()/view.width-1f)*(1-t)
                view.scaleY=1f+(old.height()/view.height-1f)*(1-t)
            }
        }
        present(0f)
        animation=ValueAnimator.ofFloat(0f,1f).apply {
            duration=220L; interpolator=PathInterpolator(.2f,.8f,.2f,1f)
            addUpdateListener { present(it.animatedValue as Float) }
            addListener(object: AnimatorListenerAdapter() {
                override fun onAnimationEnd(anim:Animator) { tracks.keys.forEach { reset(it) }; tracks=emptyMap(); animation=null }
            })
            start()
        }
    }
    fun finish() {
        animation?.removeAllListeners(); animation?.removeAllUpdateListeners(); animation?.cancel(); animation=null
        (tracks.keys+pending.keys).forEach { reset(it) }; tracks=emptyMap(); pending.clear()
    }
}
