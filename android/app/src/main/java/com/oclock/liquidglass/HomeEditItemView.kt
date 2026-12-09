package com.oclock.liquidglass

import android.content.Context
import android.graphics.*
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.hypot

/** Same remove badge / curved lower-right grip / direct drag vocabulary as Control Center. */
/** Finger-driven pull-open for a folder: start(), live progress, then commit with velocity. */
internal interface FolderDragCallbacks {
    fun onStart(): Boolean
    fun onProgress(dy: Float)
    fun onEnd(commit: Boolean, velocityY: Float = 0f)
}

internal class HomeEditItemView(context: Context, private val editing: () -> Boolean, private val widget: Boolean,
    private val beginResize: () -> Unit, private val resize: (Float, Float) -> Unit,
    private val endResize: (Boolean) -> Unit, private val remove: () -> Unit,
    private val dragOpen: FolderDragCallbacks? = null,
    private val isAppTile: Boolean = false) : FrameLayout(context) {
    private val d=resources.displayMetrics.density
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect=RectF()
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    private val longPressTimeoutMs=ViewConfiguration.getLongPressTimeout().toLong().coerceAtLeast(300L)
    private val editHoldDelayMs = 200L
    private var editTouchPager: HomeWorkspacePager? = null
    private fun registerEditTouch() {
        var ancestor = parent
        while (ancestor != null && ancestor !is HomeWorkspacePager) ancestor = ancestor.parent
        editTouchPager = ancestor as? HomeWorkspacePager
        editTouchPager?.registerEditTouch(this)
    }
    private fun clearEditTouch() {
        editTouchPager?.clearEditTouch(this)
        editTouchPager = null
    }
    private fun beginEditMove() {
        removeCallbacks(editDragHold)
        clearEditTouch()
        parent?.requestDisallowInterceptTouchEvent(true)
        dragging = performLongClick()
        if (!dragging) { cancelled = true; parent?.requestDisallowInterceptTouchEvent(false) }
    }
    private var x0=0f; private var y0=0f; private var downTimeMs=0L
    private var resizing=false; private var deleting=false; private var dragging=false; private var cancelled=false
    private val editDragHold = Runnable {
        if (editing() && !cancelled && !deleting && !resizing && !dragging && isAttachedToWindow) {
            beginEditMove()
        }
    }
    private var bodyAnimActive=false
    /** Direct jiggle-parameter slot cached per tile to avoid HashMap lookups every edit frame. */
    internal var jiggleEntryRef: Any? = null
    internal var jiggleEntryGen: Int = -1
    /** Suppresses the flattened 1-quad app sprite while live AGSL RenderEffect (menu goo) runs on the icon. */
    internal var suppressAppSprite: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    private val spriteInstanceId = if (isAppTile) nextSpriteId.incrementAndGet() else 0
    private var spriteVersion = 0
    private var lastSpriteKey: String? = null
    private var lastSpriteW = 0
    private var lastSpriteH = 0
    private var lastSpriteBw = 0
    private var lastSpriteBh = 0
    private var lastSpriteVer = -1
    private var lastSpriteLabelVis = -1
    private var lastSpriteLabelColor = 0
    private var spriteBakeScheduled = false
    internal var jigglePivotW = -1
    internal var jigglePivotH = -1
    internal val spritePadPx = kotlin.math.ceil(4f * d).toInt().coerceIn(2, 16)
    /** Invalidates the cached 1:1 flattened app tile sprite after icon/tint/label changes. */
    internal fun invalidateAppSprite() {
        if (!isAppTile) return
        spriteVersion++
        lastSpriteKey?.let { appSpriteCache.remove(it) }
        lastSpriteKey = null
        invalidate()
    }
    /** App tiles render as a single non-overlapping flattened quad, avoiding per-tile saveLayerAlpha FBOs during page swipe fades. */
    override fun hasOverlappingRendering(): Boolean = !isAppTile
    /** True while this tile is actively driving a vertical pull-to-open folder gesture. */
    val isPullingFolder: Boolean get() = pulling
    /** Exact local fingertip offset recorded on ACTION_DOWN so widget drags never jump toward the finger. */
    var lastDownX: Float = Float.NaN; private set
    var lastDownY: Float = Float.NaN; private set
    private var gripPulse=0f
    private var resizeBlockedVisual=false
    private var resizeCaption=""
    private var pullVelocity: VelocityTracker?=null
    /** Cancel any active/pending folder pull-open gesture so drag-move never collides with opening. */
    fun cancelPullOpen() {
        val wasPulling=pulling
        pulling=false
        pullVelocity?.recycle(); pullVelocity=null
        if(wasPulling) parent?.requestDisallowInterceptTouchEvent(false)
        if(wasPulling || bodyAnimActive || hasBodyTransform()) resetBodyMotion()
    }
    private fun hasBodyTransform(): Boolean {
        val tile = body() ?: return false
        return tile.scaleX != 1f || tile.scaleY != 1f || tile.translationX != 0f || tile.translationY != 0f
    }
    /** Called by the grid preview with the elastic size, e.g. "2 × 2". */
    fun setResizeCaption(value:String) {
        if(resizeCaption==value) return
        resizeCaption=value
        invalidate()
    }
    /** Tints the elastic resize frame softly warm while pushing against a full page/edge. */
    fun setResizeBlocked(value:Boolean) {
        if(resizeBlockedVisual==value) return
        resizeBlockedVisual=value
        invalidate()
    }
    init { clipChildren=false; clipToPadding=false; isClickable=true }
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if(event.actionMasked==MotionEvent.ACTION_DOWN) {
            lastDownX=event.x; lastDownY=event.y
        }
        return editing() || super.onInterceptTouchEvent(event)
    }
    private fun invalidateOverflow() {
        invalidate()
        (parent as? View)?.invalidate()
    }
    private fun withCenteredBody(action: (View) -> Unit) {
        val tile=body() ?: return
        if(tile.width>0 && tile.height>0) {
            tile.pivotX=tile.width*0.5f; tile.pivotY=tile.height*0.5f
            action(tile)
        } else {
            tile.post {
                if(tile.isAttachedToWindow && tile.width>0 && tile.height>0) {
                    tile.pivotX=tile.width*0.5f; tile.pivotY=tile.height*0.5f
                    action(tile)
                }
            }
        }
    }
    /** True when the inner icon tile or label carries an unfinished transform/opacity fade. */
    fun needsBodyRestore(): Boolean {
        if (bodyAnimActive) return true
        val tile = body()
        if (tile != null && (tile.alpha != 1f || tile.scaleX != 1f || tile.scaleY != 1f ||
                tile.translationX != 0f || tile.translationY != 0f)) return true
        val lbl = if (childCount > 1) getChildAt(1) else null
        return lbl != null && lbl.alpha != 1f
    }
    /** Reset any temporary rubber transform or opacity fade on the inner tile/card and label. */
    fun resetBodyMotion() {
        val it = body() ?: return
        val lbl = if (childCount > 1) getChildAt(1) else null
        val wasAnimated = bodyAnimActive
        val transformed = it.alpha != 1f || it.scaleX != 1f || it.scaleY != 1f ||
            it.translationX != 0f || it.translationY != 0f
        val lblDim = lbl != null && lbl.alpha != 1f
        if (!wasAnimated && !transformed && !lblDim) return
        bodyAnimActive = false
        if (wasAnimated || it.alpha != 1f) it.animate().setUpdateListener(null).cancel()
        if(it.width>0 && it.height>0) { it.pivotX=it.width*0.5f; it.pivotY=it.height*0.5f }
        it.alpha=1f
        it.scaleX=1f; it.scaleY=1f
        it.translationX=0f; it.translationY=0f
        if (lbl != null && (wasAnimated || lblDim)) {
            lbl.animate().cancel()
            lbl.alpha = 1f
        }
        invalidateOverflow()
    }
    /** Soft rubbery pop-in when the drag slot placeholder ghost first appears or re-emerges. */
    fun playGhostAppearBounce(fromScale: Float = 0.84f) {
        withCenteredBody { tile ->
            bodyAnimActive = true
            tile.animate().setUpdateListener(null).cancel()
            tile.scaleX=fromScale; tile.scaleY=fromScale
            tile.animate()
                .scaleX(1f).scaleY(1f)
                .setDuration(320L)
                .setInterpolator(OvershootInterpolator(2.15f))
                .setUpdateListener { invalidateOverflow() }
                .withEndAction {
                    bodyAnimActive = false
                    tile.animate().setUpdateListener(null)
                    invalidateOverflow()
                }.start()
        }
    }
    /** Smooth bloom restoring the target app icon when cancelling a newly previewed folder mid-drag. */
    fun playFolderCancelRestoreBounce(fromScale: Float = 0.62f) {
        val lbl = if (childCount > 1) getChildAt(1) else null
        if (lbl != null && lbl.visibility == View.VISIBLE) {
            lbl.animate().cancel()
            lbl.alpha = 0f
            lbl.animate().alpha(1f).setDuration(190L)
                .setInterpolator(DecelerateInterpolator(1.5f))
                .withEndAction { lbl.alpha = 1f }.start()
        }
        withCenteredBody { tile ->
            bodyAnimActive = true
            tile.animate().setUpdateListener(null).cancel()
            tile.translationX = 0f; tile.translationY = 0f
            tile.scaleX = (fromScale + 0.02f).coerceIn(0.45f, 0.95f)
            tile.scaleY = (fromScale - 0.02f).coerceIn(0.45f, 0.95f)
            tile.alpha = 0.72f
            tile.animate()
                .scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(290L)
                .setInterpolator(OvershootInterpolator(1.75f))
                .setUpdateListener { invalidateOverflow() }
                .withEndAction {
                    tile.alpha = 1f
                    bodyAnimActive = false
                    tile.animate().setUpdateListener(null)
                    invalidateOverflow()
                }.start()
        }
    }
    /** Gentle exhale recoil when a dragged app pulls back out of an existing folder preview. */
    fun playFolderCancelReleaseBounce() {
        withCenteredBody { tile ->
            bodyAnimActive = true
            tile.animate().setUpdateListener(null).cancel()
            tile.translationX = 0f; tile.translationY = 0f
            tile.scaleX = 1.10f; tile.scaleY = 1.07f
            tile.animate()
                .scaleX(1f).scaleY(1f)
                .setDuration(260L)
                .setInterpolator(OvershootInterpolator(1.55f))
                .setUpdateListener { invalidateOverflow() }
                .withEndAction {
                    bodyAnimActive = false
                    tile.animate().setUpdateListener(null)
                    invalidateOverflow()
                }.start()
        }
    }
    /** Prepare the inner body at frame-0 for a soft liquid-glass drop cushion (no 1-frame flash). */
    fun prepareDropSettleBody(startScaleX: Float, startScaleY: Float, nudgeX: Float, nudgeY: Float): View? {
        val tile=body() ?: return null
        if (bodyAnimActive) {
            bodyAnimActive = false
            tile.animate().setUpdateListener(null).cancel()
        }
        if(tile.width>0 && tile.height>0) {
            tile.pivotX=tile.width*0.5f; tile.pivotY=tile.height*0.5f
        }
        tile.scaleX=startScaleX; tile.scaleY=startScaleY
        tile.translationX=nudgeX; tile.translationY=nudgeY
        invalidateOverflow()
        return tile
    }
    /** Invalidate both this wrapper and its parent so elastic unclipped overshoots never smear. */
    fun notifyBodyOverflow() = invalidateOverflow()
    /** Elastic liquid-glass hover bloom when dragging an app over a folder or grouping candidate. */
    fun setDropTargetExpanded(expanded: Boolean) {
        withCenteredBody { tile ->
            bodyAnimActive = true
            tile.animate().setUpdateListener(null).cancel()
            val target=if(expanded) 1.18f else 1f
            val duration=if(expanded) 260L else 250L
            val interp=OvershootInterpolator(if(expanded) 1.90f else 1.45f)
            tile.animate()
                .scaleX(target).scaleY(target)
                .setDuration(duration)
                .setInterpolator(interp)
                .setUpdateListener { invalidateOverflow() }
                .withEndAction {
                    bodyAnimActive = false
                    tile.animate().setUpdateListener(null)
                    invalidateOverflow()
                }.start()
        }
    }
    /** Lock-screen-style anisotropic jelly gulp played when a dropped app merges into this folder. */
    fun playFolderAbsorbBounce() {
        withCenteredBody { tile ->
            bodyAnimActive = true
            tile.animate().setUpdateListener(null).cancel()
            tile.translationX=0f; tile.translationY=0f
            tile.animate()
                .scaleX(1.20f).scaleY(1.12f)
                .setDuration(90L)
                .setInterpolator(DecelerateInterpolator(1.4f))
                .setUpdateListener { invalidateOverflow() }
                .withEndAction {
                    tile.animate()
                        .scaleX(0.92f).scaleY(1.06f)
                        .setDuration(105L)
                        .setInterpolator(DecelerateInterpolator(1.2f))
                        .setUpdateListener { invalidateOverflow() }
                        .withEndAction {
                            tile.animate()
                                .scaleX(1f).scaleY(1f)
                                .setDuration(340L)
                                .setInterpolator(OvershootInterpolator(2.05f))
                                .setUpdateListener { invalidateOverflow() }
                                .withEndAction {
                                    bodyAnimActive = false
                                    tile.animate().setUpdateListener(null)
                                    invalidateOverflow()
                                }.start()
                        }.start()
                }.start()
        }
    }
    /** Ensure the folder icon tile is cleanly settled at rest after close without replaying a press squish. */
    fun playFolderLandBounce() {
        resetBodyMotion()
    }
    /** @return true when the pull-open owns this gesture. */
    private fun handlePullOpen(event: MotionEvent): Boolean {
        val callback=dragOpen ?: return false
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0=event.rawX; y0=event.rawY; downTimeMs=event.eventTime; pulling=false
                pullVelocity?.recycle(); pullVelocity=VelocityTracker.obtain()
                addRawVelocity(event)
                // Tactile press feedback: the folder tile visibly squishes under
                // the finger like liquid glass before the window emerges.
                body()?.let {
                    bodyAnimActive = true
                    it.animate().cancel()
                    it.animate().scaleX(.89f).scaleY(.89f).translationY(1.2f*d)
                        .setDuration(110L).setInterpolator(DecelerateInterpolator(1.6f))
                        .withEndAction { bodyAnimActive = false }.start()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                addRawVelocity(event)
                val dx=event.rawX-x0; val dy=event.rawY-y0
                val heldMs=(event.eventTime-downTimeMs).coerceAtLeast(0L)
                val pullWindowMs=(longPressTimeoutMs*0.58f).toLong().coerceAtLeast(180L)
                val pullThreshold=maxOf(slop*1.45f,14f*d)
                if(!pulling) {
                    // Micro rubber follow under the fingertip while deciding tap vs pull vs long-press.
                    if(heldMs<pullWindowMs) {
                        body()?.let {
                            val clamp=5f*d
                            it.translationX=(dx*.14f).coerceIn(-clamp,clamp)
                            it.translationY=(dy*.14f+1.2f*d).coerceIn(-clamp,clamp)
                        }
                    }
                    // Require a deliberate, brisk vertical swipe BEFORE long-press hold commitment;
                    // holding steady or nudging diagonally belongs strictly to long-press/move.
                    if(heldMs<pullWindowMs && abs(dy)>pullThreshold && abs(dy)>abs(dx)*1.35f) {
                        if(callback.onStart()) {
                            pulling=true
                            // Immediately cancel Android's pending CheckForLongPress so pausing
                            // mid-pull can NEVER enter edit/drag mode over the opening folder.
                            cancelLongPress()
                            isPressed=false
                            body()?.let {
                                bodyAnimActive = true
                                it.animate().cancel()
                                it.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                                    .setDuration(120L).withEndAction { bodyAnimActive = false }.start()
                            }
                            parent?.requestDisallowInterceptTouchEvent(true)
                            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        }
                    }
                }
                if(pulling) { callback.onProgress(dy); return true }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                addRawVelocity(event)
                pullVelocity?.computeCurrentVelocity(1000)
                val vy=pullVelocity?.yVelocity ?: 0f
                pullVelocity?.recycle(); pullVelocity=null
                if(pulling) {
                    pulling=false
                    callback.onEnd(event.actionMasked==MotionEvent.ACTION_UP, vy)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                body()?.let {
                    bodyAnimActive = true
                    it.animate().cancel()
                    it.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                        .setDuration(290L).setInterpolator(OvershootInterpolator(2.3f))
                        .withEndAction { bodyAnimActive = false }.start()
                }
            }
        }
        return false
    }
    private fun addRawVelocity(event: MotionEvent) {
        val vt=pullVelocity ?: return
        val copy=MotionEvent.obtain(event)
        copy.offsetLocation(event.rawX-event.x, event.rawY-event.y)
        vt.addMovement(copy)
        copy.recycle()
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if(event.actionMasked==MotionEvent.ACTION_DOWN) {
            lastDownX=event.x; lastDownY=event.y
        }
        if(!editing()) return if(handlePullOpen(event)) true else super.onTouchEvent(event)
        // If edit mode began while a folder touch/pull was in flight, discard pull state cleanly.
        if(pulling || pullVelocity!=null) cancelPullOpen()
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0=event.rawX; y0=event.rawY; dragging=false; cancelled=false
                deleting=event.x<36*d && event.y<36*d
                val gripZone=minOf(72*d,maxOf(48*d,minOf(width,height)*0.44f))
                resizing=widget && !deleting && event.x>=width-gripZone && event.y>=height-gripZone
                removeCallbacks(editDragHold)
                // The pager sees the speed first; a quick horizontal flick pages,
                // while a slow move or a short stationary hold starts this tile drag.
                clearEditTouch()
                if (resizing || deleting) parent?.requestDisallowInterceptTouchEvent(true)
                else {
                    registerEditTouch()
                    postDelayed(editDragHold, editHoldDelayMs)
                }
                if(resizing) {
                    gripPulse=1f
                    resizeBlockedVisual=false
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
                else if(!deleting && !dragging && (abs(dx)>maxOf(slop * 1.1f, 10f*d) || abs(dy)>maxOf(slop * 1.1f, 10f*d))) {
                    beginEditMove()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(editDragHold)
                clearEditTouch()
                val commit=event.actionMasked==MotionEvent.ACTION_UP && !cancelled
                if(resizing) {
                    resizing=false; gripPulse=0f; resizeBlockedVisual=false; resizeCaption=""; invalidate()
                    endResize(commit)
                    if(commit) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                else if(commit && !dragging) { if(deleting) remove() else performClick() }
                deleting=false; dragging=false; cancelled=false; lastSteps=0; parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(editDragHold)
                clearEditTouch()
                cancelled=true
                if(resizing) { resizing=false; gripPulse=0f; resizeBlockedVisual=false; resizeCaption=""; invalidate(); endResize(false) }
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
     * Elastic "no space left" feedback: the card nudges out along the blocked resize
     * axis, recoils inward with a subtle squash, and springs back to rest so the user
     * immediately feels and sees that there is no room to enlarge.
     */
    fun bounceBlocked(dirX: Float = 1f, dirY: Float = 0f) {
        val now=System.currentTimeMillis()
        if(now-blockedAt<240L) return
        blockedAt=now
        val haptic=if(Build.VERSION.SDK_INT>=30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.CLOCK_TICK
        performHapticFeedback(haptic)
        val card=body() ?: return
        val len=hypot(dirX.toDouble(),dirY.toDouble()).toFloat()
        val nx=if(len>0.01f) dirX/len else 1f
        val ny=if(len>0.01f) dirY/len else 0f
        bodyAnimActive = true
        card.animate().cancel()
        card.animate()
            .scaleX(1f+0.055f*nx-0.022f*ny)
            .scaleY(1f+0.055f*ny-0.022f*nx)
            .translationX(nx*5.5f*d)
            .translationY(ny*5.5f*d)
            .setDuration(75L)
            .setInterpolator(DecelerateInterpolator(1.4f))
            .withEndAction {
                card.animate()
                    .scaleX(1f-0.032f*nx+0.012f*ny)
                    .scaleY(1f-0.032f*ny+0.012f*nx)
                    .translationX(-nx*3.5f*d)
                    .translationY(-ny*3.5f*d)
                    .setDuration(90L)
                    .withEndAction {
                        card.animate()
                            .scaleX(1f).scaleY(1f)
                            .translationX(0f).translationY(0f)
                            .setDuration(290L)
                            .setInterpolator(OvershootInterpolator(2.8f))
                            .withEndAction { bodyAnimActive = false }
                            .start()
                    }.start()
            }.start()
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(editDragHold)
        clearEditTouch()
        pullVelocity?.recycle(); pullVelocity=null
        super.onDetachedFromWindow()
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    /**
     * Draw a 1:1 native-resolution flattened bitmap of this static 1x1 app tile
     * (matte tile + glyph + colorFilter + innerLight + shadowed label) in one unclipped
     * textured quad, eliminating rotated analytic RRect outline clips, LinearGradient
     * shader switches, inner-light transparent overdraw, and blurred TextView shadow churn
     * across 24–60 rotated edit-mode icons.
     */
    private fun drawCachedAppSprite(canvas: Canvas): Boolean {
        if (!isAppTile || suppressAppSprite || bodyAnimActive || !canvas.isHardwareAccelerated) return false
        val w = width
        val h = height
        if (w <= 4 || h <= 4 || w > 512 || h > 512) return false
        val tile = body() as? android.view.ViewGroup ?: return false
        val bw = tile.width
        val bh = tile.height
        if (bw <= 0 || bh <= 0) return false
        if (tile.scaleX != 1f || tile.scaleY != 1f || tile.translationX != 0f || tile.translationY != 0f ||
            tile.alpha != 1f || tile.rotation != 0f) return false
        val iv = if (tile.childCount > 0) tile.getChildAt(0) as? android.widget.ImageView else null
        if (iv != null && iv.drawable == null) return false
        val label = if (childCount > 1) getChildAt(1) as? android.widget.TextView else null
        val labelVis = label?.visibility ?: GONE
        if (label != null && labelVis == VISIBLE && (label.width <= 0 || label.height <= 0)) return false
        val labelColor = label?.currentTextColor ?: 0
        val key = resolveSpriteKey(w, h, bw, bh, spriteVersion, labelVis, labelColor)
        val existing = appSpriteCache.get(key)
        if (existing != null && !existing.isRecycled) {
            canvas.drawBitmap(existing, -spritePadPx.toFloat(), -spritePadPx.toFloat(), badgePaint)
            return true
        }
        val frameMs = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
        if (frameMs != lastBakeFrameMs) {
            lastBakeFrameMs = frameMs
            bakesThisFrame = 0
        }
        if (bakesThisFrame >= interactiveBakeLimit) {
            if (!spriteBakeScheduled && isAttachedToWindow) {
                spriteBakeScheduled = true
                postOnAnimation {
                    spriteBakeScheduled = false
                    if (isAttachedToWindow && isShown) invalidate()
                }
            }
            return false
        }
        bakesThisFrame++
        val baked = bakeAppSprite(w, h) ?: return false
        appSpriteCache.put(key, baked)
        canvas.drawBitmap(baked, -spritePadPx.toFloat(), -spritePadPx.toFloat(), badgePaint)
        return true
    }

    /** True when the tile draws edit-mode overlay chrome (delete badge / resize grip) over its body sprite. */
    internal fun hasEditOverlayChrome(): Boolean = editing()

    /** Return already-baked 1:1 native app sprite without allocating, for instant drag shadows. */
    internal fun cachedAppSpriteIfReady(): Bitmap? {
        if (!isAppTile || suppressAppSprite || bodyAnimActive || width <= 4 || height <= 4) return null
        val tile = body() as? android.view.ViewGroup ?: return null
        val bw = tile.width; val bh = tile.height
        if (bw <= 0 || bh <= 0) return null
        val label = if (childCount > 1) getChildAt(1) as? android.widget.TextView else null
        val key = resolveSpriteKey(
            width, height, bw, bh, spriteVersion,
            label?.visibility ?: GONE, label?.currentTextColor ?: 0
        )
        return appSpriteCache.get(key)?.takeIf { !it.isRecycled }
    }

    /** Gently pre-bake this app tile's 1:1 sprite on an idle frame; returns true if a bake ran. */
    internal fun prebakeAppSpriteIfNeeded(): Boolean {
        if (!isAppTile || suppressAppSprite || bodyAnimActive || width <= 4 || height <= 4 || width > 512 || height > 512) return false
        val tile = body() as? android.view.ViewGroup ?: return false
        val bw = tile.width; val bh = tile.height
        if (bw <= 0 || bh <= 0) return false
        if (tile.scaleX != 1f || tile.scaleY != 1f || tile.translationX != 0f || tile.translationY != 0f ||
            tile.alpha != 1f || tile.rotation != 0f) return false
        val iv = if (tile.childCount > 0) tile.getChildAt(0) as? android.widget.ImageView else null
        if (iv != null && iv.drawable == null) return false
        val label = if (childCount > 1) getChildAt(1) as? android.widget.TextView else null
        val labelVis = label?.visibility ?: GONE
        if (label != null && labelVis == VISIBLE && (label.width <= 0 || label.height <= 0)) return false
        val key = resolveSpriteKey(width, height, bw, bh, spriteVersion, labelVis, label?.currentTextColor ?: 0)
        if (appSpriteCache.get(key)?.takeIf { !it.isRecycled } != null) return false
        val baked = bakeAppSprite(width, height) ?: return false
        appSpriteCache.put(key, baked)
        return true
    }

    private fun resolveSpriteKey(
        w: Int, h: Int, bw: Int, bh: Int, ver: Int, labelVis: Int, labelColor: Int
    ): String {
        val prev = lastSpriteKey
        if (prev != null && w == lastSpriteW && h == lastSpriteH && bw == lastSpriteBw &&
            bh == lastSpriteBh && ver == lastSpriteVer && labelVis == lastSpriteLabelVis &&
            labelColor == lastSpriteLabelColor) {
            return prev
        }
        if (prev != null) appSpriteCache.remove(prev)
        lastSpriteW = w; lastSpriteH = h; lastSpriteBw = bw; lastSpriteBh = bh
        lastSpriteVer = ver; lastSpriteLabelVis = labelVis; lastSpriteLabelColor = labelColor
        val next = "$spriteInstanceId:$ver:${w}x${h}:${bw}x${bh}:$labelVis:$labelColor"
        lastSpriteKey = next
        return next
    }

    internal fun bakeAppSpriteForTest(): Bitmap? {
        if (!isAppTile || width <= 4 || height <= 4) return null
        val tile = body() as? android.view.ViewGroup ?: return null
        val label = if (childCount > 1) getChildAt(1) as? android.widget.TextView else null
        val key = resolveSpriteKey(
            width, height, tile.width, tile.height, spriteVersion,
            label?.visibility ?: GONE, label?.currentTextColor ?: 0
        )
        appSpriteCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        return bakeAppSprite(width, height)?.also { appSpriteCache.put(key, it) }
    }

    private fun bakeAppSprite(w: Int, h: Int): Bitmap? {
        val pad = spritePadPx
        return runCatching {
            val bmp = Bitmap.createBitmap(w + pad * 2, h + pad * 2, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.translate(pad.toFloat(), pad.toFloat())
            super.dispatchDraw(c)
            bmp.prepareToDraw()
            bmp
        }.getOrNull()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!drawCachedAppSprite(canvas)) {
            super.dispatchDraw(canvas)
        }
        if(!editing()) return
        // Cached shared delete badge sprite (identical visual to circle + minus capsule,
        // avoiding 2 AA vector paths per icon × 60 rotated items every jiggle frame on Mali GPUs).
        val badge = sharedDeleteBadge(d)
        val pad = 3f * d
        canvas.drawBitmap(badge, pad, pad, badgePaint)
        if(widget) {
            // Borderless editing with zero red/white radial halo: clean crisp white
            // curved corner grabber + contact dot, subtle width press feedback & caption pill.
            paint.style=Paint.Style.STROKE; paint.strokeWidth=(if(gripPulse>0f) 5.0f else 4.2f)*d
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
                paint.typeface=boldCaptionTypeface
                val tw=paint.measureText(label)
                val padPx=10*d; val pillW=tw+padPx*2; val pillH=25*d
                val cx=width/2f; val top=10*d
                paint.style=Paint.Style.FILL; paint.color=0xb8101820.toInt()
                rect.set(cx-pillW/2,top,cx+pillW/2,top+pillH)
                canvas.drawRoundRect(rect,pillH/2,pillH/2,paint)
                paint.style=Paint.Style.FILL; paint.color=Color.WHITE
                canvas.drawText(label,cx,top+pillH*.69f,paint)
                paint.typeface=null
            }
        }
    }

    companion object {
        private val boldCaptionTypeface: Typeface by lazy { Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
        private var cachedBadgeDensity = 0f
        private var cachedBadgeBmp: android.graphics.Bitmap? = null
        private val badgePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val nextSpriteId = java.util.concurrent.atomic.AtomicInteger(0)
        internal const val MAX_SPRITE_BAKES_PER_FRAME = 4
        internal var interactiveBakeLimit: Int = MAX_SPRITE_BAKES_PER_FRAME
        private var lastBakeFrameMs = Long.MIN_VALUE
        private var bakesThisFrame = 0
        private val appSpriteCache = object : android.util.LruCache<String, Bitmap>(
            ((Runtime.getRuntime().maxMemory() / 16L).coerceIn(6L * 1024L * 1024L, 18L * 1024L * 1024L)).toInt()
        ) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
        }
        internal fun clearAppSpriteCache() {
            appSpriteCache.evictAll()
        }
        internal fun cachedAppSpriteCount(): Int = appSpriteCache.snapshot().size

        internal fun sharedDeleteBadge(density: Float): android.graphics.Bitmap {
            val existing = cachedBadgeBmp
            if (existing != null && !existing.isRecycled && cachedBadgeDensity == density) return existing
            val d = density.coerceAtLeast(1f)
            val br = 11f * d
            val margin = 1f * d
            val size = ((br + margin) * 2f + 0.99f).toInt().coerceAtLeast(8)
            val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val center = br + margin
            p.style = Paint.Style.FILL
            p.color = 0xe6e2e8f0.toInt()
            c.drawCircle(center, center, br, p)
            p.color = 0xff181c24.toInt()
            c.drawRoundRect(center - 5f * d, center - 1.3f * d, center + 5f * d, center + 1.3f * d, 2f * d, 2f * d, p)
            cachedBadgeBmp = bmp
            cachedBadgeDensity = density
            return bmp
        }
    }
}
