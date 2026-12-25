package com.oclock.liquidglass

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.appwidget.AppWidgetHostView
import android.content.ClipData
import android.content.Context
import android.graphics.*
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.*
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.util.Locale
import kotlin.math.roundToInt

/** Native home workspace, not a mock grid: real apps, persistent drops and real AppWidgetHost children. */
internal class LauncherHomeView(context: Context, private val controller: LauncherController,
    private val backdrop: LiquidGlassShaders.BackdropState, private val perf: PerfMonitor, private val shell: View,
    private val customize: () -> Unit, private val lock: () -> Unit, private val music: () -> Pair<String, Boolean>,
    private val toggleMusic: () -> Unit, private val notify: (String) -> Unit,
    private val previewBanner: (() -> Unit)? = null) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private fun dp(n: Int) = (n * d).roundToInt()
    private var topSafe = 0; private var bottomSafe = 0; private var ink = Color.WHITE
    private var editing = false; private var active = false; private var dragId: String? = null
    private var resizeSession: HomeEditSession? = null
    private val reflowMotion=HomeReflowMotion()
    /** Dedicated rubbery spring with velocity-coupled jelly stretch for the drag target-slot ghost. */
    private val dragGhostMotion=HomeReflowMotion(omega=12.6f,zeta=.60f,jellyStretch=.14f,maxOvershoot=1.14f) {
        val body = (it as? ViewGroup)?.getChildAt(0)
        if (body !is HomeSurfaceFrame) refreshMaterial(it)
        (it.parent as? View)?.invalidate()
    }
    private var resizeSpring: HomeResizeSpring?=null
    private var resizeTargetView: HomeEditItemView?=null
    private var resizeTargetItem: HomeItem?=null
    private var resizeDelta=0f to 0f
    private var resizeBlocked=false
    private var resizeBlockedSeq=0
    private var resizeEngaged=false
    private var lastBlurFraction=0f
    private var pendingResizeCommit: List<HomeItem>?=null
    private var glassOverlay: FrameLayout?=null
    private var closingMenuOverlay: FrameLayout? = null
    /** Currently pressed anchor tile & inner icon view deformed in lockstep with [MenuDragPanel.morphProgress]. */
    private var activeMenuAnchor: View?=null
    private var activeMenuAnchorTile: View?=null
    /** Notifies the unlocked top iOS notification banner whenever content behind it changes. */
    var onBannerBackdropDirty: ((settled: Boolean) -> Unit)? = null
    // Reusable zero-allocation double-buffered top-band capture for live notification banner refraction
    // (avoids Skia RenderThread texture race conditions on Android 13–15 Vulkan/GLES).
    private val bannerLiveBmps = arrayOfNulls<Bitmap>(2)
    private val bannerLiveCanvases = arrayOfNulls<Canvas>(2)
    private var bannerLiveSlot = 0
    private var bannerWallCache: Bitmap? = null
    private var bannerWallSrcRef: Bitmap? = null
    private var bannerWallSrcGen: Int = Int.MIN_VALUE
    private var bannerWallKey: String = ""
    private var bannerPixels: IntArray? = null
    private var bannerScratch: IntArray? = null
    // Reused compact CPU buffers for the synchronous folder/menu backdrop snapshot.
    // Every capture fully overwrites the active pixel range before using these arrays.
    private var folderBlurPixels: IntArray? = null
    private var folderBlurScratch: IntArray? = null
    private val bannerFilterPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bannerWallMatrix = Matrix()
    /** Reusable lookup map + precomputed per-item oscillation table for zero-alloc edit-mode jiggle. */
    private val jiggleItemsById = HashMap<String, HomeItem>(48)
    private class JiggleEntry(
        val id: String,
        val dir: Float,
        val phase: Float,
        val freqRad: Float,
        val amp: Float
    )
    private val jiggleParamsById = HashMap<String, JiggleEntry>(48)
    private var jiggleParamsDirty = true
    private var jiggleParamsGen = 0
    /** Reusable O(1) item lookup and layout-revision guards to avoid O(N²) scans on edit toggle & swipes. */
    private val layoutItemsById = HashMap<String, HomeItem>(64)
    private var layoutRevision = 1
    private var pagesCleanRevision = -1
    private var lastPopulatedItemCount = -1
    private var cellsDirty = true
    private var lastCellsPageW = -1
    private var lastCellsPageH = -1
    private var prewarmDirty = true
    /** Floating miniature pill shown ONLY while the user actively records a Home perf trace. */
    private val perfRecChip = TextView(context)
    private var perfSheetUpdater: ((PerfMonitor.SummarySnapshot) -> Unit)? = null
    internal val isPerfSheetOpen: Boolean get() = perfSheetUpdater != null && glassOverlay != null
    private var perfTouchDownMs = 0L
    private var perfTouchDownX = 0f
    private var perfTouchDownY = 0f
    private var perfSwipeStartPage = 0
    private var perfSwipeStartMs = 0L
    /** Reused unlocked Home settings sheet host so forward/back transitions never rebuild glass shaders. */
    private var activeSettingsSheet: SettingsSheetHost?=null
    /** Single Choreographer driver for iPhone-style alternating jiggle on visible tiles in edit mode. */
    private var jiggleRunning = false
    private var jiggleStartNs = 0L
    private val jiggleCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!jiggleRunning) return
            if (!shouldJiggle()) {
                stopJiggleLoop(animateReset = false)
                return
            }
            if (jiggleStartNs == 0L) jiggleStartNs = frameTimeNanos
            val elapsedSec = ((frameTimeNanos - jiggleStartNs) / 1_000_000_000f).coerceAtLeast(0f)
            applyJiggleFrame(elapsedSec)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
    private class SettingsSheetHost(
        val overlay: FrameLayout,
        val panel: SettingsGlassSheetCard,
        val grabberWrap: View,
        val header: View,
        val headerDivider: View,
        val titleView: TextView,
        val backSlot: FrameLayout,
        var backAction: (() -> Unit)?,
        val bodySlot: FrameLayout,
        var currentBody: LinearLayout,
        val maxSheetH: Int,
        val dens: Float,
        var targetH: Int,
        var heightAnim: ValueAnimator? = null,
        val cachedGlass: ArrayList<View> = ArrayList(12),
        var glassDirty: Boolean = true
    ) {
        // Choreographer damped-spring state matching lock-screen EditorSheetView 1:1
        // (open: omega=23.5/zeta=0.86, close: omega=26.0/zeta=0.94, morph: omega=22.0/zeta=0.87).
        var sheetSlideY: Float = 0f
        var velSlideY: Float = 0f
        var targetSlideY: Float = 0f
        var sheetScale: Float = 1f
        var velScale: Float = 0f
        var targetScale: Float = 1f
        var morphTopPx: Float = (maxSheetH - targetH).coerceAtLeast(0).toFloat()
        var velMorphTop: Float = 0f
        var targetMorphTop: Float = morphTopPx
        var lastOutlineMorphTop: Float = -1f
        var isClosing: Boolean = false
        var isDragging: Boolean = false
        var scrimAlpha: Int = 0
        var scrimAnim: ValueAnimator? = null
        var onClosed: (() -> Unit)? = null
        private var springRunning: Boolean = false
        private var lastFrameNs: Long = 0L

        private val springCallback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!springRunning) return
                val dt = if (lastFrameNs == 0L) 1f / 60f
                else ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceIn(1f / 240f, 1f / 30f)
                lastFrameNs = frameTimeNanos

                val omegaSlide = if (isClosing) 26.0f else 23.5f
                val zetaSlide = if (isClosing) 0.94f else 0.86f
                val axSlide = -omegaSlide * omegaSlide * (sheetSlideY - targetSlideY) - 2f * zetaSlide * omegaSlide * velSlideY
                velSlideY += axSlide * dt
                sheetSlideY += velSlideY * dt

                val omegaScale = if (isClosing) 24.0f else 22.0f
                val zetaScale = 0.88f
                val axScale = -omegaScale * omegaScale * (sheetScale - targetScale) - 2f * zetaScale * omegaScale * velScale
                velScale += axScale * dt
                sheetScale += velScale * dt

                val omegaMorph = 22.0f
                val zetaMorph = 0.87f
                val axMorph = -omegaMorph * omegaMorph * (morphTopPx - targetMorphTop) - 2f * zetaMorph * omegaMorph * velMorphTop
                velMorphTop += axMorph * dt
                morphTopPx += velMorphTop * dt

                applyVisualState()

                if (isClosing) {
                    val visH = currentVisibleHeight()
                    val offscreen = sheetSlideY >= maxOf(120f * dens, visH * 0.72f) || panel.alpha <= 0.03f
                    if (offscreen) {
                        stopSpring()
                        val cb = onClosed
                        onClosed = null
                        cb?.invoke()
                        return
                    }
                    Choreographer.getInstance().postFrameCallback(this)
                    return
                }

                val settledSlide = kotlin.math.abs(sheetSlideY - targetSlideY) < 0.35f && kotlin.math.abs(velSlideY) < 8f
                val settledScale = kotlin.math.abs(sheetScale - targetScale) < 0.0005f && kotlin.math.abs(velScale) < 0.01f
                val settledMorph = kotlin.math.abs(morphTopPx - targetMorphTop) < 0.35f && kotlin.math.abs(velMorphTop) < 8f
                if (settledSlide && settledScale && settledMorph) {
                    sheetSlideY = targetSlideY; velSlideY = 0f
                    sheetScale = targetScale; velScale = 0f
                    morphTopPx = targetMorphTop; velMorphTop = 0f
                    stopSpring()
                    applyVisualState()
                    glassDirty = true
                    syncGlass()
                } else {
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
        }

        fun currentVisibleHeight(): Float {
            val totalH = (panel.height.takeIf { it > 0 } ?: maxSheetH).toFloat()
            return (totalH - morphTopPx).coerceAtLeast(180f * dens)
        }

        fun ensureSpringRunning() {
            if (springRunning) return
            springRunning = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(springCallback)
        }

        fun stopSpring() {
            springRunning = false
            lastFrameNs = 0L
            Choreographer.getInstance().removeFrameCallback(springCallback)
        }

        fun dispose() {
            stopSpring()
            scrimAnim?.cancel()
            scrimAnim = null
            heightAnim?.cancel()
            heightAnim = null
            onClosed = null
        }

        fun animateScrimTo(targetAlpha: Int, durationMs: Long) {
            scrimAnim?.cancel()
            val clamped = targetAlpha.coerceIn(0, 255)
            if (scrimAlpha == clamped) return
            scrimAnim = ValueAnimator.ofInt(scrimAlpha, clamped).apply {
                duration = durationMs
                interpolator = android.view.animation.DecelerateInterpolator(1.4f)
                addUpdateListener { anim ->
                    scrimAlpha = anim.animatedValue as Int
                    overlay.setBackgroundColor(Color.argb(scrimAlpha, 0, 0, 0))
                }
                start()
            }
        }

        fun setScrimImmediate(alpha: Int) {
            scrimAnim?.cancel()
            scrimAlpha = alpha.coerceIn(0, 255)
            overlay.setBackgroundColor(Color.argb(scrimAlpha, 0, 0, 0))
        }

        fun applyVisualState() {
            val clampedTop = morphTopPx.coerceIn(0f, maxOf(0f, (maxSheetH - (200f * dens).roundToInt()).toFloat()))
            panel.topInsetPx = clampedTop
            if (lastOutlineMorphTop < 0f || kotlin.math.abs(clampedTop - lastOutlineMorphTop) >= 0.5f) {
                lastOutlineMorphTop = clampedTop
                panel.invalidateOutline()
                panel.invalidate()
            }
            grabberWrap.translationY = clampedTop
            header.translationY = clampedTop
            headerDivider.translationY = clampedTop
            bodySlot.translationY = clampedTop

            val pw = (panel.width.takeIf { it > 0 } ?: overlay.width.takeIf { it > 0 } ?: (360f * dens).roundToInt()).toFloat()
            val ph = (panel.height.takeIf { it > 0 } ?: maxSheetH).toFloat()
            panel.pivotX = pw * 0.5f
            panel.pivotY = ph
            panel.translationY = sheetSlideY
            panel.scaleX = sheetScale
            panel.scaleY = sheetScale

            val visH = currentVisibleHeight()
            val slideFade = (1f - (sheetSlideY / (visH * 0.78f)).coerceIn(0f, 1f)).let { it * it }
            panel.alpha = if (isClosing || sheetSlideY > 0.5f) slideFade else 1f
            syncGlass()
        }

        fun setTargetHeight(newTargetH: Int, animate: Boolean) {
            targetH = newTargetH.coerceAtMost(maxSheetH)
            val newTop = (maxSheetH - targetH).coerceAtLeast(0).toFloat()
            targetMorphTop = newTop
            val padBot = newTop.roundToInt()
            if (bodySlot.paddingBottom != padBot) bodySlot.setPadding(0, 0, 0, padBot)
            if (animate) {
                ensureSpringRunning()
            } else {
                morphTopPx = newTop
                velMorphTop = 0f
                applyVisualState()
            }
        }

        fun startOpenSpring(startSlideY: Float, startScale: Float, initVelY: Float) {
            isClosing = false
            isDragging = false
            onClosed = null
            sheetSlideY = startSlideY
            sheetScale = startScale
            velSlideY = initVelY
            velScale = 0f
            targetSlideY = 0f
            targetScale = 1f
            applyVisualState()
            animateScrimTo(44, 230L)
            ensureSpringRunning()
        }

        fun startCloseSpring(initialVelocityY: Float, onDone: () -> Unit) {
            isClosing = true
            isDragging = false
            onClosed = onDone
            val visH = currentVisibleHeight()
            targetSlideY = maxOf(160f * dens, visH * 0.84f + 36f * dens)
            targetScale = 0.965f
            velSlideY = maxOf(initialVelocityY, 160f * dens)
            animateScrimTo(0, 190L)
            ensureSpringRunning()
        }

        fun syncGlass() {
            if (glassDirty) {
                glassDirty = false
                cachedGlass.clear()
                collect(panel)
            }
            for (i in 0 until cachedGlass.size) {
                when (val v = cachedGlass[i]) {
                    is SettingsGlassSheetCard -> v.syncLiveRefraction()
                    is SettingsGlassSectionCard -> v.syncLiveRefraction()
                    is SettingsGlassPill -> v.syncLiveRefraction()
                }
            }
        }
        private fun collect(v: View) {
            if (v is SettingsGlassSheetCard || v is SettingsGlassSectionCard || v is SettingsGlassPill) {
                cachedGlass.add(v)
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) collect(v.getChildAt(i))
            }
        }
    }
    private var closingSettingsSheet: SettingsSheetHost? = null
    private val sheetSansBold: Typeface by lazy { Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val sheetSansNormal: Typeface by lazy { Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL) }
    private val folderSnapMatrix = Matrix()
    private val folderSnapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val folderSnapRect = RectF()
    // v1.9.82: last folder/menu blur capture, reused while the scene is
    // unchanged instead of re-drawing the whole page synchronously on
    // every menu/folder open (measured up to 160ms on-device).
    private var folderBlurCacheBmp: Bitmap? = null
    private var folderBlurCacheKey: String? = null
    private var suppressPersistRebuild = false
    private var dockLayoutDirty = true
    private var spritePrewarmPosted = false
    /** Host callbacks wired by MainActivity (nullable so standalone tests stay decoupled). */
    var onClearAppCache: (() -> Unit)? = null
    var onCheckForAppUpdate: (() -> Unit)? = null
    var onOpenOverlayPermissionSetup: (() -> Unit)? = null

    /**
     * Rebuilds Home icon sprites, matte/glass caches, and grid/dock geometry cleanly after
     * a manual cache clear without losing layout, folders, widgets, or user preferences.
     */
    fun clearHomeCachesAndRebuild() {
        trimMemoryCaches(aggressive = true)
        HomeIconTint.clearFilterCache()
        dockLayoutDirty = true
        cellsDirty = true
        prewarmDirty = true
        jiggleParamsDirty = true
        lastLayout = null
        controller.forceClearCachesAndReload()
        rebuild()
        refreshAppIcons()
        refreshGlass()
        requestLayout()
        invalidate()
        onBannerBackdropDirty?.invoke(true)
        if (active) scheduleSpritePrewarm()
    }
    private val sheetEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val sheetExitEase = PathInterpolator(0.4f, 0f, 1f, 1f)
    private var appearanceRefresh: (() -> Unit)?=null
    private var dragSession: HomeDragSession?=null
    private var dragCommitted=false
    private var dragMovedFromOrigin=false
    private var dragStartedOutsideEdit=false
    private var dragOriginSlot: Pair<Int,Int>?=null
    private var dragGrabOffset: Pair<Float,Float>?=null
    private var hoveredFolderTargetId: String?=null
    /** Holds (folderId, appKey) hidden until its flying drop icon arrives in the 2x2 grid. */
    private var pendingAbsorbSlot: Pair<String,String>?=null
    private val activeDropSprings=mutableListOf<SpringAnimation>()
    private val activeMenuSprings=mutableListOf<SpringAnimation>()
    private val activeSearchSprings=mutableListOf<SpringAnimation>()
    private val searchSpringTargets=mutableMapOf<SpringAnimation, View>()
    private val activeFolderDissolveGhosts=mutableListOf<View>()
    /** Restores unsaved live folder name/color preview if the inline editor closes without saving. */
    private var menuDismissRevert: (()->Unit)?=null
    /** Guards against phantom folder open/pull gestures immediately after moving a folder. */
    private var lastDraggedItemId: String?=null
    private var lastDragEndedAtMs: Long=0L
    private fun wasJustDragged(id: String): Boolean =
        lastDraggedItemId==id && (android.os.SystemClock.uptimeMillis()-lastDragEndedAtMs) in 0L..180L
    private fun cancelMenuSprings() {
        if(activeMenuSprings.isEmpty()) return
        val copy=activeMenuSprings.toList()
        activeMenuSprings.clear()
        copy.forEach { it.cancel() }
    }
    private fun cancelSearchSprings() {
        if(activeSearchSprings.isEmpty()) return
        val copy=activeSearchSprings.toList()
        activeSearchSprings.clear()
        searchSpringTargets.clear()
        copy.forEach { it.cancel() }
    }
    private fun cancelSearchSpringsFor(target: View) {
        searchSpringTargets.filterValues { it === target }.keys.toList().forEach { it.cancel() }
    }
    private fun hideSoftKeyboard(target: View? = null) {
        val imm=context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager ?: return
        val token=(target ?: glassOverlay ?: this).windowToken ?: return
        imm.hideSoftInputFromWindow(token,0)
    }
    private val folderDwell=HomeFolderDwell()
    private var hoverCell:Pair<Int,Int>?=null
    private fun liveItem(fallback: HomeItem): HomeItem =
        controller.layout.items.firstOrNull { it.id==fallback.id } ?: fallback
    private fun titleShadowColor(color: Int): Int {
        val lum=0.2126f*Color.red(color)+0.7152f*Color.green(color)+0.0722f*Color.blue(color)
        return if(lum<72f) Color.TRANSPARENT else 0xb8000000.toInt()
    }
    private fun cancelDropSprings() {
        if(activeDropSprings.isEmpty()) return
        val copy=activeDropSprings.toList()
        activeDropSprings.clear()
        copy.forEach { it.cancel() }
    }
    private val folderHover=Runnable {
        val session=dragSession
        val point=lastDragPoint
        if(session!=null && point!=null && active && !pager.isMoving && folderDwell.ready(android.os.SystemClock.uptimeMillis())) {
            val target=dropTarget(session.draggedItem,point.first,point.second)
            val candidate=session.folderCandidate(target.first,target.second)
            if(candidate!=null && candidate.id==folderDwell.targetId && inFolderCenter(target,point.first,point.second,candidate.kind=="folder")) {
                setFolderDropTarget(null)
                val addedKey=session.draggedItem.target
                val wasExisting=candidate.kind=="folder"
                if(wasExisting) pendingAbsorbSlot=candidate.id to addedKey
                session.previewFolder(candidate.id,"folder:${java.util.UUID.randomUUID()}")?.let { result ->
                    applyEditLayout(result)
                    pendingAbsorbSlot=null
                    workspaceItems().firstOrNull { it.tag==session.groupedFolderId }?.let { view ->
                        val itemView=view as? HomeEditItemView
                        if(itemView!=null) itemView.playFolderAbsorbBounce()
                        else {
                            view.scaleX=.84f; view.scaleY=.84f; view.alpha=.75f
                            view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320L).setInterpolator(OvershootInterpolator(1.85f)).start()
                        }
                        if(wasExisting && view is ViewGroup) {
                            val folder=controller.layout.items.firstOrNull { it.id==session.groupedFolderId }
                            val slot=folder?.target?.split('\n')?.filter { it.isNotBlank() }?.indexOf(addedKey) ?: -1
                            if(slot in 0..3) animateFolderMiniSlotIn(view,slot,40L)
                        }
                    }
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                } ?: run { pendingAbsorbSlot=null }
            }
        }
    }
    private val reorderHover=Runnable {
        val session=dragSession; val point=lastDragPoint
        if(session!=null && point!=null && !pager.isMoving && session.groupedFolderId==null && folderDwell.targetId==null) {
            val target=dropTarget(session.draggedItem,point.first,point.second)
            if(target==hoverCell) session.preview(target.first,target.second)?.let { applyEditLayout(it) }
        }
    }
    private var lastDragPoint: Pair<Float,Float>?=null
    private var queuedDrop: Pair<Float,Float>?=null
    private var queuedDragEnd: Boolean?=null
    private var edgeDirection = 0
    private val settled = Runnable {
        if(!pager.isMoving && resizeSession==null) {
            // A drop during an edge-scroll page transition belongs to the page the
            // user actually saw, not to a half-finished pager target.
            queuedDrop?.let { queuedDrop=null; previewDrag(it.first,it.second,true) }
            populateVisiblePages()
            lastDragPoint?.let { if(dragSession!=null && queuedDragEnd==null) previewDrag(it.first,it.second) }
            // Refresh only genuinely moved visible glass frames on settle (never invalidate all
            // off-screen pages, which previously caused 9 simultaneous AGSL draws / 50-66ms stalls).
            refreshLiveGlass()
            onBannerBackdropDirty?.invoke(true)
            queuedDragEnd?.let { queuedDragEnd=null; finishDrag(it) }
            scheduleSpritePrewarm()
        }
    }
    private val pager = HomeWorkspacePager(context) {
        updateDots()
        populateVisiblePages()
        refreshLiveGlass()
    }
    private var prewarmed=false
    private var prewarmPending=false
    /** Build cached lens geometry and shader programs before the unlock reveal. */
    fun prepareUnlockReveal() {
        if(prewarmed) return
        if(width<=0 || pager.width<=0) {
            if(!prewarmPending) {
                prewarmPending=true
                post { prewarmPending=false; prepareUnlockReveal() }
            }
            return
        }
        prewarmed=true
        prewarmDirty=false
        HomeEditItemView.sharedDeleteBadge(d)
        prewarmTree(this)
        refreshMaterial(pager)
        refreshMaterial(dock)
    }
    private fun prewarmTree(view: View) {
        if(view is HomeGlassFrame) view.prewarm()
        if(view is HomeSurfaceFrame) view.prewarm()
        if(view is ViewGroup) for(i in 0 until view.childCount) prewarmTree(view.getChildAt(i))
    }
    /** Refresh only visible-page glass frames that actually moved (eliminates duplicate invalidates & off-screen work). */
    private fun refreshLiveGlass() {
        if(!active) return
        val count = pager.childCount
        if (count <= 0) return
        val timing = perf.isSamplingActive
        val t0 = if (timing) android.os.SystemClock.elapsedRealtimeNanos() else 0L
        val pw = pager.width
        val minP: Int
        val maxP: Int
        if (pager.isMoving && pw > 0) {
            minP = kotlin.math.floor(pager.scrollX.toFloat() / pw).toInt().coerceIn(0, count - 1)
            maxP = kotlin.math.ceil(pager.scrollX.toFloat() / pw).toInt().coerceIn(0, count - 1)
        } else {
            val cur = pager.currentPage.coerceIn(0, count - 1)
            minP = cur
            maxP = cur
        }
        for (p in minP..maxP) {
            val page = pager.getChildAt(p)
            if (page is HomePageView) {
                if (page.glassFramesDirty) page.syncGlassFrames()
                val frames = page.glassFrames
                for (i in 0 until frames.size) frames[i].invalidateIfMoved()
            } else {
                refreshGlassFramesOnly(page)
            }
        }
        if (timing) {
            perf.recordWork("home.refreshLiveGlass", (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
        }
    }
    private fun refreshGlassFramesOnly(v: View) {
        if (v is HomeSurfaceFrame) return // Matte app icon discs never host nested HomeGlassFrame children.
        if (v is HomeGlassFrame) {
            v.invalidateIfMoved()
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i)
                if (c is ViewGroup && c !is HomeSurfaceFrame) refreshGlassFramesOnly(c)
            }
        }
    }
    /** Update PerfMonitor's active Home scene/counts without allocation (no-op overhead when idle). */
    private fun syncPerfHomeContext() {
        val ovTag = glassOverlay?.tag as? String
        val isMenu = glassOverlay?.let { it.childCount > 0 && it.getChildAt(0) is MenuDragPanel } == true
        val isFolder = folderWindow != null && !folderWindow!!.closing
        val scene = when {
            !active -> "lock"
            searchOverlay != null -> "home_search"
            isFolder -> "home_folder"
            isMenu -> "home_menu"
            glassOverlay != null -> "home_sheet"
            editing -> "home_edit"
            else -> "home"
        }
        var visItems = 0
        var visGlass = 0
        var visWidgets = 0
        if (perf.isSamplingActive && pager.childCount > 0) {
            val cur = pager.currentPage.coerceIn(0, pager.childCount - 1)
            val lo = if (pager.isMoving) (cur - 1).coerceAtLeast(0) else cur
            val hi = if (pager.isMoving) (cur + 1).coerceAtMost(pager.childCount - 1) else cur
            for (p in lo..hi) {
                val pg = pager.getChildAt(p) as? ViewGroup ?: continue
                visItems += pg.childCount
                for (i in 0 until pg.childCount) {
                    val c = pg.getChildAt(i)
                    val id = c.tag as? String ?: continue
                    val kind = jiggleItemsById[id]?.kind ?: controller.layout.items.firstOrNull { it.id == id }?.kind
                    if (kind == "folder") visGlass++
                    else if (kind == "widget") visWidgets++
                }
            }
            visGlass += 1 // dock
        }
        perf.setHomeContext(
            scene = scene,
            page = pager.currentPage,
            pageCount = pager.childCount.coerceAtLeast(1),
            editing = editing,
            jiggling = jiggleRunning,
            paging = pager.isMoving,
            dragging = dragId != null || activeFolderItemDrag != null,
            resizing = resizeSession != null,
            menuOpen = isMenu,
            folderOpen = isFolder || (ovTag?.startsWith("folder:") == true),
            visibleItems = visItems,
            visibleGlass = visGlass,
            visibleWidgets = visWidgets
        )
    }
    /** Refresh the live floating recording badge & open Home perf analyzer sheet (if visible). */
    internal fun updatePerfUi(snap: PerfMonitor.SummarySnapshot) {
        val rec = snap.isRecording && active
        if (rec) {
            if (perfRecChip.visibility != VISIBLE) {
                perfRecChip.visibility = VISIBLE
                requestLayout()
            }
            perfRecChip.text = "● ${snap.currentFps} FPS · ${snap.rateDrops} هبوط"
        } else if (perfRecChip.visibility != GONE) {
            perfRecChip.visibility = GONE
        }
        if (glassOverlay != null) {
            perfSheetUpdater?.invoke(snap)
        } else {
            perfSheetUpdater = null
        }
    }
    // Thicker capsule optics: the dock bends and chromatically splits the
    // wallpaper behind it instead of reading as a plain translucent strip.
    private val dock = HomeGlassFrame(context, backdrop, perf, shell, 34f, 1.55f).apply { softRefraction = true }
    private val dots = HomePageDotsView(context)
    private val tools = LinearLayout(context)
    private val searchButton: SettingsGlassPill
    private val searchButtonIcon: MenuIconTile
    private var lastLayout: List<HomeItem>? = null
    private var searchOverlay: FrameLayout? = null
    private var appDrawer: HomeAppDrawerView? = null
    private var warmAppDrawer: HomeAppDrawerView? = null
    private val warmDrawerTask = Runnable {
        if (active && !editing && appDrawer == null && warmAppDrawer == null && width > 0 && height > 0 &&
            dragId == null && !pager.isMoving && searchOverlay == null && glassOverlay == null) {
            val drawer = createAppDrawer()
            drawer.updateApps(controller.apps)
            drawer.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            drawer.layout(0, 0, width, height)
            prewarmTree(drawer)
            warmAppDrawer = drawer
        }
    }
    private fun scheduleDrawerWarmup() {
        removeCallbacks(warmDrawerTask)
        if (active && appDrawer == null) postDelayed(warmDrawerTask, 900L)
    }
    private fun invalidateWarmDrawer() {
        warmAppDrawer = null
        scheduleDrawerWarmup()
    }
    // v1.9.80: prebuild the Spotlight overlay at idle (same pattern as the
    // drawer warmup above) so the first search open never pays the ~70ms
    // synchronous tree build measured in home.searchOpen on-device.
    private val warmSpotlightTask = Runnable {
        if (active && cachedSpotlight == null && searchOverlay == null && width > 0 && height > 0 &&
            dragId == null && !pager.isMoving && controller.apps.isNotEmpty()) {
            val holder = buildSpotlightOverlay()
            // v1.9.82: also measure/layout the detached tree (like the
            // drawer warmup) so the first open does not pay its first
            // layout inside the open gesture either.
            if (width > 0 && height > 0) {
                val ov = holder.overlay
                ov.measure(
                    MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
                )
                ov.layout(0, 0, width, height)
            }
        }
    }
    private fun scheduleSpotlightWarmup() {
        removeCallbacks(warmSpotlightTask)
        if (active && cachedSpotlight == null) postDelayed(warmSpotlightTask, 1600L)
    }
    // v1.9.82: pre-capture the settled page's folder/menu blur backdrop at
    // idle so the next long-press menu or folder open hits the cache
    // instead of paying the synchronous page redraw on the open frame.
    private val warmBlurBackdropTask = Runnable {
        if (active && isAttachedToWindow && searchOverlay == null && glassOverlay == null &&
            dragId == null && !pager.isMoving) {
            captureFolderBlurBackdrop(null)?.recycle()
        }
    }
    private fun scheduleBlurBackdropWarmup() {
        removeCallbacks(warmBlurBackdropTask)
        if (active) postDelayed(warmBlurBackdropTask, 400L)
    }
    private var pendingDrawerSearch: Runnable? = null
    private val drawerGesture = HomeAppDrawerGesture(ViewConfiguration.get(context).scaledTouchSlop.toFloat(), dp(220).toFloat())
    private val recentsGesture = HomeRecentsGesture(
        slopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        minimumTravelPx = dp(72).toFloat()
    )
    private var recentsSequence = false
    private var recentsOwnsTouch = false
    private var recentsTouchId = MotionEvent.INVALID_POINTER_ID
    private var drawerTouchId = MotionEvent.INVALID_POINTER_ID
    private var drawerOwnsTouch = false
    private var drawerVelocity: VelocityTracker? = null
    private var searchOpenedFromPull = false
    private var refreshSearch: (() -> Unit)? = null
    private var pendingSearchRefresh: Runnable? = null
    private var pendingSearchIme: Runnable? = null
    private var pendingSearchCloseBtnAnim: Runnable? = null
    private var pullOpenVelocityPx: Float = 0f
    private var searchSessionToken = 0
    private var cachedSpotlight: SpotlightSheetHolder? = null
    private val tfSearchRegular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val tfSearchMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val tfSearchBold: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    /** Live 1:1 scrubbed full-screen normal Gaussian blur veil shown while pulling down for Spotlight. */
    private val pullBlurScrim = SearchBlurBackdropView(context).apply {
        tag = "searchPullBlurScrim"
        visibility = GONE
        alpha = 0f
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val pullSearch = HomeSearchPullView(context,backdrop,perf,shell)
    private val pullGesture = HomePullSearchGesture(ViewConfiguration.get(context).scaledTouchSlop.toFloat(),dp(116).toFloat())
    private var pullTouchId = MotionEvent.INVALID_POINTER_ID
    private var pullOwnsTouch = false
    private var pullVelocity: android.view.VelocityTracker? = null
    private val searchMarks=Regex("\\p{Mn}+")
    private fun searchKey(value:String):String {
        // Arabic search ignores diacritics/tatweel and unifies alef/ya forms.
        val normalized=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFD)
            .replace(searchMarks,"").replace("\u0640","")
            .replace('أ','ا').replace('إ','ا').replace('آ','ا').replace('ٱ','ا')
            .replace('ى','ي').replace('ؤ','و').replace('ئ','ي')
        return normalized.trim().lowercase(Locale.ROOT)
    }
    private var lastMusic: Pair<String, Boolean>? = null
    private val edgeScroll = object : Runnable {
        override fun run() {
            if (dragId == null || edgeDirection == 0 || !active) return
            val next = pager.currentPage + edgeDirection
            if (next in 0 until LauncherLayout.MAX_PAGES) {
                clearFolderHover(true)
                ensurePages(maxOf(controller.layout.pageCount, next + 1)); pager.showPage(next)
            }
            if(controller.layout.items.find { it.id==dragId }?.kind in listOf("app","folder")) postDelayed(this,850L)
        }
    }
    private val tick = object : Runnable {
        override fun run() { if (active) { refreshGlass(); postDelayed(this, 30000L) } }
    }
    init {
        isClickable = true; isFocusable = true; clipChildren = false; clipToPadding = false; layoutDirection = LAYOUT_DIRECTION_LTR
        setWillNotDraw(false)
        addView(pager)
        dots.contentDescription = "صفحات الشاشة الرئيسية"
        addView(dots)
        tools.gravity = Gravity.CENTER_VERTICAL or Gravity.END
        tools.orientation = LinearLayout.HORIZONTAL
        tools.clipChildren = false
        tools.clipToPadding = false
        // Top-right "تعديل" and "OClock Home ⌄" buttons are removed in idle mode.
        // Stage-1 edit mode surfaces clean Liquid Glass "＋" and "تم" pills here.
        val editAddPill = SettingsGlassPill(
            context, backdrop, perf, shell, "＋",
            isAccent = false, minWidthDp = 38f, isCrystal = true
        ) { showAddMenu() }.apply {
            tag = "homeEditAddBtn"
            contentDescription = "إضافة ويدجت أو اختصار"
        }
        val editDonePill = SettingsGlassPill(
            context, backdrop, perf, shell, "تم",
            isAccent = false, minWidthDp = 58f, isCrystal = true
        ) { setEditing(false) }.apply {
            tag = "homeEditDoneBtn"
            contentDescription = "إنهاء وضع التعديل"
        }
        tools.addView(editAddPill, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(8) })
        tools.addView(editDonePill, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)))
        tools.visibility = GONE
        addView(tools)
        searchButton = SettingsGlassPill(
            context, backdrop, perf, shell, "ابحث أو اسأل",
            isAccent = false, minWidthDp = 98f, isCrystal = true
        ) { showSearch() }.apply {
            tag = "homeSearchPill"
            contentDescription = "بحث في التطبيقات"
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
        }
        searchButtonIcon = searchButton.setLeadingGlyph(MenuGlyph.SEARCH, sizeDp = 13.5f, gapDp = 5.5f)
        addView(searchButton)
        dock.layoutDirection = LAYOUT_DIRECTION_LTR
        dock.clipChildren = false; dock.clipToPadding = false; dock.clipToOutline = false
        addView(dock)
        // Live scrubbed full-screen normal blur veil + sleek top-center pull capsule (zero Liquid Glass).
        addView(pullBlurScrim, LayoutParams(-1, -1))
        addView(pullSearch, LayoutParams(dp(168),dp(54)))
        // Compact recording chip — strictly GONE unless the user starts a live Home perf trace.
        perfRecChip.apply {
            tag = "homePerfRecChip"
            visibility = GONE
            text = "● 60 FPS"
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = sheetSansBold
            gravity = Gravity.CENTER
            includeFontPadding = false
            minWidth = dp(132)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 999f
                setColor(0xCCDC2626.toInt())
                setStroke(maxOf(1, (1f * d).roundToInt()), 0x66FFFFFF)
            }
            elevation = 8f * d
            contentDescription = "تسجيل الأداء نشط، اضغط لفتح التقرير أو الإيقاف"
            setOnClickListener { showPerfAnalyzerMenu() }
        }
        addView(perfRecChip, LayoutParams(LayoutParams.WRAP_CONTENT, dp(26)))
        setOnLongClickListener { handleEmptySpaceLongPress(); true }
        pager.perf = perf
        pager.onEmptyLongPress = { handleEmptySpaceLongPress() }
        setOnDragListener { _, event -> handleDrag(event) }
        pager.onPageBecameVisible = { pageIdx -> syncPageEditingState(pageIdx) }
        pager.onMotionStarted = {
            HomeEditItemView.interactiveBakeLimit = 1
            perfSwipeStartPage = pager.currentPage
            perfSwipeStartMs = android.os.SystemClock.elapsedRealtime()
            syncPerfHomeContext()
            perf.recordInteraction("pager_swipe_start", "from=${pager.currentPage},edit=$editing,jiggle=$jiggleRunning")
        }
        pager.onSettled = {
            if (resizeSession == null) HomeEditItemView.interactiveBakeLimit = HomeEditItemView.MAX_SPRITE_BAKES_PER_FRAME
            removeCallbacks(settled); post(settled)
            val dur = if (perfSwipeStartMs > 0L) (android.os.SystemClock.elapsedRealtime() - perfSwipeStartMs).toDouble() else Double.NaN
            perfSwipeStartMs = 0L
            syncPerfHomeContext()
            perf.recordInteraction("pager_settle", "$perfSwipeStartPage->${pager.currentPage},edit=$editing", extraMs = dur)
            scheduleBlurBackdropWarmup()
        }
        pager.onScrolled = {
            val timing = perf.isSamplingActive
            val t0 = if (timing) android.os.SystemClock.elapsedRealtimeNanos() else 0L
            refreshLiveGlass()
            dots.setScrollPosition(pager.scrollX.toFloat() / pager.width.coerceAtLeast(1))
            updateDotsOverscroll(pager.overscrollFraction)
            onBannerBackdropDirty?.invoke(false)
            if (timing) {
                perf.recordWork("home.pagerScroll", (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
            }
        }
        pager.shouldCachePage = { page ->
            val p=pager.getChildAt(page) as? ViewGroup
            p==null || (0 until p.childCount).none { i ->
                val item=controller.layout.items.find { it.id==p.getChildAt(i).tag }
                item!=null && item.kind!="app"
            }
        }
        controller.onChanged = { invalidateWarmDrawer(); if(resizeSession==null && !suppressPersistRebuild) rebuild(); refreshSearch?.invoke(); appDrawer?.updateApps(controller.apps); appearanceRefresh?.invoke() }
        controller.onChooseWidget={ showProviderGallery() }
        controller.onWidgetAdded = { item ->
            // Placement can fall through to another page when the current page is full.
            ensurePages(controller.layout.pageCount)
            pager.showPage(item.page, true)
        }
        controller.onIconsChanged = { invalidateWarmDrawer(); refreshAppIcons(); refreshSearch?.invoke(); appDrawer?.updateApps(controller.apps); appearanceRefresh?.invoke() }
        controller.onIconColorsChanged = { invalidateWarmDrawer(); refreshAppIcons(); refreshSearch?.invoke(); appDrawer?.updateApps(controller.apps); appearanceRefresh?.invoke() }
        controller.onWidgetColorsChanged = { itemId ->
            workspaceItems().firstOrNull { it.tag == itemId }?.let { applyWidgetColorStyle(it, itemId) }
        }
        controller.onWidgetPhotoUpdated = { itemId ->
            workspaceItems().firstOrNull { it.tag == itemId }?.let { findBuiltinView(it)?.refreshPhoto() }
        }
        controller.onAppearanceChanged = {
            invalidateWarmDrawer()
            HomeEditItemView.clearAppSpriteCache()
            HomeSurfaceFrame.clearMattePlateCache()
            finishWidgetResize(false); cancelReveal(); lastLayout=null; rebuild(); refreshAppIcons(); refreshSearch?.invoke(); appearanceRefresh?.invoke()
        }
        // Prepare persisted page views while the PIN is visible, without showing home.
        visibility = GONE
    }
    private fun chip(value: String, click: () -> Unit): TextView = TextView(context).apply {
        text = value; textSize = 12f; gravity = Gravity.CENTER; setTextColor(ink)
        minimumHeight = dp(36); minimumWidth = dp(44); setPadding(dp(13), 0, dp(13), 0)
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(24).toFloat(); orientation=android.graphics.drawable.GradientDrawable.Orientation.TL_BR
            colors=intArrayOf(0x26ffffff,0x08ffffff,0x16ffffff)
        }
        setOnClickListener { click() }
    }
    fun applyInsets(top: Int, bottom: Int) {
        if (topSafe == top && bottomSafe == bottom) return
        topSafe = top; bottomSafe = bottom; invalidateWarmDrawer(); requestLayout()
    }
    fun applyInk(color: Int) {
        if (ink == color) return
        ink = color; dots.setInk(color)
        searchButton.tv.setTextColor(color)
        searchButtonIcon.setGlyphTint(color)
        searchButton.tv.setShadowLayer(2.4f * d, 0f, 0.8f * d, if (color == Color.BLACK) Color.TRANSPARENT else 0x80000000.toInt())
        searchButton.invalidate()
        HomeEditItemView.clearAppSpriteCache()
        for (i in 0 until tools.childCount) {
            val child = tools.getChildAt(i)
            if (child is TextView) child.setTextColor(color)
            else if (child is SettingsGlassPill) child.invalidate()
        }
        lastLayout=null; rebuild()
    }
    /**
     * Two-stage empty-space long-press gesture on the Home workspace:
     * 1) First long-press (idle) enters Stage-1 edit mode (widget resize grips, drag/reorder,
     *    Liquid Glass "تم" button at top-right).
     * 2) Second long-press (already in edit mode) opens the Stage-2 Home settings/edit sheet.
     */
    internal fun handleEmptySpaceLongPress() {
        if (glassOverlay != null || searchOverlay != null || dragId != null ||
            resizeSession != null || folderDrag != null || activeFolderItemDrag != null || pager.isMoving) return
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (!editing) {
            setEditing(true)
        } else {
            showHomeMenu()
        }
    }
    private fun findBuiltinView(root: View): HomeBuiltinView? {
        if (root is HomeBuiltinView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findBuiltinView(root.getChildAt(i))?.let { return it }
        }
        return null
    }
    /**
     * Smooth iOS-style elastic pop-in, shrink & fade dissolve when removing a widget, folder, or shortcut.
     * Commits model removal immediately (zero async race conditions) while animating a detached visual
     * snapshot ghost floating above the workspace as remaining items stay responsive.
     */
    internal fun animateRemoveItem(item: HomeItem) {
        val latest = liveItem(item)
        val anchor = workspaceItems().firstOrNull { it.tag == latest.id }
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (anchor != null && anchor.width > 4 && anchor.height > 4 && width > 0 && height > 0) {
            playRemoveDissolveGhost(anchor, latest.id)
        }
        val siblings = workspaceItems().filter { it.tag != latest.id }
        if (siblings.isNotEmpty()) reflowMotion.capture(siblings)
        if (latest.kind !in listOf("app", "folder")) controller.clearWidgetColors(latest.id)
        controller.remove(latest)
        if (siblings.isNotEmpty()) post { reflowMotion.afterLayout() }
    }
    private fun playRemoveDissolveGhost(anchor: View, itemId: String) {
        val w = anchor.width.coerceAtLeast(1)
        val h = anchor.height.coerceAtLeast(1)
        val aLoc = IntArray(2); val hLoc = IntArray(2)
        anchor.getLocationInWindow(aLoc); getLocationInWindow(hLoc)
        val left = (aLoc[0] - hLoc[0]).toFloat()
        val top = (aLoc[1] - hLoc[1]).toFloat()

        val maxDim = 512f
        val scale = minOf(1f, maxDim / maxOf(w, h).toFloat())
        val bw = (w * scale).roundToInt().coerceAtLeast(1)
        val bh = (h * scale).roundToInt().coerceAtLeast(1)
        val snap = runCatching {
            Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { bmp ->
                val c = Canvas(bmp)
                c.scale(scale, scale)
                anchor.draw(c)
            }
        }.getOrNull()

        val ghost = ImageView(context).apply {
            tag = "removeGhost:$itemId"
            isClickable = false; isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.FIT_XY
            if (snap != null) {
                setImageBitmap(snap)
            } else {
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 24f * d
                    setColor(0x881E2028.toInt())
                }
            }
            translationX = left
            translationY = top
            pivotX = w * 0.5f
            pivotY = h * 0.5f
            elevation = dp(12).toFloat()
        }
        addView(ghost, LayoutParams(w, h))
        layoutFloatingChild(ghost, w, h)
        var cleaned = false
        val cleanup = {
            if (!cleaned) {
                cleaned = true
                ghost.setImageDrawable(null)
                removeView(ghost)
                snap?.let { if (!it.isRecycled) it.recycle() }
            }
        }
        // Subtle tactile pop outward (55ms) followed by smooth elastic shrink + lift fade dissolve (240ms).
        ghost.animate()
            .scaleX(1.055f).scaleY(1.055f)
            .setDuration(55L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
            .withEndAction {
                if (cleaned || ghost.parent == null) { cleanup(); return@withEndAction }
                ghost.animate()
                    .scaleX(0.20f).scaleY(0.20f)
                    .alpha(0f)
                    .translationY(top - dp(10).toFloat())
                    .rotation(if (w > h * 1.4f) -1.2f else -2.8f)
                    .setDuration(240L)
                    .setInterpolator(android.view.animation.AnticipateInterpolator(1.30f))
                    .withEndAction { cleanup() }
                    .start()
            }
            .start()
    }
    private fun applyAppIconStyle(
        app: LaunchableApp?,
        appKey: String?,
        image: ImageView,
        tile: HomeSurfaceFrame? = null,
        padDp: Int = 7
    ) {
        val style = controller.resolvedIconStyle(appKey ?: app?.key)
        var changed = false
        if (tile?.setMatteEnabled(controller.iconMode == HomeIconMode.DARK) == true) changed = true
        if (tile?.setCustomFillColor(style.tileColor) == true) changed = true
        val glyph = if (app == null) null else if (style.useMonochromeGlyph) app.icon else app.colorIcon
        if (image.tag !== glyph) {
            image.setImageDrawable(glyph?.constantState?.newDrawable()?.mutate() ?: glyph)
            image.tag = glyph
            changed = true
        }
        val pad = if (style.useMatteTile) dp(padDp) else 0
        if (image.paddingLeft != pad || image.paddingTop != pad) {
            image.setPadding(pad, pad, pad, pad)
            changed = true
        }
        val newFilter = HomeIconTint.glyphFilterFor(style)
        if (image.colorFilter != newFilter) {
            image.colorFilter = newFilter
            changed = true
        }
        if (changed) (tile?.parent as? HomeEditItemView)?.invalidateAppSprite()
        if (changed) { image.invalidate(); tile?.invalidate() }
    }
    /** Apply saved free-form content & background colors to a placed built-in or external widget view. */
    private fun applyWidgetColorStyle(wrapper: View, itemId: String, override: HomeWidgetColorOverride = controller.widgetColorOverride(itemId)) {
        val child = (wrapper as? ViewGroup)?.getChildAt(0) ?: return
        when (child) {
            is HomeSurfaceFrame -> {
                child.setCustomFillColor(override.backgroundColor)
                findBuiltinView(child)?.setCustomContentColor(override.contentColor)
            }
            is ExternalWidgetGlassFrame -> {
                child.setCustomColors(override.contentColor, override.backgroundColor)
            }
        }
    }
    /** Release non-essential cached bitmaps when Android signals memory pressure or Home hides. */
    fun trimMemoryCaches(aggressive: Boolean = false) {
        releaseBannerBlurBuffers()
        if (aggressive && searchOverlay == null) {
            cachedSpotlight = null
        }
        if (aggressive || !active) {
            HomeEditItemView.clearAppSpriteCache()
            HomeSurfaceFrame.clearMattePlateCache()
            HomeInnerLight.clearCache()
        }
    }
    /** Zero-allocation lookup of a workspace item view by tag id across visible page first, then rest + dock. */
    private fun findWorkspaceView(id: String?): View? {
        if (id == null) return null
        val pc = pager.childCount
        val cur = if (pc > 0) pager.currentPage.coerceIn(0, pc - 1) else -1
        if (cur >= 0) {
            val cp = pager.getChildAt(cur) as? ViewGroup
            if (cp != null) for (i in 0 until cp.childCount) {
                val c = cp.getChildAt(i); if (c.tag == id) return c
            }
        }
        for (i in 0 until dock.childCount) {
            val c = dock.getChildAt(i); if (c.tag == id) return c
        }
        for (p in 0 until pc) {
            if (p == cur) continue
            val pg = pager.getChildAt(p) as? ViewGroup ?: continue
            for (i in 0 until pg.childCount) {
                val c = pg.getChildAt(i); if (c.tag == id) return c
            }
        }
        return null
    }
    /** Lazily pre-bake up to 2 app sprites per idle frame so edit entry and first swipe hit warm 1-quad textures. */
    private fun scheduleSpritePrewarm() {
        if (spritePrewarmPosted || !active || !isAttachedToWindow) return
        spritePrewarmPosted = true
        postOnAnimation {
            spritePrewarmPosted = false
            if (!active || !isAttachedToWindow || pager.isMoving || dragId != null ||
                resizeSession != null || glassOverlay != null || searchOverlay != null) return@postOnAnimation
            val pc = pager.childCount
            if (pc <= 0) return@postOnAnimation
            val cur = pager.currentPage.coerceIn(0, pc - 1)
            val lo = (cur - 1).coerceAtLeast(0)
            val hi = (cur + 1).coerceAtMost(pc - 1)
            var baked = 0
            val budget = 2
            for (i in 0 until dock.childCount) {
                val ev = dock.getChildAt(i) as? HomeEditItemView ?: continue
                if (ev.prebakeAppSpriteIfNeeded() && ++baked >= budget) { scheduleSpritePrewarm(); return@postOnAnimation }
            }
            val cp = pager.getChildAt(cur) as? ViewGroup
            if (cp != null) for (i in 0 until cp.childCount) {
                val ev = cp.getChildAt(i) as? HomeEditItemView ?: continue
                if (ev.prebakeAppSpriteIfNeeded() && ++baked >= budget) { scheduleSpritePrewarm(); return@postOnAnimation }
            }
            for (p in lo..hi) {
                if (p == cur) continue
                val pg = pager.getChildAt(p) as? ViewGroup ?: continue
                for (i in 0 until pg.childCount) {
                    val ev = pg.getChildAt(i) as? HomeEditItemView ?: continue
                    if (ev.prebakeAppSpriteIfNeeded() && ++baked >= budget) { scheduleSpritePrewarm(); return@postOnAnimation }
                }
            }
        }
    }
    private var idlePrewarmPosted = false
    /**
     * Gentle lock-screen idle sprite prewarm: bakes dock + page-0 1:1 app icon sprites
     * in 2-tile animation chunks before the user unlocks, eliminating first-unlock stalls.
     */
    fun prewarmSpritesIdle() {
        if (idlePrewarmPosted || active || !isAttachedToWindow) return
        idlePrewarmPosted = true
        postOnAnimation {
            idlePrewarmPosted = false
            if (active || !isAttachedToWindow || pager.childCount <= 0) return@postOnAnimation
            var baked = 0
            val budget = 2
            for (i in 0 until dock.childCount) {
                val ev = dock.getChildAt(i) as? HomeEditItemView ?: continue
                if (ev.prebakeAppSpriteIfNeeded() && ++baked >= budget) { prewarmSpritesIdle(); return@postOnAnimation }
            }
            val page0 = pager.getChildAt(pager.currentPage.coerceIn(0, pager.childCount - 1)) as? ViewGroup
            if (page0 != null) {
                for (i in 0 until page0.childCount) {
                    val ev = page0.getChildAt(i) as? HomeEditItemView ?: continue
                    if (ev.prebakeAppSpriteIfNeeded() && ++baked >= budget) { prewarmSpritesIdle(); return@postOnAnimation }
                }
            }
        }
    }
    private val deferredWidgetListen = Runnable {
        if (active) controller.setVisible(true)
    }
    fun setActive(value: Boolean) {
        if (value == active) return
        active = value
        removeCallbacks(deferredWidgetListen)
        removeCallbacks(tick)
        if (value) {
            if (isAttachedToWindow) {
                // Defer AppWidgetHost.startListening() Binder IPC until after the unlock
                // spring finishes so RemoteViews re-inflation never drops unlock frames.
                postDelayed(deferredWidgetListen, 360L)
            } else {
                controller.setVisible(true)
            }
            HomeEditItemView.interactiveBakeLimit = HomeEditItemView.MAX_SPRITE_BAKES_PER_FRAME
            rebuild(); post(tick); syncJiggleState(animateStop = false); syncPerfHomeContext(); updatePerfUi(perf.snapshot()); scheduleSpritePrewarm(); scheduleDrawerWarmup(); scheduleSpotlightWarmup(); scheduleBlurBackdropWarmup()
        } else {
            resetOutsidePagerTouch()
            cancelHomeRecentsGesture()
            removeCallbacks(warmDrawerTask); warmAppDrawer = null; removeCallbacks(warmSpotlightTask); removeCallbacks(warmBlurBackdropTask)
            controller.setVisible(false)
            HomeEditItemView.interactiveBakeLimit = HomeEditItemView.MAX_SPRITE_BAKES_PER_FRAME; stopJiggleLoop(animateReset = false); releaseBannerBlurBuffers(); cancelPendingDrawerSearch(); closeAppDrawer(false); closeGlassSheet(); cancelMenuSprings(); cancelSearchSprings(); cancelPendingSearchWork(); cancelPullSearch(); restoreWorkspaceVisibilityAfterSearch(); cachedSpotlight = null; finishDrag(false); finishWidgetResize(false); cancelDropSprings(); pendingAbsorbSlot=null; resizeSpring?.cancel(); resizeSpring=null; reflowMotion.finish(); dragGhostMotion.finish(); cancelReveal(); closeSearch(); setSearchPullDepth(0f,false); removeCallbacks(edgeScroll); edgeDirection = 0; dragId = null; dragMovedFromOrigin = false; dragStartedOutsideEdit = false; dragOriginSlot = null; dragGrabOffset = null; setFolderDropTarget(null); pager.stop(); perfRecChip.visibility = GONE; syncPerfHomeContext()
        }
    }
    fun resetHome() {
        closeGlassSheet(); cancelPendingDrawerSearch(); closeAppDrawer(false); cancelPullSearch(); closeSearch(); if (editing) setEditing(false)
        // Android may re-deliver ACTION_MAIN/CATEGORY_HOME when returning to this launcher.
        // Settle the selected page instead of unexpectedly rewinding a user on the last page.
        pager.showPage(pager.currentPage, animated = false)
    }
    fun goHome(): Boolean {
        if (pendingDrawerSearch != null) { cancelPendingDrawerSearch(); return true }
        if (appDrawer != null) { closeAppDrawer(true); return true }
        val overlay=glassOverlay
        if(overlay!=null) {
            val isFolder=(overlay.tag as? String)?.startsWith("folder:")==true
            closeGlassSheet(animated=isFolder)
            return true
        }
        if (searchOverlay != null) { closeSearch(); return true }
        if (editing) { setEditing(false); return true }
        // The selected workspace page is state, not a Back-stack entry; keep it until the user swipes.
        return false
    }
    /** Mirror the pager's edge overscroll on the page dots so the last page feels alive. */
    private fun updateDotsOverscroll(fraction: Float) {
        val f=fraction.coerceIn(-1f,1f)
        val mag=kotlin.math.abs(f)
        if(mag<=0.002f) {
            dots.translationX=0f; dots.scaleX=1f; dots.scaleY=1f; dots.alpha=1f
        } else {
            dots.translationX=-dp(14)*f
            dots.scaleX=1f+0.22f*mag
            dots.scaleY=1f-0.10f*mag
            dots.alpha=1f-0.14f*mag
        }
    }
    private fun workspaceItems(): List<View> {
        val result=mutableListOf<View>()
        for(p in 0 until pager.childCount) {
            val page=pager.getChildAt(p) as ViewGroup
            for(i in 0 until page.childCount) result.add(page.getChildAt(i))
        }
        for(i in 0 until dock.childCount) result.add(dock.getChildAt(i))
        return result
    }
    private fun refreshAppIcons() {
        val apps=controller.apps.associateBy { it.key }
        val items=controller.layout.items.associateBy { it.id }
        for(view in workspaceItems()) {
            val item=items[view.tag] ?: continue
            val wrapper=view as? ViewGroup ?: continue
            if(item.kind=="app") {
                val app=apps[item.target] ?: continue
                val tile=wrapper.getChildAt(0) as? HomeSurfaceFrame
                val image=(wrapper.getChildAt(0) as? ViewGroup)?.getChildAt(0) as? ImageView ?: continue
                applyAppIconStyle(app, item.target, image, tile, padDp = 7)
                val labelView = wrapper.getChildAt(1) as? TextView
                if (labelView != null && labelView.text != app.label) {
                    labelView.text = app.label
                    (wrapper as? HomeEditItemView)?.invalidateAppSprite()
                }
                view.contentDescription=app.label+"؛ اضغط مطولًا للنقل"
            } else if(item.kind=="folder") {
                updateFolderTileInPlace(wrapper,item,apps)
            }
        }
    }
    /** Pop-bloom one newly added mini-icon slot inside a folder tile instead of snapping it in. */
    private fun animateFolderMiniSlotIn(wrapper: ViewGroup, slotIndex: Int, delayMs: Long = 0L) {
        val tile=wrapper.getChildAt(0) as? ViewGroup ?: return
        val grid=tile.getChildAt(0) as? GridLayout ?: return
        val child=grid.getChildAt(slotIndex) ?: return
        child.animate().cancel()
        child.alpha=0f; child.scaleX=0.16f; child.scaleY=0.16f
        child.animate()
            .alpha(1f).scaleX(1f).scaleY(1f)
            .setStartDelay(delayMs)
            .setDuration(290L)
            .setInterpolator(OvershootInterpolator(2.35f))
            .withEndAction {
                child.alpha=1f; child.scaleX=1f; child.scaleY=1f
                grid.invalidate(); tile.invalidate()
            }.start()
    }
    /** Update a folder tile's 2x2 shadowed mini-icons, tag, and custom label/color in place. */
    private fun updateFolderTileInPlace(wrapper: ViewGroup, item: HomeItem, appsMap: Map<String, LaunchableApp>? = null) {
        val tile=wrapper.getChildAt(0) as? ViewGroup ?: return
        val grid=tile.getChildAt(0) as? GridLayout ?: return
        tile.tag=item.target
        val allKeys=item.target.split('\n').filter { it.isNotBlank() }
        val previewKeys=allKeys.take(4)
        val shadowStrength=if(controller.iconMode==HomeIconMode.DARK) 0.56f else 0.36f
        val hideKey=pendingAbsorbSlot?.takeIf { it.first==item.id }?.second
        if(grid.childCount!=previewKeys.size) {
            grid.removeAllViews()
            previewKeys.forEach { _ ->
                grid.addView(FolderMiniIconView(context,shadowStrength).apply {
                    scaleType=ImageView.ScaleType.FIT_CENTER
                    setPadding(dp(2),dp(2),dp(2),dp(2))
                },GridLayout.LayoutParams().apply { width=dp(24); height=dp(24) })
            }
        }
        for(i in previewKeys.indices) {
            val image=grid.getChildAt(i) as? ImageView ?: continue
            (image as? FolderMiniIconView)?.setShadowStrength(shadowStrength)
            val key=previewKeys[i]
            val appObj=if(appsMap!=null) appsMap[key] else controller.apps.find { it.key==key }
            val style=controller.resolvedIconStyle(key)
            val icon=if(appObj==null) null else if(style.useMonochromeGlyph) appObj.icon else appObj.colorIcon
            if(image.tag!==icon) {
                image.setImageDrawable(icon?.constantState?.newDrawable()?.mutate())
                image.tag=icon
            }
            image.colorFilter=HomeIconTint.glyphFilterFor(style)
            if(hideKey!=null && key==hideKey) {
                image.animate().cancel()
                image.alpha=0f; image.scaleX=0.16f; image.scaleY=0.16f
            } else if(image.alpha<0.99f && hideKey==null) {
                // Keep settled icons crisp if no absorb animation is running.
                image.alpha=1f; image.scaleX=1f; image.scaleY=1f
            }
        }
        val folderName=if(item.customTitle.isNotBlank()) item.customTitle.trim() else {
            val firstName=if(appsMap!=null) appsMap[allKeys.firstOrNull()]?.label
                else controller.apps.find { it.key==allKeys.firstOrNull() }?.label
            val secondName=if(appsMap!=null) appsMap[allKeys.getOrNull(1)]?.label
                else controller.apps.find { it.key==allKeys.getOrNull(1) }?.label
            when {
                allKeys.size<2 -> "مجلد زجاجي"
                firstName==null -> "مجلد زجاجي"
                allKeys.size==2 -> "$firstName و${secondName ?: "تطبيق"}"
                else -> "$firstName +${allKeys.size-1}"
            }
        }
        val labelColor=if(item.titleColor!=0) item.titleColor else ink
        (wrapper.getChildAt(1) as? TextView)?.apply {
            text=folderName
            setTextColor(labelColor)
            tag="${item.customTitle}\u0000${item.titleColor}"
            visibility=if(item.inDock) GONE else VISIBLE
            setShadowLayer(3*d,0f,d,titleShadowColor(labelColor))
        }
        wrapper.contentDescription="$folderName؛ اضغط للفتح أو مطولًا للنقل"
    }
    // ---- Unlock cascade -----------------------------------------------------
    // One shared curve (HomeEntrance) drives both the live drag preview and the
    // settle, so releasing the finger continues the gesture instead of restarting
    // it. Delays radiate from where the unlock gesture actually happened.
    private var revealRadiusPx = 0f
    private var revealCascade = -1f
    private var revealDockCascade = -1f
    /** True while the reveal owns item transforms; only then may it restore them. */
    private var revealApplied = false
    /**
     * Holds the smooth preview endpoint (scale 0.97 / alpha 0.94) when UnlockTransitionDriver
     * emits progress=1f right before onUnlockSettled() hands off to playEntrance(), preventing
     * the 1-frame 0.97 -> 1.00 size jump on widgets and icons.
     */
    private var revealDeferRest = false
    /** Cached active-page reveal items & layout-space weights (zero per-frame alloc / no off-screen pages / no dock double-scale). */
    private val revealViews = ArrayList<View>(24)
    private var revealWeights = FloatArray(24)
    private var revealCachePage = -1
    private var revealCacheOriginX = Float.NaN
    private var revealCacheOriginY = Float.NaN
    private var revealCacheChildCount = -1
    /** Optical dim of the wallpaper while the home card expands over the lock screen. */
    private var sceneDim = 0f
    private var entranceRunning = false
    private var entranceStartNs = 0L
    private var entranceItems: List<HomeEntranceItem> = emptyList()
    private val entranceLoc = IntArray(2)
    private val revealOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, revealRadiusPx)
        }
    }
    /** Avoid full-screen off-screen saveLayer FBO allocation during unlock alpha fade. */
    override fun hasOverlappingRendering(): Boolean = alpha >= 0.995f
    /** Wallpaper dimming owned by the unlock scene; fades out as the card settles. */
    fun setSceneDim(value: Float) {
        val alpha = value.coerceIn(0f, 0.35f)
        if (kotlin.math.abs(alpha - sceneDim) < 0.002f) return
        sceneDim = alpha
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (sceneDim > 0.002f) {
            canvas.drawColor(Color.argb((sceneDim * 255f).roundToInt().coerceIn(0, 255), 0, 0, 0))
        }
    }
    /** The home stage is a rounded card that expands into the full display. */
    fun setRevealRadius(px: Float) {
        val radius = px.coerceAtLeast(0f)
        if (radius <= 0.5f) {
            revealRadiusPx = 0f
            if (clipToOutline) { clipToOutline = false; outlineProvider = ViewOutlineProvider.BACKGROUND }
            return
        }
        if (kotlin.math.abs(radius - revealRadiusPx) < 1.5f) return
        revealRadiusPx = radius
        outlineProvider = revealOutline
        if (!clipToOutline) clipToOutline = true
        invalidateOutline()
    }
    private fun cascadeSpanX(): Float = width.coerceAtLeast(1).toFloat()
    private fun cascadeSpanY(): Float = height.coerceAtLeast(1).toFloat()
    private fun ensureCenteredPivot(v: View) {
        val w = v.width
        val h = v.height
        if (w > 0 && h > 0) {
            val px = w * 0.5f
            val py = h * 0.5f
            if (v.pivotX != px) v.pivotX = px
            if (v.pivotY != py) v.pivotY = py
        }
    }
    private fun invalidateRevealCache() {
        revealViews.clear()
        revealCachePage = -1
        revealCacheChildCount = -1
        revealCacheOriginX = Float.NaN
        revealCacheOriginY = Float.NaN
    }
    /**
     * Collects ONLY the currently visible page's children (skipping off-screen hidden pages
     * and keeping dock children at rest inside the scaled dock container to eliminate
     * double-scaling) with static resting layout-space cascade weights (0 allocations per frame).
     */
    private fun syncRevealCache(originX: Float, originY: Float) {
        val pc = pager.childCount
        val cur = if (pc > 0) pager.currentPage.coerceIn(0, pc - 1) else -1
        val page = if (cur >= 0) pager.getChildAt(cur) as? ViewGroup else null
        val cnt = page?.childCount ?: 0
        if (cur == revealCachePage && cnt == revealCacheChildCount &&
            ((originX.isNaN() && revealCacheOriginX.isNaN()) || kotlin.math.abs(originX - revealCacheOriginX) < 4f) &&
            ((originY.isNaN() && revealCacheOriginY.isNaN()) || kotlin.math.abs(originY - revealCacheOriginY) < 4f)
        ) {
            return
        }
        revealViews.clear()
        revealCachePage = cur
        revealCacheChildCount = cnt
        revealCacheOriginX = originX
        revealCacheOriginY = originY
        if (page == null || cnt <= 0) return
        if (revealWeights.size < cnt) revealWeights = FloatArray(maxOf(cnt, revealWeights.size * 2))
        val spanX = cascadeSpanX()
        val spanY = cascadeSpanY()
        val localOx: Float
        val localOy: Float
        if (originX < 0f || originY < 0f) {
            localOx = -1f
            localOy = -1f
        } else {
            getLocationOnScreen(entranceLoc)
            localOx = originX - entranceLoc[0]
            localOy = originY - entranceLoc[1]
        }
        val baseX = pager.left.toFloat()
        val baseY = pager.top.toFloat()
        for (i in 0 until cnt) {
            val child = page.getChildAt(i)
            val cx = baseX + child.left + child.width * 0.5f
            val cy = baseY + child.top + child.height * 0.5f
            revealViews.add(child)
            revealWeights[i] = HomeEntrance.weight(cx, cy, localOx, localOy, spanX, spanY)
        }
        // Keep dock icons strictly at 1.0x so scaling the dock container never double-scales them.
        for (i in 0 until dock.childCount) {
            val dc = dock.getChildAt(i)
            if (dc.alpha != 1f) dc.alpha = 1f
            if (dc.scaleX != 1f) dc.scaleX = 1f
            if (dc.scaleY != 1f) dc.scaleY = 1f
            if (dc.translationY != 0f) dc.translationY = 0f
        }
    }
    /**
     * Live reveal while the lock screen is still moving. Deliberately stops at
     * HomeEntrance.PREVIEW_LIMIT so the settle spring owns the final stretch without
     * snapping 0.97 -> 1.00 before playEntrance() takes over.
     */
    fun setUnlockReveal(iconCascade: Float, dockCascade: Float, originScreenX: Float, originScreenY: Float) {
        if (entranceRunning) return
        if (kotlin.math.abs(iconCascade - revealCascade) < 0.0015f &&
            kotlin.math.abs(dockCascade - revealDockCascade) < 0.0015f) return
        revealCascade = iconCascade
        revealDockCascade = dockCascade
        if (iconCascade >= 0.999f && dockCascade >= 0.999f && !revealDeferRest) {
            // Never fight a drag, a resize or the edit session for item ownership.
            if (revealApplied && dragId == null && resizeSession == null && !editing) restoreHomeRestState()
            revealApplied = false
            return
        }
        if (iconCascade < 0.999f || dockCascade < 0.999f) {
            revealDeferRest = true
        }
        revealApplied = true
        HomeEditItemView.interactiveBakeLimit = 1
        syncRevealCache(originScreenX, originScreenY)
        val n = revealViews.size
        for (i in 0 until n) {
            val v = revealViews[i]
            ensureCenteredPivot(v)
            val local = HomeEntrance.previewLocal(iconCascade, revealWeights[i])
            v.alpha = HomeEntrance.previewAlpha(local)
            val scale = HomeEntrance.previewScale(local)
            v.scaleX = scale; v.scaleY = scale
            v.translationY = HomeEntrance.previewLiftDp(local) * d
        }
        ensureCenteredPivot(dock)
        val dockLocal = HomeEntrance.previewLocal(dockCascade, 1f)
        dock.alpha = HomeEntrance.previewAlpha(dockLocal)
        dock.translationY = HomeEntrance.previewLiftDp(dockLocal) * d
        val dScale = HomeEntrance.previewScale(dockLocal)
        dock.scaleX = dScale; dock.scaleY = dScale
        dots.alpha = HomeEntrance.previewAlpha(HomeEntrance.previewLocal(dockCascade, 0.85f))
        searchButton.alpha = HomeEntrance.previewAlpha(HomeEntrance.previewLocal(dockCascade, 0.7f))
    }
    /** The settle: continues smoothly from the exact preview endpoint with zero size jump. */
    fun playEntrance(originScreenX: Float, originScreenY: Float) {
        stopEntranceLoop()
        revealDeferRest = false
        if (!active) return
        syncRevealCache(originScreenX, originScreenY)
        val n = revealViews.size
        val items = ArrayList<HomeEntranceItem>(n + 3)
        var anyMoving = false
        for (i in 0 until n) {
            val v = revealViews[i]
            ensureCenteredPivot(v)
            if (v.alpha < 0.998f || kotlin.math.abs(v.scaleX - 1f) > 0.002f || kotlin.math.abs(v.translationY) > 0.5f) {
                anyMoving = true
            }
            items.add(HomeEntranceItem(v, revealWeights[i], v.alpha, v.scaleX, v.translationY))
        }
        ensureCenteredPivot(dock)
        if (dock.alpha < 0.998f || kotlin.math.abs(dock.scaleX - 1f) > 0.002f || kotlin.math.abs(dock.translationY) > 0.5f ||
            dots.alpha < 0.998f || searchButton.alpha < 0.998f) {
            anyMoving = true
        }
        if (!anyMoving) {
            restoreHomeRestState()
            HomeEditItemView.interactiveBakeLimit = HomeEditItemView.MAX_SPRITE_BAKES_PER_FRAME
            removeCallbacks(deferredWidgetListen)
            controller.setVisible(true)
            return
        }
        items.add(HomeEntranceItem(dock, 1f, dock.alpha, dock.scaleX, dock.translationY))
        items.add(HomeEntranceItem(dots, 0.85f, dots.alpha, dots.scaleX, 0f))
        items.add(HomeEntranceItem(searchButton, 0.7f, searchButton.alpha, searchButton.scaleX, 0f))
        entranceItems = items
        entranceStartNs = 0L
        entranceRunning = true
        HomeEditItemView.interactiveBakeLimit = 1
        revealCascade = 1f; revealDockCascade = 1f
        Choreographer.getInstance().postFrameCallback(entranceCallback)
    }
    fun cancelEntrance() {
        stopEntranceLoop()
        revealDeferRest = false
        restoreHomeRestState()
    }
    private fun stopEntranceLoop() {
        entranceRunning = false
        entranceStartNs = 0L
        entranceItems = emptyList()
        Choreographer.getInstance().removeFrameCallback(entranceCallback)
    }
    private fun restoreHomeRestState() {
        revealCascade = 1f; revealDockCascade = 1f
        revealApplied = false
        revealDeferRest = false
        invalidateRevealCache()
        HomeEditItemView.interactiveBakeLimit = HomeEditItemView.MAX_SPRITE_BAKES_PER_FRAME
        for (v in workspaceItems() + listOf(dock, dots, searchButton)) {
            v.animate().cancel()
            v.alpha = 1f
            v.translationX = 0f; v.translationY = 0f
            v.scaleX = 1f; v.scaleY = 1f
        }
    }
    private val entranceCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!entranceRunning) return
            if (entranceStartNs == 0L) entranceStartNs = frameTimeNanos
            val elapsedMs = (frameTimeNanos - entranceStartNs) / 1_000_000f
            var finished = true
            val list = entranceItems
            for (i in 0 until list.size) {
                val item = list[i]
                val t = HomeEntrance.progress(elapsedMs, item.weight)
                if (t < 1f) finished = false
                applyEntranceStep(item, t)
            }
            if (finished) {
                revealCascade = 1f; revealDockCascade = 1f
                revealApplied = false
                revealDeferRest = false
                invalidateRevealCache()
                stopEntranceLoop()
                HomeEditItemView.interactiveBakeLimit = HomeEditItemView.MAX_SPRITE_BAKES_PER_FRAME
                refreshLiveGlass()
                dock.invalidate()
                searchButton.invalidate()
                if (active) {
                    removeCallbacks(deferredWidgetListen)
                    controller.setVisible(true)
                    scheduleSpritePrewarm()
                }
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
    private fun applyEntranceStep(item: HomeEntranceItem, t: Float) {
        val eased = HomeEntrance.ease(t)
        val fade = HomeEntrance.alpha(t)
        item.view.alpha = (item.startAlpha + (1f - item.startAlpha) * fade).coerceIn(0f, 1f)
        val scale = item.startScale + (1f - item.startScale) * eased
        item.view.scaleX = scale; item.view.scaleY = scale
        item.view.translationY = item.startLift * (1f - eased)
    }
    fun revealFromUnlock() {
        // The state change arms the cascade; MainActivity plays it when the unlock
        // spring lands, so the drag, the release and the cascade are one gesture.
        // Item transforms are NOT reset here: the lock scene still owns them and any
        // reset would flash every icon opaque for one frame.
        stopEntranceLoop()
        revealDeferRest = true
        invalidateRevealCache()
        revealCascade = -1f
        revealDockCascade = -1f
    }
    private fun cancelReveal() {
        stopEntranceLoop()
        revealCascade = -1f; revealDockCascade = -1f
        revealApplied = false
        revealDeferRest = false
        invalidateRevealCache()
        HomeEditItemView.interactiveBakeLimit = HomeEditItemView.MAX_SPRITE_BAKES_PER_FRAME
        for(v in workspaceItems()+listOf(dock,dots,searchButton)) {
            v.animate().cancel(); v.animate().setStartDelay(0L).setUpdateListener(null); v.setLayerType(View.LAYER_TYPE_NONE,null); v.alpha=1f; v.translationX=0f; v.translationY=0f; v.scaleX=1f; v.scaleY=1f
        }
    }
    private fun launchApp(key: String) {
        if(active) controller.launch(key) // Only the phone's own activity transition.
    }
    fun refreshMedia() {
        if (!active) return
        val state = music()
        if (state == lastMusic) return
        lastMusic = state
        val ids = controller.layout.items.filter { it.kind == "music" }.map { it.id }.toSet()
        fun refresh(view: View) {
            if (view is HomeBuiltinView) view.invalidate()
            if (view is ViewGroup) for (i in 0 until view.childCount) refresh(view.getChildAt(i))
        }
        for (p in 0 until pager.childCount) {
            val page = pager.getChildAt(p) as ViewGroup
            for (i in 0 until page.childCount) if (page.getChildAt(i).tag in ids) refresh(page.getChildAt(i))
        }
    }
    private fun refreshMaterial(v: View) {
        if (v is HomeGlassFrame) v.requestGlassRefresh(immediateIfVisible = true)
        else if (v is HomeBuiltinView) v.invalidate()
        if (v is ViewGroup) for (i in 0 until v.childCount) refreshMaterial(v.getChildAt(i))
    }
    fun refreshGlass() {
        if(active && !pager.isMoving && resizeSession==null) {
            // Immediately invalidate the visible page; mark off-screen pages dirty with ZERO
            // off-screen GPU work so every folder redraws fresh Liquid Glass on viewport entry.
            if (pager.childCount > 0) {
                val cur = pager.currentPage.coerceIn(0, pager.childCount - 1)
                for (p in 0 until pager.childCount) {
                    val pageView = pager.getChildAt(p)
                    if (p == cur) {
                        refreshMaterial(pageView)
                    } else if (pageView is HomePageView) {
                        pageView.syncGlassFrames()
                        for (g in pageView.glassFrames) g.requestGlassRefresh(immediateIfVisible = false)
                    }
                }
            }
            refreshMaterial(dock)
            searchButton.syncLiveRefraction()
            searchButton.invalidate()
            if(tools.visibility==VISIBLE) for(i in 0 until tools.childCount) tools.getChildAt(i).invalidate()
        }
    }
    /** Cancel any stale fade/squish animation and guarantee the item stays visible at rest. */
    private fun restoreItemVisibility(view: View) {
        view.animate().cancel()
        view.alpha=1f; view.scaleX=1f; view.scaleY=1f
        view.translationX=0f; view.translationY=0f; view.translationZ=0f
        if (!jiggleRunning) view.rotation=0f
        (view as? HomeEditItemView)?.resetBodyMotion()
    }
    private fun resetMenuAnchorTransform() {
        MenuDragPanel.clearAnchorGooRenderEffect(activeMenuAnchorTile)
        activeMenuAnchorTile = null
        val anchor = activeMenuAnchor ?: return
        activeMenuAnchor = null
        (anchor as? HomeEditItemView)?.suppressAppSprite = false
        anchor.animate().cancel()
        anchor.alpha = 1f
        anchor.scaleX = 1f
        anchor.scaleY = 1f
        anchor.translationY = 0f
        anchor.translationZ = 0f
        (anchor as? HomeEditItemView)?.resetBodyMotion()
    }
    /** Sample dominant color near the menu-facing edge of an app icon for a seamless liquid tether tint. */
    private fun sampleAnchorEdgeColor(tile: View, menuBelow: Boolean): Int {
        fun findIconImage(v: View): ImageView? {
            if (v is ImageView && v.drawable != null) return v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) findIconImage(v.getChildAt(i))?.let { return it }
            }
            return null
        }
        val iv = findIconImage(tile) ?: return MenuDragPanel.MENU_SURFACE_COLOR
        val bmp = (iv.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            ?.takeIf { !it.isRecycled && it.width > 4 && it.height > 4 }
            ?: return MenuDragPanel.MENU_SURFACE_COLOR
        if (android.os.Build.VERSION.SDK_INT >= 26 && bmp.config == Bitmap.Config.HARDWARE) {
            return MenuDragPanel.MENU_SURFACE_COLOR
        }
        return runCatching {
            val y = if (menuBelow) (bmp.height * 0.84f).roundToInt().coerceIn(0, bmp.height - 1)
            else (bmp.height * 0.16f).roundToInt().coerceIn(0, bmp.height - 1)
            var rSum = 0; var gSum = 0; var bSum = 0; var n = 0
            for (fx in floatArrayOf(0.32f, 0.50f, 0.68f)) {
                val x = (bmp.width * fx).roundToInt().coerceIn(0, bmp.width - 1)
                val px = bmp.getPixel(x, y)
                if (Color.alpha(px) >= 120) {
                    rSum += Color.red(px); gSum += Color.green(px); bSum += Color.blue(px); n++
                }
            }
            if (n > 0) Color.rgb(rSum / n, gSum / n, bSum / n) else MenuDragPanel.MENU_SURFACE_COLOR
        }.getOrDefault(MenuDragPanel.MENU_SURFACE_COLOR)
    }
    private fun shouldJiggle(): Boolean =
        editing && active && glassOverlay == null && searchOverlay == null

    /**
     * Deterministic per-item iPhone-style jiggle angle in degrees:
     * - 1x1 app icons & folders wiggle ~±2.25° at 3.55–4.15 Hz with per-item phase & direction.
     * - Larger widgets scale down proportionally so wide cards wobble subtly without shearing.
     * - Smooth 140ms fade-in envelope on entering edit mode.
     */
    internal fun jiggleAngleFor(item: HomeItem, elapsedSec: Float): Float {
        val h = item.id.hashCode()
        val seed = (h and 0x7fffffff)
        val dir = if ((seed and 1) == 0) 1f else -1f
        val phase = ((seed % 628) / 100f)
        val freqHz = 3.55f + ((seed ushr 4) % 61) * 0.01f
        val maxSpan = maxOf(item.spanX, item.spanY)
        val area = item.spanX * item.spanY
        val amp = when {
            item.kind == "app" || item.kind == "folder" || area <= 1 -> 2.25f
            maxSpan >= 4 || area >= 6 -> 0.50f
            maxSpan >= 3 -> 0.72f
            else -> 1.05f
        }
        val env = (elapsedSec / 0.14f).coerceIn(0f, 1f)
        val smoothEnv = env * env * (3f - 2f * env)
        val angleRad = (elapsedSec * freqHz * 2.0 * Math.PI + phase).toFloat()
        return dir * amp * smoothEnv * kotlin.math.sin(angleRad)
    }

    private fun ensureJiggleParams() {
        val layoutItems = controller.layout.items
        if (!jiggleParamsDirty && jiggleParamsById.size == layoutItems.size) return
        jiggleParamsDirty = false
        jiggleParamsGen++
        jiggleItemsById.clear()
        jiggleParamsById.clear()
        for (i in 0 until layoutItems.size) {
            val item = layoutItems[i]
            jiggleItemsById[item.id] = item
            val seed = item.id.hashCode() and 0x7fffffff
            val dir = if ((seed and 1) == 0) 1f else -1f
            val phase = (seed % 628) / 100f
            val freqHz = 3.55f + ((seed ushr 4) % 61) * 0.01f
            val maxSpan = maxOf(item.spanX, item.spanY)
            val area = item.spanX * item.spanY
            val amp = when {
                item.kind == "app" || item.kind == "folder" || area <= 1 -> 2.25f
                maxSpan >= 4 || area >= 6 -> 0.50f
                maxSpan >= 3 -> 0.72f
                else -> 1.05f
            }
            jiggleParamsById[item.id] = JiggleEntry(
                id = item.id,
                dir = dir,
                phase = phase,
                freqRad = (freqHz * 2.0 * Math.PI).toFloat(),
                amp = amp
            )
        }
    }

    private var jiggleRotatedPageMask = 0
    private var jiggleLastElapsedSec = -1f
    private var jiggleScrollTick = 0
    private var jiggleStopAnim: ValueAnimator? = null

    internal fun applyJiggleFrame(elapsedSec: Float) {
        jiggleStopAnim?.let { it.cancel(); jiggleStopAnim = null }
        val timing = perf.isSamplingActive
        val t0 = if (timing) android.os.SystemClock.elapsedRealtimeNanos() else 0L
        ensureJiggleParams()
        val env = (elapsedSec / 0.14f).coerceIn(0f, 1f)
        val smoothEnv = env * env * (3f - 2f * env)
        val count = pager.childCount
        val pw = pager.width
        val scrollX = pager.scrollX
        val isPaging = pager.isMoving && pw > 0 && count > 0
        val minPage: Int
        val maxPage: Int
        if (isPaging) {
            minPage = kotlin.math.floor(scrollX.toFloat() / pw).toInt().coerceIn(0, count - 1)
            maxPage = kotlin.math.ceil(scrollX.toFloat() / pw).toInt().coerceIn(0, count - 1)
        } else {
            val curPage = pager.currentPage.coerceIn(0, (count - 1).coerceAtLeast(0))
            minPage = curPage
            maxPage = curPage
        }
        // Cull horizontally off-screen icons during swipes and stagger visible rotation writes
        // (including across 33ms recovery frames up to 60ms so a single drop never causes a burst,
        // and interleaving dense pages on 90/120Hz displays for an effective smooth 60Hz wobble).
        val dt = if (jiggleLastElapsedSec >= 0f) elapsedSec - jiggleLastElapsedSec else 1f
        jiggleLastElapsedSec = elapsedSec
        val continuousFrame = dt in 0.001f..0.060f
        var visibleCount = 0
        if (continuousFrame && count > 0) {
            for (p in minPage..maxPage) {
                visibleCount += (pager.getChildAt(p) as? ViewGroup)?.childCount ?: 0
            }
        }
        val isResizing = resizeSession != null
        val alternateDensePages = visibleCount > 24
        val jiggleStride = when {
            !continuousFrame -> 1
            isPaging && alternateDensePages -> 3
            isPaging && visibleCount > 14 -> 2
            isResizing && visibleCount > 10 -> 3
            !isPaging && dt < 0.012f && visibleCount >= 16 -> 2
            else -> 1
        }
        val activeSlot = if (jiggleStride > 1) (++jiggleScrollTick % jiggleStride) else 0
        val minRotDelta = if (isPaging || isResizing) 0.16f else 0.05f
        val activeResizeId = resizeSession?.id
        val gen = jiggleParamsGen
        val curDragId = dragId
        val marginPx = 16f
        for (p in 0 until count) {
            val pageView = pager.getChildAt(p) as? ViewGroup ?: continue
            val bit = if (p < 31) (1 shl p) else 0
            if (p in minPage..maxPage) {
                if (pageView.alpha <= 0.02f) continue
                jiggleRotatedPageMask = jiggleRotatedPageMask or bit
                val pageScreenX = if (isPaging) (pageView.left - scrollX + pageView.translationX) else 0f
                val cc = pageView.childCount
                for (i in 0 until cc) {
                    if (jiggleStride > 1 && ((i + p) % jiggleStride) != activeSlot) continue
                    val child = pageView.getChildAt(i)
                    if (isPaging) {
                        val cl = pageScreenX + child.left + child.translationX
                        if (cl + child.width < -marginPx || cl > pw + marginPx) continue
                    }
                    updateJiggleChild(child, curDragId, activeResizeId, gen, smoothEnv, elapsedSec, minRotDelta)
                }
            } else if (bit == 0 || (jiggleRotatedPageMask and bit) != 0) {
                for (i in 0 until pageView.childCount) {
                    val c = pageView.getChildAt(i)
                    if (c.rotation != 0f) c.rotation = 0f
                }
                jiggleRotatedPageMask = jiggleRotatedPageMask and bit.inv()
            }
        }
        if (jiggleStride == 1 || activeSlot == 0) {
            for (i in 0 until dock.childCount) {
                updateJiggleChild(dock.getChildAt(i), curDragId, activeResizeId, gen, smoothEnv, elapsedSec, minRotDelta)
            }
        }
        if (timing) {
            perf.recordWork("home.jiggleFrame", (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
        }
    }

    private fun updateJiggleChild(
        v: View,
        curDragId: String?,
        activeResizeId: String?,
        gen: Int,
        smoothEnv: Float,
        elapsedSec: Float,
        minRotDelta: Float
    ) {
        if (v.visibility != VISIBLE) {
            if (v.rotation != 0f) v.rotation = 0f
            return
        }
        val editView = v as? HomeEditItemView
        val entry: JiggleEntry
        if (editView != null && editView.jiggleEntryGen == gen) {
            entry = editView.jiggleEntryRef as? JiggleEntry ?: return
            if (entry.id == curDragId || entry.id == activeResizeId) {
                if (v.rotation != 0f) v.rotation = 0f
                return
            }
        } else {
            val id = v.tag as? String ?: return
            if (id == curDragId || id == activeResizeId) {
                if (v.rotation != 0f) v.rotation = 0f
                return
            }
            entry = jiggleParamsById[id] ?: return
            if (editView != null) {
                editView.jiggleEntryRef = entry
                editView.jiggleEntryGen = gen
            }
        }
        val vw = v.width
        val vh = v.height
        if (vw > 0 && vh > 0) {
            if (editView != null) {
                if (editView.jigglePivotW != vw || editView.jigglePivotH != vh) {
                    editView.jigglePivotW = vw
                    editView.jigglePivotH = vh
                    v.pivotX = vw * 0.5f
                    v.pivotY = vh * 0.46f
                }
            } else {
                val px = vw * 0.5f
                val py = vh * 0.46f
                if (kotlin.math.abs(v.pivotX - px) > 0.25f) v.pivotX = px
                if (kotlin.math.abs(v.pivotY - py) > 0.25f) v.pivotY = py
            }
        }
        val target = entry.dir * entry.amp * smoothEnv * kotlin.math.sin(elapsedSec * entry.freqRad + entry.phase)
        if (kotlin.math.abs(v.rotation - target) >= minRotDelta) {
            v.rotation = target
        }
    }

    private fun stopJiggleLoop(animateReset: Boolean) {
        if (jiggleRunning) {
            jiggleRunning = false
            jiggleStartNs = 0L
            Choreographer.getInstance().removeFrameCallback(jiggleCallback)
        }
        jiggleStopAnim?.let { it.cancel(); jiggleStopAnim = null }
        val curPage = pager.currentPage.coerceIn(0, (pager.childCount - 1).coerceAtLeast(0))
        val doAnim = animateReset && isAttachedToWindow && active
        var animViews: ArrayList<View>? = null
        var animStarts: FloatArray? = null
        var animCount = 0
        fun recordOrReset(v: View, allowAnimate: Boolean) {
            val r = v.rotation
            if (r == 0f) return
            if (!allowAnimate || kotlin.math.abs(r) < 0.08f) {
                v.rotation = 0f
                return
            }
            val list = animViews ?: ArrayList<View>(28).also { animViews = it }
            list.add(v)
            val arr = animStarts ?: FloatArray(32).also { animStarts = it }
            val nextArr = if (animCount < arr.size) arr else arr.copyOf(arr.size * 2).also { animStarts = it }
            nextArr[animCount++] = r
        }
        for (p in 0 until pager.childCount) {
            val bit = if (p < 31) (1 shl p) else 0
            if (p != curPage && bit != 0 && (jiggleRotatedPageMask and bit) == 0) continue
            val pageView = pager.getChildAt(p) as? ViewGroup ?: continue
            val allowAnim = doAnim && p == curPage
            for (i in 0 until pageView.childCount) {
                recordOrReset(pageView.getChildAt(i), allowAnim)
            }
        }
        for (i in 0 until dock.childCount) {
            recordOrReset(dock.getChildAt(i), doAnim)
        }
        jiggleRotatedPageMask = 0
        val targets = animViews
        val starts = animStarts
        if (targets != null && starts != null && animCount > 0) {
            // Single shared ValueAnimator replaces 30-60 concurrent ViewPropertyAnimator instances.
            val n = animCount
            jiggleStopAnim = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 110L
                addUpdateListener { a ->
                    val f = a.animatedValue as Float
                    for (i in 0 until n) targets[i].rotation = starts[i] * f
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        for (i in 0 until n) targets[i].rotation = 0f
                        if (jiggleStopAnim === animation) jiggleStopAnim = null
                    }
                    override fun onAnimationCancel(animation: Animator) {
                        if (jiggleStopAnim === animation) jiggleStopAnim = null
                    }
                })
                start()
            }
        }
    }

    private fun syncJiggleState(animateStop: Boolean = true) {
        if (shouldJiggle()) {
            if (!jiggleRunning) {
                jiggleRunning = true
                jiggleStartNs = 0L
                jiggleParamsDirty = true
                Choreographer.getInstance().postFrameCallback(jiggleCallback)
                perf.recordInteraction("jiggle_start", "page=${pager.currentPage}")
            }
        } else {
            val wasRunning = jiggleRunning
            stopJiggleLoop(animateReset = animateStop)
            if (wasRunning) perf.recordInteraction("jiggle_stop", "page=${pager.currentPage}")
        }
        syncPerfHomeContext()
    }
    private fun activeDragSourceAlpha(): Float = if(dragMovedFromOrigin) 0.34f else 0.90f
    /** Lazily invalidate an off-screen page's edit badges the first time it scrolls into view. */
    private fun syncPageEditingState(pageIndex: Int) {
        if (pageIndex !in 0 until pager.childCount) return
        val page = pager.getChildAt(pageIndex) as? HomePageView ?: return
        if (page.renderedEditing == editing) return
        page.renderedEditing = editing
        for (i in 0 until page.childCount) {
            val child = page.getChildAt(i)
            if (!editing && child.rotation != 0f) child.rotation = 0f
            child.invalidate()
        }
    }
    private fun needsVisibilityRestore(v: View): Boolean =
        v.alpha != 1f || v.scaleX != 1f || v.scaleY != 1f ||
            v.translationX != 0f || v.translationY != 0f || v.translationZ != 0f ||
            (!jiggleRunning && v.rotation != 0f) ||
            ((v as? HomeEditItemView)?.needsBodyRestore() == true)
    /** Guarantee no page or dock icon stays stuck at drag-ghost opacity once idle or exiting edit mode. */
    private fun restoreStaleWorkspaceVisibility(forceLastDragged: Boolean = false) {
        if (dragId != null || revealApplied || entranceRunning) return
        val hiddenFolderId = folderWindow?.item?.id
        val lastId = if (forceLastDragged) lastDraggedItemId else null
        for (p in 0 until pager.childCount) {
            val pg = pager.getChildAt(p) as? ViewGroup ?: continue
            for (i in 0 until pg.childCount) {
                val c = pg.getChildAt(i)
                if (c.tag != hiddenFolderId && ((lastId != null && c.tag == lastId) || needsVisibilityRestore(c))) {
                    restoreItemVisibility(c)
                }
            }
        }
        for (i in 0 until dock.childCount) {
            val c = dock.getChildAt(i)
            if (c.tag != hiddenFolderId && ((lastId != null && c.tag == lastId) || needsVisibilityRestore(c))) {
                restoreItemVisibility(c)
            }
        }
    }
    private fun setEditing(value: Boolean) = setEditing(value, keepFolderWindow = false)
    private fun setEditing(value: Boolean, keepFolderWindow: Boolean) {
        val count = pager.childCount
        val pw = pager.width
        val minVis: Int
        val maxVis: Int
        if (count <= 0) {
            minVis = 0; maxVis = -1
        } else if (pager.isMoving && pw > 0) {
            minVis = kotlin.math.floor(pager.scrollX.toFloat() / pw).toInt().coerceIn(0, count - 1)
            maxVis = kotlin.math.ceil(pager.scrollX.toFloat() / pw).toInt().coerceIn(0, count - 1)
        } else {
            val cur = pager.currentPage.coerceIn(0, count - 1)
            minVis = cur; maxVis = cur
        }
        if(value) {
            if(!keepFolderWindow && (folderDrag!=null || folderWindow!=null)) closeGlassSheet(false)
            for (p in minVis..maxVis) {
                val pg = pager.getChildAt(p) as? ViewGroup ?: continue
                for (i in 0 until pg.childCount) (pg.getChildAt(i) as? HomeEditItemView)?.cancelPullOpen()
            }
            for (i in 0 until dock.childCount) (dock.getChildAt(i) as? HomeEditItemView)?.cancelPullOpen()
        } else {
            if (dragId != null) finishDrag(dragCommitted)
            finishWidgetResize(false)
            cancelDropSprings()
            stopJiggleLoop(animateReset = true)
            restoreStaleWorkspaceVisibility(forceLastDragged = true)
        }
        val wasEditing = editing
        editing = value
        // Only invalidate currently visible page(s) + dock immediately so entering edit mode
        // with 100+ apps never re-records off-screen page display lists on the tap frame.
        // Hidden pages sync their delete badges lazily via pager.onPageBecameVisible.
        for (p in minVis..maxVis) {
            val pg = pager.getChildAt(p) as? ViewGroup ?: continue
            if (pg is HomePageView) pg.renderedEditing = value
            for (i in 0 until pg.childCount) {
                val child = pg.getChildAt(i)
                child.invalidate()
                if (!value) (child as? ViewGroup)?.getChildAt(0)?.let { (it as? HomeGlassFrame)?.requestGlassRefresh() }
            }
        }
        for (i in 0 until dock.childCount) {
            val child = dock.getChildAt(i)
            child.invalidate()
            if (!value) (child as? ViewGroup)?.getChildAt(0)?.let { (it as? HomeGlassFrame)?.requestGlassRefresh() }
        }
        if (wasEditing != value) {
            perf.recordInteraction(if (value) "edit_mode_enter" else "edit_mode_exit", "page=${pager.currentPage}")
            syncPerfHomeContext()
        }
        tools.animate().cancel()
        if (value) {
            tools.visibility = VISIBLE
            if (!wasEditing) {
                tools.alpha = 0f
                tools.scaleX = 0.78f
                tools.scaleY = 0.78f
                tools.translationY = -dp(6).toFloat()
                // SettingsGlassPill.originTracker tracks scale/translation on PreDraw automatically.
                tools.animate()
                    .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                    .setDuration(260L)
                    .setInterpolator(OvershootInterpolator(1.35f))
                    .start()
            } else {
                tools.alpha = 1f; tools.scaleX = 1f; tools.scaleY = 1f; tools.translationY = 0f
            }
            for (i in 0 until tools.childCount) tools.getChildAt(i).invalidate()
        } else {
            tools.visibility = GONE
            tools.alpha = 1f; tools.scaleX = 1f; tools.scaleY = 1f; tools.translationY = 0f
        }
        syncJiggleState(animateStop = true)
        if (value) scheduleSpritePrewarm()
        if (!isLayoutRequested) requestLayout()
    }
    /**
     * Non-overlapping workspace page container so page-transition alpha (`page.alpha < 1f`)
     * avoids full-screen HWUI offscreen `saveLayerAlpha` FBOs across up to 60 rotated edit tiles,
     * while caching its edit-badge sync flag, population revision, and flat glass-frame list.
     */
    private class HomePageView(context: Context) : FrameLayout(context) {
        init { layoutDirection = LAYOUT_DIRECTION_LTR }
        var renderedEditing: Boolean = false
        var populatedRevision: Int = -1
        var populatedChildCount: Int = -1
        var glassFramesDirty: Boolean = true
        val glassFrames = ArrayList<HomeGlassFrame>(4)
        override fun hasOverlappingRendering(): Boolean = false
        fun syncGlassFrames() {
            glassFramesDirty = false
            glassFrames.clear()
            collectGlass(this)
        }
        private fun collectGlass(v: View) {
            if (v is HomeSurfaceFrame) return
            if (v is HomeGlassFrame) {
                glassFrames.add(v)
                return
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    val c = v.getChildAt(i)
                    if (c is ViewGroup && c !is HomeSurfaceFrame) collectGlass(c)
                }
            }
        }
    }

    private fun ensurePages(count: Int) {
        // During a drag/resize the logical layout may temporarily lose its last
        // page (for example while the only icon is being moved to page 0). Never
        // remove the page currently under the finger; rebuild() trims it on commit.
        val interactiveFloor=if(dragId!=null || resizeSession!=null) pager.currentPage+1 else 1
        val target = maxOf(count.coerceIn(1, LauncherLayout.MAX_PAGES),interactiveFloor)
            .coerceIn(1, LauncherLayout.MAX_PAGES)
        while (pager.childCount < target) pager.addView(HomePageView(context).apply {
            clipChildren = false; clipToPadding = false; renderedEditing = editing
        })
        while (pager.childCount > target) pager.removeViewAt(pager.childCount - 1)
    }
    private fun rebuild() {
        if (dragId != null) return
        val snapshot=controller.layout.items.map { it.copy() }
        if (lastLayout==snapshot && pager.childCount>0) { refreshAppIcons(); return }
        lastLayout=snapshot
        layoutRevision++
        cellsDirty = true
        prewarmDirty = true
        jiggleParamsDirty = true
        cancelDropSprings(); pendingAbsorbSlot=null
        resizeSpring?.cancel(); resizeSpring=null
        reflowMotion.finish(); dragGhostMotion.finish(); cancelReveal()
        ensurePages(controller.layout.pageCount)
        // Keep the existing children and diff them in place: clearing every page
        // made the whole grid blink on any add/remove/rename.
        populateVisiblePages(); rebuildDock(); updateDots(); requestLayout()
        pager.showPage(pager.currentPage, false)
    }
    private var prebuildPosted=false
    /**
     * Pages are never torn down any more: destroying a neighbour's children on
     * every page change was both the "icons disappear" flash and the hitch at
     * the start of a swipe. Distant pages are simply filled in during the next
     * idle frame in small micro-batches.
     */
    private fun populateVisiblePages() {
        val pageCount = pager.childCount
        if (pageCount == 0) return
        val cur = pager.currentPage.coerceIn(0, pageCount - 1)
        val lo = (cur - 1).coerceAtLeast(0)
        val hi = (cur + 1).coerceAtMost(pageCount - 1)
        val rev = layoutRevision
        val allItems = controller.layout.items
        val layoutClean = pagesCleanRevision == rev && lastPopulatedItemCount == allItems.size
        val canResetAlpha = dragId==null && !revealApplied && !entranceRunning && activeDropSprings.isEmpty()
        if (layoutClean) {
            var allNearReady = true
            for (i in lo..hi) {
                val hp = pager.getChildAt(i) as? HomePageView
                if (hp == null || hp.populatedRevision != rev || hp.populatedChildCount != hp.childCount) {
                    allNearReady = false; break
                }
            }
            if (allNearReady) {
                // Fast O(1) path on repeated page swipes / settles when layout didn't change.
                schedulePrebuild()
                return
            }
        }
        val itemsByPage = Array<ArrayList<HomeItem>?>(pageCount) { null }
        for (k in 0 until allItems.size) {
            val it = allItems[k]
            if (it.page in 0 until pageCount) {
                val bucket = itemsByPage[it.page] ?: ArrayList<HomeItem>(16).also { b -> itemsByPage[it.page] = b }
                bucket.add(it)
            }
        }
        var mutated = false
        val needFullSweep = !layoutClean
        val hiddenFolderId = folderWindow?.item?.id
        for (i in 0 until pageCount) {
            val near = i in lo..hi
            if (!needFullSweep && !near) continue
            val page = pager.getChildAt(i) as FrameLayout
            val hp = page as? HomePageView
            if (!needFullSweep && hp != null && hp.populatedRevision == rev && hp.populatedChildCount == page.childCount) continue
            val bucket = itemsByPage[i]
            val pageItems = if (bucket == null || bucket.isEmpty()) emptyMap()
            else HashMap<String, HomeItem>(bucket.size * 2).also { m ->
                for (b in 0 until bucket.size) { val it = bucket[b]; m[it.id] = it }
            }
            val expected = pageItems.keys
            // Remove stale children left behind by page moves/folder previews or folder target edits;
            // otherwise an invisible orphan or outdated mini-icon grid can linger on screen.
            for (c in page.childCount - 1 downTo 0) {
                val child = page.getChildAt(c)
                if (child.tag !in expected) {
                    page.removeViewAt(c)
                    hp?.glassFramesDirty = true
                    mutated = true
                } else {
                    val item = pageItems[child.tag]
                    if (item != null && shouldRebuildFolderTile(child, item) && child is ViewGroup) {
                        updateFolderTileInPlace(child, item)
                    }
                }
            }
            if (!near) {
                if (hp != null && page.childCount == (bucket?.size ?: 0)) {
                    hp.populatedRevision = rev
                    hp.populatedChildCount = page.childCount
                }
                continue
            }
            if (bucket != null && page.childCount < bucket.size) {
                val present = HashSet<Any?>(page.childCount * 2 + 4)
                for (c in 0 until page.childCount) present.add(page.getChildAt(c).tag)
                for (b in 0 until bucket.size) {
                    val item = bucket[b]
                    if (item.id !in present) {
                        page.addView(
                            makeItem(item).apply { if (item.id == dragId) alpha = activeDragSourceAlpha() },
                            FrameLayout.LayoutParams(1, 1)
                        )
                        hp?.glassFramesDirty = true
                        mutated = true
                    }
                }
            }
            hp?.populatedRevision = rev
            hp?.populatedChildCount = page.childCount
            hp?.renderedEditing = editing
            if (canResetAlpha) {
                for (c in 0 until page.childCount) {
                    val child = page.getChildAt(c)
                    if (child.tag != hiddenFolderId && child.alpha < 0.99f) {
                        child.animate().cancel(); child.alpha = 1f
                    }
                }
            }
        }
        pagesCleanRevision = rev
        lastPopulatedItemCount = allItems.size
        if (mutated) {
            cellsDirty = true
            prewarmDirty = true
            layoutCells()
        }
        schedulePrebuild()
    }
    /** Warm distant pages in tiny 6-tile idle slices (including idle edit mode), never during a swipe. */
    private fun schedulePrebuild() {
        if (prebuildPosted) return
        val rev = layoutRevision
        val pageCount = pager.childCount
        var anyPending = false
        for (i in 0 until pageCount) {
            val hp = pager.getChildAt(i) as? HomePageView
            if (hp != null && hp.populatedRevision != rev) { anyPending = true; break }
        }
        if (!anyPending) return
        prebuildPosted = true
        postDelayed({
            prebuildPosted = false
            if (!active || pager.isMoving || resizeSession != null || dragId != null) return@postDelayed
            val pc = pager.childCount
            if (pc <= 0) return@postDelayed
            val curRev = layoutRevision
            val cur = pager.currentPage.coerceIn(0, pc - 1)
            val order = (0 until pc).sortedBy { kotlin.math.abs(it - cur) }
            var added = 0
            var moreRemain = false
            val maxPerSlice = 6
            for (i in order) {
                val page = pager.getChildAt(i) as FrameLayout
                val hp = page as? HomePageView
                if (hp != null && hp.populatedRevision == curRev) continue
                val present = HashSet<Any?>(page.childCount * 2 + 4)
                for (c in 0 until page.childCount) present.add(page.getChildAt(c).tag)
                var pageComplete = true
                val allItems = controller.layout.items
                for (k in 0 until allItems.size) {
                    val item = allItems[k]
                    if (item.page != i || item.id in present) continue
                    if (added >= maxPerSlice) {
                        pageComplete = false
                        moreRemain = true
                        break
                    }
                    page.addView(makeItem(item), FrameLayout.LayoutParams(1, 1))
                    hp?.glassFramesDirty = true
                    added++
                }
                if (pageComplete) {
                    hp?.populatedRevision = curRev
                    hp?.populatedChildCount = page.childCount
                    hp?.renderedEditing = editing
                }
                if (moreRemain) break
            }
            if (added > 0) {
                cellsDirty = true
                prewarmDirty = true
                layoutCells()
            }
            if (moreRemain) schedulePrebuild()
        }, if (editing) 90L else 180L)
    }
    private fun rebuildDock() {
        dockLayoutDirty = true
        val items=controller.layout.items.filter { it.inDock }
        for(i in dock.childCount-1 downTo 0) {
            val child=dock.getChildAt(i)
            if(items.none { it.id==child.tag }) dock.removeView(child)
        }
        items.forEach { item ->
            val existing=(0 until dock.childCount).map { dock.getChildAt(it) }.firstOrNull { it.tag==item.id }
            if(existing==null) dock.addView(makeItem(item),FrameLayout.LayoutParams(1,1))
            else if(shouldRebuildFolderTile(existing,item) && existing is ViewGroup) updateFolderTileInPlace(existing,item)
        }
        if(dragId==null && !revealApplied && !entranceRunning && activeDropSprings.isEmpty()) {
            val hiddenFolderId=folderWindow?.item?.id
            for(i in 0 until dock.childCount) {
                val child=dock.getChildAt(i)
                if(child.tag!=hiddenFolderId && child.alpha<0.99f) {
                    child.animate().cancel(); child.alpha=1f
                }
            }
        }
    }
    private fun updateDots() {
        dots.setPages(pager.childCount, pager.currentPage,
            pager.scrollX.toFloat() / pager.width.coerceAtLeast(1))
    }
    private fun makeItem(item: HomeItem): View {
        val wrapper = HomeEditItemView(context, { editing }, item.kind != "app" && item.kind != "folder",
            beginResize={ beginWidgetResize(item.id) }, resize={ dx,dy -> previewWidgetResize(dx,dy) },
            endResize={ commit -> finishWidgetResize(commit) }, remove={
                val latest=liveItem(item)
                if(latest.kind=="app") showItemMenu(latest) else animateRemoveItem(latest)
            },
            dragOpen=folderDragCallbacks(item),
            isAppTile=(item.kind == "app"))
        wrapper.tag = item.id; wrapper.clipChildren = false; wrapper.clipToPadding = false; wrapper.isClickable = true
        val app = controller.apps.find { it.key == item.target }
        if (item.kind == "app") {
            val icon = HomeSurfaceFrame(context,18f,matte=controller.iconMode==HomeIconMode.DARK)
            val image = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setLayerType(View.LAYER_TYPE_NONE, null)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            applyAppIconStyle(app, item.target, image, icon, padDp = 7)
            icon.addView(image, LayoutParams(-1, -1)); wrapper.addView(icon, LayoutParams(dp(64), dp(64), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            val label = TextView(context).apply {
                text = app?.label ?: item.target.substringBefore('/').substringAfterLast('.')
                setTextColor(ink); textSize = 11f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER; setShadowLayer(3*d, 0f, d, if (ink == Color.BLACK) Color.TRANSPARENT else 0xaa000000.toInt())
                visibility = if (item.inDock) GONE else VISIBLE
            }
            wrapper.addView(label, LayoutParams(-1, dp(19), Gravity.BOTTOM))
            wrapper.contentDescription = "${app?.label ?: "تطبيق غير متاح"}؛ اضغط مطولًا للنقل"
        } else if (item.kind == "folder") {
            // Optical power 1.32f engages HOME_GLASS's curved bevel dispersion & crystal rim lift so
            // every closed folder tile displays unmistakable Liquid Glass even over smooth/dark wallpaper patches.
            val tile = HomeGlassFrame(context,backdrop,perf,shell,18f,1.32f).apply {
                tag = item.target
                // HOME_GLASS SDF & HomeLensFallback draw smooth anti-aliased rounded corners;
                // disable hard outline clipping so hover/absorb scale bounces never show a cut mask.
                clipChildren = false; clipToPadding = false; clipToOutline = false
            }
            val grid = GridLayout(context).apply {
                columnCount = 2; setPadding(dp(6),dp(6),dp(6),dp(6))
                clipChildren = false; clipToPadding = false
            }
            tile.addView(grid, LayoutParams(-1,-1))
            wrapper.addView(tile, LayoutParams(dp(60),dp(60),Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(2) })
            wrapper.addView(TextView(context).apply {
                textSize=10f; gravity=Gravity.CENTER; setTextColor(ink); maxLines=1
                ellipsize=android.text.TextUtils.TruncateAt.END
                setShadowLayer(3*d, 0f, d, if (ink == Color.BLACK) Color.TRANSPARENT else 0xb3000000.toInt())
                if(item.inDock) visibility=GONE
            }, LayoutParams(-1,dp(19),Gravity.BOTTOM))
            updateFolderTileInPlace(wrapper, item)
        } else if (item.kind == "widget") {
            // Third-party Android AppWidgets (e.g. Google Search bar): NO opaque dark box behind them;
            // ExternalWidgetGlassFrame keeps the background completely transparent and draws the soft
            // fading directional white inner shadow/glow directly over the widget's own contour.
            val hostFrame = ExternalWidgetGlassFrame(context)
            val widget = controller.widgetView(item)
            val content: View = widget ?: TextView(context).apply {
                text = "الويدجت غير متاح\nاضغط للتعديل أو الإزالة"
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 22f * d
                    setColor(0x9916181F.toInt())
                }
            }
            hostFrame.addView(content, LayoutParams(-1, -1))
            wrapper.addView(hostFrame, LayoutParams(-1, -1))
            applyWidgetColorStyle(wrapper, item.id)
            wrapper.contentDescription = "ويدجت ${item.kind}؛ اضغط مطولًا للخيارات والألوان أو النقل"
            hostFrame.isClickable = false
        } else {
            val card = HomeSurfaceFrame(context,27f)
            val content = HomeBuiltinView(context, item.kind, music, item.id).apply { this.ink = Color.WHITE }
            card.addView(content, LayoutParams(-1, -1)); wrapper.addView(card, LayoutParams(-1, -1))
            applyWidgetColorStyle(wrapper, item.id)
            wrapper.contentDescription = "ويدجت ${HomeWidgetsContent.titleFor(item.kind)}؛ اضغط مطولًا للخيارات والألوان أو النقل"
            card.isClickable = false
        }
        wrapper.setOnClickListener {
            if (!active) return@setOnClickListener
            if (dragId != null || dragSession != null || folderDrag != null || activeFolderItemDrag != null || wrapper.isPullingFolder) return@setOnClickListener
            val latest=liveItem(item)
            if (!editing && latest.kind=="folder" && wasJustDragged(latest.id)) return@setOnClickListener
            if (editing) { showItemMenu(latest) } else when (latest.kind) {
                "app" -> launchApp(latest.target)
                "folder" -> showFolder(latest)
                "music" -> toggleMusic()
                "photo" -> if (!WidgetPhotoStore.hasPhoto(context, latest.id)) controller.pickWidgetPhoto(latest.id) else showItemMenu(latest)
                "weekday" -> {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    val next = HomeWidgetsContent.cycleWeekdayStyle(context, latest.id)
                    findBuiltinView(wrapper)?.pulseContentTransition()
                    val name = when (next) { 0 -> "رقعة ذهبي"; 1 -> "رقعة فضّي"; else -> "نسخ أميري سماوي" }
                    notify("الخط: $name")
                }
                "ayah" -> {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    HomeWidgetsContent.advanceAyah(context, latest.id)
                    findBuiltinView(wrapper)?.pulseContentTransition()
                }
                "hadith" -> {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    HomeWidgetsContent.advanceHadith(context, latest.id)
                    findBuiltinView(wrapper)?.pulseContentTransition()
                }
                "quote" -> {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    HomeWidgetsContent.advanceQuote(context, latest.id)
                    findBuiltinView(wrapper)?.pulseContentTransition()
                }
                "dhikr" -> {
                    val completed = HomeWidgetsContent.tapDhikr(context, latest.id)
                    performHapticFeedback(if (completed) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.CLOCK_TICK)
                    findBuiltinView(wrapper)?.pulseContentTransition()
                    if (completed) notify("تقبّل الله • انتقل للذكر التالي")
                }
                "hijri" -> {
                    val h = HomeWidgetsContent.currentHijriDate()
                    notify("${HomeWidgetsContent.toArabicDigits(h.day.toString())} ${h.monthName} ${HomeWidgetsContent.toArabicDigits(h.year.toString())} هـ")
                }
                "calendar" -> try { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("content://com.android.calendar/time/${System.currentTimeMillis()}"))) } catch (_: Exception) { notify("التاريخ الحالي معروض؛ لا يوجد تطبيق تقويم متاح") }
                "clock" -> try { context.startActivity(android.content.Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)) } catch (_: Exception) { notify("لا يوجد تطبيق منبه متاح") }
                else -> showItemMenu(latest)
            }
        }
        wrapper.setOnLongClickListener {
            // Never hijack an active folder pull-to-open or open folder window into a move drag.
            if(wrapper.isPullingFolder || folderDrag!=null || (folderWindow!=null && !folderWindow!!.closing)) {
                return@setOnLongClickListener false
            }
            if(folderWindow!=null || glassOverlay!=null) closeGlassSheet(false)
            wrapper.cancelPullOpen()
            if(dragId!=null) finishDrag(false)
            val wasEditing=editing
            setEditing(true)
            val latest=liveItem(item)
            restoreItemVisibility(wrapper)
            cancelDropSprings(); reflowMotion.finish(); dragGhostMotion.finish(); cancelReveal()
            restoreItemVisibility(wrapper)
            controller.beginWorkspaceEdit()
            dragId=latest.id; dragSession=HomeDragSession(controller.layout,latest.id); dragCommitted=false
            dragMovedFromOrigin=false
            dragStartedOutsideEdit=!wasEditing
            dragOriginSlot=(if(latest.inDock) -1 else latest.page) to latest.cell
            val grabX=if(!wrapper.lastDownX.isNaN()) wrapper.lastDownX.coerceIn(0f,wrapper.width.toFloat().coerceAtLeast(1f)) else wrapper.width*0.5f
            val grabY=if(!wrapper.lastDownY.isNaN()) wrapper.lastDownY.coerceIn(0f,wrapper.height.toFloat().coerceAtLeast(1f)) else wrapper.height*0.5f
            dragGrabOffset=grabX to grabY
            val shadow=SafeDragShadowBuilder(wrapper,grabX,grabY)
            if(wrapper.startDragAndDrop(ClipData.newPlainText("home-item",latest.id),shadow,latest.id,View.DRAG_FLAG_OPAQUE)) {
                // Keep the selected tile visible (never fire a lingering alpha(0f)
                // animator that can outlive a quick release and hide the item);
                // dim gently into a slot ghost only once the finger moves to a new cell.
                wrapper.animate().cancel()
                wrapper.alpha=activeDragSourceAlpha()
            } else {
                dragId=null; dragSession=null; dragMovedFromOrigin=false; dragStartedOutsideEdit=false; dragOriginSlot=null; dragGrabOffset=null
                controller.endWorkspaceEdit()
                restoreItemVisibility(wrapper)
            }
            true
        }
        wrapper.setOnTouchListener { v, ev ->
            if(ev.actionMasked==MotionEvent.ACTION_DOWN && dragId!=null) finishDrag(false)
            if (item.kind == "app" && !editing && dragId == null) when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.94f).scaleY(0.94f).setStartDelay(0L).setDuration(90L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setStartDelay(0L).setDuration(240L).setInterpolator(OvershootInterpolator(0.5f)).start()
                    if(dragId==null && folderWindow?.item?.id!=item.id && !revealApplied && !entranceRunning) v.alpha=1f
                }
            }
            false
        }
        return wrapper
    }
    private fun showFolder(item: HomeItem) {
        if(dragId!=null || dragSession!=null) return
        showFolderContents(liveItem(item))
    }
    private fun showItemMenu(item: HomeItem) {
        openAnchoredItemMenu(item,startInFolderEditor=false)
    }
    /** Average perceived luminance (0..1) behind the menu rectangle for adaptive iOS 26.2 light/dark crystal. */
    private fun sampleMenuRegionLuminance(bmp: Bitmap?, left: Float, top: Float, right: Float, bottom: Float): Float {
        if(bmp==null || bmp.isRecycled || bmp.width<=0 || bmp.height<=0 || width<=0 || height<=0) {
            return if(ink==Color.BLACK) 0.72f else 0.42f
        }
        val sx=bmp.width.toFloat()/width.toFloat()
        val sy=bmp.height.toFloat()/height.toFloat()
        val x0=(left*sx).roundToInt().coerceIn(0,bmp.width-1)
        val x1=(right*sx).roundToInt().coerceIn(x0,bmp.width-1)
        val y0=(top*sy).roundToInt().coerceIn(0,bmp.height-1)
        val y1=(bottom*sy).roundToInt().coerceIn(y0,bmp.height-1)
        var sum=0.0
        var count=0
        for(iy in 0..4) {
            val py=y0+((y1-y0)*iy)/4
            for(ix in 0..4) {
                val px=x0+((x1-x0)*ix)/4
                val c=bmp.getPixel(px,py)
                sum+=(0.2126*Color.red(c)+0.7152*Color.green(c)+0.0722*Color.blue(c))/255.0
                count++
            }
        }
        return if(count>0) (sum/count).toFloat() else 0.5f
    }
    /** Whisper-thin hairline separating logical groups inside the iOS 26.2 Liquid Glass menu. */
    private fun menuHairline(lightGlass: Boolean, insetDp: Int = 12): View = View(context).apply {
        setBackgroundColor(if(lightGlass) 0x1e000000 else 0x24ffffff)
        layoutParams=LinearLayout.LayoutParams(-1,maxOf(1,(0.7f*d).roundToInt())).apply {
            leftMargin=dp(insetDp); rightMargin=dp(insetDp)
            topMargin=dp(3); bottomMargin=dp(3)
        }
    }
    /**
     * Opens the iOS 26.2 Beta 3 Liquid Glass anchored popup menu (tag="menuSpring"):
     * - Luminous frosted crystal card refracting the live wallpaper directly behind it
     *   (without blurring the rest of the screen), adapting ink to background luminance.
     * - Elastic metaball bud -> pear/teardrop -> spherical barrel-lens -> sharp 28dp card morph.
     * - Clean minimalist inline SF-Symbol monochrome stroke icons & whisper-thin hairline groups.
     * - Folder editing morphs smoothly IN PLACE inside this exact same MenuDragPanel.
     */
    private fun openAnchoredItemMenu(item: HomeItem, startInFolderEditor: Boolean) {
        val latest=liveItem(item)
        val anchor=workspaceItems().firstOrNull { it.tag==latest.id } ?: return
        closeGlassSheet(); closeSearch()
        val system=latest.kind=="app" && controller.isSystemApp(latest.target)
        val primaryActions=when {
            latest.kind=="folder" -> listOf("فتح المجلد","تعديل المجلد")
            latest.kind=="app" -> listOf(
                if(system) "تعطيل التطبيق أو إزالة تحديثاته" else "معلومات التطبيق",
                "لون الأيقونة",
                "إنشاء مجلد زجاجي مع عدة تطبيقات",
                "تعديل الشاشة الرئيسية"
            )
            latest.kind=="photo" -> buildList {
                add(if (WidgetPhotoStore.hasPhoto(context, latest.id)) "تغيير الصورة" else "اختيار صورة من الجهاز")
                if (WidgetPhotoStore.hasPhoto(context, latest.id)) add("إزالة الصورة")
                add("لون الويدجت")
                add("تعديل الحجم والمكان")
            }
            latest.kind=="weekday" -> listOf("تبديل الخط المزخرف", "لون الويدجت", "تعديل الحجم والمكان")
            latest.kind=="ayah" -> listOf("الآية التالية", "لون الويدجت", "تعديل الحجم والمكان")
            latest.kind=="hadith" -> listOf("الحديث التالي", "لون الويدجت", "تعديل الحجم والمكان")
            latest.kind=="dhikr" -> listOf("الذكر التالي", "تصفير العدّاد", "لون الويدجت", "تعديل الحجم والمكان")
            latest.kind=="quote" -> listOf("الحكمة التالية", "لون الويدجت", "تعديل الحجم والمكان")
            else -> listOf("لون الويدجت", "تعديل الحجم والمكان")
        }
        val secondaryActions=when {
            latest.kind=="folder" -> listOf("إزالة المجلد من الرئيسية")
            latest.kind=="app" -> listOf(
                "إزالة الاختصار من الرئيسية",
                if(system) "تطبيق نظام محمي • لا يمكن حذفه كالمعتاد" else "إلغاء تثبيت التطبيق"
            )
            else -> listOf("إزالة الويدجت")
        }
        val title=when {
            latest.kind=="app" -> controller.apps.find { it.key==latest.target }?.label ?: "تطبيق"
            latest.kind=="folder" -> folderTitle(latest,latest.target.split('\n').filter { it.isNotBlank() })
            latest.kind=="widget" -> "ويدجت تطبيق"
            else -> HomeWidgetsContent.titleFor(latest.kind)
        }
        val appIcon=if(latest.kind=="app") controller.apps.find { it.key==latest.target }?.iconFor(controller.iconMode) else null
        val menuW=dp(252)
        // Capture one fast blurred workspace snapshot for real glass refraction right behind the card.
        val menuSnap=captureFolderBlurBackdrop(null)
        val estH=dp(if(latest.kind=="folder") 250 else if(latest.kind=="app") 340 else 190)
        val (estX, estY, _)=computeMenuPos(menuW,estH,anchor,0)
        // Always use the user-requested #1D1E20 dark smoked Liquid Glass tint with crisp white ink;
        // region luminance modulates only subtle scrim depth so live folder previews stay vivid.
        val regionLum=sampleMenuRegionLuminance(menuSnap,estX,estY,estX+menuW,estY+estH)
        val lightGlass=false
        val primaryInk=0xfff5f6fa.toInt()
        val secondaryInk=0xa8f2f2f7.toInt()

        var imeBottom=0
        // Gentle dimming so the tapped folder/app tile beside the menu stays clearly legible during live preview.
        val overlay=FrameLayout(context).apply {
            isClickable=true; setBackgroundColor(if(regionLum>=0.5f) 0x16000000 else 0x20000000)
            setOnClickListener { hideSoftKeyboard(this); closeGlassSheet(true) }
            tag="menuSpring"; alpha=0f
        }
        val panel=MenuDragPanel(context).apply {
            isClickable=true
            contentDescription=title
            setGlassBackdrop(menuSnap,width,height,lightGlass)
            onDismiss={ hideSoftKeyboard(this); closeGlassSheet(true) }
        }
        val stage=FrameLayout(context).apply { clipChildren=true; clipToPadding=false }
        var currentBody: View? = null

        fun anchorCenter(): Pair<Float,Float> {
            val visualTile: View = if (latest.kind == "app" || latest.kind == "folder") {
                val inner = (anchor as? HomeEditItemView)?.getChildAt(0) ?: anchor
                if (inner is LinearLayout && inner.childCount > 0) inner.getChildAt(0) else inner
            } else anchor
            val target = if (visualTile.width > 0 && visualTile.height > 0) visualTile else anchor
            val anchorLoc=IntArray(2); val homeLoc=IntArray(2)
            target.getLocationInWindow(anchorLoc); getLocationInWindow(homeLoc)
            val cx=anchorLoc[0]-homeLoc[0]+target.width*0.5f
            val cy=anchorLoc[1]-homeLoc[1]+target.height*(if (target === anchor && (latest.kind == "app" || latest.kind == "folder")) 0.44f else 0.5f)
            return cx to cy
        }

        fun updateAnchorMetrics(pw: Int, panelX: Float, pivotY: Float) {
            val (ax, _)=anchorCenter()
            val normX=(((ax-panelX)/pw.coerceAtLeast(1).toFloat())-0.5f)*2f
            panel.setMorphAnchor(anchorAbovePanel=pivotY<1f, normalizedOffsetX=normX)
        }

        var anchoredBelowInitialized=false
        var initialAnchoredBelow=true
        var initialRestX=estX
        var initialRestY=estY
        var initialRestBottom=estY+estH

        /**
         * Keep the anchored card in its EXACT initial side & place when morphing between
         * folder actions and inline folder editor (never flipping across the folder to the top!).
         * Only nudges by the minimum delta needed to stay inside the viewport or above an open IME.
         */
        fun computeInPlacePos(endH: Int, ime: Int): Triple<Float,Float,Float> {
            if(!anchoredBelowInitialized) return computeMenuPos(menuW,endH,anchor,ime)
            val margin=dp(10).toFloat()
            val minY=topSafe+margin
            val safeBot=maxOf(bottomSafe,ime)
            val maxY=(height-safeBot-endH-margin).coerceAtLeast(minY)
            val desiredY=if(initialAnchoredBelow) initialRestY else (initialRestBottom-endH)
            val clampedY=desiredY.coerceIn(minY,maxY)
            val pivotY=if(initialAnchoredBelow) 0f else endH.toFloat()
            return Triple(initialRestX,clampedY,pivotY)
        }

        fun morphTo(nextBody: View, forward: Boolean, dragEnabled: Boolean) {
            val prev=currentBody ?: run {
                stage.removeAllViews()
                stage.addView(nextBody,LayoutParams(-1,LayoutParams.WRAP_CONTENT))
                currentBody=nextBody
                panel.allowDrag=dragEnabled
                return
            }
            if(prev===nextBody) return
            cancelMenuSprings()
            val startH=panel.height.takeIf { it>0 } ?: run {
                prev.measure(View.MeasureSpec.makeMeasureSpec(menuW,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
                prev.measuredHeight
            }
            nextBody.measure(
                View.MeasureSpec.makeMeasureSpec(menuW,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED)
            )
            val endH=nextBody.measuredHeight.coerceAtLeast(dp(120))
            val (targetX, targetY, targetPivotY)=computeInPlacePos(endH,imeBottom)
            updateAnchorMetrics(menuW,targetX,targetPivotY)
            panel.allowDrag=false
            // Drop any previously fading third body when toggling rapidly back and forth.
            for(i in stage.childCount-1 downTo 0) {
                val c=stage.getChildAt(i)
                if(c!==prev) { c.animate().cancel(); stage.removeViewAt(i) }
            }
            val slideDist=dp(18).toFloat()*(if(forward) 1f else -1f)
            (nextBody.parent as? ViewGroup)?.removeView(nextBody)
            nextBody.animate().cancel()
            nextBody.alpha=0f; nextBody.scaleX=0.95f; nextBody.scaleY=0.95f; nextBody.translationX=slideDist
            stage.addView(nextBody,LayoutParams(-1,LayoutParams.WRAP_CONTENT))
            currentBody=nextBody

            prev.animate().cancel()
            prev.animate()
                .alpha(0f).scaleX(0.94f).scaleY(0.94f).translationX(-slideDist*0.85f)
                .setDuration(120L)
                .setInterpolator(android.view.animation.AccelerateInterpolator(1.35f))
                .withEndAction {
                    if(currentBody!==prev) stage.removeView(prev)
                    prev.alpha=1f; prev.scaleX=1f; prev.scaleY=1f; prev.translationX=0f
                }.start()

            nextBody.animate()
                .alpha(1f).scaleX(1f).scaleY(1f).translationX(0f)
                .setStartDelay(48L)
                .setDuration(240L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.75f))
                .start()

            if(panel.width>0 && startH!=endH) {
                val plp=panel.layoutParams
                plp.height=startH; panel.layoutParams=plp
                val heightProp=object: FloatPropertyCompat<View>("menuHeight") {
                    override fun getValue(v: View): Float = v.layoutParams.height.takeIf { it>0 }?.toFloat() ?: v.height.toFloat()
                    override fun setValue(v: View, value: Float) {
                        val lp=v.layoutParams ?: return
                        val next=value.roundToInt().coerceAtLeast(dp(80))
                        if(lp.height!=next) { lp.height=next; v.layoutParams=lp; v.invalidate() }
                    }
                }
                val hSpring=springFor(panel,heightProp,335f,0.68f)
                activeMenuSprings.add(hSpring)
                hSpring.addEndListener { _, canceled, _, _ ->
                    activeMenuSprings.remove(hSpring)
                    if(!canceled && panel.isAttachedToWindow) {
                        panel.layoutParams.height=LayoutParams.WRAP_CONTENT
                        panel.requestLayout()
                        panel.allowDrag=dragEnabled
                    }
                }
                hSpring.animateToFinalPosition(endH.toFloat())
            } else {
                panel.layoutParams.height=LayoutParams.WRAP_CONTENT
                panel.requestLayout()
                panel.allowDrag=dragEnabled
            }
            panel.pivotX=menuW/2f; panel.pivotY=targetPivotY
            panel.updateRestPosition(targetX,targetY)
            if(kotlin.math.abs(panel.translationY-targetY)>0.5f) {
                val ySpring=springFor(panel,DynamicAnimation.TRANSLATION_Y,340f,0.72f)
                activeMenuSprings.add(ySpring)
                ySpring.addEndListener { _, _, _, _ -> activeMenuSprings.remove(ySpring) }
                ySpring.animateToFinalPosition(targetY)
            } else {
                panel.translationY=targetY
            }
            // Elastic jelly breath right in place so swapping views stays rubbery even when height matches.
            panel.scaleX=if(forward) 1.036f else 0.968f
            panel.scaleY=if(forward) 0.964f else 1.032f
            val sxSpring=springFor(panel,DynamicAnimation.SCALE_X,330f,0.60f)
            val sySpring=springFor(panel,DynamicAnimation.SCALE_Y,350f,0.62f)
            activeMenuSprings.add(sxSpring); activeMenuSprings.add(sySpring)
            sxSpring.addUpdateListener { _, _, _ -> panel.invalidate() }
            sySpring.addUpdateListener { _, _, _ -> panel.invalidate() }
            sxSpring.addEndListener { _, _, _, _ -> activeMenuSprings.remove(sxSpring) }
            sySpring.addEndListener { _, _, _, _ -> activeMenuSprings.remove(sySpring) }
            sxSpring.animateToFinalPosition(1f)
            sySpring.animateToFinalPosition(1f)

            // Live liquid-lens ripple across content during the in-place morph.
            panel.pulseContentMorph()
        }

        lateinit var menuBody: LinearLayout
        fun createEditorBody(folder: HomeItem): LinearLayout =
            buildInlineFolderEditorBody(
                folder=folder,
                showBack=!startInFolderEditor,
                lightGlass=lightGlass,
                onBack={
                    hideSoftKeyboard(panel)
                    morphTo(menuBody,forward=false,dragEnabled=true)
                },
                onSaved={
                    hideSoftKeyboard(panel)
                    closeGlassSheet(true)
                    notify("تم حفظ اسم ولون المجلد")
                }
            )
        fun createWidgetColorEditorBody(widgetItem: HomeItem): View =
            buildInlineWidgetColorEditorBody(
                widgetItem=widgetItem,
                onBack={
                    hideSoftKeyboard(panel)
                    morphTo(menuBody,forward=false,dragEnabled=true)
                },
                onSaved={ msg ->
                    hideSoftKeyboard(panel)
                    closeGlassSheet(true)
                    notify(msg)
                }
            )

        menuBody=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            layoutDirection=LAYOUT_DIRECTION_RTL
            setPadding(dp(8),dp(10),dp(8),dp(10))
        }
        // Compact, airy iOS 26.2 header showing the item's icon + title & subtle caption.
        val header=LinearLayout(context).apply {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(10),dp(3),dp(10),dp(6))
        }
        val iconTile:View = if(appIcon!=null) {
            FrameLayout(context).apply {
                background=android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius=dp(9).toFloat()
                    setColor(if(lightGlass) 0x10000000 else 0x18ffffff)
                }
                addView(ImageView(context).apply {
                    setImageDrawable(appIcon.constantState?.newDrawable()?.mutate())
                    scaleType=ImageView.ScaleType.FIT_CENTER; setPadding(dp(2),dp(2),dp(2),dp(2))
                },LayoutParams(-1,-1))
            }
        } else {
            val glyph = when (latest.kind) {
                "folder" -> MenuGlyph.FOLDER
                "app" -> MenuGlyph.INFO
                else -> MenuGlyph.WIDGET
            }
            MenuIconTile(context, glyph).apply {
                setGlyphTint(primaryInk)
            }
        }
        header.addView(iconTile,LinearLayout.LayoutParams(dp(28),dp(28)))
        val headerText=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(10),0,dp(10),0)
        }
        headerText.addView(TextView(context).apply {
            text=title; textSize=14f; setTextColor(Color.WHITE); maxLines=1
            ellipsize=android.text.TextUtils.TruncateAt.END
            typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        headerText.addView(TextView(context).apply {
            text=when {
                system -> "تطبيق نظام محمي"
                latest.kind=="folder" -> "مجلد زجاجي"
                latest.kind=="app" -> "خيارات التطبيق"
                latest.kind=="widget" -> "ويدجت خارجي"
                else -> "ويدجت OClock"
            }
            textSize=10.5f; setTextColor(secondaryInk); maxLines=1
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        header.addView(headerText,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
        menuBody.addView(header)
        menuBody.addView(menuHairline(lightGlass, insetDp = 12))

        fun dispatchAction(label: String) {
            if(label=="تعديل المجلد") {
                morphTo(createEditorBody(liveItem(latest)),forward=true,dragEnabled=false)
                return
            }
            if(label=="لون الويدجت") {
                morphTo(createWidgetColorEditorBody(liveItem(latest)),forward=true,dragEnabled=false)
                return
            }
            closeGlassSheet()
            when(label) {
                "فتح المجلد" -> showFolder(latest)
                "لون الأيقونة" -> showSingleIconColorMenu(latest.target, title)
                "تعديل الشاشة الرئيسية" -> setEditing(true)
                "إزالة المجلد من الرئيسية" -> animateRemoveItem(latest)
                "إزالة الاختصار من الرئيسية" -> animateRemoveItem(latest)
                "تعطيل التطبيق أو إزالة تحديثاته" -> { controller.appInfo(latest.target); notify("من معلومات التطبيق يمكنك اختيار تعطيل أو إزالة تحديثات تطبيق النظام، حسب جهازك") }
                "إنشاء مجلد زجاجي مع عدة تطبيقات" -> showFolderPicker(null,latest.target)
                "إلغاء تثبيت التطبيق" -> controller.uninstall(latest.target)
                "اختيار صورة من الجهاز", "تغيير الصورة" -> controller.pickWidgetPhoto(latest.id)
                "إزالة الصورة" -> controller.clearWidgetPhoto(latest.id)
                "تبديل الخط المزخرف" -> {
                    HomeWidgetsContent.cycleWeekdayStyle(context, latest.id)
                    workspaceItems().firstOrNull { it.tag == latest.id }?.let { findBuiltinView(it)?.pulseContentTransition() }
                }
                "الآية التالية" -> {
                    HomeWidgetsContent.advanceAyah(context, latest.id)
                    workspaceItems().firstOrNull { it.tag == latest.id }?.let { findBuiltinView(it)?.pulseContentTransition() }
                }
                "الحديث التالي" -> {
                    HomeWidgetsContent.advanceHadith(context, latest.id)
                    workspaceItems().firstOrNull { it.tag == latest.id }?.let { findBuiltinView(it)?.pulseContentTransition() }
                }
                "الذكر التالي" -> {
                    HomeWidgetsContent.nextDhikr(context, latest.id)
                    workspaceItems().firstOrNull { it.tag == latest.id }?.let { findBuiltinView(it)?.pulseContentTransition() }
                }
                "تصفير العدّاد" -> {
                    HomeWidgetsContent.resetDhikr(context, latest.id)
                    workspaceItems().firstOrNull { it.tag == latest.id }?.let { findBuiltinView(it)?.pulseContentTransition() }
                }
                "الحكمة التالية" -> {
                    HomeWidgetsContent.advanceQuote(context, latest.id)
                    workspaceItems().firstOrNull { it.tag == latest.id }?.let { findBuiltinView(it)?.pulseContentTransition() }
                }
                "تعديل الحجم والمكان" -> { setEditing(true); notify("اسحب المقبض المنحني لتغيير الحجم، أو اسحب جسم الويدجت لنقله") }
                "إزالة الويدجت" -> animateRemoveItem(latest)
                else -> controller.appInfo(latest.target)
            }
        }

        primaryActions.forEach { label ->
            menuBody.addView(menuRow(label,lightGlass) { dispatchAction(label) },LinearLayout.LayoutParams(-1,dp(42)))
        }
        if(secondaryActions.isNotEmpty()) {
            menuBody.addView(menuHairline(lightGlass, insetDp = 12))
            secondaryActions.forEach { label ->
                menuBody.addView(menuRow(label,lightGlass) { dispatchAction(label) },LinearLayout.LayoutParams(-1,dp(42)))
            }
        }
        menuBody.addView(menuHairline(lightGlass, insetDp = 12))
        menuBody.addView(menuRow("إغلاق",lightGlass) { closeGlassSheet(true) },LinearLayout.LayoutParams(-1,dp(38)))

        val initialBody: View = if(startInFolderEditor && latest.kind=="folder") {
            panel.allowDrag=false
            createEditorBody(latest)
        } else {
            panel.allowDrag=true
            menuBody
        }
        stage.addView(initialBody,LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        currentBody=initialBody
        panel.addView(stage,LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        panel.setMorphContentTarget(stage)
        // Position and bridge geometry are in physical home coordinates even in RTL.
        overlay.addView(panel,LayoutParams(menuW,LayoutParams.WRAP_CONTENT,Gravity.TOP or Gravity.LEFT))
        // Lift the anchored card smoothly above the soft keyboard when typing a folder name.
        overlay.setOnApplyWindowInsetsListener { _, insets ->
            val newIme=if(android.os.Build.VERSION.SDK_INT>=30) {
                insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetBottom
            }
            if(newIme!=imeBottom && glassOverlay===overlay) {
                imeBottom=newIme
                val h=panel.height.takeIf { it>0 } ?: panel.measuredHeight
                if(h>0) {
                    val (tx, targetY, pivY)=computeInPlacePos(h,imeBottom)
                    updateAnchorMetrics(menuW,tx,pivY)
                    panel.updateRestPosition(tx,targetY)
                    springFor(panel,DynamicAnimation.TRANSLATION_Y,340f,0.78f).animateToFinalPosition(targetY)
                }
            }
            insets
        }
        glassOverlay=overlay
        syncJiggleState(animateStop = false)
        addView(overlay,LayoutParams(-1,-1))
        positionMenu(panel,anchor)
        val restX=panel.translationX
        val restY=panel.translationY
        val measuredH=panel.measuredHeight.coerceAtLeast(dp(120))
        initialAnchoredBelow=panel.pivotY<1f
        initialRestX=restX
        initialRestY=restY
        initialRestBottom=restY+measuredH
        anchoredBelowInitialized=true
        val (acx, acy)=anchorCenter()
        val isWidget = latest.kind != "app" && latest.kind != "folder"
        val tileView: View = if (!isWidget) {
            val inner = (anchor as? HomeEditItemView)?.getChildAt(0) ?: anchor
            if (inner is LinearLayout && inner.childCount > 0) inner.getChildAt(0) else inner
        } else anchor
        val tileW = (tileView.width.takeIf { it > 0 } ?: anchor.width.takeIf { it > 0 } ?: dp(60)).toFloat()
        val tileH = (tileView.height.takeIf { it > 0 } ?: anchor.height.takeIf { it > 0 } ?: dp(60)).toFloat()
        updateAnchorMetrics(menuW,restX,panel.pivotY)
        // Bind exact tapped app/folder tile center & bounds so the menu literally blooms out of it.
        panel.setAnchorTravel(restX,restY,acx,acy,menuW,measuredH)
        panel.setAnchorTileSize(tileW,tileH)
        // Sticky circular bottom droplet distortion + concave metaball tether bridge +
        // elastic rubber snap-back recoil once the emerging #1D1E20 menu pulls free.
        resetMenuAnchorTransform()
        activeMenuAnchor = anchor
        activeMenuAnchorTile = tileView
        (anchor as? HomeEditItemView)?.suppressAppSprite = true
        anchor.animate().cancel()
        anchor.alpha = 1f
        anchor.rotation = 0f
        if (anchor.width > 0 && anchor.height > 0) {
            anchor.pivotX = anchor.width * 0.5f
            anchor.pivotY = if (isWidget) anchor.height * 0.5f
            else anchor.height * (if (initialAnchoredBelow) 0.14f else 0.86f)
        }
        // Keep MenuDragPanel at child index 0 (contract) and add the transient liquid bridge at index 1.
        val gooBridge = MenuGooBridgeView(context).apply {
            setEdgeColors(if (latest.kind == "app") sampleAnchorEdgeColor(tileView, initialAnchoredBelow) else MenuDragPanel.MENU_SURFACE_COLOR)
        }
        overlay.addView(gooBridge, LayoutParams(-1, -1))
        val restTileEdgeY = if (initialAnchoredBelow) acy + tileH * 0.5f else acy - tileH * 0.5f
        val leanDir = if (initialAnchoredBelow) 1f else -1f
        val leanPull = dp(if (isWidget) 3 else 7).toFloat()
        val stretchYGain = if (isWidget) 0.055f else 0.155f
        val pinchXGain = if (isWidget) 0.025f else 0.068f
        val gooBuf = FloatArray(5)
        panel.onMorphProgress = { progress, isClosing ->
            if (activeMenuAnchor === anchor) {
                val timing = perf.isSamplingActive
                val t0 = if (timing) android.os.SystemClock.elapsedRealtimeNanos() else 0L
                MenuDragPanel.computeGooState(progress, isClosing, isWidget, gooBuf)
                val bulge = gooBuf[0]
                val neck = gooBuf[1]
                val waist = gooBuf[2]
                val retract = gooBuf[3]
                val baseScale = gooBuf[4]
                val sy = baseScale * (1f + bulge * stretchYGain)
                val sx = baseScale * (1f - bulge * pinchXGain)
                anchor.scaleX = sx
                anchor.scaleY = sy
                val ty = bulge * leanPull * leanDir
                anchor.translationY = ty
                anchor.translationZ = if (kotlin.math.abs(bulge) > 0.008f || kotlin.math.abs(baseScale - 1f) > 0.008f) dp(10).toFloat() else 0f
                MenuDragPanel.applyAnchorGooRenderEffect(tileView, bulge, initialAnchoredBelow, d)
                // Live outer coordinate of the icon's stretched menu-facing edge.
                val extraStretch = (sy - 1f) * tileH * 0.86f
                val liveIconEdgeY = restTileEdgeY + leanDir * extraStretch + ty
                gooBridge.updateGeometry(
                    icx = acx,
                    iEdgeY = liveIconEdgeY,
                    iWidth = tileW * sx,
                    mcx = panel.currentDropletAnchorX(),
                    mEdgeY = panel.currentDropletAnchorEdgeY(),
                    mWidth = panel.currentDropletWidth(),
                    isMenuBelow = initialAnchoredBelow,
                    bulgeAmt = bulge,
                    neckAmt = neck,
                    waistFrac = waist,
                    retractAmt = retract
                )
                if (timing) {
                    perf.recordWork("home.menuGooFrame", (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
                }
            } else if (gooBridge.visibility != GONE) {
                gooBridge.visibility = GONE
            }
        }
        // #1D1E20 Liquid Glass droplet morph glued directly to the distorted icon/folder tile.
        panel.scaleX=1f; panel.scaleY=1f; panel.alpha=1f
        panel.animateLiquidOpen()
        overlay.animate().alpha(1f).setDuration(170L).start()
        perf.recordInteraction("menu_open", "${latest.kind}:${latest.id}")
        syncPerfHomeContext()
        onBannerBackdropDirty?.invoke(true)
    }
    /**
     * Compact inline folder name + text-color editor rendered inside the same #1D1E20 Liquid Glass card:
     * - All text inside the editor window stays pure crisp WHITE and cleanly CENTERED.
     * - Picking any color swatch (or typing a name) updates the ACTUAL folder tile on the home screen
     *   live in real time, and reverts cleanly if cancelled/dismissed without pressing "حفظ".
     */
    private fun buildInlineFolderEditorBody(
        folder: HomeItem,
        showBack: Boolean,
        @Suppress("UNUSED_PARAMETER") lightGlass: Boolean,
        onBack: () -> Unit,
        onSaved: () -> Unit
    ): LinearLayout {
        val latest=liveItem(folder)
        val originalTitle=latest.customTitle
        val originalColor=latest.titleColor
        val keys=latest.target.split('\n').filter { it.isNotBlank() }
        val defaultTitle=folderTitle(latest.copy(customTitle=""),keys)
        var selectedColor=originalColor
        var committed=false

        fun applyLiveFolderPreview(titleText: String, colorInt: Int, pulseLabel: Boolean) {
            val preview=liveItem(latest).copy(customTitle=titleText,titleColor=colorInt)
            workspaceItems().firstOrNull { it.tag==preview.id }?.let { v ->
                if(v is ViewGroup) {
                    updateFolderTileInPlace(v,preview)
                    if(pulseLabel) {
                        (v.getChildAt(1) as? TextView)?.apply {
                            animate().cancel()
                            scaleX=1.09f; scaleY=1.09f
                            animate().scaleX(1f).scaleY(1f).setDuration(190L)
                                .setInterpolator(OvershootInterpolator(1.7f)).start()
                        }
                    }
                }
            }
        }
        fun revertLivePreview() {
            if(committed) return
            applyLiveFolderPreview(originalTitle,originalColor,pulseLabel=false)
        }
        menuDismissRevert={ revertLivePreview() }

        val box=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            gravity=Gravity.CENTER_HORIZONTAL
            layoutDirection=LAYOUT_DIRECTION_RTL
            setPadding(dp(12),dp(10),dp(12),dp(10))
            clipChildren=false; clipToPadding=false
            tag="folderInlineEditor"
        }
        // Balanced symmetric header so title & subtitle sit dead-center inside the popup window.
        val header=LinearLayout(context).apply {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(2),0,dp(2),dp(6))
        }
        val sideSize=dp(30)
        if(showBack) {
            val backTile=MenuIconTile(context,MenuGlyph.BACK,framed=true).apply {
                setGlyphTint(Color.WHITE, 0x1cffffff)
                isClickable=true; isFocusable=true
                contentDescription="رجوع"
                tag="folderEditorBack"
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    revertLivePreview()
                    menuDismissRevert=null
                    onBack()
                }
            }
            header.addView(backTile,LinearLayout.LayoutParams(sideSize,sideSize))
        } else {
            header.addView(View(context),LinearLayout.LayoutParams(sideSize,sideSize))
        }
        val previewCol=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            gravity=Gravity.CENTER_HORIZONTAL
        }
        val previewLabel=TextView(context).apply {
            textSize=15f; maxLines=1
            gravity=Gravity.CENTER
            textAlignment=View.TEXT_ALIGNMENT_CENTER
            setTextColor(Color.WHITE)
            ellipsize=android.text.TextUtils.TruncateAt.END
            typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
        }
        val subtitle=TextView(context).apply {
            text="تعديل الاسم ولون النص"; textSize=10.5f
            gravity=Gravity.CENTER
            textAlignment=View.TEXT_ALIGNMENT_CENTER
            setTextColor(0xb3ffffff.toInt())
            maxLines=1
        }
        previewCol.addView(previewLabel,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        previewCol.addView(subtitle,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        header.addView(previewCol,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f).apply {
            leftMargin=dp(4); rightMargin=dp(4)
        })
        // Mirror spacer on the far side so previewCol is mathematically centered.
        header.addView(View(context),LinearLayout.LayoutParams(sideSize,sideSize))
        box.addView(header,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))

        val input=EditText(context).apply {
            setText(latest.customTitle)
            setSelection(text.length)
            hint=defaultTitle
            textSize=14f; setSingleLine()
            gravity=Gravity.CENTER
            textAlignment=View.TEXT_ALIGNMENT_CENTER
            setTextColor(Color.WHITE)
            setHintTextColor(0x80ffffff.toInt())
            setPadding(dp(12),0,dp(12),0)
            tag="folderNameInput"
            background=android.graphics.drawable.GradientDrawable().apply {
                cornerRadius=dp(14).toFloat()
                setColor(0x18ffffff)
                setStroke(dp(1),0x30ffffff)
            }
        }
        box.addView(input,LinearLayout.LayoutParams(-1,dp(38)).apply { topMargin=dp(1); bottomMargin=dp(7) })

        box.addView(TextView(context).apply {
            text="لون نص اسم المجلد"; textSize=11f
            gravity=Gravity.CENTER
            textAlignment=View.TEXT_ALIGNMENT_CENTER
            setTextColor(0xd8ffffff.toInt())
            setPadding(dp(4),0,dp(4),0)
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT).apply { bottomMargin=dp(4) })

        // First swatch (0) restores default adaptive white/ink; next 11 are curated text colors.
        val swatches=listOf(
            0 to Color.WHITE,
            0xffd8dee9.toInt() to 0xffd8dee9.toInt(),
            0xffffd166.toInt() to 0xffffd166.toInt(),
            0xffff9f43.toInt() to 0xffff9f43.toInt(),
            0xffff6b6b.toInt() to 0xffff6b6b.toInt(),
            0xffff85b3.toInt() to 0xffff85b3.toInt(),
            0xffb794f4.toInt() to 0xffb794f4.toInt(),
            0xff63b3ed.toInt() to 0xff63b3ed.toInt(),
            0xff4fd1c5.toInt() to 0xff4fd1c5.toInt(),
            0xff68d391.toInt() to 0xff68d391.toInt(),
            0xffd9f99d.toInt() to 0xffd9f99d.toInt(),
            0xff181c24.toInt() to 0xff181c24.toInt()
        )
        val swatchViews=mutableListOf<Pair<Int,View>>()

        fun refreshPreview(animated: Boolean, pushToFolderTile: Boolean = false) {
            val rawInput=input.text?.toString()?.trim().orEmpty()
            val textNow=rawInput.ifEmpty { defaultTitle }
            // Keep popup editor text ALWAYS pure centered WHITE (never tinted inside the dialog).
            previewLabel.text=textNow
            previewLabel.setTextColor(Color.WHITE)
            input.setTextColor(Color.WHITE)
            swatchViews.forEach { (stored, view) ->
                val chosen=stored==selectedColor
                val display=swatches.first { it.first==stored }.second
                (view.background as? android.graphics.drawable.GradientDrawable)?.apply {
                    setColor(display)
                    val ringColor=if(display==Color.WHITE || display==0xffd9f99d.toInt()) 0xff38bdf8.toInt() else Color.WHITE
                    setStroke(if(chosen) dp(2) else dp(1), if(chosen) ringColor else 0x44ffffff)
                }
                view.isSelected=chosen
                val targetScale=if(chosen) 1.20f else 1f
                if(animated) {
                    view.animate().scaleX(targetScale).scaleY(targetScale).setDuration(200L)
                        .setInterpolator(OvershootInterpolator(2.15f)).start()
                } else {
                    view.scaleX=targetScale; view.scaleY=targetScale
                }
            }
            if(pushToFolderTile) {
                applyLiveFolderPreview(rawInput,selectedColor,pulseLabel=animated)
            }
        }

        val palette=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            gravity=Gravity.CENTER
            clipChildren=false; clipToPadding=false
            background=android.graphics.drawable.GradientDrawable().apply {
                cornerRadius=dp(14).toFloat()
                setColor(0x12ffffff)
            }
            setPadding(dp(4),dp(5),dp(4),dp(5))
        }
        swatches.chunked(6).forEachIndexed { rowIdx, rowItems ->
            val row=LinearLayout(context).apply {
                orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER
                clipChildren=false; clipToPadding=false
            }
            rowItems.forEach { (stored, display) ->
                val dot=View(context).apply {
                    tag="colorSwatch:$stored"
                    isClickable=true; isFocusable=true
                    background=android.graphics.drawable.GradientDrawable().apply {
                        shape=android.graphics.drawable.GradientDrawable.OVAL
                        setColor(display)
                        setStroke(dp(1),0x44ffffff)
                    }
                    setOnClickListener {
                        selectedColor=stored
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        refreshPreview(animated=true, pushToFolderTile=true)
                    }
                }
                swatchViews.add(stored to dot)
                row.addView(dot,LinearLayout.LayoutParams(dp(26),dp(26)).apply {
                    leftMargin=dp(4); rightMargin=dp(4); topMargin=dp(2); bottomMargin=dp(2)
                })
            }
            palette.addView(row,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT).apply {
                if(rowIdx>0) topMargin=dp(3)
            })
        }
        box.addView(palette,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT).apply { bottomMargin=dp(8) })

        input.addTextChangedListener(object: TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshPreview(animated=false, pushToFolderTile=true)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        refreshPreview(animated=false, pushToFolderTile=false)

        val btnRow=LinearLayout(context).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER }
        val savePill=TextView(context).apply {
            text="حفظ"; textSize=13f; gravity=Gravity.CENTER
            setTextColor(Color.WHITE)
            typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
            isClickable=true; isFocusable=true
            background=android.graphics.drawable.GradientDrawable().apply {
                cornerRadius=dp(99).toFloat()
                setColor(0xff0a84ff.toInt())
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                committed=true
                menuDismissRevert=null
                val current=liveItem(latest)
                val idx=controller.layout.items.indexOfFirst { it.id==current.id }
                if(idx>=0) {
                    val updated=current.copy(
                        customTitle=input.text?.toString()?.trim().orEmpty(),
                        titleColor=selectedColor
                    )
                    controller.layout.items[idx]=updated
                    workspaceItems().firstOrNull { it.tag==updated.id }?.let { v ->
                        if(v is ViewGroup) updateFolderTileInPlace(v,updated)
                    }
                    lastLayout=controller.layout.items.map { it.copy() }
                    controller.persist()
                }
                onSaved()
            }
        }
        val cancelPill=TextView(context).apply {
            text="إلغاء"; textSize=13f; gravity=Gravity.CENTER; setTextColor(Color.WHITE)
            typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.NORMAL)
            isClickable=true; isFocusable=true
            background=android.graphics.drawable.GradientDrawable().apply {
                cornerRadius=dp(99).toFloat()
                setColor(0x1cffffff)
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                revertLivePreview()
                menuDismissRevert=null
                if(showBack) onBack() else { hideSoftKeyboard(box); closeGlassSheet(true) }
            }
        }
        btnRow.addView(savePill,LinearLayout.LayoutParams(0,dp(38),1.15f).apply { marginEnd=dp(6) })
        btnRow.addView(cancelPill,LinearLayout.LayoutParams(0,dp(38),0.85f))
        box.addView(btnRow,LinearLayout.LayoutParams(-1,dp(38)))
        return box
    }
    /**
     * Inline free-form widget color editor rendered directly inside the anchored teardrop
     * Liquid Glass MenuDragPanel (morphing smoothly in place via `morphTo`).
     * Supports live independent editing of content/text/tint color and widget background tint
     * across the full 16.7M HSV space (`FreeColorSvPadView` + `FreeColorHueBarView`), quick swatches,
     * and `#RRGGBB` hex input — with instant revert if dismissed without tapping حفظ.
     */
    private fun buildInlineWidgetColorEditorBody(
        widgetItem: HomeItem,
        onBack: () -> Unit,
        onSaved: (String) -> Unit
    ): View {
        val original = controller.widgetColorOverride(widgetItem.id)
        var draftContent = original.contentColor
        var draftBg = original.backgroundColor
        var editingBg = false
        var committedSave = false
        val hsv = FloatArray(3)
        var syncingHex = false

        fun revertDraft() {
            if (!committedSave) {
                controller.setWidgetColors(widgetItem.id, original.contentColor, original.backgroundColor, persist = false)
            }
        }
        menuDismissRevert = { revertDraft() }

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            tag = "widgetFreeColorStudio"
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }

        // Top bar: title + back pill
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        val titleStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleStack.addView(TextView(context).apply {
            text = "لون الويدجت"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
        })
        titleStack.addView(TextView(context).apply {
            text = if (widgetItem.kind == "widget") "ويدجت خارجي • معاينة مباشرة" else "${HomeWidgetsContent.titleFor(widgetItem.kind)} • معاينة مباشرة"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(0xA8F2F2F7.toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val backBtn = TextView(context).apply {
            text = "رجوع"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(0xF0FFFFFF.toInt())
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(11), dp(5), dp(11), dp(5))
            isClickable = true; isFocusable = true
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 999f * d
                setColor(Color.argb(38, 255, 255, 255))
                setStroke(maxOf(1, (0.7f * d).roundToInt()), Color.argb(56, 255, 255, 255))
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                revertDraft()
                menuDismissRevert = null
                onBack()
            }
        }
        topBar.addView(titleStack, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(backBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(28)))
        box.addView(topBar)

        // Two compact target tabs: Content/Tint vs Background
        val tabRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 999f * d
                setColor(Color.argb(30, 255, 255, 255))
                setStroke(maxOf(1, (0.7f * d).roundToInt()), Color.argb(40, 255, 255, 255))
            }
        }
        fun makeTabBg(selected: Boolean) = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 999f * d
            setColor(if (selected) Color.argb(72, 255, 255, 255) else Color.TRANSPARENT)
            if (selected) setStroke(maxOf(1, (0.7f * d).roundToInt()), Color.argb(95, 255, 255, 255))
        }
        val contentTab = TextView(context).apply {
            tag = "widgetContentColorBtn"
            text = if (widgetItem.kind == "widget") "صبغة اللون" else "لون المحتوى"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            isClickable = true; isFocusable = true
        }
        val bgTab = TextView(context).apply {
            tag = "widgetBgColorBtn"
            text = "لون الخلفية"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            isClickable = true; isFocusable = true
        }
        tabRow.addView(contentTab, LinearLayout.LayoutParams(0, dp(28), 1f))
        tabRow.addView(bgTab, LinearLayout.LayoutParams(0, dp(28), 1f))
        box.addView(tabRow, LinearLayout.LayoutParams(-1, dp(34)).apply { bottomMargin = dp(8) })

        val previewDotBg = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setStroke(maxOf(1, (1.2f * d).roundToInt()), Color.argb(145, 255, 255, 255))
        }
        val hexInput = EditText(context).apply {
            tag = "widgetColorHexInput"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.WHITE)
            setHintTextColor(0x70FFFFFF)
            hint = "افتراضي"
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER_VERTICAL
            isSingleLine = true
            layoutDirection = LAYOUT_DIRECTION_LTR
            background = null
            setPadding(dp(6), 0, dp(6), 0)
            filters = arrayOf(android.text.InputFilter.LengthFilter(7))
        }

        lateinit var svPad: FreeColorSvPadView
        lateinit var hueBar: FreeColorHueBarView

        fun activeColor(): Int = if (editingBg) draftBg else draftContent
        fun setActiveColor(c: Int) {
            val norm = if (c != 0) (c or 0xFF000000.toInt()) else 0
            if (editingBg) draftBg = norm else draftContent = norm
            controller.setWidgetColors(widgetItem.id, draftContent, draftBg, persist = false)
        }
        fun syncControlsFromActive(updateHex: Boolean = true) {
            val cur = activeColor()
            val seed = if (cur != 0) cur else if (editingBg) 0xFF1F2937.toInt() else 0xFFF3D08C.toInt()
            Color.colorToHSV(seed, hsv)
            svPad.setHsv(hsv[0], hsv[1], hsv[2])
            hueBar.setHue(hsv[0])
            previewDotBg.setColor(if (cur != 0) cur else Color.argb(46, 255, 255, 255))
            if (updateHex) {
                syncingHex = true
                hexInput.setText(if (cur != 0) String.format(java.util.Locale.US, "#%06X", cur and 0xFFFFFF) else "")
                hexInput.setSelection(hexInput.text.length)
                syncingHex = false
            }
            contentTab.background = makeTabBg(!editingBg)
            contentTab.setTextColor(if (!editingBg) Color.WHITE else 0xA8F2F2F7.toInt())
            bgTab.background = makeTabBg(editingBg)
            bgTab.setTextColor(if (editingBg) Color.WHITE else 0xA8F2F2F7.toInt())
        }

        svPad = FreeColorSvPadView(context) { s, v, _ ->
            hsv[1] = s
            hsv[2] = v
            val c = Color.HSVToColor(hsv)
            setActiveColor(c)
            previewDotBg.setColor(c)
            syncingHex = true
            hexInput.setText(String.format(java.util.Locale.US, "#%06X", c and 0xFFFFFF))
            syncingHex = false
        }
        hueBar = FreeColorHueBarView(context) { h, _ ->
            hsv[0] = h
            svPad.setHsv(hsv[0], hsv[1], hsv[2])
            val c = Color.HSVToColor(hsv)
            setActiveColor(c)
            previewDotBg.setColor(c)
            syncingHex = true
            hexInput.setText(String.format(java.util.Locale.US, "#%06X", c and 0xFFFFFF))
            syncingHex = false
        }
        box.addView(svPad, LinearLayout.LayoutParams(-1, dp(108)).apply { bottomMargin = dp(8) })
        box.addView(hueBar, LinearLayout.LayoutParams(-1, dp(24)).apply { bottomMargin = dp(8) })

        // Compact curated quick-pick swatches (first chip = auto/clear active channel)
        val swatches = intArrayOf(
            0,
            0xFFF8FAFC.toInt(),
            0xFFF3D08C.toInt(),
            0xFF60A5FA.toInt(),
            0xFF34D399.toInt(),
            0xFFFB7185.toInt(),
            0xFFA78BFA.toInt(),
            0xFF111827.toInt()
        )
        val swatchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_LTR
        }
        swatches.forEachIndexed { idx, col ->
            val chip = TextView(context).apply {
                text = if (col == 0) "×" else ""
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(0xDCFFFFFF.toInt())
                gravity = Gravity.CENTER
                isClickable = true; isFocusable = true
                contentDescription = if (col == 0) "تلقائي" else String.format(java.util.Locale.US, "#%06X", col and 0xFFFFFF)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(if (col == 0) Color.argb(40, 255, 255, 255) else col)
                    setStroke(maxOf(1, (1f * d).roundToInt()), Color.argb(120, 255, 255, 255))
                }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    setActiveColor(col)
                    syncControlsFromActive(updateHex = true)
                }
            }
            swatchRow.addView(chip, LinearLayout.LayoutParams(dp(23), dp(23)).apply {
                if (idx > 0) leftMargin = dp(6)
            })
        }
        box.addView(swatchRow, LinearLayout.LayoutParams(-1, dp(26)).apply { bottomMargin = dp(8) })

        // Compact Hex input row with live color dot
        val hexRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            setPadding(dp(8), 0, dp(8), 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 12f * d
                setColor(Color.argb(30, 255, 255, 255))
                setStroke(maxOf(1, (0.7f * d).roundToInt()), Color.argb(46, 255, 255, 255))
            }
            addView(View(context).apply { background = previewDotBg }, LinearLayout.LayoutParams(dp(18), dp(18)))
            addView(hexInput, LinearLayout.LayoutParams(0, dp(32), 1f))
            addView(TextView(context).apply {
                text = "HEX"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                setTextColor(0x88FFFFFF.toInt())
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            })
        }
        hexInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (syncingHex) return
                val clean = s?.toString()?.trim()?.removePrefix("#").orEmpty()
                if (clean.length == 6) {
                    val parsed = clean.toIntOrNull(16)
                    if (parsed != null) {
                        val c = parsed or 0xFF000000.toInt()
                        setActiveColor(c)
                        syncControlsFromActive(updateHex = false)
                    }
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        box.addView(hexRow, LinearLayout.LayoutParams(-1, dp(34)).apply { bottomMargin = dp(10) })

        contentTab.setOnClickListener {
            if (editingBg) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                editingBg = false
                syncControlsFromActive(updateHex = true)
            }
        }
        bgTab.setOnClickListener {
            if (!editingBg) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                editingBg = true
                syncControlsFromActive(updateHex = true)
            }
        }

        // Bottom actions: Save + Reset to default
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_RTL
        }
        val savePill = TextView(context).apply {
            tag = "widgetColorSaveBtn"
            text = "حفظ"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            isClickable = true; isFocusable = true
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 999f * d
                setColor(Color.argb(228, 14, 165, 233))
                setStroke(maxOf(1, (0.8f * d).roundToInt()), Color.argb(135, 186, 230, 253))
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                committedSave = true
                menuDismissRevert = null
                controller.setWidgetColors(widgetItem.id, draftContent, draftBg, persist = true)
                onSaved("تم حفظ ألوان الويدجت")
            }
        }
        val resetPill = TextView(context).apply {
            tag = "widgetColorResetBtn"
            text = "افتراضي"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xE8FFFFFF.toInt())
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            isClickable = true; isFocusable = true
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 999f * d
                setColor(Color.argb(38, 255, 255, 255))
                setStroke(maxOf(1, (0.7f * d).roundToInt()), Color.argb(58, 255, 255, 255))
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                committedSave = true
                menuDismissRevert = null
                controller.clearWidgetColors(widgetItem.id)
                onSaved("تمت استعادة لون الويدجت الافتراضي")
            }
        }
        btnRow.addView(savePill, LinearLayout.LayoutParams(0, dp(36), 1.15f).apply { marginEnd = dp(8) })
        btnRow.addView(resetPill, LinearLayout.LayoutParams(0, dp(36), 0.85f))
        box.addView(btnRow, LinearLayout.LayoutParams(-1, dp(36)))

        syncControlsFromActive(updateHex = true)
        return box
    }
    /** One clean iOS 26.2 menu row: frameless minimalist SF-Symbol stroke icon + crisp label. */
    private fun menuRow(label:String, lightGlass:Boolean=true, action:()->Unit): View {
        val tone=menuTone(label)
        val tint=when(tone) {
            1 -> if(lightGlass) 0xffd72f26.toInt() else 0xffff6f66.toInt()
            2 -> if(lightGlass) 0xff9a6700.toInt() else 0xfff0c96c.toInt()
            else -> if(lightGlass) 0xff16181d.toInt() else 0xfff5f6fa.toInt()
        }
        val pressBg=android.graphics.drawable.GradientDrawable().apply {
            cornerRadius=dp(15).toFloat()
            setColor(Color.TRANSPARENT)
        }
        val pressColor=if(lightGlass) 0x14000000 else 0x1cffffff
        val row=LinearLayout(context).apply {
            gravity=Gravity.CENTER_VERTICAL
            isClickable=true; isFocusable=true
            background=pressBg
            setPadding(dp(12),0,dp(12),0)
            contentDescription=label
            setOnTouchListener { v, ev ->
                when(ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pressBg.setColor(pressColor)
                        v.animate().cancel()
                        v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(75L).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        pressBg.setColor(Color.TRANSPARENT)
                        v.animate().cancel()
                        v.animate().scaleX(1f).scaleY(1f).setDuration(200L)
                            .setInterpolator(OvershootInterpolator(1.2f)).start()
                    }
                }
                false
            }
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); action() }
        }
        row.addView(MenuIconTile(context,menuGlyphKind(label)).apply { setGlyphTint(tint) },LinearLayout.LayoutParams(dp(21),dp(21)))
        row.addView(TextView(context).apply {
            text=label; textSize=14f; setTextColor(tint)
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END
            setPadding(dp(12),0,dp(12),0)
        },LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
        return row
    }
    /** Drawn glyph per action — one minimalist SF-Symbol-inspired family, no emoji. */
    private fun menuGlyphKind(label:String):MenuGlyph = when(label) {
        "فتح المجلد" -> MenuGlyph.FOLDER
        "تعديل المجلد" -> MenuGlyph.PENCIL
        "لون الأيقونة", "لون الويدجت", "تبديل الخط المزخرف" -> MenuGlyph.PALETTE
        "اختيار صورة من الجهاز", "تغيير الصورة" -> MenuGlyph.WALLPAPER
        "إزالة الصورة" -> MenuGlyph.REMOVE
        "الآية التالية", "الحديث التالي", "الذكر التالي", "تصفير العدّاد", "الحكمة التالية" -> MenuGlyph.WIDGET
        "تعديل الشاشة الرئيسية" -> MenuGlyph.ARRANGE
        "إزالة المجلد من الرئيسية" -> MenuGlyph.TRASH
        "إزالة الاختصار من الرئيسية" -> MenuGlyph.REMOVE
        "تعطيل التطبيق أو إزالة تحديثاته" -> MenuGlyph.PAUSE
        "معلومات التطبيق" -> MenuGlyph.INFO
        "إنشاء مجلد زجاجي مع عدة تطبيقات" -> MenuGlyph.PLUS
        "إلغاء تثبيت التطبيق" -> MenuGlyph.TRASH
        "تطبيق نظام محمي • لا يمكن حذفه كالمعتاد" -> MenuGlyph.SHIELD
        "تعديل الحجم والمكان" -> MenuGlyph.RESIZE
        "إزالة الويدجت" -> MenuGlyph.TRASH
        "إغلاق" -> MenuGlyph.CLOSE
        else -> MenuGlyph.INFO
    }
    private fun menuTone(label:String):Int = when(label) {
        "إزالة المجلد من الرئيسية","إزالة الاختصار من الرئيسية","إلغاء تثبيت التطبيق","إزالة الويدجت","إزالة الصورة" -> 1
        "تطبيق نظام محمي • لا يمكن حذفه كالمعتاد" -> 2
        else -> 0
    }
    private fun springFor(view:View, property:FloatPropertyCompat<View>, stiffness:Float, damping:Float):SpringAnimation =
        SpringAnimation(view,property).setSpring(SpringForce().apply { this.stiffness=stiffness; this.dampingRatio=damping })
    private fun computeMenuPos(pw:Int, ph:Int, anchor:View, imeBottom:Int=0): Triple<Float,Float,Float> {
        val anchorLoc=IntArray(2); val homeLoc=IntArray(2)
        anchor.getLocationInWindow(anchorLoc); getLocationInWindow(homeLoc)
        val ax=anchorLoc[0]-homeLoc[0]+anchor.width/2f
        val ay=anchorLoc[1]-homeLoc[1]
        val margin=dp(10).toFloat()
        val safeBottom=maxOf(bottomSafe,imeBottom)
        val desiredX=(ax-pw/2f).coerceIn(margin,(width-pw-margin).coerceAtLeast(margin))
        val below=(ay+anchor.height+dp(8)).toFloat()
        val above=(ay-ph-dp(8)).toFloat()
        val y=when {
            below+ph<=height-safeBottom-margin -> below
            above>=topSafe+margin -> above
            else -> (height-safeBottom-ph-margin).coerceAtLeast(topSafe+margin)
        }
        val pivotY=if(y>ay) 0f else ph.toFloat()
        return Triple(desiredX,y,pivotY)
    }
    private fun positionMenu(panel:View,anchor:View) {
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(dp(252),View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED)
        )
        val parent=panel.parent as? ViewGroup ?: return
        val pw=panel.measuredWidth
        val ph=panel.measuredHeight
        val (desiredX,y,pivotY)=computeMenuPos(pw,ph,anchor,0)
        panel.translationX=desiredX
        panel.translationY=y
        panel.pivotX=pw/2f; panel.pivotY=pivotY
        (panel as? MenuDragPanel)?.updateRestPosition(desiredX,y)
        parent.invalidate()
    }
    /**
     * Unlocked Home settings panel — complete visual redesign matching the lock-screen
     * EditorSheetView identity 1:1 (floating bottom dark obsidian Liquid Glass sheet,
     * drag grabber, sticky RTL header with accent pill, quick action tiles, muted
     * section headers, grouped GlassSectionCards, tinted vector icon badges, indented
     * hairline dividers, and RTL iOS chevrons).
     */
    private fun showHomeMenu() = showHomeMenu(isBack = false)
    private fun showHomeMenu(isBack: Boolean) {
        controller.prefetchWidgetProviders()
        val body=openGlassSheet("إعدادات الشاشة الرئيسية", maxHeightFraction = 0.72f, isBack = isBack)
        val scroll=ScrollView(context).apply {
            isVerticalScrollBarEnabled=false
            overScrollMode=OVER_SCROLL_ALWAYS
        }
        val list=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            layoutDirection=LAYOUT_DIRECTION_RTL
            setPadding(0,dp(4),0,dp(6))
        }
        val iconModeCaption=when {
            controller.hasCustomIconColors() -> "ألوان مخصّصة"
            controller.iconMode==HomeIconMode.DARK -> "داكن"
            else -> "أصلية"
        }
        val quickRow=LinearLayout(context).apply {
            orientation=LinearLayout.HORIZONTAL
            layoutDirection=LAYOUT_DIRECTION_RTL
        }
        quickRow.addView(
            settingsQuickTile(MenuGlyph.PALETTE, 0xFFF472B6.toInt(), "المظهر", iconModeCaption) { showAppearanceMenu() },
            LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f).apply { marginEnd=dp(8) }
        )
        quickRow.addView(
            settingsQuickTile(MenuGlyph.WIDGET, 0xFFFBBF24.toInt(), "ويدجت", "إضافة") { showWidgetGallery() },
            LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f).apply { marginEnd=dp(8) }
        )
        quickRow.addView(
            settingsQuickTile(MenuGlyph.FOLDER, 0xFF60A5FA.toInt(), "مجلد", "جديد") { showFolderPicker() },
            LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f)
        )
        list.addView(quickRow,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT).apply { bottomMargin=dp(4) })

        // Section 1: Home & Appearance
        list.addView(settingsSectionHeader("الشاشة والمظهر"))
        list.addView(SettingsGlassSectionCard(context,backdrop,perf,shell,padHdp=12f,padVdp=6f).apply {
            layoutDirection=LAYOUT_DIRECTION_RTL
            addView(settingsActionRow(MenuGlyph.PALETTE, 0xFFF472B6.toInt(), "مظهر الأيقونات", iconModeCaption) {
                showAppearanceMenu()
            })
            addView(settingsHairline(indented=true))
            addView(settingsActionRow(MenuGlyph.ARRANGE, 0xFF38BDF8.toInt(), "ترتيب الأيقونات", if(editing) "مفعّل" else null) {
                closeGlassSheet(); setEditing(true)
            })
            addView(settingsHairline(indented=true))
            addView(settingsActionRow(MenuGlyph.WALLPAPER, 0xFFA78BFA.toInt(), "تخصيص الخلفية والقفل") {
                closeGlassSheet(); customize()
            })
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))

        // Section 2: Add & Organize
        list.addView(settingsSectionHeader("إضافة وتنظيم"))
        list.addView(SettingsGlassSectionCard(context,backdrop,perf,shell,padHdp=12f,padVdp=6f).apply {
            layoutDirection=LAYOUT_DIRECTION_RTL
            addView(settingsActionRow(MenuGlyph.WIDGET, 0xFFFBBF24.toInt(), "إضافة ويدجت") {
                showWidgetGallery()
            })
            addView(settingsHairline(indented=true))
            addView(settingsActionRow(MenuGlyph.FOLDER, 0xFF60A5FA.toInt(), "إنشاء مجلد زجاجي") {
                showFolderPicker()
            })
            addView(settingsHairline(indented=true))
            addView(settingsActionRow(MenuGlyph.SEARCH, 0xFF34D399.toInt(), "تطبيقات الجهاز والبحث") {
                closeGlassSheet(); showSearch()
            })
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))

        // Section 3: System & Lock
        list.addView(settingsSectionHeader("النظام والأمان"))
        list.addView(SettingsGlassSectionCard(context,backdrop,perf,shell,padHdp=12f,padVdp=6f).apply {
            layoutDirection=LAYOUT_DIRECTION_RTL
            addView(settingsActionRow(
                MenuGlyph.SHIELD,
                0xFF5EEAD4.toInt(),
                "شريط الحالة ومركز التحكم",
                SystemOverlayPermissionPolicy.summary(context)
            ) {
                closeGlassSheet(true)
                onOpenOverlayPermissionSetup?.invoke()
            })
            addView(settingsHairline(indented=true))
            val bannerStatus=IosNotificationBannerPolicy.statusSummary(
                context, OClockNotificationListenerService.hasAccess(context)
            )
            addView(settingsActionRow(MenuGlyph.BELL, 0xFF38BDF8.toInt(), "إشعارات الآيفون العلوية", bannerStatus) {
                showBannerSettingsMenu()
            })
            addView(settingsHairline(indented=true))
            val perfStatusLabel = if (perf.isRecordingSession) {
                val ps = perf.snapshot()
                "يسجّل · ${ps.currentFps} FPS"
            } else {
                val ps = perf.snapshot()
                if (ps.rateDrops > 0L || ps.interactionCount > 0L) "${ps.rateDrops} هبوط" else "متوقف"
            }
            addView(settingsActionRow(MenuGlyph.PULSE, 0xFF34D399.toInt(), "محلل الأداء وهبوط الفريمات", perfStatusLabel) {
                showPerfAnalyzerMenu()
            })
            addView(settingsHairline(indented=true))
            val cacheSizeLabel = AppCacheManager.formatBytesArabic(AppCacheManager.measureCacheBytes(context))
            addView(settingsActionRow(MenuGlyph.TRASH, 0xFFFBBF24.toInt(), "مسح الكاش وإعادة التحميل", cacheSizeLabel) {
                closeGlassSheet(true)
                val cb = onClearAppCache
                if (cb != null) {
                    cb.invoke()
                } else {
                    val freed = AppCacheManager.clearAll(context, includeUpdateApk = true, includePerfReports = false)
                    clearHomeCachesAndRebuild()
                    val label = if (freed >= 1024L) " (${AppCacheManager.formatBytesArabic(freed)})" else ""
                    notify("تم مسح الكاش$label وإعادة التحميل ✓")
                }
            })
            addView(settingsHairline(indented=true))
            addView(settingsActionRow(MenuGlyph.INFO, 0xFF60A5FA.toInt(), "التحقق من تحديث التطبيق") {
                closeGlassSheet(true)
                onCheckForAppUpdate?.invoke()
            })
            addView(settingsHairline(indented=true))
            addView(settingsActionRow(MenuGlyph.HOME, 0xFF5EEAD4.toInt(), "تعيين كشاشة رئيسية") {
                closeGlassSheet(); controller.requestDefaultHome()
            })
            addView(settingsHairline(indented=true))
            addView(settingsActionRow(MenuGlyph.LOCK, 0xFFFB7185.toInt(), "قفل واجهة OClock") {
                closeGlassSheet(); lock()
            })
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))

        scroll.addView(list)
        body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
    }
    /**
     * In-launcher Performance, Tap & Frame-Drop Analyzer matching the Lock-screen Editor's
     * performance monitor: lets the user start continuous background recording, navigate/swipe/edit
     * normally, inspect per-scenario FPS & worst drops, and save/share a JSON report file.
     */
    internal fun showPerfAnalyzerMenu() {
        val body = openGlassSheet(
            "محلل الأداء وهبوط الفريمات",
            onBack = {
                perfSheetUpdater = null
                showHomeMenu(isBack = true)
            },
            maxHeightFraction = 0.80f
        )
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_ALWAYS
        }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            setPadding(0, dp(2), 0, dp(8))
        }

        val intro = TextView(context).apply {
            text = "اضغط «بدء التسجيل والتنقل» لإغلاق القائمة وتجربة وضع التخصيص وتقليب الصفحات؛ سيتسجّل كل لمسة وهبوط فريم بدقة ثم يمكنك حفظ أو مشاركة ملف JSON."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.argb(192, 255, 255, 255))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        list.addView(intro)

        fun makeStatTile(title: String, isLast: Boolean = false): Pair<LinearLayout, TextView> {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(8), dp(6), dp(8))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 13f * d
                    setColor(0x1EFFFFFF)
                    setStroke(maxOf(1, (0.75f * d).roundToInt()), 0x28FFFFFF)
                }
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (!isLast) marginEnd = dp(6)
                }
            }
            val valTv = TextView(context).apply {
                text = "--"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                maxLines = 1
                includeFontPadding = false
            }
            val lblTv = TextView(context).apply {
                text = title
                setTextColor(Color.argb(165, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setPadding(0, dp(3), 0, 0)
                maxLines = 1
            }
            box.addView(valTv)
            box.addView(lblTv)
            return box to valTv
        }

        fun makeActionPill(label: String, bgColor: Int, isLast: Boolean = false, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 14f * d
                    setColor(bgColor)
                    setStroke(maxOf(1, (0.8f * d).roundToInt()), 0x33FFFFFF)
                }
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (!isLast) marginEnd = dp(6)
                }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onClick()
                }
            }

        val metaTv = TextView(context).apply {
            setTextColor(Color.argb(200, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val stateBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(8), dp(2), dp(8), dp(2))
        }
        val (bFps, vFps) = makeStatTile("FPS (حالي/متوسط)")
        val (bLow, vLow) = makeStatTile("أدنى 5%")
        val (bDrop, vDrop) = makeStatTile("هبوط/شديد")
        val (bRam, vRam) = makeStatTile("RAM", isLast = true)
        val statusMsgTv = TextView(context).apply {
            text = ""
            setTextColor(0xFF93C5FD.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(2), dp(6), dp(2), 0)
            visibility = GONE
        }
        lateinit var recToggleBtn: TextView
        val scenBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val topBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val dropsBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        fun makeMonoRow(primary: String, secondary: String, accent: Int = 0xFFE2E8F0.toInt()): LinearLayout =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(5), dp(4), dp(5))
                addView(TextView(context).apply {
                    text = primary
                    setTextColor(accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                })
                if (secondary.isNotEmpty()) {
                    addView(TextView(context).apply {
                        text = secondary
                        setTextColor(Color.argb(175, 255, 255, 255))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f)
                        setPadding(0, dp(1), 0, 0)
                    })
                }
            }

        var lastScenSig = ""
        var lastTopSig = ""
        var lastDropSig = ""
        fun renderSnapshot(snap: PerfMonitor.SummarySnapshot) {
            val nextMeta = "${snap.uptimeSec}ث · ${snap.refreshRateHz}Hz · ${snap.interactionCount} نقرة/حركة · أقصى فجوة ${snap.maxFrameGapMs}ms"
            if (metaTv.text.toString() != nextMeta) metaTv.text = nextMeta
            if (snap.isRecording) {
                if (stateBadge.text.toString() != "● يسجّل الآن") {
                    stateBadge.text = "● يسجّل الآن"
                    stateBadge.setTextColor(0xFFFCA5A5.toInt())
                    recToggleBtn.text = "إيقاف التسجيل"
                    (recToggleBtn.background as? android.graphics.drawable.GradientDrawable)?.setColor(0xCCDC2626.toInt())
                }
            } else {
                if (stateBadge.text.toString() != "متوقف (صفر حمل)") {
                    stateBadge.text = "متوقف (صفر حمل)"
                    stateBadge.setTextColor(0xFF86EFAC.toInt())
                    recToggleBtn.text = "بدء التسجيل والتنقل"
                    (recToggleBtn.background as? android.graphics.drawable.GradientDrawable)?.setColor(0xCC2563EB.toInt())
                }
            }
            val fpsStr = "${snap.currentFps}/${snap.avgFps}"
            if (vFps.text.toString() != fpsStr) vFps.text = fpsStr
            val lowStr = "${snap.low5Fps}"
            if (vLow.text.toString() != lowStr) vLow.text = lowStr
            val dropStr = "${snap.rateDrops}/${snap.rateSevere}"
            if (vDrop.text.toString() != dropStr) vDrop.text = dropStr
            val ramStr = if (snap.totalPssMb > 0.0) "${snap.totalPssMb}MB" else "--"
            if (vRam.text.toString() != ramStr) vRam.text = ramStr

            // Diff each section signature so unchanged 1s ticks never trigger removeAllViews() + full glass re-layout.
            val scens = perf.scenarioSummarySnapshot().take(6)
            val scenSig = if (scens.isEmpty()) "empty" else scens.joinToString("|") {
                "${it.key}:${it.frames}:${it.drops}:${it.severe}:${it.avgFps}:${it.low5Fps}:${it.maxMs}:${it.avgGlassInvPerFrame}"
            }
            if (scenSig != lastScenSig) {
                lastScenSig = scenSig
                scenBox.removeAllViews()
                if (scens.isEmpty()) {
                    scenBox.addView(makeMonoRow("لا توجد بيانات بعد", "ابدأ التسجيل وقلب الصفحات في الوضع العادي ووضع التخصيص."))
                } else {
                    scens.forEachIndexed { idx, s ->
                        if (idx > 0) scenBox.addView(settingsHairline(indented = false))
                        val color = when {
                            s.drops > 0 && s.low5Fps < (snap.refreshRateHz * 0.65f) -> 0xFFFCA5A5.toInt()
                            s.drops > 0 -> 0xFFFDE68A.toInt()
                            else -> 0xFF86EFAC.toInt()
                        }
                        scenBox.addView(makeMonoRow(
                            "${PerfMonitor.scenarioLabelAr(s.key)} — ${s.avgFps} FPS (أدنى ${s.low5Fps})",
                            "${s.frames} إطار · ${s.drops} هبوط (${s.severe} شديد) · أقصى ${s.maxMs}ms · زجاج/إطار ${s.avgGlassInvPerFrame}",
                            accent = color
                        ))
                    }
                }
            }

            val tops = perf.topConsumersSnapshot(6)
            val topSig = if (tops.isEmpty()) "empty" else tops.joinToString("|") {
                "${it.name}:${it.calls}:${it.totalMs}:${it.avgMs}:${it.maxMs}"
            }
            if (topSig != lastTopSig) {
                lastTopSig = topSig
                topBox.removeAllViews()
                if (tops.isEmpty()) {
                    topBox.addView(makeMonoRow("لا توجد عمليات مقاسة بعد", "سيتم قياس الاهتزاز، التمرير، انكسار الزجاج، والتقاط الإشعار."))
                } else {
                    tops.forEachIndexed { idx, c ->
                        if (idx > 0) topBox.addView(settingsHairline(indented = false))
                        topBox.addView(makeMonoRow(
                            "${c.name}  (${c.totalMs}ms إجمالي)",
                            "${c.calls} استدعاء · متوسط ${c.avgMs}ms · أقصى ${c.maxMs}ms"
                        ))
                    }
                }
            }

            val drops = perf.worstDropsSnapshot(5)
            val dropSig = if (drops.isEmpty()) "empty" else drops.joinToString("|") {
                "${it.tSec}:${it.dtMs}:${it.page}:${it.scenario}:${it.lastAction}:${it.glassInvalidates}:${it.topWork}"
            }
            if (dropSig != lastDropSig) {
                lastDropSig = dropSig
                dropsBox.removeAllViews()
                if (drops.isEmpty()) {
                    dropsBox.addView(makeMonoRow("لا يوجد هبوط فريم مسجّل ✓", "ممتاز! لم يتجاوز أي إطار حد الشاشة (${snap.refreshRateHz}Hz)."))
                } else {
                    drops.forEachIndexed { idx, dr ->
                        if (idx > 0) dropsBox.addView(settingsHairline(indented = false))
                        val workPart = if (dr.topWork.isNotEmpty()) " · السبب: ${dr.topWork}" else ""
                        dropsBox.addView(makeMonoRow(
                            "عند ${dr.tSec}ث: ${dr.dtMs}ms (${dr.fpsInst} FPS) · صفحة ${dr.page + 1}",
                            "${PerfMonitor.scenarioLabelAr(dr.scenario)} · آخر حركة: ${dr.lastAction} · زجاج=${dr.glassInvalidates}$workPart",
                            accent = 0xFFFCA5A5.toInt()
                        ))
                    }
                }
            }
        }

        // Primary live summary & control card
        list.addView(SettingsGlassSectionCard(context, backdrop, perf, shell, padHdp = 12f, padVdp = 12f).apply {
            layoutDirection = LAYOUT_DIRECTION_RTL
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(metaTv)
                addView(stateBadge)
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
                addView(bFps); addView(bLow); addView(bDrop); addView(bRam)
            })
            val startRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
            }
            recToggleBtn = makeActionPill("بدء التسجيل والتنقل", 0xCC2563EB.toInt(), isLast = true) {
                if (perf.isRecordingSession) {
                    perf.stopRecordingSession()
                    updatePerfUi(perf.snapshot())
                    renderSnapshot(perf.snapshot())
                    statusMsgTv.text = "تم إيقاف التسجيل — يمكنك الآن حفظ الملف أو مشاركته لإرساله."
                    statusMsgTv.visibility = VISIBLE
                } else {
                    syncPerfHomeContext()
                    perf.startRecordingSession(source = "all", resetStats = true)
                    updatePerfUi(perf.snapshot())
                    perfSheetUpdater = null
                    closeGlassSheet()
                    notify("بدأ تسجيل الأداء والنقرات — اضغط الشارة الحمراء أعلى اليسار للإيقاف والتصدير")
                }
            }.apply { tag = "homePerfToggleBtn" }
            startRow.addView(recToggleBtn)
            addView(startRow)

            val ioRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(7) }
            }
            ioRow.addView(makeActionPill("حفظ الملف", 0x36FFFFFF) {
                val saved = perf.saveReportToDownloads(filePrefix = "oclock-home-perf")
                if (saved != null) {
                    statusMsgTv.text = "تم الحفظ: $saved"
                    statusMsgTv.visibility = VISIBLE
                    notify("تم حفظ تقرير الأداء في $saved ✓")
                } else {
                    statusMsgTv.text = "تعذر حفظ الملف في التنزيلات"
                    statusMsgTv.visibility = VISIBLE
                }
            }.apply { tag = "homePerfSaveBtn" })
            ioRow.addView(makeActionPill("مشاركة الملف", 0x3638BDF8) {
                val intent = perf.shareReport(filePrefix = "oclock-home-perf")
                if (intent != null) {
                    runCatching {
                        context.startActivity(
                            android.content.Intent.createChooser(intent, "مشاركة تقرير أداء الشاشة الرئيسية")
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.onFailure { notify("تعذر فتح نافذة المشاركة") }
                } else {
                    notify("تعذر تجهيز ملف التقرير")
                }
            }.apply { tag = "homePerfShareBtn" })
            ioRow.addView(makeActionPill("تصفير", 0x26FFFFFF, isLast = true) {
                perf.reset()
                statusMsgTv.text = "تم تصفير البيانات"
                statusMsgTv.visibility = VISIBLE
                renderSnapshot(perf.snapshot())
            }.apply { tag = "homePerfResetBtn" })
            addView(ioRow)
            addView(statusMsgTv)
        }, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))

        list.addView(settingsSectionHeader("الأداء حسب الحالة"))
        list.addView(SettingsGlassSectionCard(context, backdrop, perf, shell, padHdp = 10f, padVdp = 6f).apply {
            layoutDirection = LAYOUT_DIRECTION_RTL
            addView(scenBox)
        }, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))

        list.addView(settingsSectionHeader("أكثر العمليات استهلاكاً"))
        list.addView(SettingsGlassSectionCard(context, backdrop, perf, shell, padHdp = 10f, padVdp = 6f).apply {
            layoutDirection = LAYOUT_DIRECTION_RTL
            addView(topBox)
        }, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))

        list.addView(settingsSectionHeader("أسوأ هبوطات الفريم"))
        list.addView(SettingsGlassSectionCard(context, backdrop, perf, shell, padHdp = 10f, padVdp = 6f).apply {
            layoutDirection = LAYOUT_DIRECTION_RTL
            addView(dropsBox)
        }, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))

        scroll.addView(list)
        body.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        perfSheetUpdater = { snap -> renderSnapshot(snap) }
        renderSnapshot(perf.snapshot())
    }

    private fun showBannerSettingsMenu() {
        val body=openGlassSheet("إشعارات الآيفون العلوية", onBack = { showHomeMenu(isBack = true) }, maxHeightFraction = 0.64f)
        body.addView(TextView(context).apply {
            text="تظهر الإشعارات بأعلى الشاشة بتصميم الآيفون الزجاجي وحركة مطاطية سلسة على الرئيسية وفوق التطبيقات المفتوحة"
            setTextSize(TypedValue.COMPLEX_UNIT_SP,12f)
            setTextColor(Color.argb(180,255,255,255))
            setPadding(dp(2),dp(2),dp(2),dp(12))
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        val enabled=IosNotificationBannerPolicy.isEnabled(context)
        val lightStyle=IosNotificationBannerPolicy.isLightGlass(context)
        val hasNotif=OClockNotificationListenerService.hasAccess(context)
        val hasOverlay=IosNotificationBannerPolicy.canDrawOverlays(context)
        body.addView(SettingsGlassSectionCard(context,backdrop,perf,shell,padHdp=12f,padVdp=6f).apply {
            layoutDirection=LAYOUT_DIRECTION_RTL
            addView(settingsActionRow(
                MenuGlyph.BELL,
                if(enabled) 0xFF34D399.toInt() else 0xFF94A3B8.toInt(),
                "تفعيل الإشعارات العلوية",
                if(enabled) "مفعّل ✓" else "متوقف"
            ) {
                IosNotificationBannerPolicy.setEnabled(context,!enabled)
                notify(if(!enabled) "تم تفعيل إشعارات الآيفون العلوية" else "تم إيقاف الإشعارات العلوية")
                showBannerSettingsMenu()
            })
            addView(settingsHairline(indented=true))
            addView(settingsActionRow(
                MenuGlyph.PALETTE,
                if(lightStyle) 0xFFE2E8F0.toInt() else 0xFF64748B.toInt(),
                "نمط زجاج الإشعار",
                if(lightStyle) "شفاف (Liquid Glass)" else "داكن (#1D1E20)"
            ) {
                IosNotificationBannerPolicy.setLightGlass(context,!lightStyle)
                showBannerSettingsMenu()
            })
            addView(settingsHairline(indented=true))
            addView(settingsActionRow(
                MenuGlyph.APPS,
                if(hasOverlay) 0xFF34D399.toInt() else 0xFF38BDF8.toInt(),
                "الظهور فوق التطبيقات الأخرى",
                if(hasOverlay) "مسموح ✓" else "تفعيل"
            ) {
                IosNotificationBannerPolicy.openOverlaySettings(context)
                notify("فعّل السماح بالظهور فوق التطبيقات لـ OClock زجاج")
            })
            addView(settingsHairline(indented=true))
            addView(settingsActionRow(
                MenuGlyph.SHIELD,
                if(hasNotif) 0xFF34D399.toInt() else 0xFFF59E0B.toInt(),
                "صلاحية قراءة الإشعارات",
                if(hasNotif) "مسموح ✓" else "تفعيل"
            ) {
                try {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    notify("فعّل إشعارات OClock زجاج من القائمة")
                } catch (_: Throwable) {}
            })
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT).apply { bottomMargin=dp(12) })
        body.addView(SettingsGlassPill(context,backdrop,perf,shell,"تجربة إشعار آيفون الآن",isAccent=true) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            closeGlassSheet(true)
            previewBanner?.invoke() ?: notify("أرسل إشعاراً أو فعّل المعاينة من الرئيسية")
        }.apply {
            tag="previewIosBannerBtn"
        },LinearLayout.LayoutParams(-1,dp(44)))
    }
    private fun showAppearanceMenu() {
        val body=openGlassSheet("مظهر الأيقونات", onBack = { showHomeMenu(isBack = true) }, maxHeightFraction = 0.84f)
        body.addView(TextView(context).apply {
            text="معاينة مباشرة • يُحفظ اختيارك تلقائيًا • الدّوك والمجلدات زجاجية"
            setTextSize(TypedValue.COMPLEX_UNIT_SP,12f)
            setTextColor(Color.argb(175,255,255,255))
            setPadding(dp(2),dp(2),dp(2),dp(10))
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        val scroll=ScrollView(context).apply { isVerticalScrollBarEnabled=false }
        val list=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; layoutDirection=LAYOUT_DIRECTION_RTL }
        list.addView(settingsSectionHeader("اختر نمط الأيقونات"))
        val indicators=mutableMapOf<HomeIconMode,TextView>()
        val cards=mutableMapOf<HomeIconMode,View>()
        val columnBgs=mutableMapOf<HomeIconMode,android.graphics.drawable.GradientDrawable>()
        val images=mutableMapOf<HomeIconMode,List<ImageView>>()
        HomeIconMode.entries.forEach { mode ->
            // Plain lightweight frosted surface over the already-blurred SettingsGlassSheetCard
            // (no redundant nested HomeGlassFrame AGSL refraction shader behind preview icons).
            val card=FrameLayout(context)
            val colBg=android.graphics.drawable.GradientDrawable().apply {
                cornerRadius=20f*d
                setColor(Color.argb(132,17,20,31))
                setStroke(maxOf(1,(1f*d).roundToInt()),Color.argb(34,255,255,255))
            }
            columnBgs[mode]=colBg
            val column=LinearLayout(context).apply {
                orientation=LinearLayout.VERTICAL
                layoutDirection=LAYOUT_DIRECTION_RTL
                setPadding(dp(14),dp(12),dp(14),dp(14))
                background=colBg
            }
            val title=TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP,14f)
                typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
                setTextColor(Color.WHITE)
            }
            indicators[mode]=title; cards[mode]=card
            column.addView(title,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT).apply { bottomMargin=dp(10) })
            val row=LinearLayout(context).apply { gravity=Gravity.CENTER; importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
            images[mode]=(0..2).map {
                val tile=HomeSurfaceFrame(context,16f,mode==HomeIconMode.DARK)
                val image=ImageView(context).apply { scaleType=ImageView.ScaleType.FIT_CENTER; val pad=if(mode==HomeIconMode.DARK) dp(7) else 0; setPadding(pad,pad,pad,pad) }
                tile.addView(image,LayoutParams(-1,-1))
                row.addView(tile,LinearLayout.LayoutParams(dp(58),dp(58)).apply { setMargins(dp(8),dp(4),dp(8),dp(4)) })
                image
            }
            column.addView(row,LinearLayout.LayoutParams(-1,dp(72)))
            card.addView(column,LayoutParams(-1,-1)); card.isFocusable=true
            card.setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                controller.setIconMode(mode)
            }
            list.addView(card,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT).apply { bottomMargin=dp(12) })
        }

        // Free-form custom icon color studio mirroring the lock-screen clock color pickers:
        // two direct independent pickers ("لون الشعار" & "لون الخلفية"), live 2D SV pad,
        // 360° rainbow Hue spectrum bar, Saturation/Brightness tracks, curated palette & hex input.
        list.addView(settingsSectionHeader("تلوين الأيقونات بحرّية (مثل ساعة القفل)"))
        val syncColorStudio = buildFreeIconColorStudio(
            parentList = list,
            appKey = null,
            previewApps = { controller.apps.take(4) },
            readColors = { controller.iconGlyphColor to controller.iconTileColor },
            writeColors = { glyph, tile, persist -> controller.setGlobalIconColors(glyph, tile, persist) },
            onReset = {
                controller.resetAllIconColors()
                notify("تمت استعادة ألوان الأيقونات الافتراضية")
            },
            resetLabel = "إعادة جميع الألوان للافتراضي"
        )

        scroll.addView(list); body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        var shown:HomeIconMode?=null
        appearanceRefresh={
            val changed=shown!=null && shown!=controller.iconMode
            HomeIconMode.entries.forEach { mode ->
                val selected=controller.iconMode==mode
                val label=if(mode==HomeIconMode.DARK) "داكن • شعار أبيض" else "ألوان أصلية • بدون خلفية إضافية"
                indicators.getValue(mode).apply {
                    text=if(selected) "✓  $label" else "○  $label"
                    setTextColor(if(selected) 0xFFE0F2FE.toInt() else Color.argb(230,255,255,255))
                }
                columnBgs.getValue(mode).apply {
                    setColor(if(selected) Color.argb(164,20,44,72) else Color.argb(132,17,20,31))
                    setStroke(
                        maxOf(1,((if(selected) 1.5f else 0.8f)*d).roundToInt()),
                        if(selected) Color.argb(180,56,189,248) else Color.argb(34,255,255,255)
                    )
                }
                cards.getValue(mode).apply {
                    isSelected=selected; contentDescription="$label؛ ${if(selected) "محدد" else "غير محدد"}"
                    if(changed) {
                        animate().cancel(); alpha=.76f; scaleX=.96f; scaleY=.96f
                        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(300L).setInterpolator(OvershootInterpolator(.6f)).start()
                    }
                }
                images.getValue(mode).forEachIndexed { index,image ->
                    val appObj=controller.apps.getOrNull(index)
                    val tileView=image.parent as? HomeSurfaceFrame
                    val style=HomeIconTint.resolve(mode,controller.iconGlyphColor,controller.iconTileColor,null)
                    tileView?.setCustomFillColor(style.tileColor)
                    val icon=if(appObj==null) null else if(style.useMonochromeGlyph) appObj.icon else appObj.colorIcon
                    if(image.tag!==icon) { image.setImageDrawable(icon?.constantState?.newDrawable()?.mutate()); image.tag=icon }
                    val pad=if(style.useMatteTile) dp(7) else 0
                    image.setPadding(pad,pad,pad,pad)
                    image.colorFilter=HomeIconTint.glyphFilterFor(style)
                }
            }
            syncColorStudio()
            shown=controller.iconMode
        }
        appearanceRefresh?.invoke()
    }
    private fun showAddMenu() { showWidgetGallery() }

    /** Opens the free-form Liquid Glass two-picker color studio for one specific app icon. */
    private fun showSingleIconColorMenu(appKey: String, appLabel: String) {
        val body = openGlassSheet("لون أيقونة $appLabel", onBack = null, maxHeightFraction = 0.78f)
        body.addView(TextView(context).apply {
            text = "خصّص لون الشعار والخلفية لهذه الأيقونة بحرّية • معاينة فورية"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.argb(175, 255, 255, 255))
            setPadding(dp(2), dp(2), dp(2), dp(10))
        }, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))
        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; layoutDirection = LAYOUT_DIRECTION_RTL }
        val syncStudio = buildFreeIconColorStudio(
            parentList = list,
            appKey = appKey,
            previewApps = { listOfNotNull(controller.apps.find { it.key == appKey }) },
            readColors = {
                val ov = controller.appIconOverride(appKey)
                ov.glyphColor to ov.tileColor
            },
            writeColors = { glyph, tile, persist -> controller.setAppIconColors(appKey, glyph, tile, persist) },
            onReset = {
                controller.clearAppIconColors(appKey)
                notify("تمت استعادة اللون الافتراضي لـ $appLabel")
            },
            resetLabel = "استعادة لون هذه الأيقونة"
        )
        scroll.addView(list)
        body.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        appearanceRefresh = { syncStudio() }
        syncStudio()
    }

    /**
     * Reusable inline Liquid Glass color studio modeled after the lock-screen clock pickers:
     * - Two direct independent pickers: "لون الشعار" (glyph) and "لون الخلفية" (tile)
     * - Interactive 2D Saturation × Brightness pad ([FreeColorSvPadView])
     * - 360° rainbow Hue spectrum bar ([FreeColorHueBarView])
     * - Saturation & Brightness fine-tune sliders + direct `#RRGGBB` hex field
     * - Curated [AppConstants.CLOCK_COLORS] swatches + instant auto/reset pill
     */
    private fun buildFreeIconColorStudio(
        parentList: LinearLayout,
        appKey: String?,
        previewApps: () -> List<LaunchableApp>,
        readColors: () -> Pair<Int, Int>,
        writeColors: (glyph: Int, tile: Int, persist: Boolean) -> Unit,
        onReset: () -> Unit,
        resetLabel: String
    ): () -> Unit {
        val section = SettingsGlassSectionCard(context, backdrop, perf, shell, padHdp = 12f, padVdp = 12f).apply {
            layoutDirection = LAYOUT_DIRECTION_RTL
            tag = "iconFreeColorStudio"
        }

        // Live preview icon strip reflecting current colors at 60/120fps during drag.
        val previewRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(10))
        }
        val previewSlots = (0 until (if (appKey != null) 1 else 4)).map {
            val sizeDp = if (appKey != null) 68 else 50
            val tile = HomeSurfaceFrame(context, if (appKey != null) 19f else 15f, matte = controller.iconMode == HomeIconMode.DARK)
            val img = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            tile.addView(img, LayoutParams(-1, -1))
            previewRow.addView(tile, LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply {
                setMargins(dp(6), dp(2), dp(6), dp(2))
            })
            tile to img
        }
        section.addView(previewRow, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))

        // Two direct independent color buttons ("لون الشعار" & "لون الخلفية") mirroring lock-screen clock.
        var editingTile = false
        val tabRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_RTL
        }
        class PickerTab(
            val box: LinearLayout,
            val bg: android.graphics.drawable.GradientDrawable,
            val dot: android.graphics.drawable.GradientDrawable,
            val sub: TextView
        )
        fun makePickerTab(titleText: String, tabTag: String): PickerTab {
            val bg = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 14f * d }
            val dot = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setStroke(maxOf(1, (1.2f * d).roundToInt()), Color.argb(150, 255, 255, 255))
            }
            val sub = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTextColor(Color.argb(185, 226, 232, 240))
                maxLines = 1
                layoutDirection = LAYOUT_DIRECTION_LTR
            }
            val box = LinearLayout(context).apply {
                tag = tabTag
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = bg
                isClickable = true; isFocusable = true
                addView(View(context).apply { background = dot }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(8) })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(context).apply {
                        text = titleText
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        maxLines = 1
                    })
                    addView(sub)
                }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                contentDescription = titleText
            }
            return PickerTab(box, bg, dot, sub)
        }
        val glyphTab = makePickerTab("لون الشعار", "iconGlyphColorBtn")
        val tileTab = makePickerTab("لون الخلفية", "iconTileColorBtn")
        tabRow.addView(glyphTab.box, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        tabRow.addView(tileTab.box, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        section.addView(tabRow, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        val hsv = floatArrayOf(210f, 0.78f, 0.96f)
        var syncingUi = false

        lateinit var svPad: FreeColorSvPadView
        lateinit var hueBar: FreeColorHueBarView
        lateinit var satSeek: SeekBar
        lateinit var valSeek: SeekBar
        lateinit var hexInput: EditText
        lateinit var hexSwatch: android.graphics.drawable.GradientDrawable
        lateinit var syncVisuals: (reloadHsv: Boolean) -> Unit

        fun applyActiveColor(color: Int, persist: Boolean) {
            val (curGlyph, curTile) = readColors()
            if (editingTile) writeColors(curGlyph, color, persist)
            else writeColors(color, curTile, persist)
            syncVisuals(false)
        }

        // Curated quick palette swatches (same curated palette as lock-screen clock + "تلقائي").
        val paletteScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val paletteRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(4))
        }
        paletteRow.addView(TextView(context).apply {
            text = "تلقائي"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(11), 0, dp(11), 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 11f * d
                setColor(Color.argb(66, 255, 255, 255))
                setStroke(maxOf(1, (0.9f * d).roundToInt()), Color.argb(95, 255, 255, 255))
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                applyActiveColor(0, persist = true)
            }
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(6) })
        AppConstants.CLOCK_COLORS.filter { it != "auto" }.forEach { hex ->
            val swatchColor = AppConstants.parseHexColor(hex, Color.WHITE)
            paletteRow.addView(View(context).apply {
                contentDescription = hex
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 11f * d
                    setColor(swatchColor)
                    setStroke(maxOf(1, (0.9f * d).roundToInt()), Color.argb(95, 255, 255, 255))
                }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    Color.colorToHSV(swatchColor, hsv)
                    applyActiveColor(swatchColor, persist = true)
                    syncVisuals(true)
                }
            }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(6) })
        }
        paletteScroll.addView(paletteRow)
        section.addView(paletteScroll, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        // 2D free-form Saturation × Brightness color pad.
        svPad = FreeColorSvPadView(context) { s, v, committed ->
            hsv[1] = s; hsv[2] = v
            applyActiveColor(Color.HSVToColor(255, hsv), persist = committed)
        }.apply {
            tag = "iconFreeColorPad"
            contentDescription = "لوحة اختيار درجة اللون بحرّية"
        }
        section.addView(svPad, LinearLayout.LayoutParams(-1, dp(122)).apply { bottomMargin = dp(8) })

        // 360° rainbow Hue spectrum bar.
        hueBar = FreeColorHueBarView(context) { h, committed ->
            hsv[0] = h
            svPad.setHsv(hsv[0], hsv[1], hsv[2])
            applyActiveColor(Color.HSVToColor(255, hsv), persist = committed)
        }.apply {
            tag = "iconFreeHueBar"
            contentDescription = "شريط طيف الألوان"
        }
        section.addView(hueBar, LinearLayout.LayoutParams(-1, dp(30)).apply { bottomMargin = dp(6) })

        // Fine-tune Saturation & Brightness tracks matching openClockColorPicker.
        fun makeSliderRow(title: String, onVal: (Int, Boolean) -> Unit): SeekBar {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(context).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(Color.argb(215, 255, 255, 255))
            }, LinearLayout.LayoutParams(dp(50), LayoutParams.WRAP_CONTENT))
            val seek = SeekBar(context).apply {
                max = 100
                layoutDirection = LAYOUT_DIRECTION_LTR
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                        if (fromUser && !syncingUi) onVal(value, false)
                    }
                    override fun onStartTrackingTouch(bar: SeekBar?) {}
                    override fun onStopTrackingTouch(bar: SeekBar?) {
                        if (!syncingUi) onVal(progress, true)
                    }
                })
            }
            row.addView(seek, LinearLayout.LayoutParams(0, dp(30), 1f))
            section.addView(row, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(2) })
            return seek
        }
        satSeek = makeSliderRow("التشبع") { v, done ->
            hsv[1] = v / 100f
            svPad.setHsv(hsv[0], hsv[1], hsv[2])
            applyActiveColor(Color.HSVToColor(255, hsv), persist = done)
        }
        valSeek = makeSliderRow("السطوع") { v, done ->
            hsv[2] = v / 100f
            svPad.setHsv(hsv[0], hsv[1], hsv[2])
            applyActiveColor(Color.HSVToColor(255, hsv), persist = done)
        }

        // Direct #RRGGBB hex field + live color swatch preview.
        hexSwatch = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 9f * d
            setStroke(maxOf(1, (1f * d).roundToInt()), Color.argb(120, 255, 255, 255))
        }
        hexInput = EditText(context).apply {
            tag = "iconColorHexInput"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(Color.WHITE)
            setHintTextColor(Color.argb(120, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.MONOSPACE
            setSingleLine(true)
            layoutDirection = LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            hint = "#RRGGBB"
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 11f * d
                setColor(Color.argb(60, 0, 0, 0))
                setStroke(maxOf(1, (0.8f * d).roundToInt()), Color.argb(65, 255, 255, 255))
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (syncingUi) return
                    val clean = s?.toString()?.trim().orEmpty()
                    if (clean.matches(Regex("^#?[0-9a-fA-F]{6}$"))) {
                        val parsed = AppConstants.parseHexColor(if (clean.startsWith("#")) clean else "#$clean", 0)
                        if (parsed != 0) {
                            Color.colorToHSV(parsed, hsv)
                            applyActiveColor(parsed, persist = true)
                            syncingUi = true
                            svPad.setHsv(hsv[0], hsv[1], hsv[2])
                            hueBar.setHue(hsv[0])
                            satSeek.progress = (hsv[1] * 100f).roundToInt()
                            valSeek.progress = (hsv[2] * 100f).roundToInt()
                            hexSwatch.setColor(parsed)
                            syncingUi = false
                        }
                    }
                }
            })
        }
        val hexRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(8))
            addView(TextView(context).apply {
                text = "كود اللون"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(Color.argb(215, 255, 255, 255))
            }, LinearLayout.LayoutParams(dp(56), LayoutParams.WRAP_CONTENT))
            addView(hexInput, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(8) })
            addView(View(context).apply { background = hexSwatch }, LinearLayout.LayoutParams(dp(34), dp(34)))
        }
        section.addView(hexRow, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))

        // Reset button pill in Liquid Glass.
        section.addView(
            SettingsGlassPill(context, backdrop, perf, shell, resetLabel, isAccent = false) {
                onReset()
                syncVisuals(true)
            }.apply { tag = "iconColorResetBtn" },
            LinearLayout.LayoutParams(-1, dp(38))
        )

        syncVisuals = { reloadHsv ->
            val (g, t) = readColors()
            val gEff = if (g != 0) g else if (controller.iconMode == HomeIconMode.DARK) Color.WHITE else 0xFF38BDF8.toInt()
            val tEff = if (t != 0) t else 0xFF1D1E20.toInt()
            glyphTab.dot.setColor(gEff)
            glyphTab.sub.text = if (g != 0) AppConstants.toHex(g) else "تلقائي"
            tileTab.dot.setColor(tEff)
            tileTab.sub.text = if (t != 0) AppConstants.toHex(t) else "تلقائي"

            fun styleTab(tab: PickerTab, active: Boolean) {
                tab.bg.setColor(if (active) Color.argb(115, 32, 82, 136) else Color.argb(56, 255, 255, 255))
                tab.bg.setStroke(
                    maxOf(1, ((if (active) 1.4f else 0.7f) * d).roundToInt()),
                    if (active) Color.argb(190, 96, 185, 255) else Color.argb(38, 255, 255, 255)
                )
            }
            styleTab(glyphTab, !editingTile)
            styleTab(tileTab, editingTile)

            val activeRaw = if (editingTile) t else g
            val activeDisplay = if (editingTile) tEff else gEff
            if (reloadHsv) {
                Color.colorToHSV(activeDisplay, hsv)
            }
            syncingUi = true
            svPad.setHsv(hsv[0], hsv[1], hsv[2])
            hueBar.setHue(hsv[0])
            satSeek.progress = (hsv[1] * 100f).roundToInt().coerceIn(0, 100)
            valSeek.progress = (hsv[2] * 100f).roundToInt().coerceIn(0, 100)
            hexSwatch.setColor(activeDisplay)
            val hexText = if (activeRaw != 0) AppConstants.toHex(activeRaw) else ""
            if (!hexInput.isFocused && hexInput.text.toString() != hexText) {
                hexInput.setText(hexText)
            }
            syncingUi = false

            val appsList = previewApps()
            previewSlots.forEachIndexed { idx, (tile, img) ->
                val a = appsList.getOrNull(idx)
                if (a != null) {
                    tile.visibility = VISIBLE
                    applyAppIconStyle(a, a.key, img, tile, padDp = if (appKey != null) 8 else 6)
                } else {
                    tile.visibility = if (idx == 0) VISIBLE else GONE
                    tile.setCustomFillColor(if (t != 0) t else 0)
                }
            }
        }

        glyphTab.box.setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            editingTile = false
            syncVisuals(true)
        }
        tileTab.box.setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            editingTile = true
            syncVisuals(true)
        }

        parentList.addView(section, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        return { syncVisuals(true) }
    }
    private fun restoreFolderAnchor(window:FolderWindow, bounce:Boolean=false) {
        val anchor=window.anchor ?: return
        anchor.animate().cancel()
        anchor.alpha=1f
        val itemView=anchor as? HomeEditItemView
        if(bounce) itemView?.playFolderLandBounce() else itemView?.resetBodyMotion()
    }
    private fun disposeFolderWindow(window:FolderWindow, bounceAnchor:Boolean=false) {
        window.spring.cancel()
        window.closing=false
        restoreFolderAnchor(window,bounceAnchor)
        if(window.anchor?.parent==null && dragId!=window.item.id) {
            workspaceItems().firstOrNull { it.tag==window.item.id }?.let { restoreItemVisibility(it) }
        }
        (window.panel as? HomeShortcutGlassFrame)?.setBackdropSnapshot(null,0,0)
        val overlay=window.overlay
        if(glassOverlay===overlay) glassOverlay=null
        if(folderWindow===window) {
            folderWindow=null
            setWorkspaceBlurAmount(0f)
        }
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        overlay.releaseBlurSnapshot()
    }
    private fun closeGlassSheet(animated:Boolean=false) {
        closeGlassSheetInternal(animated, initialVelocityY = 0f)
    }
    private fun disposeClosingMenuOverlay() {
        val old = closingMenuOverlay ?: return
        closingMenuOverlay = null
        old.animate().cancel()
        val panel = (0 until old.childCount).map { old.getChildAt(it) }.filterIsInstance<MenuDragPanel>().firstOrNull()
        panel?.onMorphProgress = null
        panel?.stopMorphSpring()
        panel?.releaseBackdrop()
        old.findViewWithTag<MenuGooBridgeView>("menuGooBridge")?.visibility = GONE
        if (old.parent === this) removeView(old)
        resetMenuAnchorTransform()
    }
    private fun closeGlassSheetInternal(animated:Boolean, initialVelocityY:Float) {
        if (!animated) disposeClosingMenuOverlay()
        appearanceRefresh=null
        perfSheetUpdater=null
        controller.cancelWidgetPreviewLoads()
        val overlay=glassOverlay
        if(overlay==null) {
            if(!animated) {
                resetMenuAnchorTransform()
                activeSettingsSheet?.dispose()
                activeSettingsSheet=null
                closingSettingsSheet?.let { cs ->
                    cs.dispose()
                    if (cs.overlay.parent === this) removeView(cs.overlay)
                }
                closingSettingsSheet=null
                folderDrag=null
                folderWindow?.let { disposeFolderWindow(it) }
            }
            return
        }
        cancelMenuSprings()
        glassOverlay=null; overlay.animate().cancel()
        val tag=overlay.tag as? String
        val closingHost=if(activeSettingsSheet?.overlay===overlay) {
            activeSettingsSheet.also { activeSettingsSheet=null }
        } else null
        if(tag=="menuSpring") {
            hideSoftKeyboard(overlay)
            menuDismissRevert?.let { revert -> menuDismissRevert=null; revert() }
        }
        if(tag?.startsWith("folder:")==true && folderWindow?.overlay!==overlay) setWorkspaceBlurred(false)
        if(!animated) {
            closingHost?.dispose()
            closingSettingsSheet?.let { cs ->
                cs.dispose()
                if (cs.overlay.parent === this) removeView(cs.overlay)
            }
            closingSettingsSheet=null
            resetMenuAnchorTransform()
            folderDrag=null
            val window=folderWindow?.takeIf { it.overlay===overlay }
            if(window!=null) { disposeFolderWindow(window); syncJiggleState(animateStop = false); onBannerBackdropDirty?.invoke(true); return }
            folderWindow?.let { disposeFolderWindow(it) }
            if (tag == "menuSpring") {
                for (i in 0 until overlay.childCount) (overlay.getChildAt(i) as? MenuDragPanel)?.releaseBackdrop()
            }
            removeView(overlay)
            syncJiggleState(animateStop = false)
            onBannerBackdropDirty?.invoke(true)
            return
        }
        // The folder overlay carries the name view above the panel, so pick the glass child.
        val panel=(0 until overlay.childCount).map { overlay.getChildAt(it) }.firstOrNull { it is HomeGlassFrame } ?: overlay.getChildAt(0)
        if(panel!=null && tag=="menuSpring") {
            // Reverse liquid droplet collapse straight back into the anchor icon (which swells to absorb it).
            val dragPanel=panel as? MenuDragPanel
            if(dragPanel!=null && overlay.isAttachedToWindow) {
                disposeClosingMenuOverlay()
                closingMenuOverlay = overlay
                overlay.isClickable=false
                overlay.animate().alpha(0f).setDuration(195L).start()
                dragPanel.animateLiquidClose {
                    if (closingMenuOverlay !== overlay) return@animateLiquidClose
                    closingMenuOverlay = null
                    dragPanel.onMorphProgress = null
                    dragPanel.releaseBackdrop()
                    resetMenuAnchorTransform()
                    removeView(overlay)
                    syncJiggleState(animateStop = false)
                    onBannerBackdropDirty?.invoke(true)
                }
            } else {
                resetMenuAnchorTransform()
                panel.animate().scaleX(.72f).scaleY(.72f).alpha(0f).setDuration(140L)
                    .setInterpolator(android.view.animation.AccelerateInterpolator()).start()
                overlay.animate().alpha(0f).setDuration(150L).withEndAction {
                    (panel as? MenuDragPanel)?.releaseBackdrop()
                    removeView(overlay)
                    syncJiggleState(animateStop = false)
                }.start()
            }
            return
        }
        if(panel is SettingsGlassSheetCard && tag=="settingsSheet") {
            overlay.isClickable=false
            panel.animate().cancel()
            // Keep panel unfrozen (no LAYER_TYPE_HARDWARE cache) so live Liquid Glass refraction
            // tracks every spring frame smoothly without lagging or jumping.
            if(panel.layerType!=LAYER_TYPE_NONE) panel.setLayerType(LAYER_TYPE_NONE,null)
            if(closingHost!=null && overlay.isAttachedToWindow) {
                closingSettingsSheet?.let { prev ->
                    if (prev !== closingHost) {
                        prev.dispose()
                        if (prev.overlay.parent === this) removeView(prev.overlay)
                    }
                }
                closingSettingsSheet=closingHost
                closingHost.startCloseSpring(initialVelocityY) {
                    if (closingSettingsSheet === closingHost) closingSettingsSheet = null
                    closingHost.dispose()
                    if (overlay.parent === this) removeView(overlay)
                    if (!editing) restoreStaleWorkspaceVisibility(forceLastDragged = true)
                    syncJiggleState(animateStop = false)
                    onBannerBackdropDirty?.invoke(true)
                }
            } else {
                closingHost?.dispose()
                syncSettingsGlassTree(panel)
                if (overlay.parent === this) removeView(overlay)
                if (!editing) restoreStaleWorkspaceVisibility(forceLastDragged = true)
                syncJiggleState(animateStop = false)
                onBannerBackdropDirty?.invoke(true)
            }
            return
        }
        if(tag!=null && tag.startsWith("folder:")) {
            // The window rewinds smoothly along the reverse spring curve into its icon.
            val window=folderWindow?.takeIf { it.overlay===overlay }
            if(window!=null) { closeFolderWindow(window); syncJiggleState(animateStop = false); return }
            removeView(overlay); setWorkspaceBlurred(false); syncJiggleState(animateStop = false)
            return
        }
        overlay.animate().alpha(0f).translationY(dp(28).toFloat()).setDuration(165L).withEndAction {
            removeView(overlay)
            syncJiggleState(animateStop = false)
        }.start()
    }
    /** Smoothly scale workspace depth with folder progress; blur itself is a single cached downscaled bokeh snapshot. */
    private fun setWorkspaceBlurred(blurred:Boolean) = setWorkspaceBlurAmount(if(blurred) 1f else 0f)
    /**
     * Lightweight, jank-free workspace depth for folder open/close: updates the
     * tracked 0..1 progress fraction and GPU scale matrices only — no per-frame
     * RenderEffect allocations across workspace layers.
     */
    private fun setWorkspaceBlurAmount(fraction:Float) {
        val f=fraction.coerceIn(0f,1f)
        lastBlurFraction=f
        val wsScale=1f-0.028f*f
        pager.scaleX=wsScale; pager.scaleY=wsScale
        val dockScale=1f-0.018f*f
        dock.scaleX=dockScale; dock.scaleY=dockScale
    }
    /**
     * Capture one downscaled workspace snapshot (wallpaper + active page +
     * dock + dots + tools + search, excluding the opening folder's own tile),
     * apply a 3-pass sliding-window box blur (smooth iOS 26 Gaussian bokeh)
     * and gentle color vibrancy lift. Rendered once on open (~0.8ms) and shared
     * between the opaque bokeh backdrop and the folder card's real Liquid Glass
     * refraction shader — zero per-frame RenderEffect lag and zero sharp ghosts.
     */
    /**
     * Capture a crisp higher-resolution workspace snapshot (wallpaper + active page widgets &
     * colorful top-row icons) with only a single subtle 1px soften pass so the notification
     * banner's AGSL shader renders genuine transparent Liquid Glass with a light, airy blur
     * instead of heavy opaque milky fog.
     */
    /**
     * Release temporary top-band live notification banner capture buffers once the banner hides
     * or the workspace goes inactive so idle RAM stays near zero.
     */
    internal fun releaseBannerBlurBuffers() {
        for (i in bannerLiveBmps.indices) {
            bannerLiveCanvases[i] = null
            bannerLiveBmps[i]?.let { if (!it.isRecycled) it.recycle() }
            bannerLiveBmps[i] = null
        }
        bannerLiveSlot = 0
        bannerWallCache?.let { if (!it.isRecycled) it.recycle() }
        bannerWallCache = null
        bannerWallSrcRef = null
        bannerWallSrcGen = Int.MIN_VALUE
        bannerWallKey = ""
        bannerPixels = null
        bannerScratch = null
    }

    /**
     * Fast zero-allocation double-buffered live top-strip capture for the top iOS Liquid Glass
     * notification banner while the user flips between Home pages, pulls search, drags icons,
     * or opens/closes sheets.
     * - Alternates between 2 reused Bitmaps (`bannerLiveBmps[0..1]`) so Skia RenderThread never
     *   races with in-place CPU `setPixels()` writes on Android 13–15 Vulkan/GLES.
     * - Matches the exact wallpaper zoom/crop shown on screen (`compositedBitmap` / `wallMatrix`).
     * - Draws ONLY visible pages intersecting the viewport and skips child rows below the 46% top band.
     */
    internal fun captureBannerLiveBackdrop(): Bitmap? = renderBannerBackdrop(reuseSharedBuffer = true)

    internal fun captureBannerBlurBackdrop(): Bitmap? = renderBannerBackdrop(reuseSharedBuffer = false)

    private fun renderBannerBackdrop(reuseSharedBuffer: Boolean): Bitmap? {
        val w = width; val h = height
        if (w <= 0 || h <= 0) return null
        val timing = perf.isSamplingActive
        val t0 = if (timing) android.os.SystemClock.elapsedRealtimeNanos() else 0L
        val maxDim = 540f
        // Live banner snapshots sample a compact 256px band (4.5x fewer pixels than 540px);
        // API 33+ BANNER_GLASS_AGSL applies an 8-tap rotated bilinear blur + saturation boost on GPU,
        // keeping visual frost & refraction indistinguishable while cutting capture cost by ~10x.
        val effectiveMaxDim = if (reuseSharedBuffer) 256f else maxDim
        val scale = minOf(1f, effectiveMaxDim / maxOf(w, h))
        val bw = maxOf(32, (w * scale).roundToInt())
        val bh = maxOf(32, (h * scale).roundToInt())
        val bandFrac = IosNotificationBannerView.BANNER_CAPTURE_BAND_FRACTION
        val bandH = minOf(bh, maxOf(28, (bh * bandFrac).roundToInt()))
        val bandScreenBottom = h * bandFrac + dp(18)
        val result = runCatching {
            val bmp: Bitmap
            val c: Canvas
            if (reuseSharedBuffer) {
                val slot = bannerLiveSlot and 1
                bannerLiveSlot = slot xor 1
                val existing = bannerLiveBmps[slot]?.takeIf { !it.isRecycled && it.width == bw && it.height == bh }
                if (existing != null) {
                    bmp = existing
                    c = bannerLiveCanvases[slot] ?: Canvas(bmp).also { bannerLiveCanvases[slot] = it }
                } else {
                    bannerLiveBmps[slot]?.let { if (!it.isRecycled) it.recycle() }
                    bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    bannerLiveBmps[slot] = bmp
                    c = Canvas(bmp)
                    bannerLiveCanvases[slot] = c
                }
            } else {
                bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                c = Canvas(bmp)
            }

            // Clip strictly to the top 46% band (covers compact, expanded & downward-dragged banner).
            val topSave = c.save()
            c.clipRect(0, 0, bw, bandH)
            c.drawColor(0xff0b0e14.toInt())

            val blurWall = backdrop.blurredBitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
            val compWall = backdrop.compositedBitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
            val rawWall = compWall
                ?: (if (reuseSharedBuffer) blurWall else null)
                ?: backdrop.wallBitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
                ?: blurWall
            if (rawWall != null) {
                val gen = rawWall.generationId
                val useWallTransform = (rawWall === backdrop.wallBitmap && backdrop.wallScaleX > 0.001f && backdrop.wallScaleY > 0.001f)
                val wKey = if (useWallTransform) {
                    "${bw}x${bandH}:${backdrop.wallScaleX}:${backdrop.wallScaleY}:${backdrop.wallLeft}:${backdrop.wallTop}"
                } else {
                    "${bw}x${bandH}:fit:${rawWall === compWall}"
                }
                var cachedWall = bannerWallCache?.takeIf {
                    !it.isRecycled && it.width == bw && it.height == bandH &&
                        bannerWallSrcRef === rawWall && bannerWallSrcGen == gen && bannerWallKey == wKey
                }
                if (cachedWall == null) {
                    bannerWallCache?.let { if (!it.isRecycled) it.recycle() }
                    cachedWall = runCatching {
                        val isHw = android.os.Build.VERSION.SDK_INT >= 26 && rawWall.config == Bitmap.Config.HARDWARE
                        val drawWall = if (isHw) rawWall.copy(Bitmap.Config.ARGB_8888, false) else rawWall
                        try {
                            val strip = Bitmap.createBitmap(bw, bandH, Bitmap.Config.ARGB_8888)
                            if (drawWall != null) {
                                bannerWallMatrix.reset()
                                if (useWallTransform) {
                                    val sxRatio = bw.toFloat() / w
                                    val syRatio = bh.toFloat() / h
                                    bannerWallMatrix.setScale(backdrop.wallScaleX * sxRatio, backdrop.wallScaleY * syRatio)
                                    bannerWallMatrix.postTranslate(backdrop.wallLeft * sxRatio, backdrop.wallTop * syRatio)
                                } else if (rawWall === compWall) {
                                    bannerWallMatrix.setScale(bw.toFloat() / drawWall.width, bh.toFloat() / drawWall.height)
                                } else {
                                    val sc = maxOf(bw.toFloat() / drawWall.width, bh.toFloat() / drawWall.height)
                                    bannerWallMatrix.setScale(sc, sc)
                                    bannerWallMatrix.postTranslate((bw - drawWall.width * sc) * 0.5f, (bh - drawWall.height * sc) * 0.5f)
                                }
                                Canvas(strip).drawBitmap(drawWall, bannerWallMatrix, bannerFilterPaint)
                            }
                            strip
                        } finally {
                            if (isHw && drawWall !== rawWall && !drawWall.isRecycled) drawWall.recycle()
                        }
                    }.getOrNull()
                    bannerWallCache = cachedWall
                    bannerWallSrcRef = rawWall
                    bannerWallSrcGen = gen
                    bannerWallKey = wKey
                }
                if (cachedWall != null) {
                    c.drawBitmap(cachedWall, 0f, 0f, null)
                }
            }

            val sx = bw.toFloat() / w; val sy = bh.toFloat() / h
            c.save()
            c.scale(sx, sy)
            if (pager.visibility == VISIBLE && pager.alpha > 0.01f && pager.width > 0 && pager.height > 0) {
                runCatching {
                    val pSave = c.save()
                    c.translate(pager.left + pager.translationX, pager.top + pager.translationY)
                    if (pager.scaleX != 1f || pager.scaleY != 1f) {
                        c.scale(pager.scaleX, pager.scaleY, pager.pivotX, pager.pivotY)
                    }
                    c.clipRect(0f, 0f, pager.width.toFloat(), minOf(pager.height.toFloat(), bandScreenBottom - pager.top + dp(24)))
                    val scrollX = pager.scrollX
                    val pw = pager.width
                    val count = pager.childCount
                    val firstP = kotlin.math.floor((scrollX - pw * 0.12f) / pw).toInt().coerceIn(0, (count - 1).coerceAtLeast(0))
                    val lastP = kotlin.math.ceil((scrollX + pw * 0.12f) / pw).toInt().coerceIn(0, (count - 1).coerceAtLeast(0))
                    val maxLocalChildTop = bandScreenBottom - pager.top + dp(32)
                    for (p in firstP..lastP) {
                        val pageView = pager.getChildAt(p) as? ViewGroup ?: continue
                        if (pageView.visibility != VISIBLE || pageView.alpha <= 0.01f) continue
                        val pgSave = c.save()
                        c.translate(pageView.left - scrollX + pageView.translationX, pageView.top + pageView.translationY)
                        if (pageView.scaleX != 1f || pageView.scaleY != 1f) {
                            c.scale(pageView.scaleX, pageView.scaleY, pageView.pivotX, pageView.pivotY)
                        }
                        // Draw only children intersecting the top banner band (skips lower rows & heavy widgets).
                        for (ci in 0 until pageView.childCount) {
                            val child = pageView.getChildAt(ci)
                            if (child.visibility != VISIBLE || child.alpha <= 0.01f) continue
                            if (child.top + child.translationY > maxLocalChildTop) continue
                            val chSave = c.save()
                            c.translate(child.left + child.translationX, child.top + child.translationY)
                            if (child.rotation != 0f) c.rotate(child.rotation, child.pivotX, child.pivotY)
                            if (child.scaleX != 1f || child.scaleY != 1f) {
                                c.scale(child.scaleX, child.scaleY, child.pivotX, child.pivotY)
                            }
                            child.draw(c)
                            c.restoreToCount(chSave)
                        }
                        c.restoreToCount(pgSave)
                    }
                    c.restoreToCount(pSave)
                }
            }
            // Include open overlays (folders, settings sheets, search) if they overlap the banner band.
            // For live captures skip software-drawing full glass sheet trees (which caused ~189ms UI stalls
            // when a notification arrived over the open settings sheet) and composite their matching scrim.
            val activeOver = searchOverlay ?: glassOverlay
            if (activeOver != null && activeOver.visibility == VISIBLE && activeOver.alpha > 0.02f &&
                activeOver.width > 0 && activeOver.height > 0
            ) {
                if (reuseSharedBuffer) {
                    val scrimA = (activeOver.alpha * 0x4C).roundToInt().coerceIn(0, 0x60)
                    c.drawColor(Color.argb(scrimA, 10, 12, 18))
                } else {
                    runCatching {
                        c.save()
                        c.translate(activeOver.left.toFloat(), activeOver.top.toFloat())
                        activeOver.draw(c)
                        c.restore()
                    }
                }
            }
            c.restore()
            c.restoreToCount(topSave)

            // On API 33+ BANNER_GLASS_AGSL performs 8-tap rotated bilinear blur + saturation boost on GPU,
            // so live captures skip the CPU getPixels/boxBlurPass/boostSaturationInPlace/setPixels round-trip.
            val skipCpuBlur = reuseSharedBuffer && android.os.Build.VERSION.SDK_INT >= 33
            if (!skipCpuBlur) {
                val needed = bw * bandH
                val pixels = bannerPixels?.takeIf { it.size == needed } ?: IntArray(needed).also { bannerPixels = it }
                val scratch = bannerScratch?.takeIf { it.size == needed } ?: IntArray(needed).also { bannerScratch = it }
                bmp.getPixels(pixels, 0, bw, 0, 0, bw, bandH)
                boxBlurPass(pixels, scratch, bw, bandH, 1)
                boostSaturationInPlace(pixels, 1.10f)
                bmp.setPixels(pixels, 0, bw, 0, 0, bw, bandH)
                if (bandH < bh) {
                    bmp.setPixels(pixels, (bandH - 1) * bw, bw, 0, bandH, bw, 1)
                }
            } else if (bandH < bh) {
                // Repeat last valid scanline into the next row for clean edge clamping under bilinear filtering.
                val rowSrc = Rect(0, bandH - 1, bw, bandH)
                val rowDst = Rect(0, bandH, bw, bandH + 1)
                c.drawBitmap(bmp, rowSrc, rowDst, null)
            }
            bmp
        }.getOrNull()
        if (timing) {
            perf.noteBannerCapture()
            perf.recordWork("home.bannerLiveCapture", (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
        }
        return result
    }
    private fun captureFolderBlurBackdrop(hiddenAnchor: View? = null): Bitmap? {
        val t0 = android.os.SystemClock.elapsedRealtimeNanos()
        val w=width; val h=height
        if(w<=0 || h<=0) return null
        val maxDim=144f
        val scale=minOf(1f,maxDim/maxOf(w,h))
        val bw=maxOf(24,(w*scale).roundToInt())
        val bh=maxOf(24,(h*scale).roundToInt())
        // v1.9.82: identical-scene cache hit — return a copy of the master
        // capture (callers may recycle their copy) instead of re-drawing
        // the whole page synchronously on the menu/folder open frame.
        val pagerW0=pager.width
        val keyFirstP=if(pagerW0>0) kotlin.math.floor(pager.scrollX.toFloat()/pagerW0).toInt().coerceIn(0,(pager.childCount-1).coerceAtLeast(0)) else 0
        val keyLastP=if(pagerW0>0) kotlin.math.ceil(pager.scrollX.toFloat()/pagerW0).toInt().coerceIn(0,(pager.childCount-1).coerceAtLeast(0)) else 0
        val cacheKey="fb2:$bw:$bh:$keyFirstP:$keyLastP:${pager.scrollX}:${pager.currentPage}:$editing:${controller.layout.items.size}:${controller.layout.items.hashCode()}:${System.identityHashCode(backdrop.wallBitmap)}:${System.identityHashCode(backdrop.blurredBitmap)}:${System.identityHashCode(backdrop.compositedBitmap)}"
        val cachedHit=folderBlurCacheBmp?.takeIf { !it.isRecycled && folderBlurCacheKey==cacheKey }
        if(cachedHit!=null) {
            val hitCopy=cachedHit.copy(Bitmap.Config.ARGB_8888,false)
            perf.recordWork("home.blurBackdrop", (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
            return if(hitCopy!=null) hitCopy else { folderBlurCacheBmp=null; folderBlurCacheKey=null; cachedHit }
        }
        val prevAnchorVis=hiddenAnchor?.visibility
        if(hiddenAnchor!=null && prevAnchorVis==VISIBLE) hiddenAnchor.visibility=INVISIBLE
        return try {
            runCatching {
                val bmp=Bitmap.createBitmap(bw,bh,Bitmap.Config.ARGB_8888)
                val c=Canvas(bmp)
                c.drawColor(0xff0b0e14.toInt())
                // v1.9.82: prefer the pre-sized blurred bitmap first — the
                // composited/wall sources can force a slow full-resolution
                // HARDWARE copy before the downscale this capture even needs.
                val blurSmall=backdrop.blurredBitmap?.takeIf { !it.isRecycled && it.width>0 && it.height>0 }
                val blurIsHw=blurSmall!=null && android.os.Build.VERSION.SDK_INT>=26 && blurSmall.config==Bitmap.Config.HARDWARE
                val rawWall=(if(blurIsHw) null else blurSmall)
                    ?: backdrop.compositedBitmap?.takeIf { !it.isRecycled && it.width>0 && it.height>0 }
                    ?: blurSmall
                    ?: backdrop.wallBitmap?.takeIf { !it.isRecycled && it.width>0 && it.height>0 }
                val tWallNs=android.os.SystemClock.elapsedRealtimeNanos()
                if(rawWall!=null && rawWall.width>0 && rawWall.height>0) {
                    runCatching {
                        val isHw=android.os.Build.VERSION.SDK_INT>=26 && rawWall.config==Bitmap.Config.HARDWARE
                        val drawWall=if(isHw) rawWall.copy(Bitmap.Config.ARGB_8888,false) else rawWall
                        if(drawWall!=null) {
                            try {
                                val sc=maxOf(bw.toFloat()/drawWall.width,bh.toFloat()/drawWall.height)
                                folderSnapMatrix.reset()
                                folderSnapMatrix.setScale(sc,sc)
                                folderSnapMatrix.postTranslate((bw-drawWall.width*sc)*0.5f,(bh-drawWall.height*sc)*0.5f)
                                c.drawBitmap(drawWall,folderSnapMatrix,folderSnapPaint)
                            } finally {
                                if(isHw && drawWall!==rawWall && !drawWall.isRecycled) drawWall.recycle()
                            }
                        }
                    }
                }
                perf.recordWork("home.blurBackdropWall", (android.os.SystemClock.elapsedRealtimeNanos() - tWallNs) / 1_000_000.0)
                val sx=bw.toFloat()/w; val sy=bh.toFloat()/h
                val prevFastSnap = HomeGlassFrame.fastBlurSnapshotMode
                HomeGlassFrame.fastBlurSnapshotMode = true
                c.save()
                c.scale(sx,sy)
                try {
                    val tPagesNs=android.os.SystemClock.elapsedRealtimeNanos()
                    if(pager.visibility==VISIBLE && pager.width>0 && pager.height>0) {
                        runCatching {
                            c.save()
                            c.clipRect(pager.left.toFloat(),pager.top.toFloat(),pager.right.toFloat(),pager.bottom.toFloat())
                            val sxPager=pager.scrollX
                            val pw=pager.width
                            val firstP=kotlin.math.floor(sxPager.toFloat()/pw).toInt().coerceIn(0,(pager.childCount-1).coerceAtLeast(0))
                            val lastP=kotlin.math.ceil(sxPager.toFloat()/pw).toInt().coerceIn(0,(pager.childCount-1).coerceAtLeast(0))
                            for(p in firstP..lastP) {
                                val pv=pager.getChildAt(p) ?: continue
                                if(pv.visibility!=VISIBLE || pv.alpha<=0.01f) continue
                                c.save()
                                c.translate(pager.left+pv.left-sxPager+pv.translationX,pager.top+pv.top+pv.translationY)
                                val pvg=pv as? ViewGroup
                                if(pvg==null) {
                                    pv.draw(c)
                                } else {
                                    // v1.9.82: draw prefetched icon sprites
                                    // directly instead of re-running every
                                    // child's full onDraw into the tiny
                                    // snapshot canvas (the measured 160ms).
                                    val ccCount=pvg.childCount
                                    for(ci in 0 until ccCount) {
                                        val child=pvg.getChildAt(ci) ?: continue
                                        if(child.visibility!=VISIBLE || child.alpha<=0.01f || child.width<=0 || child.height<=0) continue
                                        val sprite=(child as? HomeEditItemView)?.cachedAppSpriteIfReady()
                                        if(sprite!=null) {
                                            folderSnapRect.set(child.left.toFloat(),child.top.toFloat(),child.right.toFloat(),child.bottom.toFloat())
                                            c.drawBitmap(sprite,null,folderSnapRect,folderSnapPaint)
                                        } else {
                                            c.save()
                                            c.translate(child.left.toFloat(),child.top.toFloat())
                                            child.draw(c)
                                            c.restore()
                                        }
                                    }
                                }
                                c.restore()
                            }
                            c.restore()
                        }
                    }
                    drawFolderSnapshotChild(c, dock)
                    drawFolderSnapshotChild(c, dots)
                    drawFolderSnapshotChild(c, tools)
                    drawFolderSnapshotChild(c, searchButton)
                    perf.recordWork("home.blurBackdropPages", (android.os.SystemClock.elapsedRealtimeNanos() - tPagesNs) / 1_000_000.0)
                } finally {
                    HomeGlassFrame.fastBlurSnapshotMode = prevFastSnap
                    c.restore()
                }
                val pixelCount=bw*bh
                val pixels=folderBlurPixels?.takeIf { it.size==pixelCount }
                    ?: IntArray(pixelCount).also { folderBlurPixels=it }
                val scratch=folderBlurScratch?.takeIf { it.size==pixelCount }
                    ?: IntArray(pixelCount).also { folderBlurScratch=it }
                bmp.getPixels(pixels,0,bw,0,0,bw,bh)
                // 2-pass separable box blur at compact 144px snapshot size; fuse the
                // unchanged vibrancy transform into the final vertical pass to avoid a full extra pixel scan.
                val rad=minOf(3,maxOf(2,(minOf(bw,bh)*0.018f).roundToInt()))
                val tBlurNs=android.os.SystemClock.elapsedRealtimeNanos()
                repeat(2) { boxBlurPass(pixels,scratch,bw,bh,rad, if(it==1) 1.18f else null) }
                perf.recordWork("home.blurBackdropBlur", (android.os.SystemClock.elapsedRealtimeNanos() - tBlurNs) / 1_000_000.0)
                bmp.setPixels(pixels,0,bw,0,0,bw,bh)
                perf.recordWork("home.blurBackdrop", (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
                // Cache the master capture; callers own (and may recycle)
                // the copy handed out below.
                folderBlurCacheBmp?.takeIf { !it.isRecycled }?.recycle()
                folderBlurCacheBmp=bmp
                folderBlurCacheKey=cacheKey
                val copyBmp=bmp.copy(Bitmap.Config.ARGB_8888,false)
                if(copyBmp!=null) copyBmp else { folderBlurCacheBmp=null; folderBlurCacheKey=null; bmp }
            }.getOrNull()
        } finally {
            if(hiddenAnchor!=null && prevAnchorVis!=null) hiddenAnchor.visibility=prevAnchorVis
        }
    }
    /** Draw one small foreground item into the folder snapshot without allocating a temporary child list. */
    private fun drawFolderSnapshotChild(canvas: Canvas, child: View) {
        if(child.visibility!=VISIBLE || child.width<=0 || child.height<=0 || child.alpha<=0.01f) return
        runCatching {
            canvas.save()
            canvas.translate(child.left.toFloat(),child.top.toFloat())
            child.draw(canvas)
            canvas.restore()
        }
    }
    /**
     * Floating bottom Liquid Glass sheet matching the lock screen's EditorSheetView 1:1:
     * dark obsidian optical glass (SettingsGlassSheetCard, radius 30dp, tint 198/12/14/22),
     * drag grabber + swipe-down dismiss on grabber and sticky RTL header, bold 16sp title,
     * optional neutral "رجوع" pill, and accent blue "تم" capsule button.
     */
    private fun openGlassSheet(
        title: String,
        onBack: (() -> Unit)? = null,
        maxHeightFraction: Float = 0.78f,
        isBack: Boolean = false
    ): LinearLayout {
        val availableH=(height-topSafe-bottomSafe-dp(28)).coerceAtLeast(dp(340))
        val targetH=(availableH*maxHeightFraction).roundToInt().coerceIn(dp(320),availableH)
        val maxSheetH=maxOf(targetH,(availableH*0.88f).roundToInt().coerceIn(dp(340),availableH))
        val existing=activeSettingsSheet
        if(existing!=null && glassOverlay===existing.overlay && existing.overlay.parent===this) {
            // Reuse the open SettingsGlassSheetCard & header pills in place so forward/back
            // transitions never destroy or re-allocate AGSL glass shaders.
            appearanceRefresh=null
            controller.cancelWidgetPreviewLoads()
            existing.backAction=onBack
            val showBack=onBack!=null
            val backWasVisible=existing.backSlot.visibility==VISIBLE
            val slot=existing.bodySlot
            val canAnimate=active && slot.isAttachedToWindow && slot.width>0
            existing.backSlot.animate().cancel()
            if(showBack && !backWasVisible) {
                existing.backSlot.visibility=VISIBLE
                if(canAnimate) {
                    existing.backSlot.alpha=0f
                    existing.backSlot.scaleX=0.90f; existing.backSlot.scaleY=0.90f
                    existing.backSlot.animate().alpha(1f).scaleX(1f).scaleY(1f)
                        .setDuration(210L).setInterpolator(sheetEase).start()
                } else {
                    existing.backSlot.alpha=1f; existing.backSlot.scaleX=1f; existing.backSlot.scaleY=1f
                }
            } else if(!showBack && backWasVisible) {
                existing.backSlot.visibility=GONE
                existing.backSlot.alpha=1f; existing.backSlot.scaleX=1f; existing.backSlot.scaleY=1f
            }
            if(existing.titleView.text.toString()!=title) {
                existing.titleView.animate().cancel()
                existing.titleView.text=title
                if(canAnimate) {
                    existing.titleView.alpha=0.25f
                    existing.titleView.translationX=dp(if(isBack) 10 else -10).toFloat()
                    existing.titleView.animate().alpha(1f).translationX(0f)
                        .setDuration(175L).setInterpolator(sheetEase).start()
                } else {
                    existing.titleView.alpha=1f; existing.titleView.translationX=0f
                }
            }

            val prevBody=existing.currentBody
            // Drop any stale third page immediately when navigating rapidly back and forth.
            val stale=(0 until slot.childCount).map { slot.getChildAt(it) }.filter { it!==prevBody }
            stale.forEach { c ->
                c.animate().setListener(null)
                c.animate().cancel()
                c.setLayerType(LAYER_TYPE_NONE,null)
                if(c.parent===slot) slot.removeView(c)
            }
            val nextBody=LinearLayout(context).apply {
                orientation=LinearLayout.VERTICAL
                layoutDirection=LAYOUT_DIRECTION_RTL
                translationZ=1f
            }
            existing.currentBody=nextBody
            existing.glassDirty=true
            // Insert at index 0 so findViewWithTag always resolves the active page first while
            // translationZ keeps it visually layered above the fading previous page.
            slot.addView(nextBody,0,LayoutParams(-1,-1))

            if(canAnimate) {
                // Exact EditorSheetView.switchMode() cross-slide (20dp, 155ms out / 235ms in) +
                // zero-relayout spring topInsetPx morph (omega=22, zeta=0.87).
                val shift=dp(20).toFloat()*(if(isBack) 1f else -1f)
                prevBody.animate().setUpdateListener(null)
                prevBody.animate().setListener(null)
                prevBody.animate().cancel()
                prevBody.translationZ=0f
                if(prevBody.layerType!=LAYER_TYPE_NONE) prevBody.setLayerType(LAYER_TYPE_NONE,null)
                prevBody.animate()
                    .alpha(0f)
                    .translationX(-shift*0.65f)
                    .setDuration(155L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
                    .setUpdateListener { existing.syncGlass() }
                    .setListener(object : AnimatorListenerAdapter() {
                        private fun done() {
                            prevBody.animate().setUpdateListener(null)
                            prevBody.animate().setListener(null)
                            if(existing.currentBody!==prevBody && prevBody.parent===slot) {
                                slot.removeView(prevBody)
                            }
                            existing.glassDirty=true
                        }
                        override fun onAnimationEnd(animation: Animator) = done()
                        override fun onAnimationCancel(animation: Animator) = done()
                    }).start()

                nextBody.alpha=0f
                nextBody.translationX=shift
                if(nextBody.layerType!=LAYER_TYPE_NONE) nextBody.setLayerType(LAYER_TYPE_NONE,null)
                nextBody.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(235L)
                    .setInterpolator(android.view.animation.PathInterpolator(0.22f,1f,0.36f,1f))
                    .setUpdateListener { existing.syncGlass() }
                    .setListener(object : AnimatorListenerAdapter() {
                        private fun done() {
                            nextBody.translationZ=0f
                            nextBody.animate().setUpdateListener(null)
                            nextBody.animate().setListener(null)
                            existing.glassDirty=true
                            existing.syncGlass()
                        }
                        override fun onAnimationEnd(animation: Animator) = done()
                        override fun onAnimationCancel(animation: Animator) = done()
                    }).start()

                existing.setTargetHeight(targetH, animate = true)
            } else {
                prevBody.animate().setUpdateListener(null)
                prevBody.animate().setListener(null)
                prevBody.animate().cancel()
                prevBody.setLayerType(LAYER_TYPE_NONE,null)
                if(prevBody.parent===slot) slot.removeView(prevBody)
                nextBody.translationZ=0f
                existing.setTargetHeight(targetH, animate = false)
                existing.glassDirty=true
                syncSettingsGlassTree(existing.panel)
            }
            return nextBody
        }

        // Capture mid-close spring state so reopening mid-dismiss catches smoothly (like EditorSheetView).
        val midClose = closingSettingsSheet
        val startFromMidClose = midClose != null && midClose.isClosing
        val resumeSlideY = midClose?.sheetSlideY ?: 0f
        val resumeScale = midClose?.sheetScale ?: 0.96f
        val resumeScrim = midClose?.scrimAlpha ?: 0
        if (midClose != null) {
            closingSettingsSheet = null
            midClose.dispose()
            if (midClose.overlay.parent === this) removeView(midClose.overlay)
        }

        if (dragId != null) finishDrag(dragCommitted)
        cancelDropSprings()
        restoreStaleWorkspaceVisibility(forceLastDragged = true)
        closeGlassSheet(); closeSearch()
        val overlay=FrameLayout(context).apply {
            isClickable=true
            tag="settingsSheet"
            setBackgroundColor(Color.argb(resumeScrim,0,0,0))
            alpha=1f
            setOnClickListener { closeGlassSheet(true) }
        }
        val panel=SettingsGlassSheetCard(context,backdrop,perf,shell).apply {
            isClickable=true
            layoutDirection=LAYOUT_DIRECTION_RTL
            setPadding(dp(14),dp(6),dp(14),dp(12))
        }
        // Top drag grabber pill (exact EditorSheetView: 36dp x 4dp, alpha 104 white).
        val grabberWrap=FrameLayout(context).apply {
            layoutParams=LinearLayout.LayoutParams(-1,dp(18))
            addView(View(context).apply {
                background=android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.argb(104,255,255,255))
                    cornerRadius=99f*d
                }
                layoutParams=LayoutParams(dp(36),dp(4),Gravity.CENTER)
            })
        }
        // Sticky RTL header matching EditorSheetView's 16sp bold title + 32dp GlassPillButtons.
        val header=LinearLayout(context).apply {
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
            layoutDirection=LAYOUT_DIRECTION_RTL
            setPadding(dp(2),dp(2),dp(2),dp(10))
        }
        var hostRef: SettingsSheetHost?=null
        val backSlot=FrameLayout(context).apply {
            visibility=if(onBack!=null) VISIBLE else GONE
            addView(
                SettingsGlassPill(context,backdrop,perf,shell,"رجوع",isAccent=false,minWidthDp=50f) {
                    hostRef?.backAction?.invoke()
                },
                LayoutParams(LayoutParams.WRAP_CONTENT,dp(32))
            )
        }
        header.addView(
            backSlot,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,dp(32)).apply { marginEnd=dp(8) }
        )
        val titleView=TextView(context).apply {
            text=title
            setTextSize(TypedValue.COMPLEX_UNIT_SP,16f)
            typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines=1
            ellipsize=android.text.TextUtils.TruncateAt.END
            gravity=Gravity.CENTER_VERTICAL or Gravity.START
        }
        header.addView(titleView,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f).apply { marginEnd=dp(8) })
        header.addView(
            SettingsGlassPill(context,backdrop,perf,shell,"تم",isAccent=false,minWidthDp=54f,isCrystal=true) {
                closeGlassSheet(true)
                if (editing) setEditing(false)
            }.apply {
                tag="sheetDoneBtn"
                contentDescription="إغلاق والخروج من التعديل"
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,dp(32))
        )

        // Elastic swipe-down-to-dismiss with VelocityTracker spring handoff (exact EditorSheetView feel).
        var sheetDragStartY=0f
        var sheetDragBaseSlide=0f
        var sheetDragging=false
        var sheetVelTracker: android.view.VelocityTracker? = null
        val dragSlop=ViewConfiguration.get(context).scaledTouchSlop
        val dragListener=OnTouchListener { _, ev ->
            val h = hostRef ?: return@OnTouchListener false
            when(ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sheetDragStartY=ev.rawY
                    sheetDragBaseSlide=h.sheetSlideY
                    sheetDragging=false
                    sheetVelTracker?.recycle()
                    sheetVelTracker=android.view.VelocityTracker.obtain()?.also { it.addMovement(ev) }
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    sheetVelTracker?.addMovement(ev)
                    val dy=ev.rawY-sheetDragStartY
                    if(!sheetDragging && dy>dragSlop) {
                        sheetDragging=true
                        h.isDragging=true
                        h.stopSpring()
                    }
                    if(sheetDragging) {
                        val raw=sheetDragBaseSlide+dy
                        val pull=if(raw>=0f) raw else raw*0.18f
                        h.sheetSlideY=pull
                        h.velSlideY=0f
                        val visH=h.currentVisibleHeight()
                        h.sheetScale=(1f-(pull/visH).coerceIn(0f,1f)*0.035f)
                        h.applyVisualState()
                        val frac=(1f-(pull/(visH*0.85f)).coerceIn(0f,1f))
                        h.setScrimImmediate((44f*frac).roundToInt())
                        true
                    } else false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    sheetVelTracker?.addMovement(ev)
                    sheetVelTracker?.computeCurrentVelocity(1000)
                    val vy=sheetVelTracker?.yVelocity ?: 0f
                    sheetVelTracker?.recycle()
                    sheetVelTracker=null
                    if(sheetDragging) {
                        val dy=ev.rawY-sheetDragStartY
                        val visH=h.currentVisibleHeight()
                        sheetDragging=false
                        h.isDragging=false
                        val shouldDismiss=ev.actionMasked==MotionEvent.ACTION_UP &&
                            (dy>minOf(dp(110).toFloat(),visH*0.24f) || vy>750f*d)
                        if(shouldDismiss) {
                            closeGlassSheetInternal(animated=true, initialVelocityY=maxOf(vy,160f*d))
                        } else {
                            h.startOpenSpring(h.sheetSlideY, h.sheetScale, vy*0.55f)
                        }
                        true
                    } else false
                }
                else -> false
            }
        }
        grabberWrap.setOnTouchListener(dragListener)
        header.setOnTouchListener(dragListener)

        val headerDivider=View(context).apply {
            setBackgroundColor(Color.argb(24,255,255,255))
            layoutParams=LinearLayout.LayoutParams(-1,maxOf(1,(0.6f*d).roundToInt())).apply { bottomMargin=dp(6) }
        }
        val initMorphTop=(maxSheetH-targetH).coerceAtLeast(0)
        panel.topInsetPx=initMorphTop.toFloat()
        val bodySlot=FrameLayout(context).apply {
            clipChildren=true
            clipToPadding=false
            layoutDirection=LAYOUT_DIRECTION_RTL
            setPadding(0,0,0,initMorphTop)
        }
        val body=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            layoutDirection=LAYOUT_DIRECTION_RTL
        }
        bodySlot.addView(body,LayoutParams(-1,-1))
        panel.addView(grabberWrap)
        panel.addView(header)
        panel.addView(headerDivider)
        panel.addView(bodySlot,LinearLayout.LayoutParams(-1,0,1f))

        overlay.addView(panel,LayoutParams(-1,maxSheetH,Gravity.BOTTOM).apply {
            setMargins(dp(8),0,dp(8),bottomSafe+dp(6))
        })
        val host=SettingsSheetHost(
            overlay,panel,grabberWrap,header,headerDivider,
            titleView,backSlot,onBack,bodySlot,body,maxSheetH,d,targetH
        )
        host.scrimAlpha=resumeScrim
        hostRef=host
        activeSettingsSheet=host
        glassOverlay=overlay
        panel.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if ((r - l) != (oldR - oldL) || (b - t) != (oldB - oldT)) {
                host.applyVisualState()
            }
        }
        syncJiggleState(animateStop = false)
        addView(overlay,LayoutParams(-1,-1))
        // Sync glass refraction on the exact scroll frame for any nested ScrollView inside the sheet,
        // without clobbering per-screen setOnScrollChangeListener callbacks (e.g. widget gallery).
        val scrollSyncListener = android.view.ViewTreeObserver.OnScrollChangedListener {
            host.syncGlass()
        }
        var scrollSyncVto: android.view.ViewTreeObserver? = null
        fun attachScrollSync(v: View) {
            val cur = v.viewTreeObserver
            if (scrollSyncVto === cur && cur.isAlive) return
            scrollSyncVto?.let { if (it.isAlive) it.removeOnScrollChangedListener(scrollSyncListener) }
            scrollSyncVto = if (cur.isAlive) {
                cur.addOnScrollChangedListener(scrollSyncListener)
                cur
            } else null
        }
        panel.addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = attachScrollSync(v)
            override fun onViewDetachedFromWindow(v: View) {
                scrollSyncVto?.let { if (it.isAlive) it.removeOnScrollChangedListener(scrollSyncListener) }
                scrollSyncVto = null
            }
        })
        if (panel.isAttachedToWindow) attachScrollSync(panel)
        onBannerBackdropDirty?.invoke(true)
        if(panel.layerType!=LAYER_TYPE_NONE) panel.setLayerType(LAYER_TYPE_NONE,null)
        // Exact EditorSheetView Choreographer spring launch (visH*0.44 + 22dp, vel=-120dp/s, scale 0.96 -> 1.0,
        // bottom-center pivot, quadratic position-coupled slideFade, independent 0->44 scrim over 230ms).
        val visH=targetH.toFloat().coerceAtLeast(180f*d)
        val initSlide=if(startFromMidClose) resumeSlideY else (visH*0.44f+22f*d)
        val initScale=if(startFromMidClose) resumeScale else 0.96f
        val initVel=if(startFromMidClose) -160f*d else -120f*d
        host.startOpenSpring(initSlide, initScale, initVel)
        requestLayout(); return body
    }
    /** Exact EditorSheetView.secHeader: 12sp bold muted white section caption. */
    private fun settingsSectionHeader(label: String): TextView = TextView(context).apply {
        text=label
        setTextSize(TypedValue.COMPLEX_UNIT_SP,12f)
        typeface=sheetSansBold
        setTextColor(Color.argb(170,255,255,255))
        setPadding(dp(4),dp(12),dp(4),dp(6))
        layoutParams=LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT)
    }
    /** Exact EditorSheetView.makeHairlineDivider: delicate 0.6dp hairline with optional 42dp start indent. */
    private fun settingsHairline(indented: Boolean = true): View = View(context).apply {
        setBackgroundColor(Color.argb(24,255,255,255))
        layoutParams=LinearLayout.LayoutParams(-1,maxOf(1,(0.6f*d).roundToInt())).apply {
            if(indented) marginStart=dp(42)
            topMargin=dp(2); bottomMargin=dp(2)
        }
    }
    /** Exact EditorSheetView.makeIosActionRow: 28dp tinted badge + 13.5sp bold label + value + RTL chevron. */
    private fun settingsActionRow(
        glyph: MenuGlyph,
        badgeTint: Int,
        label: String,
        valueText: String? = null,
        onClick: () -> Unit
    ): LinearLayout {
        val pressBg=android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius=12f*d
        }
        return LinearLayout(context).apply {
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
            layoutDirection=LAYOUT_DIRECTION_RTL
            isClickable=true; isFocusable=true
            background=pressBg
            contentDescription=label
            setPadding(dp(4),dp(8),dp(4),dp(8))
            layoutParams=LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT)
            addView(SettingsIconBadge(context,glyph,badgeTint),LinearLayout.LayoutParams(dp(28),dp(28)).apply {
                marginEnd=dp(10)
            })
            addView(TextView(context).apply {
                text=label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP,13.5f)
                typeface=sheetSansBold
                maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END
            },LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
            if(!valueText.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text=valueText
                    setTextColor(Color.argb(150,255,255,255))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP,12f)
                    typeface=sheetSansNormal
                    maxLines=1
                },LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT).apply {
                    marginEnd=dp(6)
                })
            }
            // Crisp RTL iOS chevron pointing left (exact EditorSheetView geometry).
            addView(object : View(context) {
                private val chevP=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style=Paint.Style.STROKE
                    strokeWidth=1.7f*d
                    strokeCap=Paint.Cap.ROUND
                    strokeJoin=Paint.Join.ROUND
                    color=Color.argb(115,255,255,255)
                }
                override fun onDraw(canvas: Canvas) {
                    val cx=width*0.5f; val cy=height*0.5f; val s=3.8f*d
                    canvas.drawLine(cx+s*0.5f,cy-s,cx-s*0.5f,cy,chevP)
                    canvas.drawLine(cx-s*0.5f,cy,cx+s*0.5f,cy+s,chevP)
                }
            },LinearLayout.LayoutParams(dp(14),dp(16)))
            setOnTouchListener { v, ev ->
                when(ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pressBg.setColor(Color.argb(26,255,255,255))
                        v.animate().cancel()
                        v.animate().scaleX(0.98f).scaleY(0.98f).setDuration(75L).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        pressBg.setColor(Color.TRANSPARENT)
                        v.animate().cancel()
                        v.animate().scaleX(1f).scaleY(1f).setDuration(200L)
                            .setInterpolator(OvershootInterpolator(1.2f)).start()
                    }
                }
                false
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            }
        }
    }
    /** Compact glass hero action tile matching EditorSheetView's quick tile grammar. */
    private fun settingsQuickTile(
        glyph: MenuGlyph,
        badgeTint: Int,
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): View = SettingsGlassSectionCard(context,backdrop,perf,shell,padHdp=8f,padVdp=10f).apply {
        gravity=Gravity.CENTER
        isClickable=true; isFocusable=true
        contentDescription="$title • $subtitle"
        addView(SettingsIconBadge(context,glyph,badgeTint),LinearLayout.LayoutParams(dp(30),dp(30)).apply {
            bottomMargin=dp(6)
        })
        addView(TextView(context).apply {
            text=title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP,12.5f)
            typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
            gravity=Gravity.CENTER; maxLines=1
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        addView(TextView(context).apply {
            text=subtitle
            setTextColor(Color.argb(145,255,255,255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP,10.5f)
            gravity=Gravity.CENTER; maxLines=1
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        setOnTouchListener { v, ev ->
            when(ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(75L).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(240L)
                        .setInterpolator(OvershootInterpolator(1.5f)).start()
                }
            }
            false
        }
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onClick()
        }
    }
    private fun sheetButton(label:String,action:()->Unit):TextView = chip(label,action).apply {
        setTextColor(Color.WHITE); textSize=14f; minimumHeight=dp(46)
    }
    private fun glassText(value:String,size:Float=13.5f,bold:Boolean=false):TextView = TextView(context).apply {
        text=value; setTextSize(TypedValue.COMPLEX_UNIT_SP,size); setTextColor(Color.WHITE)
        typeface=Typeface.create(Typeface.SANS_SERIF,if(bold) Typeface.BOLD else Typeface.NORMAL)
    }
    private fun glassAction(label:String,action:()->Unit):TextView = TextView(context).apply {
        text=label; setTextSize(TypedValue.COMPLEX_UNIT_SP,13.5f); gravity=Gravity.CENTER
        setTextColor(0xFFE0F2FE.toInt())
        typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
        minimumHeight=dp(44); setPadding(dp(16),0,dp(16),0)
        background=android.graphics.drawable.GradientDrawable().apply {
            cornerRadius=999f*d
            setColor(Color.argb(176,26,86,146))
            setStroke(maxOf(1,(0.8f*d).roundToInt()),Color.argb(112,125,211,252))
        }
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); action() }
    }
    private fun glassAppRow(app:LaunchableApp,selected:Boolean,onClick:()->Unit):View {
        val row=LinearLayout(context).apply {
            gravity=Gravity.CENTER_VERTICAL; setPadding(0,dp(4),0,dp(4))
        }
        val card=SettingsGlassSectionCard(context,backdrop,perf,shell,padHdp=10f,padVdp=8f).apply {
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
            layoutDirection=LAYOUT_DIRECTION_RTL
        }
        val iconTile=HomeSurfaceFrame(context,11f,matte=controller.iconMode==HomeIconMode.DARK)
        val icon=ImageView(context).apply { scaleType=ImageView.ScaleType.FIT_CENTER }
        applyAppIconStyle(app, app.key, icon, iconTile, padDp = 4)
        iconTile.addView(icon,LayoutParams(-1,-1))
        card.addView(iconTile,LinearLayout.LayoutParams(dp(40),dp(40)))
        card.addView(glassText(app.label,13.5f,true).apply {
            setPadding(dp(10),0,dp(10),0); maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END
            gravity=Gravity.CENTER_VERTICAL or Gravity.START
        },LinearLayout.LayoutParams(0,dp(42),1f))
        val mark=TextView(context).apply {
            text=if(selected) "✓" else "＋"; setTextSize(TypedValue.COMPLEX_UNIT_SP,14f); gravity=Gravity.CENTER
            setTextColor(if(selected) 0xFFE0F2FE.toInt() else Color.argb(220,255,255,255))
            typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
            background=android.graphics.drawable.GradientDrawable().apply {
                shape=android.graphics.drawable.GradientDrawable.OVAL
                setColor(if(selected) Color.argb(198,26,110,196) else Color.argb(38,255,255,255))
                setStroke(maxOf(1,(0.9f*d).roundToInt()),if(selected) Color.argb(190,125,211,252) else Color.argb(58,255,255,255))
            }
        }
        card.addView(mark,LinearLayout.LayoutParams(dp(28),dp(28)))
        row.addView(card,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        row.setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onClick()
        }
        return row
    }
    /** Edit ONLY the folder's display name and text color inside the same anchored menu panel. */
    private fun showFolderNameEditor(folder: HomeItem) {
        openAnchoredItemMenu(folder,startInFolderEditor=true)
    }
    private fun showFolderPicker(folder:HomeItem?=null,initial:String?=null) {
        val apps=controller.apps
        if(apps.isEmpty()) { notify("انتظر تحميل قائمة التطبيقات ثم حاول مجددًا"); return }
        val selected=(folder?.target?.split('\n') ?: listOfNotNull(initial)).toMutableSet()
        val body=openGlassSheet(
            if(folder==null) "مجلد زجاجي جديد" else "تطبيقات المجلد",
            onBack = if(folder==null && initial==null) ({ showHomeMenu(isBack = true) }) else null,
            maxHeightFraction = 0.80f
        )
        val status=TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP,12f)
            typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
            setTextColor(Color.argb(170,255,255,255))
            setPadding(dp(4),dp(4),dp(4),dp(6))
        }
        val chosen=LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL; layoutDirection=LAYOUT_DIRECTION_RTL }
        fun refreshChosen() {
            status.text="${selected.size} تطبيق • اختر تطبيقين أو أكثر"
            chosen.removeAllViews()
            selected.take(6).forEach { key ->
                val icon=controller.apps.find { it.key==key }?.iconFor(controller.iconMode) ?: return@forEach
                chosen.addView(ImageView(context).apply {
                    setImageDrawable(icon.constantState?.newDrawable()?.mutate()); scaleType=ImageView.ScaleType.FIT_CENTER
                },LinearLayout.LayoutParams(dp(34),dp(34)).apply { marginEnd=-dp(6) })
            }
            chosen.visibility=if(selected.isEmpty()) GONE else VISIBLE
        }
        refreshChosen()
        val search=EditText(context).apply {
            hint="ابحث عن تطبيق لإضافته"; setTextSize(TypedValue.COMPLEX_UNIT_SP,13.5f); setSingleLine(); setTextColor(Color.WHITE)
            setHintTextColor(Color.argb(135,255,255,255)); setPadding(dp(14),0,dp(14),0)
            background=android.graphics.drawable.GradientDrawable().apply {
                cornerRadius=16f*d
                setColor(Color.argb(172,17,20,31))
                setStroke(maxOf(1,(0.8f*d).roundToInt()),Color.argb(40,255,255,255))
            }
        }
        body.addView(search,LinearLayout.LayoutParams(-1,dp(44)).apply { topMargin=dp(4); bottomMargin=dp(8) })
        body.addView(chosen,LinearLayout.LayoutParams(-1,dp(38)))
        body.addView(status,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        val list=ListView(context).apply { divider=null; cacheColorHint=Color.TRANSPARENT; selector=android.graphics.drawable.ColorDrawable(Color.TRANSPARENT) }
        var filtered=apps
        val adapter=object:BaseAdapter() {
            override fun getCount()=filtered.size
            override fun getItem(p:Int)=filtered[p]
            override fun getItemId(p:Int)=p.toLong()
            override fun getView(p:Int,reuse:View?,parent:ViewGroup?):View {
                val app=filtered[p]
                return glassAppRow(app,app.key in selected) {
                    if(!selected.add(app.key)) selected.remove(app.key)
                    notifyDataSetChanged(); refreshChosen()
                }
            }
        }
        fun applyFilter(query:String) {
            filtered=if(query.isBlank()) apps else apps.filter { it.label.contains(query,true) || it.component.packageName.contains(query,true) }
            adapter.notifyDataSetChanged()
        }
        search.addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) { applyFilter(s?.toString().orEmpty()) }
            override fun afterTextChanged(s:Editable?) {}
        })
        list.adapter=adapter
        body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        val save=glassAction(if(folder==null) "إنشاء المجلد الزجاجي" else "حفظ المجلد") {
            if(selected.size<2) notify("اختر تطبيقين على الأقل")
            else if(controller.layout.folder(selected.toList(),folder?.id ?: "folder:${java.util.UUID.randomUUID()}",pager.currentPage)) {
                closeGlassSheet(); controller.persist()
                notify("تم إنشاء المجلد الزجاجي")
            } else notify("لا توجد مساحة للمجلد في الشاشة الرئيسية")
        }
        body.addView(save,LinearLayout.LayoutParams(-1,dp(56)).apply { topMargin=dp(10) })
    }
    private fun showFolderContents(item:HomeItem) {
        val latest=liveItem(item)
        // Interruptible: tapping the same folder while it is mid-close catches it
        // smoothly in flight and reverses it back to the center of the screen.
        val existing=folderWindow
        if(existing!=null && existing.item.id==latest.id && existing.overlay.parent===this) {
            if(existing.item.target==latest.target && existing.item.customTitle==latest.customTitle && existing.item.titleColor==latest.titleColor) {
                existing.closing=false
                existing.spring.onSettled=null
                glassOverlay=existing.overlay
                existing.spring.animate(1f)
                return
            }
        }
        val window=buildFolderWindow(latest) ?: return
        applyFolderProgress(window,0f)
        window.spring.animate(1f,0f)
    }
    /**
     * Folder backdrop container: cross-fades a single cached downscaled blurred
     * workspace snapshot (plus a light scrim) instead of running per-frame
     * RenderEffect blurs, and lets the user drag vertically to rewind the folder.
     */
    private inner class FolderBackdropView(context:Context) : FrameLayout(context) {
        private var dimFraction=0f
        private var blurSnapshot: Bitmap?=null
        private val blurPaint=Paint(Paint.FILTER_BITMAP_FLAG)
        private val scrimPaint=Paint().apply { style=Paint.Style.FILL }
        private val dstRect=RectF()
        private val wallMatrix=Matrix()
        private val touchSlop=ViewConfiguration.get(context).scaledTouchSlop
        private var downX=0f; private var downY=0f
        private var dismissing=false
        private var dragProgress=1f
        private var vt: VelocityTracker?=null
        var owner: FolderWindow?=null

        private var ownsBlurSnapshot = true

        init {
            isClickable=true
            setWillNotDraw(false)
        }

        fun setBlurSnapshot(bmp:Bitmap?, owned: Boolean = true) {
            if(blurSnapshot===bmp) { ownsBlurSnapshot = owned; return }
            if(ownsBlurSnapshot) blurSnapshot?.takeIf { !it.isRecycled }?.recycle()
            blurSnapshot=bmp
            ownsBlurSnapshot=owned
            invalidate()
        }

        fun releaseBlurSnapshot() {
            if(ownsBlurSnapshot) blurSnapshot?.takeIf { !it.isRecycled }?.recycle()
            blurSnapshot=null
            ownsBlurSnapshot=true
        }

        fun setDimFraction(fraction:Float) {
            val f=fraction.coerceIn(0f,1f)
            if(kotlin.math.abs(f-dimFraction)<0.002f && (f==0f)==(dimFraction==0f)) return
            dimFraction=f
            invalidate()
        }

        override fun onDraw(canvas:Canvas) {
            if(dimFraction<=0.002f || width<=0 || height<=0) return
            // Reach full 255 opacity slightly before progress=1 so ZERO sharp unblurred
            // workspace text or icon ghosts bleed through the creamy Gaussian bokeh.
            val opaqueAlpha=((dimFraction/0.86f).coerceIn(0f,1f)*255f).roundToInt().coerceIn(0,255)
            val snap=blurSnapshot?.takeIf { !it.isRecycled }
            if(snap!=null) {
                dstRect.set(0f,0f,width.toFloat(),height.toFloat())
                blurPaint.alpha=opaqueAlpha
                canvas.drawBitmap(snap,null,dstRect,blurPaint)
                blurPaint.alpha=255
            } else {
                backdrop.blurredBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
                    val bw=maxOf(1f,bmp.width.toFloat())
                    val bh=maxOf(1f,bmp.height.toFloat())
                    val sc=maxOf(width/bw,height/bh)
                    wallMatrix.reset()
                    wallMatrix.setScale(sc,sc)
                    wallMatrix.postTranslate((width-bw*sc)*0.5f,(height-bh*sc)*0.5f)
                    blurPaint.alpha=opaqueAlpha
                    canvas.drawBitmap(bmp,wallMatrix,blurPaint)
                    blurPaint.alpha=255
                }
            }
            scrimPaint.color=Color.argb((dimFraction*72f).roundToInt().coerceIn(0,80),0,0,0)
            canvas.drawRect(0f,0f,width.toFloat(),height.toFloat(),scrimPaint)
        }

        private fun pullDirectionSign(window:FolderWindow): Float =
            // Natural dismiss: pull down, or pull up toward a folder that lives at the top.
            if(window.startDy < -dp(84)) -1f else 1f

        private fun progressForDy(window:FolderWindow, dy:Float): Float {
            val reach=(height*0.42f).coerceAtLeast(dp(220).toFloat())
            val away=dy*pullDirectionSign(window)
            val altDown=if(away<0f && dy>0f) dy else away
            return if(altDown>=0f) {
                (1f - altDown/reach).coerceIn(0f,1f)
            } else {
                // Rubber-band slightly past 1.0 when pulled past the open rest pose.
                val over=(-altDown)/reach
                1f + over*0.18f/(1f+over*1.2f)
            }
        }

        override fun onInterceptTouchEvent(ev:MotionEvent): Boolean {
            val window=owner ?: return false
            if(window.closing) return true
            when(ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX=ev.rawX; downY=ev.rawY; dismissing=false
                    vt?.recycle(); vt=VelocityTracker.obtain()
                    addRaw(ev)
                }
                MotionEvent.ACTION_MOVE -> {
                    addRaw(ev)
                    val dx=ev.rawX-downX; val dy=ev.rawY-downY
                    val wantsClose=dy>touchSlop || (window.startDy < -dp(84) && dy < -touchSlop)
                    if(wantsClose && kotlin.math.abs(dy)>kotlin.math.abs(dx)*1.25f) {
                        dismissing=true
                        window.spring.cancel()
                        dragProgress=window.spring.current.coerceIn(0f,1f)
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.recycle(); vt=null; dismissing=false
                }
            }
            return false
        }

        override fun onTouchEvent(ev:MotionEvent): Boolean {
            val window=owner ?: return super.onTouchEvent(ev)
            if(window.closing) return true
            if(!dismissing) {
                when(ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX=ev.rawX; downY=ev.rawY
                        vt?.recycle(); vt=VelocityTracker.obtain()
                        addRaw(ev)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        addRaw(ev)
                        val dx=ev.rawX-downX; val dy=ev.rawY-downY
                        val wantsClose=dy>touchSlop || (window.startDy < -dp(84) && dy < -touchSlop)
                        if(wantsClose && kotlin.math.abs(dy)>kotlin.math.abs(dx)*1.2f) {
                            dismissing=true
                            window.spring.cancel()
                            dragProgress=progressForDy(window,dy)
                            applyFolderProgress(window,dragProgress)
                            return true
                        }
                    }
                }
                return super.onTouchEvent(ev)
            }
            addRaw(ev)
            when(ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx=ev.rawX-downX
                    val dy=ev.rawY-downY
                    dragProgress=progressForDy(window,dy)
                    val maxDrift=dp(26).toFloat()
                    window.dragOffsetX=(dx*0.18f/(1f+kotlin.math.abs(dx)/(dp(220).toFloat()))).coerceIn(-maxDrift,maxDrift)
                    applyFolderProgress(window,dragProgress)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.computeCurrentVelocity(1000)
                    val vy=vt?.yVelocity ?: 0f
                    vt?.recycle(); vt=null
                    dismissing=false
                    window.dragOffsetX=0f
                    val reach=(height*0.42f).coerceAtLeast(dp(220).toFloat())
                    val awayVel=maxOf(vy*pullDirectionSign(window), vy)
                    val progressVel=(-awayVel/reach).coerceIn(-6f,6f)
                    val shouldClose=ev.actionMasked==MotionEvent.ACTION_UP &&
                        (dragProgress<0.74f || progressVel<-1.15f)
                    if(shouldClose) {
                        if(glassOverlay===this) glassOverlay=null
                        closeFolderWindow(window,from=dragProgress.coerceIn(0f,1.08f),initialVelocity=progressVel)
                    } else {
                        window.spring.onSettled=null
                        window.spring.animate(1f,dragProgress,progressVel)
                    }
                }
            }
            return true
        }

        private fun addRaw(ev:MotionEvent) {
            val tracker=vt ?: return
            val copy=MotionEvent.obtain(ev)
            copy.offsetLocation(ev.rawX-ev.x,ev.rawY-ev.y)
            tracker.addMovement(copy)
            copy.recycle()
        }

        override fun performClick(): Boolean { super.performClick(); return true }

        override fun onDetachedFromWindow() {
            vt?.recycle(); vt=null
            (owner?.panel as? HomeShortcutGlassFrame)?.setBackdropSnapshot(null,0,0)
            releaseBlurSnapshot()
            super.onDetachedFromWindow()
        }
    }
    /** One open folder window plus the exact icon transform it emerges from and rewinds to. */
    private class FolderWindow(val item:HomeItem,val overlay:FolderBackdropView,val panel:HomeGlassFrame,
        val nameView:TextView,val anchor:View?,val rowCells:List<List<View>>,
        val startScale:Float,val startDx:Float,val startDy:Float,
        val folderPager:HomeWorkspacePager?=null,
        val pageGrids:MutableList<GridLayout> = mutableListOf(),
        val liveKeys:MutableList<String> = mutableListOf(),
        val cellW:Int=0, val cellH:Int=0, val iconSize:Int=0) {
        val spring=FolderProgressSpring()
        var closing=false
        var dragOffsetX=0f
    }
    /**
     * Continuous iPhone-style drag state for an app picked up by long-press inside an open folder.
     * Supports smooth 3×3 in-folder reordering, folder edge page flip, and seamless drag-out:
     * crossing outside the open folder panel elastically collapses the folder while handing off
     * directly into live Home workspace dragging (reflow, dock, and drop into other folders).
     */
    private class FolderItemDrag(
        val folderId: String,
        val window: FolderWindow,
        val key: String,
        val ghost: View,
        val iconSize: Int,
        val startX: Float,
        val startY: Float,
        val panelRect: RectF,
        val baselineItems: List<HomeItem>,
        var sourceCell: View,
        var currentIndex: Int,
        var moved: Boolean = false,
        var extracted: Boolean = false,
        var lastX: Float = startX,
        var lastY: Float = startY,
        var lastPageFlipMs: Long = 0L,
        var reorderedInside: Boolean = false
    )
    private var activeFolderItemDrag: FolderItemDrag? = null
    private var lastTouchInHomeX = 0f
    private var lastTouchInHomeY = 0f
    /** Live press-and-drag state while a finger pulls a folder open toward screen center. */
    private class FolderDrag(val window:FolderWindow,val reach:Float,val openSign:Float)
    private var folderDrag:FolderDrag?=null
    private var folderWindow:FolderWindow?=null
    /**
     * Rubbery lock-screen-style elastic progress spring for the folder window:
     * one continuous 0..1 spring (with juicy underdamped liquid bloom past 1.0
     * and live velocity driving anisotropic squash/stretch) drives refraction,
     * flight to center, row-staggered icon ripple, title bloom and bokeh together.
     */
    internal class FolderProgressSpring : Choreographer.FrameCallback {
        var onProgress:(Float)->Unit = {}
        private var value=0f; private var vel=0f; private var target=0f
        private var lastNs=0L; private var running=false
        val current get()=value
        val velocity get()=vel
        val isRunning get()=running
        var onSettled:(()->Unit)?=null
        fun animate(to:Float,from:Float?=null,initialVelocity:Float?=null) {
            if(from!=null) value=from
            if(initialVelocity!=null) vel=initialVelocity.coerceIn(-8f,8f)
            else if(from!=null) vel=0f
            target=to
            if(!running) { running=true; lastNs=0L; Choreographer.getInstance().postFrameCallback(this) }
        }
        fun cancel() {
            if(running) Choreographer.getInstance().removeFrameCallback(this)
            running=false; lastNs=0L; vel=0f
        }
        private fun present(v:Float) { onProgress(v.coerceIn(-0.45f,1.16f)) }
        private fun integrate(dt:Float): Boolean {
            val opening=target>=value
            // Lock-screen liquid-jelly feel: underdamped elastic opening (ω 9.8, ζ 0.58)
            // delivers a rich ~10% rubbery bloom; velvety reverse close (ω 11.8, ζ 0.82)
            // glides seamlessly back into the folder icon with zero post-close bounce replay.
            val omega=if(opening) 9.8f else 11.8f
            val zeta=if(opening) .58f else .82f
            repeat(3) {
                val step=dt/3f
                val force=(target-value)*(omega*omega)-vel*(2f*zeta*omega)
                vel+=force*step; value+=vel*step
            }
            if(!opening && target==0f && value<0f) { value=0f; vel=0f }
            present(value)
            if(kotlin.math.abs(target-value)<.0025f && kotlin.math.abs(vel)<.015f) {
                value=target; vel=0f; present(target)
                running=false; lastNs=0L
                onSettled?.invoke()
                return true
            }
            return false
        }
        /** Deterministic clock for JVM/Robolectric unit tests; production uses Choreographer. */
        internal fun advanceForTest(seconds:Float) {
            if(!running) return
            var remaining=seconds.coerceAtLeast(0f)
            while(remaining>0f && running) {
                val step=minOf(remaining,1f/60f)
                remaining-=step
                if(integrate(step)) return
            }
        }
        override fun doFrame(frameTimeNanos:Long) {
            if(!running) return
            val dt=if(lastNs==0L) 1f/60f else ((frameTimeNanos-lastNs)/1_000_000_000f).coerceIn(.004f,.032f)
            lastNs=frameTimeNanos
            if(!integrate(dt)) Choreographer.getInstance().postFrameCallback(this)
        }
    }
    /**
     * Single continuous presentation shared by tap-open, finger pull-open,
     * interactive drag-close and reverse spring-close: 0 is the exact folder icon,
     * 1 is the centered open window, >1 is the rubbery bloom overshoot, and <0
     * squishes the folder tile right under the finger.
     */
    private fun applyFolderProgress(window:FolderWindow,p:Float) {
        val anchorTile=(window.anchor as? ViewGroup)?.getChildAt(0)
        val glassPanel=window.panel as? HomeShortcutGlassFrame
        if(p<0f) {
            // Negative pull: lock-screen volume-preserving rubber squish right under the finger.
            val squish=(1f+p*.18f).coerceIn(.82f,1f)
            val widen=(1f-p*.08f).coerceIn(1f,1.06f)
            window.anchor?.alpha=1f
            anchorTile?.let { it.scaleX=widen; it.scaleY=squish }
            window.panel.scaleX=window.startScale*widen
            window.panel.scaleY=window.startScale*squish
            window.panel.translationX=window.startDx
            window.panel.translationY=window.startDy
            window.panel.rotationY=0f
            window.panel.alpha=0f
            window.nameView.alpha=0f
            window.overlay.setDimFraction(0f)
            glassPanel?.setBackdropBlend(0f)
            setWorkspaceBlurAmount(0f)
            return
        }
        val clamped=p.coerceIn(0f,1f)
        val overshoot=(p-1f).coerceAtLeast(0f)
        val eased=clamped*clamped*(3f-2f*clamped)
        val panel=window.panel
        // Direct spring travel + juicy underdamped bloom + velocity-coupled volume-preserving
        // jelly squash/stretch along the flight axis (matching Control Center / lock screen physics).
        val baseScale=window.startScale+(1f-window.startScale)*clamped+overshoot*0.68f
        val vel=window.spring.velocity
        val speedEnv=kotlin.math.sin(clamped*Math.PI).toFloat().coerceIn(0f,1f)
        val rawStretch=(kotlin.math.abs(vel)*0.014f*speedEnv).coerceIn(0f,0.068f)
        val travelLen=kotlin.math.hypot(window.startDx.toDouble(),window.startDy.toDouble()).toFloat()
        val ay=if(travelLen>1f) kotlin.math.abs(window.startDy)/travelLen else 1f
        val ax=if(travelLen>1f) kotlin.math.abs(window.startDx)/travelLen else 0f
        // On overshoot past 1.0, plump softly sideways like a settling liquid glass drop.
        val plumpX=overshoot*0.18f
        val plumpY=-overshoot*0.09f
        val jellyX=1f+rawStretch*(ax-ay*0.44f)+plumpX
        val jellyY=1f+rawStretch*(ay-ax*0.44f)+plumpY
        val pos=clamped+overshoot*0.14f
        panel.scaleX=baseScale*jellyX
        panel.scaleY=baseScale*jellyY
        val driftX=window.dragOffsetX*clamped
        panel.translationX=window.startDx*(1f-pos)+driftX
        panel.translationY=window.startDy*(1f-pos)
        panel.rotationY=(driftX/(dp(26).toFloat().coerceAtLeast(1f))*3.2f).coerceIn(-3.5f,3.5f)
        // Cross-fade seamlessly with the real folder icon so the tile itself reads
        // as morphing into the Liquid Glass window and landing right back at 1.0.
        panel.alpha=(clamped/0.20f).coerceIn(0f,1f)
        window.anchor?.alpha=(1f-clamped/0.22f).coerceIn(0f,1f)
        anchorTile?.let {
            val launchScale=1f+clamped.coerceAtMost(0.22f)*0.30f
            it.scaleX=launchScale; it.scaleY=launchScale
        }
        // Row-staggered icon bloom inside the first page (1:1 reversible with finger drag).
        window.rowCells.forEachIndexed { rowIdx, cells ->
            val delay=0.14f+rowIdx*0.08f
            val rp=((clamped-delay)/(1f-delay)).coerceIn(0f,1f)
            val re=rp*rp*(3f-2f*rp)
            val cellScale=0.84f+0.16f*re+overshoot*(0.055f-rowIdx*0.012f)
            val cellDy=dp(12+rowIdx*4)*(1f-re)
            for(cell in cells) {
                cell.alpha=re
                cell.scaleX=cellScale
                cell.scaleY=cellScale
                cell.translationY=cellDy
            }
        }
        val titleP=((clamped-0.24f)/0.76f).coerceIn(0f,1f)
        val titleEase=titleP*titleP*(3f-2f*titleP)
        val titleScale=0.88f+0.12f*titleEase+overshoot*0.045f
        window.nameView.alpha=titleEase
        window.nameView.scaleX=titleScale
        window.nameView.scaleY=titleScale
        window.nameView.translationY=dp(22)*(1f-titleEase)
        window.overlay.setDimFraction(eased)
        glassPanel?.setBackdropBlend(eased)
        // Re-record screen-space Liquid Glass bevel refraction while morphing/dragging.
        if(panel.alpha>0.01f) panel.invalidate()
        setWorkspaceBlurAmount(eased)
    }
    private var folderDragProgress=0f
    private fun settleFolderDrag(commit:Boolean, velocityY:Float=0f) {
        val drag=folderDrag ?: return
        folderDrag=null
        val window=drag.window
        val progressVel=if(drag.openSign==0f) (kotlin.math.abs(velocityY)/drag.reach) else ((velocityY*drag.openSign)/drag.reach)
        val clampedVel=progressVel.coerceIn(-6f,6f)
        val open=commit && (folderDragProgress>.28f || (folderDragProgress>.06f && clampedVel>1.25f))
        if(open) {
            window.closing=false
            window.spring.onSettled=null
            window.spring.animate(1f,folderDragProgress.coerceAtLeast(0f),clampedVel)
        } else {
            closeFolderWindow(window,from=folderDragProgress.coerceAtLeast(0f),initialVelocity=clampedVel.coerceAtMost(0f))
        }
        folderDragProgress=0f
    }
    /** Spring the window smoothly back into its folder icon without replaying a button-press squish. */
    private fun closeFolderWindow(window:FolderWindow, from:Float?=null, initialVelocity:Float?=null) {
        window.closing=true
        window.dragOffsetX=0f
        val startVal=from ?: window.spring.current
        if(startVal<=0.004f) {
            disposeFolderWindow(window,bounceAnchor=false)
            return
        }
        window.spring.onSettled={ disposeFolderWindow(window,bounceAnchor=false) }
        window.spring.animate(0f,from,initialVelocity)
    }
    /** Press-and-drag opening toward screen center (up from bottom/dock, down from top). */
    private fun folderDragCallbacks(item:HomeItem):FolderDragCallbacks? {
        if(item.kind!="folder") return null
        return object:FolderDragCallbacks {
            override fun onStart():Boolean {
                // Strictly separate opening a folder from moving/editing it or active overlays.
                if(!active || editing || dragId!=null || dragSession!=null || resizeSession!=null || glassOverlay!=null || pager.isMoving) return false
                if(wasJustDragged(item.id)) return false
                if(folderDrag!=null) return true
                val window=buildFolderWindow(liveItem(item)) ?: return false
                // Half a screen of travel opens the window: slow and tactile under the finger.
                val sign=when {
                    window.startDy < -dp(56) -> 1f   // Folder above center: pull down toward center.
                    window.startDy > dp(56) -> -1f   // Folder below center/dock: pull up toward center.
                    else -> 0f                        // Middle row: pull either way to bloom open.
                }
                folderDrag=FolderDrag(window,height*.5f,sign)
                window.spring.cancel()
                folderDragProgress=0f
                applyFolderProgress(window,0f)
                return true
            }
            override fun onProgress(dy:Float) {
                val drag=folderDrag ?: return
                // Pull toward center grows the window 1:1 with rubber resistance past 1.0;
                // pulling away produces a negative-progress elastic squish on the icon itself.
                val signed=if(drag.openSign==0f) kotlin.math.abs(dy) else dy*drag.openSign
                val raw=signed/drag.reach
                val p=when {
                    raw>1f -> 1f+(raw-1f)*.22f/(1f+(raw-1f)*.9f)
                    raw<0f -> raw*.45f/(1f+(-raw)*.8f)
                    else -> raw
                }
                folderDragProgress=p.coerceIn(-0.45f,1.12f)
                applyFolderProgress(drag.window,p)
            }
            override fun onEnd(commit:Boolean, velocityY:Float) { settleFolderDrag(commit,velocityY) }
        }
    }
    private fun buildFolderWindow(rawItem:HomeItem):FolderWindow? {
        val item=liveItem(rawItem)
        val keys=item.target.split('\n').filter { it.isNotBlank() }
        // Fixed iOS 26-style 3x3 Liquid Glass folder window: always keeps full
        // 3x3 proportions regardless of app count, shares one cached creamy
        // Gaussian bokeh snapshot between the 100%-opaque backdrop and the panel's
        // real Snell's-law Liquid Glass edge-refraction lens.
        closeGlassSheet(); closeSearch()
        val anchor=workspaceItems().firstOrNull { it.tag==item.id }
        val capturedBlur=captureFolderBlurBackdrop(anchor)
        // Guarantee open folders NEVER degrade to a flat box if snapshot capture fails transiently;
        // shared backdrop bitmaps are marked owned=false so releaseBlurSnapshot() never recycles them.
        val blurBmp=capturedBlur
            ?: backdrop.blurredBitmap?.takeIf { !it.isRecycled }
            ?: backdrop.compositedBitmap?.takeIf { !it.isRecycled }
            ?: backdrop.wallBitmap?.takeIf { !it.isRecycled }
        val overlay=FolderBackdropView(context).apply {
            setBlurSnapshot(blurBmp, owned = capturedBlur != null)
            setOnClickListener { closeGlassSheet(true) }
            tag="folder:${item.id}"
        }
        val baseW=if(width>0) width else dp(400)
        val baseH=if(height>0) height else dp(860)
        val panelWidth=minOf((baseW*0.76f).roundToInt(),dp(328))
            .coerceAtLeast(minOf((baseW-dp(40)).coerceAtLeast(dp(220)),dp(260)))
        val padH=dp(18); val padTop=dp(20); val padBottom=dp(12)
        val gridW=(panelWidth-padH*2).coerceAtLeast(dp(168))
        val cellW=gridW/3
        val iconSize=minOf(dp(64),cellW-dp(16)).coerceAtLeast(dp(42))
        val cellH=iconSize+dp(34)
        val pagerHeight=cellH*3
        val dotsSlotHeight=dp(22); val dotsTopMargin=dp(4)
        val panelHeight=padTop+pagerHeight+dotsTopMargin+dotsSlotHeight+padBottom
        val panel=HomeShortcutGlassFrame(context,backdrop,perf,shell,40f,translucentOverlay=true).apply {
            setBackdropSnapshot(blurBmp,baseW,baseH)
            isClickable=true
            cameraDistance=10000f*d
            elevation=dp(18).toFloat()
            if(android.os.Build.VERSION.SDK_INT>=28) {
                outlineAmbientShadowColor=0x28000000
                outlineSpotShadowColor=0x40000000
            }
        }
        // Airy, light floating title above the 3x3 Liquid Glass panel (respects custom name & color).
        val titleColor=if(item.titleColor!=0) item.titleColor else Color.WHITE
        val nameView=TextView(context).apply {
            text=folderTitle(item,keys); textSize=31f; gravity=Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            setTextColor(titleColor); typeface=Typeface.create("sans-serif-light",Typeface.NORMAL)
            setShadowLayer(4f*d,0f,d,titleShadowColor(titleColor)); maxLines=1
            ellipsize=android.text.TextUtils.TruncateAt.END
            alpha=0f
        }
        overlay.addView(nameView,FrameLayout.LayoutParams(-1,dp(48),Gravity.TOP).apply {
            topMargin=dp(28); leftMargin=dp(24); rightMargin=dp(24)
        })
        val body=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(padH,padTop,padH,padBottom)
            setBackgroundColor(Color.TRANSPARENT)
        }
        // Fixed 3x3 paged grid with elastic horizontal swiping (chunked 9 per page, zero dummy children).
        val pages=keys.chunked(9).ifEmpty { listOf(emptyList()) }
        val folderPager=HomeWorkspacePager(context,elasticFolderMode=true) { _ -> }.apply {
            clipChildren=true
            clipToPadding=false
        }
        val dots=LinearLayout(context).apply {
            orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER
            tag="folderDots"; visibility=if(pages.size>1) VISIBLE else GONE
        }
        fun pageIndex()=(folderPager.scrollX.toFloat()/folderPager.width.coerceAtLeast(1).toFloat()).roundToInt().coerceIn(0,pages.size-1)
        val dotsState=FolderDotsState(dots,-1,pages.size)
        renderFolderDots(dotsState,0) { target -> folderPager.showPage(target,true) }
        folderPager.onScrolled={
            renderFolderDots(dotsState,pageIndex()) { target -> folderPager.showPage(target,true) }
            dots.translationX=-folderPager.overscrollFraction*dp(12)
        }
        val firstPageRows=List(3) { mutableListOf<View>() }
        val pageGrids=mutableListOf<GridLayout>()
        val liveKeys=keys.toMutableList()
        pages.forEachIndexed { pageIdx, pageKeys ->
            val pageView=FrameLayout(context).apply { clipChildren=false; clipToPadding=false }
            val grid=GridLayout(context).apply {
                columnCount=3
                rowCount=3
                clipChildren=false; clipToPadding=false
            }
            pageGrids.add(grid)
            pageKeys.forEachIndexed { idx, key ->
                val cell=folderGridCell(key,iconSize,item.id)
                val row=idx/3
                if(pageIdx==0 && row in 0..2) firstPageRows[row].add(cell)
                val lp=GridLayout.LayoutParams(GridLayout.spec(row),GridLayout.spec(idx%3)).apply {
                    width=cellW; height=cellH
                }
                grid.addView(cell,lp)
            }
            pageView.addView(grid,LayoutParams(cellW*3,pagerHeight,Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            folderPager.addView(pageView,FrameLayout.LayoutParams(-1,-1))
        }
        body.addView(folderPager,LinearLayout.LayoutParams(-1,pagerHeight))
        val dotsSlot=FrameLayout(context)
        dotsSlot.addView(dots,FrameLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT,Gravity.CENTER))
        body.addView(dotsSlot,LinearLayout.LayoutParams(-1,dotsSlotHeight).apply { topMargin=dotsTopMargin })
        panel.addView(body,LayoutParams(-1,-1))
        overlay.addView(panel,LayoutParams(panelWidth,panelHeight,Gravity.CENTER))
        glassOverlay=overlay
        syncJiggleState(animateStop = false)
        addView(overlay,LayoutParams(-1,-1))
        onBannerBackdropDirty?.invoke(true)
        setWorkspaceBlurAmount(0f)
        // Geometry of the emerge transform: centered pivot so the scaled panel
        // starts squarely on top of the folder icon and blooms symmetrically to center.
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(panelWidth,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(panelHeight,View.MeasureSpec.EXACTLY)
        )
        val pw=panel.measuredWidth; val ph=panel.measuredHeight
        val restX=(width-pw)/2f; val restY=(height-ph)/2f
        (nameView.layoutParams as FrameLayout.LayoutParams).topMargin=maxOf((restY-dp(104)).toInt(),topSafe+dp(24))
        (anchor as? ViewGroup)?.getChildAt(0)?.let { tile ->
            tile.animate().cancel()
            tile.scaleX=1f; tile.scaleY=1f
            tile.translationX=0f; tile.translationY=0f
        }
        var startScale=.72f; var startDx=0f; var startDy=0f
        if(anchor!=null) {
            val a=IntArray(2); val h=IntArray(2); anchor.getLocationInWindow(a); getLocationInWindow(h)
            val t=folderOpenTransform((a[0]-h[0]).toFloat(),(a[1]-h[1]).toFloat(),anchor.width.toFloat(),anchor.height.toFloat(),restX,restY,pw.toFloat(),ph.toFloat())
            panel.pivotX=t.pivotX; panel.pivotY=t.pivotY
            startScale=t.startScale; startDx=t.startDx; startDy=t.startDy
        } else {
            panel.pivotX=pw/2f; panel.pivotY=ph/2f
            startDy=dp(36).toFloat()
        }
        panel.scaleX=startScale; panel.scaleY=startScale
        panel.translationX=startDx; panel.translationY=startDy
        panel.alpha=0f
        val window=FolderWindow(
            item,overlay,panel,nameView,anchor,firstPageRows,startScale,startDx,startDy,
            folderPager=folderPager,pageGrids=pageGrids,liveKeys=liveKeys,
            cellW=cellW,cellH=cellH,iconSize=iconSize
        )
        overlay.owner=window
        window.spring.onProgress={ v -> applyFolderProgress(window,v) }
        folderWindow=window
        return window
    }
    private fun renderFolderDots(state:FolderDotsState,active:Int,onSelect:((Int)->Unit)?=null) {
        if(state.last==active && state.row.childCount==state.count) return
        val firstBuild=state.row.childCount!=state.count
        state.last=active
        if(firstBuild) {
            state.row.removeAllViews()
            repeat(state.count) { i ->
                val dot=View(context).apply {
                    isClickable=onSelect!=null
                    setOnClickListener { onSelect?.invoke(i) }
                    background=android.graphics.drawable.GradientDrawable().apply {
                        shape=android.graphics.drawable.GradientDrawable.RECTANGLE
                        cornerRadius=dp(4).toFloat()
                    }
                }
                state.row.addView(dot,LinearLayout.LayoutParams(dp(7),dp(7)).apply { leftMargin=dp(4); rightMargin=dp(4) })
            }
        }
        for(i in 0 until state.row.childCount) {
            val dot=state.row.getChildAt(i)
            val isActive=i==active
            (dot.background as? android.graphics.drawable.GradientDrawable)?.setColor(
                if(isActive) 0xffffffff.toInt() else 0x66ffffff
            )
            val targetW=if(isActive) dp(16) else dp(7)
            val lp=dot.layoutParams as? LinearLayout.LayoutParams
            if(lp!=null && lp.width!=targetW) {
                lp.width=targetW; dot.layoutParams=lp
            }
            if(!firstBuild) {
                val targetScale=if(isActive) 1.12f else 1f
                dot.animate().cancel()
                dot.scaleX=if(isActive) 0.78f else 1.08f
                dot.scaleY=if(isActive) 0.85f else 1.04f
                dot.animate().scaleX(targetScale).scaleY(1f).setDuration(240L)
                    .setInterpolator(OvershootInterpolator(2.1f)).start()
            }
        }
    }
    private data class FolderDotsState(val row:LinearLayout, var last:Int, val count:Int)
    /** One fixed 3x3 grid cell: crisp iOS-proportioned app icon supporting long-press drag-out & reorder. */
    private fun folderGridCell(key:String, iconSize:Int=dp(62), folderId:String?=null):View {
        val app=controller.apps.find { it.key==key }
        val isDark=controller.iconMode==HomeIconMode.DARK
        val cell=LinearLayout(context).apply {
            tag=key
            orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER_HORIZONTAL or Gravity.TOP
            setPadding(dp(2),dp(4),dp(2),dp(2))
            clipChildren=false; clipToPadding=false
        }
        val tile=HomeSurfaceFrame(context,18f,matte=isDark).apply {
            // Subtle soft black shadow keeps open-folder icons readable over bright white wallpaper.
            elevation=dp(5).toFloat()
            if(android.os.Build.VERSION.SDK_INT>=28) {
                outlineAmbientShadowColor=0x48000000
                outlineSpotShadowColor=0x68000000
            }
        }
        val iconView: ImageView = if(isDark) ImageView(context) else FolderMiniIconView(context,0.34f)
        iconView.scaleType=ImageView.ScaleType.FIT_CENTER
        applyAppIconStyle(app, key, iconView, tile, padDp = 6)
        tile.addView(iconView,LayoutParams(-1,-1))
        cell.addView(tile,LinearLayout.LayoutParams(iconSize,iconSize))
        cell.addView(glassText(app?.label ?: "تطبيق غير متاح",11.5f).apply {
            gravity=Gravity.CENTER; maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END
            setShadowLayer(3.5f*d,0f,d,0xb8000000.toInt())
        },LinearLayout.LayoutParams(-1,dp(22)).apply { topMargin=dp(5) })
        cell.setOnClickListener {
            if (activeFolderItemDrag != null) return@setOnClickListener
            it.animate().scaleX(.90f).scaleY(.90f).setDuration(85L).withEndAction {
                it.animate().scaleX(1f).scaleY(1f).setDuration(240L).setInterpolator(OvershootInterpolator(.7f)).start()
                launchApp(key); closeGlassSheet()
            }.start()
        }
        cell.setOnLongClickListener { v ->
            val fid = folderId ?: folderWindow?.item?.id
            val win = folderWindow
            if (fid != null && win != null && !win.closing && win.item.id == fid) {
                beginFolderItemDrag(win, fid, key, v, iconSize)
            } else {
                controller.appInfo(key)
            }
            true
        }
        return cell
    }

    /** Lifts an app icon straight out of the open 3×3 folder into a continuous iPhone-style drag. */
    private fun beginFolderItemDrag(
        window: FolderWindow,
        folderId: String,
        key: String,
        cell: View,
        iconSize: Int
    ): Boolean {
        if (activeFolderItemDrag != null || window.closing) return false
        val idx = window.liveKeys.indexOf(key)
        if (idx < 0) return false
        val app = controller.apps.find { it.key == key }
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

        val hLoc = IntArray(2); getLocationInWindow(hLoc)
        val cLoc = IntArray(2); cell.getLocationInWindow(cLoc)
        val pLoc = IntArray(2); window.panel.getLocationInWindow(pLoc)
        val pw = if (window.panel.width > 0) window.panel.width else window.panel.measuredWidth
        val ph = if (window.panel.height > 0) window.panel.height else window.panel.measuredHeight
        val pLeft = if (window.panel.width > 0) (pLoc[0] - hLoc[0]).toFloat() else (width - pw) * 0.5f
        val pTop = if (window.panel.height > 0) (pLoc[1] - hLoc[1]).toFloat() else (height - ph) * 0.5f
        val panelRect = RectF(pLeft, pTop, pLeft + pw, pTop + ph)
        val cx = if (cell.width > 0) (cLoc[0] - hLoc[0] + cell.width * 0.5f) else lastTouchInHomeX
        val cy = if (cell.height > 0) (cLoc[1] - hLoc[1] + dp(4) + iconSize * 0.5f) else lastTouchInHomeY
        val startX = if (lastTouchInHomeX > 0f) lastTouchInHomeX else cx
        val startY = if (lastTouchInHomeY > 0f) lastTouchInHomeY else cy

        val isDark = controller.iconMode == HomeIconMode.DARK
        val ghostTile = HomeSurfaceFrame(context, 18f, matte = isDark).apply {
            tag = "folderDragGhost:$key"
            isClickable = false; isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            elevation = dp(26).toFloat()
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                outlineAmbientShadowColor = 0x55000000
                outlineSpotShadowColor = 0x88000000.toInt()
            }
            val img = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            applyAppIconStyle(app, key, img, this, padDp = 6)
            addView(img, LayoutParams(-1, -1))
            pivotX = iconSize * 0.5f
            pivotY = iconSize * 0.5f
            translationX = cx - iconSize * 0.5f
            translationY = cy - iconSize * 0.5f
        }
        addView(ghostTile, LayoutParams(iconSize, iconSize))
        // Immediately measure & lay out the floating ghost (LauncherHomeView overrides onLayout manually).
        layoutFloatingChild(ghostTile, iconSize, iconSize)
        ghostTile.bringToFront()
        ghostTile.animate()
            .scaleX(1.16f).scaleY(1.16f)
            .translationX(startX - iconSize * 0.5f)
            .translationY(startY - iconSize * 0.5f - dp(4))
            .setDuration(190L)
            .setInterpolator(OvershootInterpolator(1.85f))
            .start()

        cell.isPressed = false
        cell.animate().cancel()
        cell.alpha = 0f

        val state = FolderItemDrag(
            folderId = folderId,
            window = window,
            key = key,
            ghost = ghostTile,
            iconSize = iconSize,
            startX = startX,
            startY = startY,
            panelRect = panelRect,
            baselineItems = controller.layout.items.map { it.copy() },
            sourceCell = cell,
            currentIndex = idx
        )
        activeFolderItemDrag = state
        parent?.requestDisallowInterceptTouchEvent(true)
        window.folderPager?.stop()
        return true
    }

    /** Routes continuous MOVE / UP / CANCEL events while dragging an icon inside or out of a folder. */
    private fun handleFolderItemDragEvent(event: MotionEvent): Boolean {
        val state = activeFolderItemDrag ?: return false
        val x = event.x
        val y = event.y
        val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = x - state.lastX
                state.lastX = x; state.lastY = y
                if (!state.moved && (kotlin.math.abs(x - state.startX) > slop || kotlin.math.abs(y - state.startY) > slop)) {
                    state.moved = true
                }
                state.ghost.animate().cancel()
                state.ghost.scaleX = 1.15f
                state.ghost.scaleY = 1.15f
                state.ghost.translationX = x - state.iconSize * 0.5f
                state.ghost.translationY = y - state.iconSize * 0.5f - dp(4)
                val targetTilt = (dx * 0.35f).coerceIn(-6.5f, 6.5f)
                state.ghost.rotation = state.ghost.rotation * 0.65f + targetTilt * 0.35f
                state.ghost.bringToFront()

                if (!state.extracted) {
                    val exitMargin = dp(16).toFloat()
                    val outside = x < state.panelRect.left - exitMargin ||
                        x > state.panelRect.right + exitMargin ||
                        y < state.panelRect.top - exitMargin ||
                        y > state.panelRect.bottom + exitMargin
                    if (outside && state.moved) {
                        transitionFolderDragToWorkspace(state, x, y)
                    } else if (state.moved) {
                        // Flip folder page smoothly if dragged near inner panel edges on multi-page folders.
                        val fp = state.window.folderPager
                        val nowMs = android.os.SystemClock.uptimeMillis()
                        if (fp != null && state.window.pageGrids.size > 1 && nowMs - state.lastPageFlipMs > 520L) {
                            val curPage = fp.currentPage
                            if (x < state.panelRect.left + dp(22) && curPage > 0) {
                                state.lastPageFlipMs = nowMs
                                fp.showPage(curPage - 1, true)
                            } else if (x > state.panelRect.right - dp(22) && curPage < state.window.pageGrids.size - 1) {
                                state.lastPageFlipMs = nowMs
                                fp.showPage(curPage + 1, true)
                            }
                        }
                        updateInFolderReorder(state, x, y)
                    }
                } else {
                    lastDragPoint = x to y
                    val direction = if (x < dp(30)) -1 else if (x > width - dp(30)) 1 else 0
                    if (direction != edgeDirection) {
                        removeCallbacks(edgeScroll)
                        edgeDirection = direction
                        if (direction != 0) postDelayed(edgeScroll, 480L)
                    }
                    if (!pager.isMoving) {
                        previewDrag(x, y)
                        workspaceItems().firstOrNull { it.tag == state.key }?.alpha = activeDragSourceAlpha()
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                finishFolderItemDrag(commit = true, dropX = x, dropY = y)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                finishFolderItemDrag(commit = false, dropX = x, dropY = y)
                return true
            }
        }
        return true
    }

    /** Smoothly reorders icons inside the active 3×3 folder page with animated position springs. */
    private fun updateInFolderReorder(state: FolderItemDrag, x: Float, y: Float) {
        val win = state.window
        val pageIdx = (win.folderPager?.currentPage ?: 0).coerceIn(0, (win.pageGrids.size - 1).coerceAtLeast(0))
        val grid = win.pageGrids.getOrNull(pageIdx) ?: return
        if (win.cellW <= 0 || win.cellH <= 0) return
        val gLoc = IntArray(2); val hLoc = IntArray(2)
        grid.getLocationInWindow(gLoc); getLocationInWindow(hLoc)
        val lx = x - (gLoc[0] - hLoc[0])
        val ly = y - (gLoc[1] - hLoc[1])
        if (lx < 0f || ly < 0f || lx > grid.width || ly > grid.height) return
        val col = (lx / win.cellW).toInt().coerceIn(0, 2)
        val row = (ly / win.cellH).toInt().coerceIn(0, 2)
        val localIdx = row * 3 + col
        val targetGlobal = (pageIdx * 9 + localIdx).coerceIn(0, (win.liveKeys.size - 1).coerceAtLeast(0))
        if (targetGlobal == state.currentIndex) return

        // Snapshot old child positions across visible page grid for smooth elastic reflow.
        val oldPos = HashMap<String, Pair<Float, Float>>()
        for (i in 0 until grid.childCount) {
            val child = grid.getChildAt(i)
            val k = child.tag as? String ?: continue
            oldPos[k] = (child.left + child.translationX) to (child.top + child.translationY)
        }
        val movedKey = win.liveKeys.removeAt(state.currentIndex)
        win.liveKeys.add(targetGlobal, movedKey)
        state.currentIndex = targetGlobal
        state.reorderedInside = true
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

        // Rebuild slots across page grids while keeping the dragged cell invisible under the ghost.
        val chunks = win.liveKeys.chunked(9)
        win.pageGrids.forEachIndexed { pIdx, g ->
            val pKeys = chunks.getOrElse(pIdx) { emptyList() }
            g.removeAllViews()
            pKeys.forEachIndexed { slot, k ->
                val cView = folderGridCell(k, win.iconSize, state.folderId)
                if (k == state.key) {
                    cView.alpha = 0f
                    state.sourceCell = cView
                }
                val lp = GridLayout.LayoutParams(GridLayout.spec(slot / 3), GridLayout.spec(slot % 3)).apply {
                    width = win.cellW; height = win.cellH
                }
                g.addView(cView, lp)
                if (pIdx == pageIdx && k != state.key) {
                    val prev = oldPos[k]
                    if (prev != null) {
                        val nextLeft = (slot % 3) * win.cellW.toFloat()
                        val nextTop = (slot / 3) * win.cellH.toFloat()
                        cView.translationX = prev.first - nextLeft
                        cView.translationY = prev.second - nextTop
                        cView.animate()
                            .translationX(0f).translationY(0f)
                            .setDuration(220L)
                            .setInterpolator(OvershootInterpolator(0.85f))
                            .start()
                    }
                }
            }
        }
        controller.reorderFolder(state.folderId, win.liveKeys, persistNow = false)
        val updatedFolder = controller.layout.items.firstOrNull { it.id == state.folderId }
        val tileView = workspaceItems().firstOrNull { it.tag == state.folderId } as? ViewGroup
        if (updatedFolder != null && tileView != null) updateFolderTileInPlace(tileView, updatedFolder)
    }

    /**
     * Seamless iPhone handoff: pulling an app outside the open folder elastically morphs the folder
     * closed behind the floating icon and transitions straight into live workspace dragging (reflow,
     * dock drop, edge page switching, and dropping straight into another folder).
     */
    private fun transitionFolderDragToWorkspace(state: FolderItemDrag, x: Float, y: Float) {
        if (state.extracted) return
        state.extracted = true
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

        val fIdx = controller.layout.items.indexOfFirst { it.id == state.folderId && it.kind == "folder" }
        if (fIdx < 0) { finishFolderItemDrag(false, x, y); return }
        val folder = controller.layout.items[fIdx]
        val remaining = state.window.liveKeys.filter { it != state.key && it.isNotBlank() }.distinct()
        controller.beginWorkspaceEdit()

        // Keep source folder briefly visible with remaining members during its collapse morph;
        // if <= 1 member remains, commit dissolves it cleanly into that sole app just like iPhone.
        if (remaining.isEmpty()) {
            controller.layout.items.removeAt(fIdx)
        } else {
            controller.layout.items[fIdx] = folder.copy(target = remaining.joinToString("\n"))
        }

        // Remove any duplicate shortcut if present and insert the extracted app near the finger on the visible page.
        controller.layout.items.removeAll { it.id == state.key && it.kind == "app" }
        val curPage = pager.currentPage.coerceIn(0, (controller.layout.pageCount - 1).coerceAtLeast(0))
        val extracted = HomeItem(state.key, "app", state.key, curPage, 0)
        val probeTarget = dropTarget(extracted, x, y)
        val placedOnCurrent = if (controller.layout.fits(extracted, probeTarget.first, probeTarget.second)) {
            extracted.page = probeTarget.first; extracted.cell = probeTarget.second
            controller.layout.items.add(extracted)
            true
        } else {
            // Prefer the nearest free slot on the currently visible page before overflowing to another page.
            val targetCol = if (probeTarget.first == curPage) probeTarget.second % LauncherLayout.COLUMNS else 1
            val targetRow = if (probeTarget.first == curPage) probeTarget.second / LauncherLayout.COLUMNS else 2
            val freeCell = (0 until LauncherLayout.COLUMNS * LauncherLayout.ROWS)
                .filter { controller.layout.fits(extracted, curPage, it) }
                .minByOrNull { c ->
                    val dc = (c % LauncherLayout.COLUMNS) - targetCol
                    val dr = (c / LauncherLayout.COLUMNS) - targetRow
                    dc * dc + dr * dr
                }
            if (freeCell != null) {
                extracted.page = curPage; extracted.cell = freeCell
                controller.layout.items.add(extracted)
                true
            } else false
        }
        if (!placedOnCurrent && !controller.layout.add(extracted, curPage)) {
            val newPage = (controller.layout.pageCount).coerceAtMost(LauncherLayout.MAX_PAGES - 1)
            extracted.page = newPage; extracted.cell = 0
            controller.layout.items.add(extracted)
        }

        lastLayout = null
        rebuild()
        // Keep the open folder window alive so closeFolderWindow() can morph it closed elastically behind the ghost.
        setEditing(true, keepFolderWindow = true)

        // Bind directly into the existing HomeDragSession engine so reflow, dock & folder drops all work.
        cancelDropSprings(); reflowMotion.finish(); dragGhostMotion.finish(); cancelReveal()
        dragId = state.key
        dragSession = HomeDragSession(controller.layout, state.key)
        dragCommitted = false
        dragMovedFromOrigin = true
        dragStartedOutsideEdit = false
        dragOriginSlot = (if (extracted.inDock) -1 else extracted.page) to extracted.cell
        dragGrabOffset = (state.iconSize * 0.5f) to (state.iconSize * 0.5f)
        lastDragPoint = x to y
        workspaceItems().firstOrNull { it.tag == state.key }?.alpha = activeDragSourceAlpha()

        // Smoothly collapse the open Liquid Glass folder behind the floating icon!
        val updatedFolder = controller.layout.items.firstOrNull { it.id == state.folderId }
        val tileView = workspaceItems().firstOrNull { it.tag == state.folderId } as? ViewGroup
        if (updatedFolder != null && tileView != null) updateFolderTileInPlace(tileView, updatedFolder)
        closeFolderWindow(state.window, from = state.window.spring.current.coerceAtLeast(0.85f), initialVelocity = -0.9f)

        state.ghost.bringToFront()
        layoutFloatingChild(state.ghost, state.iconSize, state.iconSize)
        previewDrag(x, y)
        workspaceItems().firstOrNull { it.tag == state.key }?.alpha = activeDragSourceAlpha()
    }

    /** Directly pops one app out of a folder onto the nearest free Home cell (used by quick menu & tests). */
    internal fun extractFolderAppToWorkspace(folderId: String, key: String, preferredPage: Int = pager.currentPage): Boolean {
        val fIdx = controller.layout.items.indexOfFirst { it.id == folderId && it.kind == "folder" }
        if (fIdx < 0) return false
        val folder = controller.layout.items[fIdx]
        val keys = folder.target.split('\n').filter { it.isNotBlank() }.distinct()
        if (key !in keys) return false
        val remaining = keys.filter { it != key }
        controller.layout.items[fIdx] = folder.copy(target = remaining.joinToString("\n"))
        controller.dissolveSmallFolderInList(controller.layout.items, folderId)
        controller.layout.items.removeAll { it.id == key && it.kind == "app" }
        val appItem = HomeItem(key, "app", key)
        if (!controller.layout.add(appItem, preferredPage)) return false
        closeGlassSheet(true)
        lastLayout = null
        controller.persist()
        post {
            workspaceItems().firstOrNull { it.tag == key }?.let { landed ->
                landed.scaleX = 0.72f; landed.scaleY = 0.72f; landed.alpha = 0f
                landed.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(280L)
                    .setInterpolator(OvershootInterpolator(1.35f)).start()
            }
        }
        return true
    }

    private fun finishFolderItemDrag(commit: Boolean, dropX: Float, dropY: Float) {
        val state = activeFolderItemDrag ?: return
        activeFolderItemDrag = null
        parent?.requestDisallowInterceptTouchEvent(false)
        edgeDirection = 0; removeCallbacks(edgeScroll)

        if (!state.extracted) {
            // Released inside the open folder: glide ghost cleanly onto target slot cell!
            if (commit && state.reorderedInside) {
                controller.reorderFolder(state.folderId, state.window.liveKeys, persistNow = true)
            } else if (!commit && state.reorderedInside) {
                controller.layout.items.clear()
                controller.layout.items.addAll(state.baselineItems.map { it.copy() })
                lastLayout = null; rebuild()
            }
            val cell = state.sourceCell
            val hLoc = IntArray(2); val cLoc = IntArray(2)
            getLocationInWindow(hLoc); cell.getLocationInWindow(cLoc)
            val destX = if (cell.width > 0) (cLoc[0] - hLoc[0] + (cell.width - state.iconSize) * 0.5f) else state.ghost.translationX
            val destY = if (cell.height > 0) (cLoc[1] - hLoc[1] + dp(4).toFloat()) else state.ghost.translationY
            val showQuickMenu = commit && !state.moved && !state.reorderedInside && active
            var insideDone = false
            val finishInside = {
                if (!insideDone) {
                    insideDone = true
                    cell.alpha = 1f
                    removeView(state.ghost)
                    if (showQuickMenu && folderWindow?.item?.id == state.folderId) {
                        showFolderItemQuickActions(state.folderId, state.key)
                    }
                }
            }
            state.ghost.animate().cancel()
            state.ghost.animate()
                .translationX(destX).translationY(destY)
                .scaleX(1f).scaleY(1f).rotation(0f)
                .setDuration(190L)
                .setInterpolator(OvershootInterpolator(0.75f))
                .setListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { finishInside() }
                    override fun onAnimationCancel(animation: android.animation.Animator) { finishInside() }
                })
                .start()
            postDelayed({ finishInside() }, 320L)
            return
        }

        // Extracted onto workspace! Resolve drop or rollback cleanly.
        val session = dragSession
        if (commit && session != null) {
            previewDrag(dropX, dropY, dropping = true)
        }
        val groupedFolderId = if (commit) session?.groupedFolderId else null
        val groupedExisting = commit && (session?.groupedExisting == true)
        val absorbedKey = if (commit) session?.groupedAppKey else null

        clearFolderHover(false)
        if (!commit) {
            controller.layout.items.clear()
            controller.layout.items.addAll(state.baselineItems.map { it.copy() })
        } else {
            // Dissolve the original folder cleanly if only 0 or 1 app remained (unless we re-dropped right back inside it!).
            if (groupedFolderId != state.folderId) {
                controller.dissolveSmallFolderInList(controller.layout.items, state.folderId)
            }
            // Safety invariant: an extracted app not grouped into a folder can NEVER vanish from layout.
            if (groupedFolderId == null && controller.layout.items.none { it.id == state.key }) {
                val rescued = HomeItem(state.key, "app", state.key)
                if (!controller.layout.add(rescued, pager.currentPage)) {
                    rescued.page = controller.layout.pageCount.coerceAtMost(LauncherLayout.MAX_PAGES - 1)
                    rescued.cell = 0
                    controller.layout.items.add(rescued)
                }
            }
        }
        val placedItem = if (commit && groupedFolderId == null) {
            controller.layout.items.firstOrNull { it.id == state.key }
        } else null
        val movedToOtherPage = placedItem != null && !placedItem.inDock && placedItem.page != pager.currentPage

        dragId = null; dragSession = null; lastDragPoint = null; dragCommitted = false
        dragMovedFromOrigin = false; dragStartedOutsideEdit = false; dragOriginSlot = null; dragGrabOffset = null
        queuedDrop = null; queuedDragEnd = null
        lastLayout = null
        layoutRevision++; cellsDirty = true; prewarmDirty = true; jiggleParamsDirty = true
        controller.endWorkspaceEdit()
        if (commit) controller.persist() else rebuild()
        if (movedToOtherPage && placedItem != null) {
            ensurePages(controller.layout.pageCount)
            pager.showPage(placedItem.page, true)
            updateDots()
            notify("تم نقل التطبيق إلى الصفحة ${placedItem.page + 1}")
        }
        populateVisiblePages(); rebuildDock(); requestLayout(); invalidate()
        // Always ensure no workspace or dock tile remains stuck invisible after folder drag-out.
        val hiddenFolderId = folderWindow?.item?.id
        workspaceItems().forEach { v ->
            if (v.tag != hiddenFolderId) restoreItemVisibility(v)
        }

        if (!commit) {
            state.ghost.animate().cancel()
            removeView(state.ghost)
            return
        }

        if (groupedFolderId != null) {
            val destFolderView = workspaceItems().firstOrNull { it.tag == groupedFolderId }
            if (destFolderView != null && destFolderView.width > 0) {
                val hLoc = IntArray(2); val dLoc = IntArray(2)
                getLocationInWindow(hLoc); destFolderView.getLocationInWindow(dLoc)
                val tx = (dLoc[0] - hLoc[0] + (destFolderView.width - state.iconSize) * 0.5f)
                val ty = (dLoc[1] - hLoc[1] + dp(2).toFloat())
                var done = false
                val finishGroup = {
                    if (!done) {
                        done = true
                        removeView(state.ghost)
                        if (groupedExisting) {
                            playFolderAbsorbAnimation(groupedFolderId, absorbedKey, dropX to dropY)
                        } else {
                            setEditing(false)
                            controller.layout.items.firstOrNull { it.id == groupedFolderId }?.let { showFolder(it) }
                        }
                    }
                }
                state.ghost.animate().cancel()
                state.ghost.animate()
                    .translationX(tx).translationY(ty).scaleX(0.36f).scaleY(0.36f).alpha(0f).rotation(0f)
                    .setDuration(220L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
                    .setListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) { finishGroup() }
                        override fun onAnimationCancel(animation: android.animation.Animator) { finishGroup() }
                    })
                    .start()
                postDelayed({ finishGroup() }, 360L)
            } else {
                removeView(state.ghost)
            }
            return
        }

        // Land floating ghost smoothly onto the placed Home / Dock tile; guaranteed reveal on end, cancel or timeout.
        var landedDone = false
        val revealLanded = {
            if (!landedDone) {
                landedDone = true
                workspaceItems().firstOrNull { it.tag == state.key }?.let { restoreItemVisibility(it) }
                removeView(state.ghost)
            }
        }
        if (movedToOtherPage) {
            state.ghost.animate().cancel()
            state.ghost.animate().scaleX(0.72f).scaleY(0.72f).alpha(0f).setDuration(180L)
                .setListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { revealLanded() }
                    override fun onAnimationCancel(animation: android.animation.Animator) { revealLanded() }
                }).start()
            postDelayed({ revealLanded() }, 320L)
            return
        }
        val landedView = workspaceItems().firstOrNull { it.tag == state.key }
        if (landedView != null && width > 0 && height > 0) {
            landedView.alpha = 0f
            post {
                if (landedDone) return@post
                val live = workspaceItems().firstOrNull { it.tag == state.key }
                if (live == null || live.width <= 0 || live.height <= 0) {
                    revealLanded()
                    return@post
                }
                val hLoc = IntArray(2); val dLoc = IntArray(2)
                getLocationInWindow(hLoc); live.getLocationInWindow(dLoc)
                val destX = (dLoc[0] - hLoc[0] + (live.width - state.iconSize) * 0.5f)
                val destY = (dLoc[1] - hLoc[1]).toFloat()
                layoutFloatingChild(state.ghost, state.iconSize, state.iconSize)
                state.ghost.bringToFront()
                state.ghost.animate().cancel()
                state.ghost.animate()
                    .translationX(destX).translationY(destY)
                    .scaleX(1f).scaleY(1f).rotation(0f)
                    .setDuration(220L)
                    .setInterpolator(OvershootInterpolator(0.85f))
                    .setListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) { revealLanded() }
                        override fun onAnimationCancel(animation: android.animation.Animator) { revealLanded() }
                    })
                    .start()
            }
            postDelayed({ revealLanded() }, 380L)
        } else {
            revealLanded()
        }
    }

    /** Compact Liquid Glass quick actions when long-pressing an app inside a folder without dragging. */
    private fun showFolderItemQuickActions(folderId: String, key: String) {
        val label = controller.apps.find { it.key == key }?.label ?: "التطبيق"
        val body = openGlassSheet(label, onBack = null, maxHeightFraction = 0.44f)
        body.addView(TextView(context).apply {
            text = "اسحب الأيقونة خارج المجلد مباشرةً أو اختر إجراءً"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.argb(175, 255, 255, 255))
            setPadding(dp(4), dp(2), dp(4), dp(10))
        }, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))
        body.addView(SettingsGlassSectionCard(context, backdrop, perf, shell, padHdp = 12f, padVdp = 6f).apply {
            layoutDirection = LAYOUT_DIRECTION_RTL
            addView(settingsActionRow(MenuGlyph.ARRANGE, 0xFF38BDF8.toInt(), "إخراج إلى الشاشة الرئيسية") {
                extractFolderAppToWorkspace(folderId, key, pager.currentPage)
            })
            addView(settingsHairline(indented = true))
            addView(settingsActionRow(MenuGlyph.PALETTE, 0xFFF472B6.toInt(), "لون الأيقونة") {
                showSingleIconColorMenu(key, label)
            })
            addView(settingsHairline(indented = true))
            addView(settingsActionRow(MenuGlyph.INFO, 0xFFA78BFA.toInt(), "معلومات التطبيق") {
                closeGlassSheet(true); controller.appInfo(key)
            })
        }, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))
    }

    private fun cancelFolderItemDrag() {
        val state = activeFolderItemDrag ?: return
        finishFolderItemDrag(commit = false, dropX = state.lastX, dropY = state.lastY)
    }
    private fun folderTitle(item:HomeItem,keys:List<String>):String {
        if(item.customTitle.isNotBlank()) return item.customTitle.trim()
        if(keys.size<2) return "مجلد زجاجي"
        val first=controller.apps.find { it.key==keys.first() }?.label ?: return "مجلد زجاجي"
        return if(keys.size==2) "$first و${controller.apps.find { it.key==keys[1] }?.label ?: "تطبيق"}" else "$first +${keys.size-1}"
    }
    private fun showWidgetGallery() = showWidgetGallery(isBack = false)
    private fun showWidgetGallery(isBack: Boolean) {
        // Warm installed AppWidget metadata off the UI thread so opening phone widgets is instant.
        controller.prefetchWidgetProviders()
        val body=openGlassSheet("ويدجت OClock", onBack = { showHomeMenu(isBack = true) }, maxHeightFraction = 0.84f, isBack = isBack)
        body.addView(TextView(context).apply {
            text="ويدجت بسائل زجاجي — اضغط لإضافته ثم غيّر مقاسه بحرّية على الشاشة"
            setTextSize(TypedValue.COMPLEX_UNIT_SP,12f)
            setTextColor(Color.argb(175,255,255,255))
            setPadding(dp(4),dp(2),dp(4),dp(6))
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
        val scroll=ScrollView(context).apply { isVerticalScrollBarEnabled=false }
        val list=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; layoutDirection=LAYOUT_DIRECTION_RTL }

        // Prominent top shortcut straight into visual installed-app widgets gallery.
        list.addView(SettingsGlassSectionCard(context,backdrop,perf,shell,padHdp=12f,padVdp=6f).apply {
            layoutDirection=LAYOUT_DIRECTION_RTL
            addView(settingsActionRow(MenuGlyph.WIDGET, 0xFF38BDF8.toInt(), "ويدجت التطبيقات المثبّتة", "معاينة حيّة") {
                controller.chooseWidget()
            })
            addView(settingsHairline(indented=true))
            addView(settingsActionRow(MenuGlyph.APPS, 0xFF34D399.toInt(), "إضافة تطبيق من المكتبة") {
                closeGlassSheet(); showSearch()
            })
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT).apply { bottomMargin=dp(10) })

        val sections = listOf(
            "featured" to "الصور والخط المزخرف",
            "islamic" to "آيات وأحاديث وأذكار وهجري",
            "core" to "ويدجت أساسية"
        )
        sections.forEach { (catKey, sectionTitle) ->
            list.addView(settingsSectionHeader(sectionTitle))
            HomeWidgetsContent.CATALOG.filter { it.category == catKey }.forEach { meta ->
                val kind = meta.kind
                val label = meta.title
                val isWide = meta.defaultSpanX >= 4
                val card=SettingsGlassSectionCard(context,backdrop,perf,shell,padHdp=10f,padVdp=10f).apply {
                    tag = "builtinGalleryCard:$kind"
                    orientation=if (isWide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    gravity=Gravity.CENTER_VERTICAL
                    layoutDirection=LAYOUT_DIRECTION_RTL
                    isClickable=true; isFocusable=true
                }
                val preview=HomeSurfaceFrame(context,20f,matte=true)
                preview.addView(HomeBuiltinView(context,kind,music).apply {
                    ink=Color.WHITE
                    importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO
                },LayoutParams(-1,-1))
                val addAction = {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    closeGlassSheet()
                    val created = controller.addBuiltin(kind,pager.currentPage)
                    if (created != null && kind == "photo") {
                        controller.pickWidgetPhoto(created.id)
                    }
                }
                if (isWide) {
                    val pvH = if (kind == "year") dp(64) else dp(104)
                    card.addView(preview,LinearLayout.LayoutParams(-1,pvH).apply { bottomMargin=dp(8) })
                    val row=LinearLayout(context).apply {
                        orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL; layoutDirection=LAYOUT_DIRECTION_RTL
                    }
                    val txt=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
                    txt.addView(glassText(label,14.5f,true))
                    txt.addView(TextView(context).apply {
                        text=meta.subtitle; setTextSize(TypedValue.COMPLEX_UNIT_SP,11.2f)
                        setTextColor(Color.argb(165,255,255,255))
                    })
                    row.addView(txt,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f).apply { marginEnd=dp(8) })
                    row.addView(
                        SettingsGlassPill(context,backdrop,perf,shell,"＋  إضافة",isAccent=true,minWidthDp=82f) { addAction() },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,dp(34))
                    )
                    card.addView(row,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
                } else {
                    card.addView(preview,LinearLayout.LayoutParams(dp(120),dp(106)))
                    val info=LinearLayout(context).apply {
                        orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER_VERTICAL
                        setPadding(dp(12),0,dp(12),0)
                    }
                    info.addView(glassText(label,14.5f,true).apply { maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END })
                    info.addView(TextView(context).apply {
                        text=meta.subtitle; setTextSize(TypedValue.COMPLEX_UNIT_SP,11.2f)
                        setTextColor(Color.argb(165,255,255,255)); maxLines=2
                    },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT).apply { topMargin=dp(2); bottomMargin=dp(8) })
                    info.addView(
                        SettingsGlassPill(context,backdrop,perf,shell,"＋  إضافة",isAccent=true,minWidthDp=82f) { addAction() },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,dp(34))
                    )
                    card.addView(info,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
                }
                card.setOnClickListener { addAction() }
                list.addView(card,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT).apply { bottomMargin=dp(10) })
            }
        }
        scroll.addView(list); body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
    }

    /**
     * Fast visual AppWidget gallery:
     * pre-resolves provider labels off the UI thread with memory caching, renders groups in tiny
     * progressive batches, and lazily binds only viewport-visible previews on a parallel pool.
     * Previews stay clean without white inner shadow (the inner shadow is applied only once a
     * widget is placed on the Home screen via [ExternalWidgetGlassFrame]).
     */
    private fun showProviderGallery() {
        val body=openGlassSheet("ويدجت التطبيقات", onBack = { showWidgetGallery(isBack = true) }, maxHeightFraction = 0.86f)
        val owner=glassOverlay
        body.addView(TextView(context).apply {
            text="اضغط على أي معاينة للإضافة • غيّر المقاس بحرّية على الشاشة"
            setTextSize(TypedValue.COMPLEX_UNIT_SP,11.8f)
            setTextColor(Color.argb(175,255,255,255))
            setPadding(dp(4),dp(0),dp(4),dp(8))
        },LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))

        val searchBox=EditText(context).apply {
            tag="providerGallerySearch"
            hint="ابحث عن تطبيق أو ويدجت…"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.argb(128,255,255,255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP,13f)
            setSingleLine(true)
            layoutDirection=LAYOUT_DIRECTION_RTL
            gravity=Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(14),dp(8),dp(14),dp(8))
            background=android.graphics.drawable.GradientDrawable().apply {
                cornerRadius=15f*d
                setColor(Color.argb(54,255,255,255))
            }
        }
        body.addView(searchBox,LinearLayout.LayoutParams(-1,dp(40)).apply { bottomMargin=dp(8) })

        val status=TextView(context).apply {
            text="جارٍ التحميل…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP,12.5f)
            setTextColor(Color.argb(175,255,255,255))
            gravity=Gravity.CENTER
        }
        body.addView(status,LinearLayout.LayoutParams(-1,dp(32)))

        val scroll=ScrollView(context).apply { isVerticalScrollBarEnabled=false }
        val container=LinearLayout(context).apply {
            tag="providerGalleryList"
            orientation=LinearLayout.VERTICAL
            layoutDirection=LAYOUT_DIRECTION_RTL
        }
        scroll.addView(container)
        body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))

        class LazyPreviewSlot(val card: View, val bind: () -> Unit, var bound: Boolean = false)
        val lazySlots=ArrayList<LazyPreviewSlot>()
        var pendingBatch: Runnable? = null
        var pendingSearch: Runnable? = null

        fun isGalleryActive(): Boolean =
            glassOverlay===owner && activeSettingsSheet?.currentBody===body

        fun bindVisiblePreviews(forceCount: Int = 0) {
            if(!isGalleryActive() || lazySlots.isEmpty()) return
            val viewH=if(scroll.height>0) scroll.height else (height*0.65f).roundToInt().coerceAtLeast(dp(460))
            val minY=scroll.scrollY-dp(240)
            val maxY=scroll.scrollY+viewH+dp(380)
            var remainingForce=forceCount
            for(slot in lazySlots) {
                if(slot.bound) continue
                val top=slot.card.top
                val bottom=slot.card.bottom
                val laidOut=bottom>top
                val inViewport=if(laidOut) (bottom>=minY && top<=maxY) else (remainingForce>0)
                if(inViewport || remainingForce>0) {
                    slot.bound=true
                    if(remainingForce>0) remainingForce--
                    slot.bind()
                }
            }
        }
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> bindVisiblePreviews() }

        controller.loadWidgetProviderEntries { entries ->
            if(!isGalleryActive()) return@loadWidgetProviderEntries
            val locale=Locale.getDefault()

            fun buildGroupViews(pkg: String, items: List<WidgetProviderEntry>, gen: Int) {
                val appName=items.first().appLabel
                val header=LinearLayout(context).apply {
                    orientation=LinearLayout.HORIZONTAL
                    layoutDirection=LAYOUT_DIRECTION_RTL
                    gravity=Gravity.CENTER_VERTICAL
                    setPadding(dp(4),dp(10),dp(4),dp(6))
                }
                val appIconView=ImageView(context).apply { scaleType=ImageView.ScaleType.FIT_CENTER }
                header.addView(appIconView,LinearLayout.LayoutParams(dp(22),dp(22)).apply { marginEnd=dp(8) })
                controller.loadAppIcon(pkg, gen) { dr ->
                    if(glassOverlay===owner && controller.currentPreviewGeneration()==gen && dr!=null) {
                        appIconView.setImageDrawable(dr)
                    }
                }
                header.addView(glassText(appName,13.5f,true).apply {
                    maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END
                },LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
                header.addView(TextView(context).apply {
                    text="${items.size}"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP,11f)
                    setTextColor(Color.argb(165,255,255,255))
                    setPadding(dp(8),dp(2),dp(8),dp(2))
                    background=android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius=999f; setColor(Color.argb(40,255,255,255))
                    }
                })
                container.addView(header,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))

                items.forEach { entry ->
                    val info=entry.info
                    val isBar=entry.natSpanY==1 && entry.natSpanX>=3
                    val previewH=when {
                        isBar -> dp(72)
                        entry.natSpanY>=3 -> dp(142)
                        else -> dp(112)
                    }
                    // Lightweight translucent card without inner white shadow or per-card glass shaders.
                    val card=LinearLayout(context).apply {
                        tag="providerPreviewCard"
                        orientation=LinearLayout.VERTICAL
                        layoutDirection=LAYOUT_DIRECTION_RTL
                        isClickable=true; isFocusable=true
                        setPadding(dp(10),dp(10),dp(10),dp(10))
                        background=android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius=22f*d
                            setColor(Color.argb(34,255,255,255))
                        }
                    }
                    // Clean preview stage with NO white inner shadow (inner shadow is added only on Home).
                    val stage=FrameLayout(context).apply {
                        setPadding(dp(10),dp(8),dp(10),dp(8))
                        clipChildren=true; clipToPadding=true; clipToOutline=true
                        outlineProvider=object: ViewOutlineProvider() {
                            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0,0,v.width,v.height,16f*d) }
                        }
                        background=android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius=16f*d
                            setColor(Color.argb(26,255,255,255))
                        }
                    }
                    val previewHost=FrameLayout(context).apply {
                        tag="providerPreviewHost"
                        clipChildren=false; clipToPadding=false
                    }
                    val previewImg=ImageView(context).apply {
                        scaleType=ImageView.ScaleType.FIT_CENTER
                        adjustViewBounds=true
                    }
                    val cached=controller.cachedWidgetPreview(info)
                    if(cached!=null) {
                        previewImg.setImageDrawable(cached)
                    }
                    previewHost.addView(previewImg,LayoutParams(-1,-1,Gravity.CENTER))
                    stage.addView(previewHost,LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        if(isBar) dp(52) else LayoutParams.MATCH_PARENT,
                        Gravity.CENTER
                    ))

                    val open={
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        closeGlassSheet()
                        controller.beginWidget(info, pager.currentPage)
                    }
                    // Transparent click-catcher so interactive RemoteViews previews never steal the add tap.
                    stage.addView(View(context).apply { isClickable=true; setOnClickListener { open() } },LayoutParams(-1,-1))
                    card.addView(stage,LinearLayout.LayoutParams(-1,previewH).apply { bottomMargin=dp(8) })

                    if(cached==null) {
                        lazySlots.add(LazyPreviewSlot(card, {
                            if(glassOverlay!==owner || controller.currentPreviewGeneration()!=gen) return@LazyPreviewSlot
                            var inflatedLayout=false
                            if(android.os.Build.VERSION.SDK_INT>=31 && info.previewLayout!=0) {
                                val remoteView=runCatching {
                                    RemoteViews(info.provider.packageName,info.previewLayout).apply(context,previewHost)
                                }.getOrNull()
                                if(remoteView!=null) {
                                    previewHost.removeAllViews()
                                    previewHost.addView(remoteView,LayoutParams(-1,-1,Gravity.CENTER))
                                    inflatedLayout=true
                                }
                            }
                            if(!inflatedLayout) {
                                controller.loadWidgetPreview(info) { dr ->
                                    if(glassOverlay===owner && controller.currentPreviewGeneration()==gen) {
                                        if(dr!=null) {
                                            previewImg.setImageDrawable(dr)
                                            previewImg.alpha=0f
                                            previewImg.animate().alpha(1f).setDuration(140L).start()
                                        } else {
                                            controller.loadAppIcon(pkg, gen) { fallbackIcon ->
                                                if(glassOverlay===owner && controller.currentPreviewGeneration()==gen && previewImg.drawable==null && fallbackIcon!=null) {
                                                    previewImg.setImageDrawable(fallbackIcon)
                                                    previewImg.alpha=0.82f
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }))
                    }

                    val footer=LinearLayout(context).apply {
                        orientation=LinearLayout.HORIZONTAL
                        layoutDirection=LAYOUT_DIRECTION_RTL
                        gravity=Gravity.CENTER_VERTICAL
                    }
                    val infoCol=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
                    infoCol.addView(glassText(entry.widgetLabel,13.5f,true).apply {
                        maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END
                    })
                    infoCol.addView(TextView(context).apply {
                        text=if(entry.description.isNotEmpty()) entry.description else "مقاس حر • عدّله بعد الإضافة"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP,11f)
                        setTextColor(Color.argb(158,255,255,255))
                        maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END
                    })
                    footer.addView(infoCol,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f).apply { marginEnd=dp(8) })
                    footer.addView(TextView(context).apply {
                        text="＋  إضافة"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP,12.2f)
                        typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        gravity=Gravity.CENTER
                        minWidth=dp(76)
                        setPadding(dp(12),0,dp(12),0)
                        background=android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius=999f
                            setColor(0xD90A84FF.toInt())
                        }
                        setOnClickListener { open() }
                    },LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,dp(32)))
                    card.addView(footer,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT))
                    card.setOnClickListener { open() }
                    container.addView(card,LinearLayout.LayoutParams(-1,LayoutParams.WRAP_CONTENT).apply { bottomMargin=dp(8) })
                }
            }

            fun renderGroups(query:String) {
                pendingBatch?.let { removeCallbacks(it) }; pendingBatch=null
                val gen=controller.cancelWidgetPreviewLoads()
                lazySlots.clear()
                container.removeAllViews()
                scroll.scrollTo(0,0)

                val q=query.trim().lowercase(locale)
                val filtered=if(q.isEmpty()) entries else entries.filter { e ->
                    e.widgetLabel.lowercase(locale).contains(q) || e.appLabel.lowercase(locale).contains(q)
                }
                if(filtered.isEmpty()) {
                    status.visibility=VISIBLE
                    status.text=if(entries.isEmpty()) "لا توجد ويدجت متاحة على هذا الجهاز" else "لا توجد نتائج مطابقة لـ «$query»"
                    return
                }
                status.visibility=GONE
                val groups=filtered.groupBy { it.packageName }.entries.toList()
                var cursor=0

                fun appendBatch(count: Int, isFirst: Boolean) {
                    if(glassOverlay!==owner || controller.currentPreviewGeneration()!=gen) return
                    val end=(cursor+count).coerceAtMost(groups.size)
                    while(cursor<end) {
                        val (pkg, items)=groups[cursor++]
                        buildGroupViews(pkg, items, gen)
                    }
                    if(isFirst) {
                        bindVisiblePreviews(forceCount=6)
                        post { if(glassOverlay===owner && controller.currentPreviewGeneration()==gen) bindVisiblePreviews() }
                    }
                    if(cursor<groups.size) {
                        val next=Runnable { appendBatch(8, false) }
                        pendingBatch=next
                        post(next)
                    } else {
                        pendingBatch=null
                    }
                }
                appendBatch(6, true)
            }

            renderGroups("")
            searchBox.addTextChangedListener(object: TextWatcher {
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {}
                override fun afterTextChanged(s:Editable?) {
                    pendingSearch?.let { removeCallbacks(it) }
                    val q=s?.toString().orEmpty()
                    val task=Runnable { if(isGalleryActive()) renderGroups(q) }
                    pendingSearch=task
                    postDelayed(task, if(q.isEmpty()) 0L else 90L)
                }
            })
            requestLayout()
        }
    }
    /**
     * Full-screen pure normal Gaussian blur backdrop for iOS 26/27 Spotlight search.
     * Samples the already-prewarmed `backdrop.blurredShader` (0.0ms frame-0 cost, ZERO
     * Liquid Glass lens warping, ZERO synchronous snapshot freeze) overlaid with a refined
     * vertical atmospheric scrim so white text & hairlines stay crisp on any wallpaper.
     */
    private inner class SearchBlurBackdropView(context: Context) : View(context) {
        private val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(192, 12, 15, 24)
        }
        private val wallMatrix = android.graphics.Matrix()
        private val loc = IntArray(2)
        private val shellLoc = IntArray(2)
        private var lastScrimH = -1

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (h > 0 && h != lastScrimH) {
                lastScrimH = h
                scrimPaint.shader = android.graphics.LinearGradient(
                    0f, 0f, 0f, h.toFloat(),
                    intArrayOf(
                        Color.argb(96, 11, 14, 23),
                        Color.argb(122, 9, 12, 20),
                        Color.argb(162, 7, 9, 16)
                    ),
                    floatArrayOf(0f, 0.52f, 1f),
                    android.graphics.Shader.TileMode.CLAMP
                )
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val blurredShader = backdrop.blurredShader
            val blurredBmp = backdrop.blurredBitmap?.takeIf { !it.isRecycled }
            var drewBlur = false
            if (blurredShader != null && canvas.isHardwareAccelerated) {
                blurPaint.shader = blurredShader
                if (width == shell.width && height == shell.height && translationX == 0f && translationY == 0f) {
                    canvas.drawRect(0f, 0f, w, h, blurPaint)
                } else {
                    getLocationInWindow(loc)
                    shell.getLocationInWindow(shellLoc)
                    val ox = (loc[0] - shellLoc[0]).toFloat()
                    val oy = (loc[1] - shellLoc[1]).toFloat()
                    canvas.save()
                    canvas.translate(-ox, -oy)
                    canvas.drawRect(ox, oy, ox + w, oy + h, blurPaint)
                    canvas.restore()
                }
                blurPaint.shader = null
                drewBlur = true
            } else if (blurredBmp != null) {
                val bw = maxOf(1f, blurredBmp.width.toFloat())
                val bh = maxOf(1f, blurredBmp.height.toFloat())
                val sc = maxOf(w / bw, h / bh)
                wallMatrix.reset()
                wallMatrix.setScale(sc, sc)
                wallMatrix.postTranslate((w - bw * sc) * 0.5f, (h - bh * sc) * 0.5f)
                canvas.drawBitmap(blurredBmp, wallMatrix, blurPaint)
                drewBlur = true
            }
            if (drewBlur) {
                if (lastScrimH != height && height > 0) onSizeChanged(width, height, width, height)
                canvas.drawRect(0f, 0f, w, h, scrimPaint)
            } else {
                canvas.drawRect(0f, 0f, w, h, fallbackPaint)
            }
        }
    }

    /** Fluid iOS-style deceleration curve used across Spotlight open/dismiss choreography. */
    private val spotlightEaseOut = android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val spotlightEaseInOut = android.view.animation.PathInterpolator(0.32f, 0f, 0.20f, 1f)
    /** Unhurried silky deceleration curve for airy Spotlight blur, fade & workspace depth glides. */
    private val spotlightSoftEase = android.view.animation.PathInterpolator(0.20f, 0.72f, 0.24f, 1f)
    /** Soft cushioned exit curve so Spotlight settles away smoothly instead of snapping shut. */
    private val spotlightCloseEase = android.view.animation.PathInterpolator(0.34f, 0.06f, 0.22f, 1f)
    /** Gentle symmetric breathing alpha curve for capsule cross-morphs without sudden flashes. */
    private val spotlightFadeEase = android.view.animation.PathInterpolator(0.25f, 0.10f, 0.25f, 1f)

    private fun startSearchSpring(
        target: View,
        property: FloatPropertyCompat<View>,
        finalValue: Float,
        stiffness: Float,
        damping: Float,
        startVelocity: Float = 0f
    ): SpringAnimation = springFor(target, property, stiffness, damping).apply {
        if (startVelocity != 0f) setStartVelocity(startVelocity)
        addEndListener { _, _, _, _ ->
            activeSearchSprings.remove(this)
            searchSpringTargets.remove(this)
        }
        activeSearchSprings.add(this)
        searchSpringTargets[this] = target
        animateToFinalPosition(finalValue)
    }

    /**
     * Computes exact parent-relative `[dx, dy, scaleX, scaleY]` mapping the Spotlight bottom search
     * pill directly onto the Home screen [searchButton] so tapping/closing flows as ONE continuous
     * elastic morphing capsule (zero JNI `getLocationInWindow` calls).
     */
    private fun computeSearchPillMorphDelta(
        pill: View,
        dockRow: View,
        includeDockTranslation: Boolean = false
    ): FloatArray {
        val sbW = searchButton.width.toFloat()
        val sbH = searchButton.height.toFloat()
        val pW = pill.width.toFloat()
        val pH = pill.height.toFloat()
        if (sbW <= 1f || sbH <= 1f || pW <= 1f || pH <= 1f) {
            return floatArrayOf(0f, -dp(56).toFloat(), 0.54f, 0.76f)
        }
        val sbCx = (searchButton.left + searchButton.right) * 0.5f
        val sbCy = (searchButton.top + searchButton.bottom) * 0.5f
        val dockTy = if (includeDockTranslation) dockRow.translationY else 0f
        val pCx = dockRow.left + (pill.left + pill.right) * 0.5f
        val pCy = dockRow.top + dockTy + (pill.top + pill.bottom) * 0.5f
        val dx = (sbCx - pCx).coerceIn(-dp(220).toFloat(), dp(220).toFloat())
        // v1.9.98: the field row now sits ABOVE the idle pill, so the vertical morph is
        // positive and much longer — the old 480 dp ceiling flattened it to a constant.
        val dy = (sbCy - pCy).coerceIn(-dp(280).toFloat(), dp(820).toFloat())
        val sx = (sbW / pW).coerceIn(0.32f, 0.88f)
        val sy = (sbH / pH).coerceIn(0.60f, 0.96f)
        return floatArrayOf(dx, dy, sx, sy)
    }

    private var workspaceHiddenForSearch = false
    private var prevDotsVisibilityForSearch = VISIBLE

    private fun hideWorkspaceBehindSearch() {
        if (workspaceHiddenForSearch || searchOverlay == null) return
        workspaceHiddenForSearch = true
        prevDotsVisibilityForSearch = dots.visibility
        pager.visibility = INVISIBLE
        dock.visibility = INVISIBLE
        dots.visibility = INVISIBLE
    }

    private fun restoreWorkspaceVisibilityAfterSearch() {
        if (!workspaceHiddenForSearch) return
        workspaceHiddenForSearch = false
        pager.visibility = VISIBLE
        dock.visibility = VISIBLE
        dots.visibility = prevDotsVisibilityForSearch
    }

    private fun setSearchPullDepth(fraction: Float, animated: Boolean = false, updatePullVeil: Boolean = false) {
        val f = fraction.coerceIn(0f, 1f)
        if (f < 0.99f) restoreWorkspaceVisibilityAfterSearch()
        val wsScale = 1f - 0.065f * f
        val dkScale = 1f - 0.050f * f
        val wsShiftY = dp(18) * f
        val wsAlpha = (1f - 0.92f * f).coerceIn(0f, 1f)
        val dotsAlpha = (1f - 1.15f * f).coerceIn(0f, 1f)
        if (animated) {
            val dur = if (f > 0.01f) 460L else 440L
            val interp = spotlightSoftEase
            pager.animate().cancel(); dock.animate().cancel(); dots.animate().cancel()
            pager.animate().scaleX(wsScale).scaleY(wsScale).translationY(wsShiftY).alpha(wsAlpha)
                .setDuration(dur).setInterpolator(interp).start()
            dock.animate().scaleX(dkScale).scaleY(dkScale).translationY(wsShiftY * 0.68f).alpha(wsAlpha)
                .setDuration(dur).setInterpolator(interp).start()
            dots.animate().alpha(dotsAlpha)
                .setDuration((dur * 0.78f).roundToInt().toLong()).setInterpolator(interp).start()
        } else {
            pager.animate().cancel(); dock.animate().cancel(); dots.animate().cancel()
            pager.scaleX = wsScale; pager.scaleY = wsScale; pager.translationY = wsShiftY; pager.alpha = wsAlpha
            dock.scaleX = dkScale; dock.scaleY = dkScale; dock.translationY = wsShiftY * 0.68f; dock.alpha = wsAlpha
            dots.alpha = dotsAlpha
        }
        if (updatePullVeil) {
            pullBlurScrim.animate().cancel()
            val veilAlpha = (f * 0.92f).coerceIn(0f, 0.78f)
            if (animated) {
                if (veilAlpha <= 0.005f) {
                    if (pullBlurScrim.visibility == VISIBLE) {
                        pullBlurScrim.animate().alpha(0f).setDuration(350L)
                            .setInterpolator(spotlightSoftEase)
                            .withEndAction {
                                if (pullGesture.state == HomePullSearchGesture.State.IDLE) {
                                    pullBlurScrim.visibility = GONE
                                    pullBlurScrim.alpha = 0f
                                }
                            }.start()
                    }
                } else {
                    if (pullBlurScrim.visibility != VISIBLE) {
                        pullBlurScrim.visibility = VISIBLE
                        requestLayout()
                    }
                    pullBlurScrim.animate().alpha(veilAlpha).setDuration(320L).setInterpolator(spotlightSoftEase).start()
                }
            } else {
                if (veilAlpha <= 0.005f) {
                    pullBlurScrim.alpha = 0f
                    pullBlurScrim.visibility = GONE
                } else {
                    if (pullBlurScrim.visibility != VISIBLE) {
                        pullBlurScrim.visibility = VISIBLE
                        if (width > 0 && height > 0) {
                            pullBlurScrim.measure(
                                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
                            )
                            pullBlurScrim.layout(0, 0, width, height)
                        }
                    }
                    pullBlurScrim.alpha = veilAlpha
                    pullBlurScrim.invalidate()
                }
            }
        }
        onBannerBackdropDirty?.invoke(animated)
    }
    /** Builds an app label with matched query characters softly tinted in luminous sky-blue. */
    private fun highlightSearchMatch(label: String, query: String): CharSequence {
        val trimmed=query.trim()
        if(trimmed.isEmpty()) return label
        val idx=label.indexOf(trimmed,ignoreCase=true)
        if(idx<0) return label
        return android.text.SpannableString(label).apply {
            setSpan(
                android.text.style.ForegroundColorSpan(0xFF7DD3FC.toInt()),
                idx,(idx+trimmed.length).coerceAtMost(label.length),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }
    private fun showSearch() {
        openSearchSheet(fromPull=false)
    }
    /**
     * Lightweight pure normal-blur frosted capsule (NO Liquid Glass lens distortion, NO closed
     * outline stroke) finished with our fading directional white inner shadow (`HomeInnerLight`).
     */
    private fun createSpotlightFrostCapsule(
        cornerDp: Float,
        bg: android.graphics.drawable.GradientDrawable,
        innerShadowAlpha: () -> Int = { 210 }
    ): FrameLayout {
        val blurP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val rimP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val rimRect = android.graphics.RectF()
        val rimShader: Any? = if (android.os.Build.VERSION.SDK_INT >= 33) HomeInnerLight.createGpuShader() else null
        var rimFallbackBmp: Bitmap? = null
        val cLoc = IntArray(2)
        val sLoc = IntArray(2)
        return object : FrameLayout(context) {
            init {
                setWillNotDraw(false)
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: Outline) {
                        val r = if (cornerDp >= 500f) minOf(v.width, v.height) * 0.5f else cornerDp * d
                        outline.setRoundRect(0, 0, v.width, v.height, r)
                    }
                }
            }
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                rimRect.set(0f, 0f, w.toFloat(), h.toFloat())
                rimFallbackBmp = null
            }
            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat(); val h = height.toFloat()
                if (w > 1f && h > 1f && canvas.isHardwareAccelerated) {
                    val blurred = backdrop.blurredShader
                    if (blurred != null) {
                        getLocationInWindow(cLoc)
                        shell.getLocationInWindow(sLoc)
                        val ox = (cLoc[0] - sLoc[0]).toFloat()
                        val oy = (cLoc[1] - sLoc[1]).toFloat()
                        blurP.shader = blurred
                        canvas.save()
                        canvas.translate(-ox, -oy)
                        canvas.drawRect(ox, oy, ox + w, oy + h, blurP)
                        canvas.restore()
                        blurP.shader = null
                    }
                }
                bg.setBounds(0, 0, width, height)
                bg.draw(canvas)
                super.onDraw(canvas)
                val alpha = innerShadowAlpha().coerceIn(0, 255)
                if (width > 1 && height > 1 && alpha > 0) {
                    val r = if (cornerDp >= 500f) minOf(w, h) * 0.5f else cornerDp * d
                    rimRect.set(0f, 0f, w, h)
                    val drewGpu = if (android.os.Build.VERSION.SDK_INT >= 33) {
                        HomeInnerLight.drawWithShader(
                            canvas, rimRect, r, d, rimP, alpha,
                            rimShader as? android.graphics.RuntimeShader
                        )
                    } else false
                    if (!drewGpu) {
                        val bmp = rimFallbackBmp ?: HomeInnerLight.bitmap(width, height, r, d).also { rimFallbackBmp = it }
                        if (bmp != null && !bmp.isRecycled) {
                            rimP.alpha = alpha
                            canvas.drawBitmap(bmp, 0f, 0f, rimP)
                            rimP.alpha = 255
                        }
                    }
                }
            }
        }
    }

    /**
     * Ultra-lightweight icon binder for scrollable Spotlight app rows: avoids constructing
     * per-row [HomeSurfaceFrame] matte/inner-light bitmaps and avoids cloning drawables via
     * `constantState.newDrawable().mutate()` for every single installed app during open.
     */
    private fun applySearchRowIcon(
        app: LaunchableApp,
        image: ImageView,
        tileBg: android.graphics.drawable.GradientDrawable,
        padDp: Int = 5
    ) {
        val style = controller.resolvedIconStyle(app.key)
        val fillColor = when {
            style.tileColor != 0 -> style.tileColor
            style.useMatteTile -> Color.argb(214, 24, 27, 34)
            else -> Color.TRANSPARENT
        }
        tileBg.setColor(fillColor)
        val glyph = if (style.useMonochromeGlyph) app.icon else app.colorIcon
        val newFilter = HomeIconTint.glyphFilterFor(style)
        if (image.tag !== glyph) {
            val dToUse = if (newFilter != null) {
                glyph?.constantState?.newDrawable()?.mutate() ?: glyph
            } else {
                glyph
            }
            image.setImageDrawable(dToUse)
            image.tag = glyph
        }
        val pad = if (style.useMatteTile) dp(padDp) else 0
        if (image.paddingLeft != pad || image.paddingTop != pad) {
            image.setPadding(pad, pad, pad, pad)
        }
        if (image.colorFilter != newFilter) {
            image.colorFilter = newFilter
        }
    }

    private fun cancelPendingSearchWork() {
        pendingSearchRefresh?.let { removeCallbacks(it) }
        pendingSearchRefresh = null
        pendingSearchIme?.let { removeCallbacks(it) }
        pendingSearchIme = null
        pendingSearchCloseBtnAnim?.let { removeCallbacks(it) }
        pendingSearchCloseBtnAnim = null
    }

    private fun currentSearchStyleSig(): Int {
        var h = controller.iconMode.ordinal
        h = 31 * h + controller.iconGlyphColor
        h = 31 * h + controller.iconTileColor
        h = 31 * h + controller.iconOverrides.hashCode()
        return h
    }

    private class IndexedSearchApp(val app: LaunchableApp, val labelKey: String, val pkgKey: String)

    private class SearchRowHolder(
        val root: LinearLayout,
        val pressBg: android.graphics.drawable.GradientDrawable,
        val iconImg: ImageView,
        val iconBg: android.graphics.drawable.GradientDrawable,
        val titleTv: TextView,
        val subTv: TextView
    ) {
        var boundApp: LaunchableApp? = null
        var boundQuery: String = ""
        var boundStyleSig: Int = Int.MIN_VALUE
    }

    private class TopHitHolder(
        val root: FrameLayout,
        val iconImg: ImageView,
        val iconBg: android.graphics.drawable.GradientDrawable,
        val titleTv: TextView,
        val subTv: TextView
    ) {
        var boundApp: LaunchableApp? = null
    }

    private class SuggestionSlotHolder(
        val root: LinearLayout,
        val iconImg: ImageView,
        val iconBg: android.graphics.drawable.GradientDrawable,
        val titleTv: TextView
    ) {
        var boundApp: LaunchableApp? = null
    }

    /**
     * True zero-allocation virtualized Spotlight list container (`tag="searchResultsContainer"`).
     * Keeps only the ~12–16 rows overlapping the viewport + 2-row overscan attached regardless of
     * how many apps are installed, eliminating background batch inflation and O(N²) ScrollView
     * relayout spikes during open and scroll. Dividers and the "المزيد من التطبيقات" section
     * header are drawn directly in [dispatchDraw] with zero extra View children.
     */
    private inner class SpotlightVirtualListView(
        context: Context,
        private val topHitHolder: TopHitHolder,
        private val bindTopHit: (LaunchableApp, String) -> Unit,
        private val onLaunchApp: (LaunchableApp) -> Unit,
        private val onAppInfo: (LaunchableApp) -> Unit
    ) : ViewGroup(context) {
        private val rowH = dp(58)
        private val topHitH = dp(90)
        private val moreHeaderH = dp(38)
        private val padTop = dp(2)
        private val padBot = dp(6)
        private val overscanPx = rowH * 2
        private val insetDivEndPx = dp(56).toFloat()
        private val headerPadEndPx = dp(4).toFloat()

        private val divPaint = Paint().apply {
            color = Color.argb(32, 255, 255, 255)
            strokeWidth = maxOf(1f, 0.55f * d)
        }
        private val headerLinePaint = Paint().apply {
            color = Color.argb(42, 255, 255, 255)
            strokeWidth = maxOf(1f, 0.6f * d)
        }
        private val headerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(214, 255, 255, 255)
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
            typeface = tfSearchBold
            textAlign = Paint.Align.RIGHT
        }

        private val activeRegular = HashMap<Int, SearchRowHolder>(24)
        private val recycledPool = ArrayDeque<SearchRowHolder>(24)
        private val removeScratch = ArrayList<Int>(16)
        private val sharedRowLp = LayoutParams(LayoutParams.MATCH_PARENT, rowH)
        private val sharedTopHitLp = LayoutParams(LayoutParams.MATCH_PARENT, topHitH)

        private var items: List<LaunchableApp> = emptyList()
        private var query: String = ""
        private var queryTrimmed: String = ""
        private var hasQuery: Boolean = false
        private var styleSig: Int = currentSearchStyleSig()
        private var mountedFirst: Int = -1
        private var mountedLast: Int = -1
        private var lastSyncWidth: Int = -1
        private var cachedTotalH: Int = 0
        var lastScrollY: Int = 0
        var lastViewportH: Int = 0

        init {
            tag="searchResultsContainer"
            layoutDirection = LAYOUT_DIRECTION_RTL
            clipChildren = false
            clipToPadding = false
            background = null
        }

        private fun computeTotalHeight(): Int {
            val n = items.size
            if (n == 0) return 0
            if (!hasQuery) return padTop + n * rowH + padBot
            if (n == 1) return padTop + topHitH + padBot
            return padTop + topHitH + moreHeaderH + (n - 1) * rowH + padBot
        }

        private fun itemTop(index: Int): Int {
            if (!hasQuery) return padTop + index * rowH
            if (index == 0) return padTop
            return padTop + topHitH + moreHeaderH + (index - 1) * rowH
        }

        private fun itemHeight(index: Int): Int = if (hasQuery && index == 0) topHitH else rowH

        private fun createRowHolder(): SearchRowHolder {
            val pressBg = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 14f * d
                setColor(Color.TRANSPARENT)
            }
            val iconBg = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 10.5f * d
                setColor(Color.TRANSPARENT)
            }
            val iconImg = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = iconBg
            }
            val titleTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = tfSearchMedium
                setTextColor(Color.argb(245, 255, 255, 255))
                maxLines = 1
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.START
            }
            val subTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = tfSearchRegular
                setTextColor(Color.argb(145, 255, 255, 255))
                maxLines = 1
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.START
                visibility = GONE
            }
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                addView(titleTv, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))
                addView(subTv, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))
            }
            val arrowTv = TextView(context).apply {
                text = "↖"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(Color.argb(118, 255, 255, 255))
                gravity = Gravity.CENTER
            }
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                background = pressBg
                isClickable = true
                isFocusable = true
                setPadding(dp(4), dp(9), dp(4), dp(9))
                addView(iconImg, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(13) })
                addView(labels, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
                addView(arrowTv, LinearLayout.LayoutParams(dp(18), dp(18)))
            }
            val holder = SearchRowHolder(root, pressBg, iconImg, iconBg, titleTv, subTv)
            root.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> pressBg.setColor(Color.argb(28, 255, 255, 255))
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pressBg.setColor(Color.TRANSPARENT)
                }
                false
            }
            root.setOnClickListener {
                holder.boundApp?.let { onLaunchApp(it) }
            }
            root.setOnLongClickListener {
                holder.boundApp?.let { onAppInfo(it) }
                true
            }
            return holder
        }

        private fun bindRow(holder: SearchRowHolder, app: LaunchableApp) {
            if (holder.boundApp === app && holder.boundQuery == query && holder.boundStyleSig == styleSig) {
                return
            }
            holder.boundApp = app
            holder.boundQuery = query
            holder.boundStyleSig = styleSig
            holder.pressBg.setColor(Color.TRANSPARENT)
            holder.root.tag = "searchRow:${app.key}"
            applySearchRowIcon(app, holder.iconImg, holder.iconBg, padDp = 5)
            holder.titleTv.text = if (hasQuery) highlightSearchMatch(app.label, query) else app.label
            val pkg = app.component.packageName
            if (hasQuery && queryTrimmed.isNotEmpty() && pkg.contains(queryTrimmed, ignoreCase = true)) {
                holder.subTv.text = pkg
                if (holder.subTv.visibility != VISIBLE) holder.subTv.visibility = VISIBLE
            } else if (holder.subTv.visibility != GONE) {
                holder.subTv.visibility = GONE
            }
        }

        private fun layoutChildInPlace(child: View, index: Int, w: Int) {
            val h = itemHeight(index)
            val y = itemTop(index)
            child.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            )
            child.layout(0, y, w, y + h)
        }

        private fun visibleRange(scrollY: Int, viewportH: Int): IntRange {
            val n = items.size
            if (n == 0) return IntRange.EMPTY
            val effVh = if (viewportH > 0) viewportH else dp(760)
            val effTop = if (top > 0) top else if (hasQuery) dp(48) else dp(236)
            val relTop = (scrollY - effTop - overscanPx).coerceAtLeast(0)
            val relBot = (scrollY + effVh - effTop + overscanPx).coerceAtLeast(relTop + rowH)
            return if (!hasQuery) {
                val first = ((relTop - padTop).coerceAtLeast(0) / rowH).coerceIn(0, n - 1)
                val last = ((relBot - padTop).coerceAtLeast(0) / rowH).coerceIn(first, n - 1)
                first..last
            } else {
                val regStart = padTop + topHitH + moreHeaderH
                val first = if (relTop < regStart) 0 else (1 + (relTop - regStart) / rowH).coerceIn(0, n - 1)
                val last = if (relBot < regStart || n == 1) 0 else (1 + (relBot - regStart) / rowH).coerceIn(first, n - 1)
                first..last
            }
        }

        fun setData(
            newItems: List<LaunchableApp>,
            newQuery: String,
            newHasQuery: Boolean,
            newStyleSig: Int,
            scrollY: Int,
            viewportH: Int
        ) {
            if (newItems === items && newQuery == query && newHasQuery == hasQuery && newStyleSig == styleSig) {
                // Opening the cached Spotlight sheet often submits the exact same data again.
                // Keep the mounted rows intact and only reconcile the viewport if it actually moved.
                syncViewport(scrollY, viewportH)
                return
            }
            val prevTotalH = cachedTotalH
            items = newItems
            query = newQuery
            queryTrimmed = newQuery.trim()
            hasQuery = newHasQuery
            styleSig = newStyleSig
            cachedTotalH = computeTotalHeight()
            lastScrollY = scrollY
            lastViewportH = viewportH
            mountedFirst = -1
            mountedLast = -1
            syncViewport(scrollY, viewportH, forceRebind = true, forceLayout = width > 0)
            if (cachedTotalH != prevTotalH) {
                requestLayout()
            } else {
                invalidate()
            }
        }

        fun syncViewport(
            scrollY: Int,
            viewportH: Int,
            forceRebind: Boolean = false,
            forceLayout: Boolean = false
        ) {
            lastScrollY = scrollY
            lastViewportH = viewportH
            val n = items.size
            val w = width
            if (n == 0) {
                if (activeRegular.isNotEmpty() || topHitHolder.root.parent === this) {
                    for (h in activeRegular.values) {
                        removeViewInLayout(h.root)
                        recycledPool.addLast(h)
                    }
                    activeRegular.clear()
                    if (topHitHolder.root.parent === this) removeViewInLayout(topHitHolder.root)
                    mountedFirst = -1
                    mountedLast = -1
                    invalidate()
                }
                return
            }
            val range = visibleRange(scrollY, viewportH)
            if (!forceRebind && !forceLayout &&
                range.first == mountedFirst && range.last == mountedLast && lastSyncWidth == w
            ) {
                return
            }

            // 1) Recycle any regular rows outside the visible window (or index 0 when Top Hit is active).
            removeScratch.clear()
            for (idx in activeRegular.keys) {
                if (idx !in range || (hasQuery && idx == 0)) removeScratch.add(idx)
            }
            for (i in 0 until removeScratch.size) {
                val idx = removeScratch[i]
                val h = activeRegular.remove(idx) ?: continue
                removeViewInLayout(h.root)
                recycledPool.addLast(h)
            }

            // 2) Mount or detach the single reused Top Hit pill card at child index 0.
            val wantTopHit = hasQuery && 0 in range
            if (wantTopHit) {
                bindTopHit(items[0], query)
                if (topHitHolder.root.parent !== this) {
                    (topHitHolder.root.parent as? ViewGroup)?.removeView(topHitHolder.root)
                    addViewInLayout(topHitHolder.root, 0, sharedTopHitLp, true)
                }
                if (w > 0) layoutChildInPlace(topHitHolder.root, 0, w)
            } else if (topHitHolder.root.parent === this) {
                removeViewInLayout(topHitHolder.root)
            }

            // 3) Mount & layout visible regular rows in exact ascending visual order (zero requestLayout).
            var childSlot = if (wantTopHit) 1 else 0
            val regFirst = if (wantTopHit) maxOf(1, range.first) else range.first
            for (idx in regFirst..range.last) {
                val existing = activeRegular[idx]
                if (existing != null) {
                    if (forceRebind) bindRow(existing, items[idx])
                    if (w > 0 && (forceLayout || existing.root.top != itemTop(idx) || existing.root.width != w)) {
                        layoutChildInPlace(existing.root, idx, w)
                    }
                } else {
                    val holder = recycledPool.removeLastOrNull() ?: createRowHolder()
                    bindRow(holder, items[idx])
                    activeRegular[idx] = holder
                    addViewInLayout(holder.root, childSlot.coerceAtMost(childCount), sharedRowLp, true)
                    if (w > 0) layoutChildInPlace(holder.root, idx, w)
                }
                childSlot++
            }

            mountedFirst = range.first
            mountedLast = range.last
            lastSyncWidth = w
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(0)
            cachedTotalH = computeTotalHeight()
            setMeasuredDimension(w, cachedTotalH)
            if (w > 0) {
                if (topHitHolder.root.parent === this) {
                    topHitHolder.root.measure(
                        MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(topHitH, MeasureSpec.EXACTLY)
                    )
                }
                for (h in activeRegular.values) {
                    h.root.measure(
                        MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(rowH, MeasureSpec.EXACTLY)
                    )
                }
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            syncViewport(lastScrollY, lastViewportH, forceRebind = false, forceLayout = true)
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            val w = width.toFloat()
            if (w <= 1f || items.isEmpty()) return
            if (hasQuery && items.size > 1 && mountedFirst <= 1) {
                val headerBot = (padTop + topHitH + moreHeaderH).toFloat()
                canvas.drawText("المزيد من التطبيقات", w - headerPadEndPx, headerBot - dp(10).toFloat(), headerTextPaint)
                canvas.drawLine(0f, headerBot - 0.5f, w, headerBot - 0.5f, headerLinePaint)
            }
            val divRight = (w - insetDivEndPx).coerceAtLeast(0f)
            if (divRight > 0f && mountedFirst >= 0) {
                val lastIdx = items.lastIndex
                val startIdx = if (hasQuery && mountedFirst == 0) 1 else mountedFirst
                for (idx in startIdx..minOf(mountedLast, lastIdx - 1)) {
                    val y = (itemTop(idx) + rowH).toFloat() - 0.5f
                    canvas.drawLine(0f, y, divRight, y, divPaint)
                }
            }
        }
    }

    private inner class SpotlightSheetHolder(
        val overlay: FrameLayout,
        val backdropBlur: SearchBlurBackdropView,
        val scroll: ScrollView,
        val suggestionsWrap: LinearLayout,
        val countHeader: TextView,
        val sectionDivider: View,
        val resultsCard: SpotlightVirtualListView,
        val bottomFeather: View,
        val searchDock: LinearLayout,
        val searchPill: FrameLayout,
        val closeBtn: FrameLayout,
        val input: EditText,
        val syncInsets: () -> Unit,
        val resetForOpen: () -> Unit,
        val refreshContent: () -> Unit,
        val getImeInset: () -> Int
    )

    /**
     * Authentic frameless iPhone iOS 26 / iOS 27 Spotlight search with pure normal Gaussian blur:
     * - Zero Liquid Glass refraction and zero boxy outer sheet wrapper.
     * - Reused cached overlay + pre-compiled fading directional inner-light shaders (zero stroke).
     * - True zero-allocation virtualized list (~12–16 recycled rows total for any app count).
     * - Clean rows without per-app `+` add buttons, zero full-screen offscreen GPU FBO stalls,
     *   and hidden background Home overdraw removal while Spotlight is fully open.
     */
    /**
     * Builds the complete Spotlight overlay tree once (v1.9.80: extracted
     * verbatim from [openSearchSheet] so it can be PREBUILT at idle by
     * [warmSpotlightTask] instead of synchronously on the first open —
     * the on-device perf trace measured that first build inside
     * `home.searchOpen` at up to ~70ms on the open gesture. Building
     * detached, before any frame depends on it, makes every open take
     * the cached path. Pure construction only: no attach, no layout.
     */
    private fun buildSpotlightOverlay(): SpotlightSheetHolder {
            val overlay = FrameLayout(context).apply {
                tag = "searchGlass"
                clipChildren = false
                clipToPadding = false
                isClickable = true
                setOnClickListener { closeSearch(animated = true) }
            }

            // 1) Pure normal Gaussian blur edge-to-edge wallpaper backdrop (ZERO Liquid Glass).
            val backdropBlur = SearchBlurBackdropView(context).apply {
                tag = "searchBlurBackdrop"
                alpha = 0f
                isClickable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            overlay.addView(backdropBlur, LayoutParams(-1, -1))

            fun frostedCardBg(radiusDp: Float = 26f, topAlpha: Int = 52, botAlpha: Int = 36, rimAlpha: Int = 68) =
                android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.argb(topAlpha, 255, 255, 255), Color.argb(botAlpha, 255, 255, 255))
                ).apply {
                    cornerRadius = radiusDp * d
                    setStroke(maxOf(1, (0.8f * d).roundToInt()), Color.argb(rimAlpha, 255, 255, 255))
                }

            fun spotlightSectionLabel(text: String) = TextView(context).apply {
                this.text = text
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = tfSearchBold
                setTextColor(Color.argb(214, 255, 255, 255))
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(10), dp(4), dp(7))
            }

            fun fullHairline(alpha: Int = 44) = View(context).apply {
                setBackgroundColor(Color.argb(alpha, 255, 255, 255))
                layoutParams = LinearLayout.LayoutParams(-1, maxOf(1, (0.6f * d).roundToInt()))
            }

            // 2) Frameless full-screen scrollable content floating directly over the blurred wallpaper.
            var lastImeInset = 0
            var dismissDragStartY = 0f
            var dismissDragging = false
            val dragSlop = ViewConfiguration.get(context).scaledTouchSlop
            var virtualListRef: SpotlightVirtualListView? = null

            val scroll = object : ScrollView(context) {
                override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
                    super.onScrollChanged(l, t, oldl, oldt)
                    virtualListRef?.syncViewport(t, height)
                    // If user immediately starts browsing/scrolling apps, don't pop the keyboard in their face.
                    if (t > dp(12)) {
                        pendingSearchIme?.let {
                            removeCallbacks(it)
                            pendingSearchIme = null
                        }
                    }
                }
                override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                    super.onSizeChanged(w, h, oldw, oldh)
                    virtualListRef?.syncViewport(scrollY, h)
                }
                override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            dismissDragStartY = ev.rawY
                            dismissDragging = false
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val dy = ev.rawY - dismissDragStartY
                            if (scrollY <= 0 && dy > dragSlop * 1.35f) {
                                dismissDragging = true
                                cancelSearchSpringsFor(this)
                                animate().cancel()
                                backdropBlur.animate().cancel()
                                restoreWorkspaceVisibilityAfterSearch()
                                return true
                            }
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dismissDragging = false
                    }
                    return super.onInterceptTouchEvent(ev)
                }
                override fun onTouchEvent(ev: MotionEvent): Boolean {
                    if (dismissDragging) {
                        when (ev.actionMasked) {
                            MotionEvent.ACTION_MOVE -> {
                                val dy = (ev.rawY - dismissDragStartY).coerceAtLeast(0f)
                                val p = (dy / dp(300).toFloat()).coerceIn(0f, 1f)
                                val sc = 1f - p * 0.048f
                                pivotX = width * 0.5f
                                pivotY = (topSafe + dp(110)).toFloat().coerceAtMost(height * 0.45f)
                                translationY = dy * 0.54f
                                scaleX = sc
                                scaleY = sc
                                alpha = (1f - p * 0.68f).coerceIn(0.24f, 1f)
                                backdropBlur.alpha = (1f - p * 0.66f).coerceIn(0.28f, 1f)
                                setSearchPullDepth((1f - p * 0.65f).coerceIn(0.25f, 1f), animated = false)
                                return true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                val dy = (ev.rawY - dismissDragStartY).coerceAtLeast(0f)
                                dismissDragging = false
                                if (ev.actionMasked == MotionEvent.ACTION_UP && dy > dp(86)) {
                                    closeSearch(animated = true)
                                } else {
                                    val tok = searchSessionToken
                                    animate().cancel()
                                    startSearchSpring(this, DynamicAnimation.TRANSLATION_Y, 0f, 185f, 0.80f)
                                    startSearchSpring(this, DynamicAnimation.SCALE_X, 1f, 195f, 0.80f)
                                    startSearchSpring(this, DynamicAnimation.SCALE_Y, 1f, 195f, 0.80f)
                                    animate().alpha(1f)
                                        .setDuration(380L).setInterpolator(spotlightSoftEase).start()
                                    backdropBlur.animate().cancel()
                                    backdropBlur.animate().alpha(1f)
                                        .setDuration(400L).setInterpolator(spotlightSoftEase)
                                        .withEndAction {
                                            if (searchOverlay === overlay && searchSessionToken == tok) {
                                                hideWorkspaceBehindSearch()
                                            }
                                        }.start()
                                    setSearchPullDepth(1f, animated = true)
                                }
                                return true
                            }
                        }
                    }
                    return super.onTouchEvent(ev)
                }
            }.apply {
                tag = "searchPanel"
                isVerticalScrollBarEnabled = false
                overScrollMode = OVER_SCROLL_ALWAYS
                clipToPadding = false
                clipChildren = false
                isFillViewport = true
                setPadding(dp(18), topSafe + dp(70), dp(18), bottomSafe + dp(16))
            }

            val scrollInner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                clipChildren = false
                isClickable = true
                setOnClickListener { closeSearch(animated = true) }
            }

            // Quick 4-column App Suggestions frosted card (lightweight reused tiles).
            val suggestionsWrap = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                clipChildren = false
            }
            suggestionsWrap.addView(spotlightSectionLabel("اقتراحات التطبيقات"))
            val suggestionsCard = LinearLayout(context).apply {
                tag = "searchSuggestionsCard"
                orientation = LinearLayout.VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                background = frostedCardBg(radiusDp = 26f, topAlpha = 48, botAlpha = 32, rimAlpha = 64)
                setPadding(dp(10), dp(14), dp(10), dp(12))
                isClickable = true
            }
            suggestionsWrap.addView(suggestionsCard, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))
            scrollInner.addView(
                suggestionsWrap,
                LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
            )

            val calculatorExpression = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = tfSearchMedium
                setTextColor(Color.argb(178, 255, 255, 255))
                maxLines = 1
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                textDirection = TEXT_DIRECTION_LTR
            }
            val calculatorValue = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                typeface = tfSearchBold
                setTextColor(Color.WHITE)
                maxLines = 1
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                textDirection = TEXT_DIRECTION_LTR
            }
            val calculatorResultCard = LinearLayout(context).apply {
                tag = "searchCalculatorResult"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                background = frostedCardBg(radiusDp = 24f, topAlpha = 68, botAlpha = 42, rimAlpha = 92)
                setPadding(dp(16), dp(13), dp(16), dp(13))
                isClickable = true
                visibility = GONE
                addView(
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutDirection = LAYOUT_DIRECTION_LTR
                        gravity = Gravity.CENTER_VERTICAL
                        addView(calculatorExpression, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))
                        addView(calculatorValue, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                )
                addView(TextView(context).apply {
                    text = "="
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                    typeface = tfSearchBold
                    setTextColor(Color.argb(190, 255, 255, 255))
                    gravity = Gravity.CENTER
                    textDirection = TEXT_DIRECTION_LTR
                }, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginStart = dp(12) })
            }
            scrollInner.addView(
                calculatorResultCard,
                LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
            )

            val suggestionRows = Array(2) {
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = LAYOUT_DIRECTION_RTL
                }
            }
            val suggestionSlots = Array(8) {
                val iconBg = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 13.5f * d
                    setColor(Color.TRANSPARENT)
                }
                val iconImg = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = iconBg
                }
                val titleTv = TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = tfSearchMedium
                    setTextColor(Color.argb(242, 255, 255, 255))
                    gravity = Gravity.CENTER
                    maxLines = 1
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                val root = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    isClickable = true
                    isFocusable = true
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    addView(iconImg, LinearLayout.LayoutParams(dp(52), dp(52)).apply { bottomMargin = dp(6) })
                    addView(titleTv, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))
                }
                val slot = SuggestionSlotHolder(root, iconImg, iconBg, titleTv)
                root.setOnClickListener {
                    slot.boundApp?.let { app ->
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        launchApp(app.key)
                        closeSearch(animated = true)
                    }
                }
                slot
            }
            for (r in 0..1) {
                for (c in 0..3) {
                    suggestionRows[r].addView(
                        suggestionSlots[r * 4 + c].root,
                        LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                    )
                }
            }

            var lastSuggestionsSig = ""
            fun populateSuggestions(force: Boolean = false) {
                val all = controller.apps
                val maxItems = if (all.size >= 6) 8 else 4
                val count = minOf(all.size, maxItems)
                if (count == 0) {
                    lastSuggestionsSig = ""
                    suggestionsCard.removeAllViews()
                    suggestionsWrap.visibility = GONE
                    return
                }
                val styleSig = currentSearchStyleSig()
                val sigBuilder = StringBuilder(96).append(styleSig).append(':').append(count)
                for (i in 0 until count) sigBuilder.append('|').append(all[i].key)
                val sig = sigBuilder.toString()
                if (!force && sig == lastSuggestionsSig) return
                lastSuggestionsSig = sig

                val wantRows = if (count > 4) 2 else 1
                if (suggestionsCard.childCount != wantRows) {
                    suggestionsCard.removeAllViews()
                    for (r in 0 until wantRows) {
                        suggestionsCard.addView(
                            suggestionRows[r],
                            LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply {
                                if (r > 0) topMargin = dp(10)
                            }
                        )
                    }
                }
                for (i in 0 until wantRows * 4) {
                    val slot = suggestionSlots[i]
                    if (i < count) {
                        val app = all[i]
                        slot.boundApp = app
                        slot.root.visibility = VISIBLE
                        slot.root.isClickable = true
                        applySearchRowIcon(app, slot.iconImg, slot.iconBg, padDp = 6)
                        slot.titleTv.text = app.label
                    } else {
                        slot.boundApp = null
                        slot.root.visibility = INVISIBLE
                        slot.root.isClickable = false
                    }
                }
            }

            // Section header row directly on the blur + thin full-width horizontal hairline.
            val countHeader = spotlightSectionLabel("التطبيقات").apply {
                tag = "searchCountHeader"
            }
            val sectionDivider = fullHairline(alpha = 46)
            scrollInner.addView(countHeader, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))
            scrollInner.addView(sectionDivider)

            // Single reused Top Hit pill card (child 0 while typing — NO `+` add button).
            val topHitIconBg = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 13.5f * d
                setColor(Color.TRANSPARENT)
            }
            val topHitIconImg = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = topHitIconBg
            }
            val topHitTitleTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = tfSearchBold
                setTextColor(Color.WHITE)
                maxLines = 1
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.START
            }
            val topHitSubTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = tfSearchRegular
                setTextColor(Color.argb(166, 255, 255, 255))
                maxLines = 1
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.START
            }
            val topHitLabels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                addView(topHitTitleTv, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))
                addView(topHitSubTv, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
            }
            val openChip = TextView(context).apply {
                text = "فتح"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = tfSearchBold
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setPadding(dp(14), 0, dp(14), 0)
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 999f * d
                    setColor(Color.argb(58, 255, 255, 255))
                    setStroke(maxOf(1, (0.75f * d).roundToInt()), Color.argb(82, 255, 255, 255))
                }
            }
            val topHitCard = LinearLayout(context).apply {
                tag = "searchTopHitCard"
                contentDescription = "أفضل نتيجة"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                isClickable = true
                isFocusable = true
                background = frostedCardBg(radiusDp = 26f, topAlpha = 60, botAlpha = 36, rimAlpha = 88)
                setPadding(dp(14), dp(12), dp(12), dp(12))
                addView(topHitIconImg, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(13) })
                addView(topHitLabels, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10) })
                addView(openChip, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)))
            }
            val topHitWrap = FrameLayout(context).apply {
                layoutDirection = LAYOUT_DIRECTION_RTL
                setPadding(0, dp(6), 0, dp(8))
                addView(topHitCard, LayoutParams(-1, -1))
            }
            val topHitHolder = TopHitHolder(topHitWrap, topHitIconImg, topHitIconBg, topHitTitleTv, topHitSubTv)
            topHitCard.setOnClickListener {
                topHitHolder.boundApp?.let { app ->
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    launchApp(app.key)
                    closeSearch(animated = true)
                }
            }
            topHitCard.setOnLongClickListener {
                topHitHolder.boundApp?.let { controller.appInfo(it.key) }
                true
            }

            // Virtualized frameless results container (`tag="searchResultsContainer"`).
            val resultsCard = SpotlightVirtualListView(
                context = context,
                topHitHolder = topHitHolder,
                bindTopHit = { app, q ->
                    topHitHolder.boundApp = app
                    topHitHolder.root.tag = "searchRow:${app.key}"
                    applySearchRowIcon(app, topHitHolder.iconImg, topHitHolder.iconBg, padDp = 6)
                    topHitHolder.titleTv.text = highlightSearchMatch(app.label, q)
                    val pkg = app.component.packageName
                    topHitHolder.subTv.text = if (q.isNotBlank() && pkg.contains(q.trim(), ignoreCase = true)) pkg else "تطبيق"
                },
                onLaunchApp = { app ->
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    launchApp(app.key)
                    closeSearch(animated = true)
                },
                onAppInfo = { app -> controller.appInfo(app.key) }
            )
            virtualListRef = resultsCard
            scrollInner.addView(resultsCard, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))

            // Frameless centered empty state floating directly over the smooth Gaussian blur.
            val emptyText = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f)
                typeface = tfSearchBold
                setTextColor(Color.argb(242, 255, 255, 255))
                gravity = Gravity.CENTER
            }
            val emptySub = TextView(context).apply {
                text = "تحقق من الإملاء أو جرّب بحثًا جديدًا."
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = tfSearchRegular
                setTextColor(Color.argb(150, 255, 255, 255))
                gravity = Gravity.CENTER
            }
            val emptyClearBtn = TextView(context).apply {
                text = "مسح البحث"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = tfSearchBold
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(20), 0, dp(20), 0)
                isClickable = true
                isFocusable = true
                background = frostedCardBg(radiusDp = 999f, topAlpha = 58, botAlpha = 40, rimAlpha = 88)
            }
            val emptyCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                visibility = GONE
                alpha = 0f
                tag="searchEmptyState"
                background = null
                setPadding(dp(20), dp(72), dp(20), dp(48))
                addView(MenuIconTile(context, MenuGlyph.SEARCH).apply {
                    setGlyphTint(Color.argb(132, 255, 255, 255))
                }, LinearLayout.LayoutParams(dp(46), dp(46)).apply { bottomMargin = dp(14) })
                addView(emptyText, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
                addView(emptySub, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(18) })
                addView(emptyClearBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)))
            }
            scrollInner.addView(emptyCard, LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT))
            scroll.addView(scrollInner, LayoutParams(-1, LayoutParams.WRAP_CONTENT))
            overlay.addView(scroll, LayoutParams(-1, -1))

            // 3) Subtle bottom gradient feather so scrolling rows melt gracefully behind the search dock.
            val bottomFeather = View(context).apply {
                isClickable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.TRANSPARENT, Color.argb(118, 7, 9, 16), Color.argb(176, 6, 8, 14))
                )
            }
            overlay.addView(bottomFeather, LayoutParams(-1, bottomSafe + dp(104), Gravity.BOTTOM))

            // 4) Floating iPhone iOS 26 / iOS 27 bottom search pill + detached circular × close button.
            // Uses pure fading directional white inner shadow (HomeInnerLight) — ZERO closed outline stroke.
            var barRimAlpha = 204
            val barBg = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 999f * d
                setColor(Color.argb(152, 26, 30, 40))
            }
            val searchIcon = MenuIconTile(context, MenuGlyph.SEARCH).apply {
                setGlyphTint(0xE8FFFFFF.toInt())
            }
            val clearBtn = FrameLayout(context).apply {
                contentDescription = "مسح البحث"
                isClickable = true
                isFocusable = true
                visibility = GONE
                alpha = 0f
                scaleX = 0.55f
                scaleY = 0.55f
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.argb(220, 236, 240, 246))
                }
                addView(MenuIconTile(context, MenuGlyph.CLOSE).apply {
                    setGlyphTint(0xFF1A1D24.toInt())
                }, LayoutParams(dp(11), dp(11), Gravity.CENTER))
            }
            val input = EditText(context).apply {
                hint = "ابحث أو اسأل"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = tfSearchRegular
                setSingleLine()
                setTextColor(Color.WHITE)
                setHintTextColor(Color.argb(148, 255, 255, 255))
                background = null
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(dp(8), 0, dp(8), 0)
                inputType = android.text.InputType.TYPE_CLASS_TEXT
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                tag = "searchInput"
                setOnFocusChangeListener { v, focused ->
                    barBg.setColor(if (focused) Color.argb(170, 30, 34, 46) else Color.argb(152, 26, 30, 40))
                    barRimAlpha = if (focused) 244 else 204
                    (v.parent?.parent as? View)?.invalidate()
                }
            }
            clearBtn.setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                input.setText("")
                input.requestFocus()
            }
            emptyClearBtn.setOnClickListener { input.setText("") }

            val searchPillInner = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                setPadding(dp(15), 0, dp(11), 0)
                addView(searchIcon, LinearLayout.LayoutParams(dp(19), dp(19)).apply { marginEnd = dp(8) })
                addView(input, LinearLayout.LayoutParams(0, -1, 1f))
                addView(clearBtn, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(6) })
            }
            val searchPill = createSpotlightFrostCapsule(999f, barBg, innerShadowAlpha = { barRimAlpha }).apply {
                tag = "searchBarPill"
                isClickable = true
                addView(searchPillInner, LayoutParams(-1, -1))
                setOnClickListener {
                    input.requestFocus()
                    (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                        ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                }
            }

            val closeBg = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.argb(152, 26, 30, 40))
            }
            val closeBtn = createSpotlightFrostCapsule(999f, closeBg, innerShadowAlpha = { 212 }).apply {
                tag = "searchCloseBtn"
                contentDescription = "إغلاق البحث"
                isClickable = true
                isFocusable = true
                addView(MenuIconTile(context, MenuGlyph.CLOSE).apply {
                    setGlyphTint(0xF5FFFFFF.toInt())
                }, LayoutParams(dp(18), dp(18), Gravity.CENTER))
                setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.88f).scaleY(0.88f)
                            .setDuration(120L).setInterpolator(spotlightEaseOut).start()
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(280L).setInterpolator(spotlightSoftEase).start()
                    }
                    false
                }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    closeSearch(animated = true)
                }
            }

            val searchDock = LinearLayout(context).apply {
                tag = "searchBottomDock"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                clipChildren = false
                clipToPadding = false
                addView(searchPill, LinearLayout.LayoutParams(0, dp(46), 1f))
            }
            // v1.9.98 (iOS 27): the field lives at the TOP, right under the status bar, with the
            // suggestions and the keyboard underneath — not a bottom Spotlight bar.
            overlay.addView(searchDock, LayoutParams(-1, LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                setMargins(dp(12), topSafe + dp(8), dp(12), 0)
            })
            // Dismissal is the overlay tap, the back key and the drag; iOS shows no close circle in
            // the field row, so the old handle stays only as an invisible legacy view.
            closeBtn.visibility = GONE
            overlay.addView(closeBtn, LayoutParams(dp(30), dp(30)))

            // Pre-computed normalized search index (rebuilt only when controller.apps list changes).
            var indexedSourceRef: List<LaunchableApp>? = null
            var indexedSourceSize = -1
            var indexedApps: List<IndexedSearchApp> = emptyList()
            fun ensureIndex(): List<IndexedSearchApp> {
                val cur = controller.apps
                if (cur === indexedSourceRef && cur.size == indexedSourceSize) return indexedApps
                indexedSourceRef = cur
                indexedSourceSize = cur.size
                indexedApps = cur.map { IndexedSearchApp(it, searchKey(it.label), searchKey(it.component.packageName)) }
                return indexedApps
            }

            var clearShown = false
            var suppressTextWatch = false
            val prefixScratch = ArrayList<LaunchableApp>(24)
            val subScratch = ArrayList<LaunchableApp>(24)

            fun applyResults(query: String, animateChrome: Boolean) {
                val key = searchKey(query)
                val hasQuery = key.isNotEmpty()
                val calculation = if (hasQuery) SearchCalculator.evaluate(query) else null
                if (calculation != null) {
                    val expressionLabel = calculation.expression
                    val description = "نتيجة الحساب: $expressionLabel = ${calculation.result}"
                    if (calculatorExpression.text.toString() != expressionLabel) calculatorExpression.text = expressionLabel
                    if (calculatorValue.text.toString() != calculation.result) calculatorValue.text = calculation.result
                    if (calculatorResultCard.contentDescription != description) calculatorResultCard.contentDescription = description
                    if (calculatorResultCard.visibility != VISIBLE) calculatorResultCard.visibility = VISIBLE
                } else if (calculatorResultCard.visibility != GONE) {
                    calculatorResultCard.visibility = GONE
                }
                if (hasQuery != clearShown) {
                    clearShown = hasQuery
                    clearBtn.animate().cancel()
                    if (hasQuery) {
                        clearBtn.visibility = VISIBLE
                        if (animateChrome) {
                            clearBtn.animate().alpha(1f).scaleX(1f).scaleY(1f)
                                .setDuration(260L).setInterpolator(spotlightSoftEase).start()
                        } else {
                            clearBtn.alpha = 1f; clearBtn.scaleX = 1f; clearBtn.scaleY = 1f
                        }
                    } else if (animateChrome) {
                        clearBtn.animate().alpha(0f).scaleX(0.55f).scaleY(0.55f)
                            .setDuration(210L).setInterpolator(spotlightCloseEase)
                            .withEndAction { if (!clearShown) clearBtn.visibility = GONE }.start()
                    } else {
                        clearBtn.visibility = GONE; clearBtn.alpha = 0f; clearBtn.scaleX = 0.55f; clearBtn.scaleY = 0.55f
                    }
                }

                val wantSuggestions = !hasQuery && controller.apps.isNotEmpty()
                if (wantSuggestions) {
                    populateSuggestions()
                    if (suggestionsWrap.visibility != VISIBLE) {
                        suggestionsWrap.animate().cancel()
                        suggestionsWrap.visibility = VISIBLE
                        if (animateChrome) {
                            suggestionsWrap.alpha = 0f
                            suggestionsWrap.translationY = -dp(10).toFloat()
                            suggestionsWrap.animate().alpha(1f).translationY(0f)
                                .setDuration(300L).setInterpolator(spotlightSoftEase).start()
                        } else {
                            suggestionsWrap.alpha = 1f
                            suggestionsWrap.translationY = 0f
                        }
                    }
                } else if (suggestionsWrap.visibility == VISIBLE) {
                    suggestionsWrap.animate().cancel()
                    suggestionsWrap.visibility = GONE
                }

                val filtered: List<LaunchableApp> = if (!hasQuery) {
                    controller.apps
                } else {
                    val idx = ensureIndex()
                    prefixScratch.clear()
                    subScratch.clear()
                    for (i in 0 until idx.size) {
                        val item = idx[i]
                        when {
                            item.labelKey.startsWith(key) -> prefixScratch.add(item.app)
                            item.labelKey.contains(key) || item.pkgKey.contains(key) -> subScratch.add(item.app)
                        }
                    }
                    ArrayList<LaunchableApp>(prefixScratch.size + subScratch.size).apply {
                        addAll(prefixScratch)
                        addAll(subScratch)
                    }
                }

                val nextHeaderText = when {
                    !hasQuery -> "التطبيقات • ${filtered.size}"
                    filtered.isNotEmpty() -> "أفضل نتيجة • ${filtered.size}"
                    calculation != null -> "نتيجة الحساب"
                    else -> "نتائج البحث • 0"
                }
                if (countHeader.text.toString() != nextHeaderText) {
                    countHeader.text = nextHeaderText
                }

                if (filtered.isEmpty()) {
                    countHeader.visibility = GONE
                    sectionDivider.visibility = GONE
                    resultsCard.visibility = GONE
                    resultsCard.setData(emptyList(), query, hasQuery, currentSearchStyleSig(), 0, scroll.height)
                    if (calculation != null) {
                        emptyCard.animate().cancel()
                        emptyCard.visibility = GONE
                        emptyCard.alpha = 0f
                        return
                    }
                    emptyText.text = if (hasQuery) "لا توجد نتائج لـ «${query.trim()}»" else "لا توجد تطبيقات متاحة حاليًا"
                    emptyClearBtn.visibility = if (hasQuery) VISIBLE else GONE
                    if (emptyCard.visibility != VISIBLE) {
                        emptyCard.animate().cancel()
                        emptyCard.visibility = VISIBLE
                        if (animateChrome) {
                            emptyCard.alpha = 0f
                            emptyCard.translationY = dp(14).toFloat()
                            emptyCard.animate().alpha(1f).translationY(0f)
                                .setDuration(320L).setInterpolator(spotlightSoftEase).start()
                        } else {
                            emptyCard.alpha = 1f
                            emptyCard.translationY = 0f
                        }
                    }
                    return
                }

                countHeader.visibility = VISIBLE
                sectionDivider.visibility = if (hasQuery) GONE else VISIBLE
                resultsCard.visibility = VISIBLE
                if (emptyCard.visibility == VISIBLE) {
                    emptyCard.animate().cancel()
                    emptyCard.visibility = GONE
                    emptyCard.alpha = 0f
                }

                if (hasQuery && scroll.scrollY != 0) scroll.scrollTo(0, 0)
                resultsCard.setData(
                    newItems = filtered,
                    newQuery = query,
                    newHasQuery = hasQuery,
                    newStyleSig = currentSearchStyleSig(),
                    scrollY = scroll.scrollY,
                    viewportH = scroll.height
                )
            }

            input.setOnEditorActionListener { _, _, _ ->
                if (SearchCalculator.evaluate(input.text?.toString().orEmpty()) != null) {
                    (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                        ?.hideSoftInputFromWindow(input.windowToken, 0)
                    true
                } else {
                    val key = searchKey(input.text?.toString().orEmpty())
                    val firstMatch = if (key.isEmpty()) null else {
                        val idx = ensureIndex()
                        idx.firstOrNull { it.labelKey.startsWith(key) }?.app
                            ?: idx.firstOrNull { it.labelKey.contains(key) || it.pkgKey.contains(key) }?.app
                    }
                    if (firstMatch != null) {
                        launchApp(firstMatch.key)
                        closeSearch(animated = true)
                        true
                    } else false
                }
            }
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (!suppressTextWatch) applyResults(s?.toString() ?: "", animateChrome = true)
                }
                override fun afterTextChanged(s: Editable?) {}
            })

            // Float the bottom search dock in 1:1 vsync lockstep with the rising/falling soft keyboard
            // on Android 11+ (API 30+) using WindowInsetsAnimation.Callback, eliminating sudden double jumps.
            var imeAnimating = false
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                overlay.setWindowInsetsAnimationCallback(
                    object : android.view.WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                        override fun onPrepare(animation: android.view.WindowInsetsAnimation) {
                            if ((animation.typeMask and android.view.WindowInsets.Type.ime()) != 0) {
                                imeAnimating = true
                            }
                        }
                        override fun onProgress(
                            insets: android.view.WindowInsets,
                            runningAnimations: MutableList<android.view.WindowInsetsAnimation>
                        ): android.view.WindowInsets {
                            if (searchOverlay === overlay) {
                                var hasIme = false
                                for (i in 0 until runningAnimations.size) {
                                    if ((runningAnimations[i].typeMask and android.view.WindowInsets.Type.ime()) != 0) {
                                        hasIme = true
                                        break
                                    }
                                }
                                if (hasIme) {
                                    val ime = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
                                    val lift = (ime - bottomSafe).coerceAtLeast(0)
                                    lastImeInset = lift
                                    bottomFeather.translationY = -lift.toFloat()
                                }
                            }
                            return insets
                        }
                        override fun onEnd(animation: android.view.WindowInsetsAnimation) {
                            if ((animation.typeMask and android.view.WindowInsets.Type.ime()) != 0) {
                                imeAnimating = false
                                val wantPadBot = bottomSafe + dp(16) + lastImeInset
                                if (searchOverlay === overlay && scroll.paddingBottom != wantPadBot) {
                                    scroll.setPadding(dp(18), topSafe + dp(70), dp(18), wantPadBot)
                                }
                            }
                        }
                    }
                )
            }
            overlay.setOnApplyWindowInsetsListener { _, insets ->
                val ime = if (android.os.Build.VERSION.SDK_INT >= 30) {
                    insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
                } else {
                    @Suppress("DEPRECATION")
                    insets.systemWindowInsetBottom
                }
                val lift = (ime - bottomSafe).coerceAtLeast(0)
                if (lift != lastImeInset) {
                    lastImeInset = lift
                    val wantPadBot = bottomSafe + dp(16) + lastImeInset
                    if (!imeAnimating && searchOverlay === overlay) {
                        searchDock.animate().cancel()
                        searchDock.translationY = 0f
                        scroll.animate().cancel()
                        scroll.animate().setDuration(380L).setInterpolator(spotlightSoftEase)
                            .withEndAction {
                                if (searchOverlay === overlay && scroll.paddingBottom != wantPadBot) {
                                    scroll.setPadding(dp(18), topSafe + dp(70), dp(18), wantPadBot)
                                }
                            }.start()
                        bottomFeather.animate().cancel()
                        bottomFeather.animate().translationY(-lift.toFloat())
                            .setDuration(380L).setInterpolator(spotlightSoftEase).start()
                    }
                }
                insets
            }

            return SpotlightSheetHolder(
                overlay = overlay,
                backdropBlur = backdropBlur,
                scroll = scroll,
                suggestionsWrap = suggestionsWrap,
                countHeader = countHeader,
                sectionDivider = sectionDivider,
                resultsCard = resultsCard,
                bottomFeather = bottomFeather,
                searchDock = searchDock,
                searchPill = searchPill,
                closeBtn = closeBtn,
                input = input,
                syncInsets = {
                    // v1.9.98: the list starts under the top field (46 dp + 8 dp + 16 dp).
                    val wantTop = topSafe + dp(70)
                    val wantBot = bottomSafe + dp(16) + lastImeInset
                    if (scroll.paddingTop != wantTop || scroll.paddingBottom != wantBot) {
                        scroll.setPadding(dp(18), wantTop, dp(18), wantBot)
                    }
                    val flp = bottomFeather.layoutParams as? LayoutParams
                    val wantFh = bottomSafe + dp(104)
                    if (flp != null && flp.height != wantFh) {
                        flp.height = wantFh
                        bottomFeather.layoutParams = flp
                    }
                    val dlp = searchDock.layoutParams as? LayoutParams
                    val wantDm = topSafe + dp(8)
                    if (dlp != null && dlp.topMargin != wantDm) {
                        dlp.topMargin = wantDm
                        dlp.bottomMargin = 0
                        searchDock.layoutParams = dlp
                    }
                },
                resetForOpen = {
                    dismissDragging = false
                    imeAnimating = false
                    lastImeInset = 0
                    if (!input.text.isNullOrEmpty()) {
                        suppressTextWatch = true
                        input.setText("")
                        suppressTextWatch = false
                    }
                    if (scroll.scrollY != 0) scroll.scrollTo(0, 0)
                    applyResults("", animateChrome = false)
                },
                refreshContent = {
                    indexedSourceRef = null
                    populateSuggestions(force = true)
                    applyResults(input.text?.toString() ?: "", animateChrome = false)
                },
                getImeInset = { lastImeInset }
            ).also { cachedSpotlight = it }
    }

    private fun openSearchSheet(fromPull: Boolean) {
        if (searchOverlay != null) return
        val tOpenNs = android.os.SystemClock.elapsedRealtimeNanos()
        val handoffBlurAlpha = if (fromPull && pullBlurScrim.visibility == VISIBLE) {
            pullBlurScrim.alpha.coerceIn(0f, 0.85f)
        } else 0f
        pullBlurScrim.animate().cancel()
        pullBlurScrim.alpha = 0f
        pullBlurScrim.visibility = GONE
        if (!fromPull) cancelPullSearch()
        cancelSearchSprings()
        cancelPendingSearchWork()
        searchOpenedFromPull = fromPull
        val sessionToken = ++searchSessionToken

        if (controller.apps.isEmpty()) {
            controller.refreshApps()
        }

        val holder = cachedSpotlight ?: buildSpotlightOverlay()

        val overlay = holder.overlay
        val backdropBlur = holder.backdropBlur
        val scroll = holder.scroll
        val suggestionsWrap = holder.suggestionsWrap
        val countHeader = holder.countHeader
        val sectionDivider = holder.sectionDivider
        val resultsCard = holder.resultsCard
        val bottomFeather = holder.bottomFeather
        val searchDock = holder.searchDock
        val searchPill = holder.searchPill
        val closeBtn = holder.closeBtn
        val input = holder.input

        val releaseVy = if (fromPull) pullOpenVelocityPx else 0f
        pullOpenVelocityPx = 0f

        // Cancel any in-flight dismiss animation if user reopened rapidly before previous close ended.
        overlay.animate().cancel()
        backdropBlur.animate().cancel()
        scroll.animate().cancel()
        suggestionsWrap.animate().cancel()
        countHeader.animate().cancel()
        sectionDivider.animate().cancel()
        resultsCard.animate().cancel()
        bottomFeather.animate().cancel()
        searchDock.animate().cancel()
        searchPill.animate().cancel()
        closeBtn.animate().cancel()

        overlay.alpha = 1f
        overlay.isClickable = true
        backdropBlur.alpha = handoffBlurAlpha
        holder.syncInsets()
        holder.resetForOpen()

        refreshSearch = holder.refreshContent
        searchOverlay = overlay
        syncJiggleState(animateStop = false)
        onBannerBackdropDirty?.invoke(true)
        if (overlay.parent !== this) {
            (overlay.parent as? ViewGroup)?.removeView(overlay)
            addView(overlay, LayoutParams(-1, -1))
        } else {
            overlay.bringToFront()
        }

        // Pure-GPU unhurried, airy spring entrance without offscreen FBO allocation.
        // v1.9.98 (iOS 27): the sheet no longer flies up from the bottom; it settles in from the
        // top with a whisper of scale, exactly like Spotlight on iOS 27.
        scroll.alpha = 0f
        scroll.translationY = -dp(20).toFloat()
        scroll.scaleX = 0.985f
        scroll.scaleY = 0.985f
        suggestionsWrap.alpha = 1f
        suggestionsWrap.translationY = if (fromPull) -dp(14).toFloat() else dp(14).toFloat()
        val listLeadOffset = if (fromPull) -dp(26).toFloat() else dp(30).toFloat()
        countHeader.translationY = listLeadOffset
        sectionDivider.translationY = listLeadOffset
        resultsCard.translationY = listLeadOffset

        bottomFeather.alpha = 0f
        bottomFeather.translationY = 0f
        searchDock.alpha = 1f
        searchDock.translationY = 0f
        searchPill.alpha = 0.35f
        searchPill.translationX = 0f
        searchPill.translationY = -dp(26).toFloat()
        searchPill.scaleX = 0.94f
        searchPill.scaleY = 0.94f
        closeBtn.alpha = 0f
        closeBtn.translationX = dp(22).toFloat()
        closeBtn.scaleX = 0.44f
        closeBtn.scaleY = 0.44f

        setSearchPullDepth(1f, animated = true)
        if (fromPull) {
            searchButton.animate().cancel()
            searchButton.animate().setStartDelay(0L).translationY(dp(12).toFloat()).scaleX(0.94f).scaleY(0.94f).alpha(0f)
                .setDuration(340L).setInterpolator(spotlightSoftEase).start()
        }

        val blurDur = if (fromPull) 440L else 480L
        backdropBlur.animate().alpha(1f).setDuration(blurDur).setInterpolator(spotlightSoftEase)
            .withEndAction {
                if (searchOverlay === overlay && searchSessionToken == sessionToken) {
                    hideWorkspaceBehindSearch()
                }
            }.start()
        bottomFeather.animate().alpha(1f).setDuration(blurDur).setInterpolator(spotlightSoftEase).start()

        val launchMotion = {
            if (searchOverlay === overlay && searchSessionToken == sessionToken) {
                val sw = scroll.width.coerceAtLeast(width).coerceAtLeast(1)
                val sh = scroll.height.coerceAtLeast(height).coerceAtLeast(1)
                scroll.pivotX = sw * 0.5f
                scroll.pivotY = (topSafe + dp(115)).toFloat().coerceAtMost(sh * 0.42f)

                val pW = searchPill.width.coerceAtLeast(1)
                val pH = searchPill.height.coerceAtLeast(1)
                searchPill.pivotX = pW * 0.5f
                searchPill.pivotY = pH * 0.5f
                closeBtn.pivotX = closeBtn.width.coerceAtLeast(1) * 0.5f
                closeBtn.pivotY = closeBtn.height.coerceAtLeast(1) * 0.5f

                // 1) Floating panel + subtle waterfall stagger driven by soft rubbery springs.
                val seedVy = if (fromPull) (releaseVy * 0.14f).coerceIn(0f, 320f * d) else 0f
                startSearchSpring(scroll, DynamicAnimation.TRANSLATION_Y, 0f, if (fromPull) 155f else 150f, 0.84f, seedVy)
                startSearchSpring(scroll, DynamicAnimation.SCALE_X, 1f, 160f, 0.84f)
                startSearchSpring(scroll, DynamicAnimation.SCALE_Y, 1f, 160f, 0.84f)
                scroll.animate().cancel()
                scroll.animate().alpha(1f)
                    .setStartDelay(if (fromPull) 50L else 70L)
                    .setDuration(if (fromPull) 390L else 420L)
                    .setInterpolator(spotlightFadeEase)
                    .start()

                startSearchSpring(suggestionsWrap, DynamicAnimation.TRANSLATION_Y, 0f, 165f, 0.82f)
                startSearchSpring(countHeader, DynamicAnimation.TRANSLATION_Y, 0f, 138f, 0.85f)
                startSearchSpring(sectionDivider, DynamicAnimation.TRANSLATION_Y, 0f, 138f, 0.85f)
                startSearchSpring(resultsCard, DynamicAnimation.TRANSLATION_Y, 0f, 135f, 0.85f)

                // 2) Continuous shared-element elastic morph from Home searchButton (tap) or dreamy upward rise (pull).
                if (!fromPull) {
                    val m = computeSearchPillMorphDelta(searchPill, searchDock, includeDockTranslation = false)
                    val dx = m[0]; val dy = m[1]; val startSx = m[2]; val startSy = m[3]
                    searchPill.translationX = dx
                    searchPill.translationY = dy
                    searchPill.scaleX = startSx
                    searchPill.scaleY = startSy
                    searchPill.alpha = 0.18f

                    searchButton.animate().cancel()
                    searchButton.animate().setStartDelay(0L)
                        .translationY(-dy * 0.22f)
                        .scaleX(1.24f).scaleY(1.08f)
                        .alpha(0f)
                        .setDuration(270L)
                        .setInterpolator(spotlightFadeEase)
                        .start()

                    searchPill.animate().cancel()
                    searchPill.animate().setStartDelay(0L).alpha(1f)
                        .setDuration(270L)
                        .setInterpolator(spotlightFadeEase)
                        .start()
                    startSearchSpring(searchPill, DynamicAnimation.TRANSLATION_X, 0f, 165f, 0.80f)
                    startSearchSpring(searchPill, DynamicAnimation.TRANSLATION_Y, 0f, 165f, 0.80f)
                    startSearchSpring(searchPill, DynamicAnimation.SCALE_X, 1f, 155f, 0.72f)
                    startSearchSpring(searchPill, DynamicAnimation.SCALE_Y, 1f, 175f, 0.76f)
                } else {
                    searchPill.translationX = 0f
                    searchPill.translationY = dp(52).toFloat()
                    searchPill.scaleX = 0.78f
                    searchPill.scaleY = 0.86f
                    searchPill.alpha = 0f
                    searchPill.animate().cancel()
                    searchPill.animate().alpha(1f)
                        .setStartDelay(55L)
                        .setDuration(380L)
                        .setInterpolator(spotlightFadeEase)
                        .start()
                    startSearchSpring(searchPill, DynamicAnimation.TRANSLATION_Y, 0f, 155f, 0.78f)
                    startSearchSpring(searchPill, DynamicAnimation.SCALE_X, 1f, 150f, 0.74f)
                    startSearchSpring(searchPill, DynamicAnimation.SCALE_Y, 1f, 165f, 0.78f)
                }

                // 3) Staggered buoyant bloom for detached circular × close button tucked beside the pill.
                val closeDelay = if (fromPull) 150L else 135L
                val closeRunnable = Runnable {
                    pendingSearchCloseBtnAnim = null
                    if (searchOverlay === overlay && searchSessionToken == sessionToken) {
                        closeBtn.animate().cancel()
                        closeBtn.animate().alpha(1f)
                            .setDuration(300L).setInterpolator(spotlightFadeEase).start()
                        startSearchSpring(closeBtn, DynamicAnimation.TRANSLATION_X, 0f, 175f, 0.74f)
                        startSearchSpring(closeBtn, DynamicAnimation.SCALE_X, 1f, 180f, 0.70f)
                        startSearchSpring(closeBtn, DynamicAnimation.SCALE_Y, 1f, 180f, 0.70f)
                    }
                }
                pendingSearchCloseBtnAnim = closeRunnable
                postDelayed(closeRunnable, closeDelay)
            }
        }
        val ovto = overlay.viewTreeObserver
        if (ovto.isAlive) {
            ovto.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (overlay.viewTreeObserver.isAlive) {
                        overlay.viewTreeObserver.removeOnPreDrawListener(this)
                    }
                    launchMotion()
                    return true
                }
            })
        } else {
            launchMotion()
        }

        // Open soft keyboard softly AFTER the unhurried entrance unfolds (auto-cancelled if user starts scrolling).
        input.requestFocus()
        val imeRunnable = Runnable {
            pendingSearchIme = null
            if (searchOverlay === overlay && searchSessionToken == sessionToken && input.isAttachedToWindow) {
                (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                    ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        pendingSearchIme = imeRunnable
        postDelayed(imeRunnable, 430L)

        if (controller.apps.isNotEmpty()) {
            val refreshRunnable = Runnable {
                pendingSearchRefresh = null
                if (searchOverlay === overlay && searchSessionToken == sessionToken) {
                    controller.refreshApps()
                }
            }
            pendingSearchRefresh = refreshRunnable
            postDelayed(refreshRunnable, 760L)
        }
        perf.recordWork("home.searchOpen", (android.os.SystemClock.elapsedRealtimeNanos() - tOpenNs) / 1_000_000.0)
    }

    private fun closeSearch(animated: Boolean = false) {
        val view = searchOverlay ?: return
        searchOverlay = null
        refreshSearch = null
        val closeToken = ++searchSessionToken
        cancelSearchSprings()
        cancelPendingSearchWork()
        restoreWorkspaceVisibilityAfterSearch()
        pullBlurScrim.animate().cancel()
        pullBlurScrim.alpha = 0f
        pullBlurScrim.visibility = GONE
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(view.windowToken, 0)
        setSearchPullDepth(0f, animated = animated)
        val wasFromPull = searchOpenedFromPull
        searchOpenedFromPull = false
        searchButton.animate().cancel()
        if (!animated || !view.isAttachedToWindow) {
            searchButton.translationY = 0f
            searchButton.scaleX = 1f; searchButton.scaleY = 1f; searchButton.alpha = 1f
            view.animate().cancel()
            removeView(view)
            syncJiggleState(animateStop = false)
            onBannerBackdropDirty?.invoke(true)
            return
        }
        view.isClickable = false
        val holder = cachedSpotlight
        val panel = holder?.scroll ?: view.findViewWithTag<View>("searchPanel")
        val dockRow = holder?.searchDock ?: view.findViewWithTag<View>("searchBottomDock")
        val pill = holder?.searchPill ?: view.findViewWithTag<View>("searchBarPill")
        val closeCircle = holder?.closeBtn ?: view.findViewWithTag<View>("searchCloseBtn")
        val blur = holder?.backdropBlur ?: view.findViewWithTag<View>("searchBlurBackdrop")
        val feather = holder?.bottomFeather

        panel?.let {
            it.pivotX = it.width.coerceAtLeast(1) * 0.5f
            it.pivotY = (topSafe + dp(115)).toFloat().coerceAtMost(it.height.coerceAtLeast(1) * 0.42f)
            it.animate().cancel()
            it.animate().setStartDelay(0L)
                .translationY(if (wasFromPull) -dp(38).toFloat() else dp(38).toFloat())
                .scaleX(0.94f).scaleY(0.94f)
                .alpha(0f)
                .setDuration(340L)
                .setInterpolator(spotlightCloseEase)
                .start()
        }
        closeCircle?.let {
            it.animate().cancel()
            it.animate().setStartDelay(0L)
                .translationX(dp(20).toFloat())
                .scaleX(0.45f).scaleY(0.45f)
                .alpha(0f)
                .setDuration(250L)
                .setInterpolator(spotlightCloseEase)
                .start()
        }
        dockRow?.animate()?.cancel()
        if (!wasFromPull && pill != null && dockRow != null) {
            val m = computeSearchPillMorphDelta(pill, dockRow, includeDockTranslation = true)
            val dx = m[0]; val dy = m[1]; val targetSx = m[2]; val targetSy = m[3]
            pill.pivotX = pill.width.coerceAtLeast(1) * 0.5f
            pill.pivotY = pill.height.coerceAtLeast(1) * 0.5f
            pill.animate().cancel()
            pill.animate().setStartDelay(0L)
                .translationX(dx).translationY(dy)
                .scaleX(targetSx).scaleY(targetSy)
                .alpha(0f)
                .setDuration(390L)
                .setInterpolator(spotlightCloseEase)
                .start()

            // Cross-morph Home searchButton smoothly back into its resting slot.
            searchButton.translationY = (-dy * 0.14f).coerceIn(-dp(36).toFloat(), dp(36).toFloat())
            searchButton.scaleX = 1.20f
            searchButton.scaleY = 1.06f
            searchButton.alpha = 0f
            searchButton.animate()
                .translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                .setStartDelay(120L)
                .setDuration(340L)
                .setInterpolator(spotlightSoftEase)
                .start()
        } else {
            pill?.let {
                it.pivotX = it.width.coerceAtLeast(1) * 0.5f
                it.pivotY = it.height.coerceAtLeast(1) * 0.5f
                it.animate().cancel()
                it.animate().setStartDelay(0L)
                    .translationY(dp(48).toFloat())
                    .scaleX(0.80f).scaleY(0.88f)
                    .alpha(0f)
                    .setDuration(360L)
                    .setInterpolator(spotlightCloseEase)
                    .start()
            }
            searchButton.translationY = dp(10).toFloat()
            searchButton.scaleX = 0.94f
            searchButton.scaleY = 0.94f
            searchButton.animate()
                .translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                .setStartDelay(120L)
                .setDuration(340L)
                .setInterpolator(spotlightSoftEase)
                .start()
        }
        feather?.let {
            it.animate().cancel()
            it.animate().alpha(0f).setDuration(380L).setInterpolator(spotlightSoftEase).start()
        }
        blur?.let {
            it.animate().cancel()
            it.animate().alpha(0f).setDuration(430L).setInterpolator(spotlightSoftEase).start()
        }
        view.animate().cancel()
        view.animate().alpha(0f).setDuration(445L)
            .setInterpolator(spotlightSoftEase)
            .withEndAction {
                if (searchSessionToken == closeToken && searchOverlay !== view) {
                    removeView(view)
                    syncJiggleState(animateStop = false)
                    onBannerBackdropDirty?.invoke(true)
                }
            }
            .start()
    }
    private fun recyclePullVelocity() {
        pullVelocity?.recycle()
        pullVelocity = null
    }
    private fun pullSearchEligible() =
        active && !editing && dragId==null && resizeSession==null && glassOverlay==null &&
            searchOverlay==null && appDrawer==null && folderWindow==null && folderDrag==null && !pager.isMoving && !pullOwnsTouch
    private fun isPointOnFolderTile(x: Float, y: Float): Boolean {
        val pg = pager.getChildAt(pager.currentPage) as? ViewGroup ?: return false
        val relX = x - pager.left + pager.scrollX - pg.left
        val relY = y - pager.top - pg.top
        for (i in 0 until pg.childCount) {
            val child = pg.getChildAt(i)
            val id = child.tag as? String ?: continue
            val item = controller.layout.items.firstOrNull { it.id == id } ?: continue
            if (item.kind == "folder" &&
                relX >= child.left && relX <= child.right &&
                relY >= child.top && relY <= child.bottom) {
                return true
            }
        }
        return false
    }
    private fun cancelPendingDrawerSearch() {
        pendingDrawerSearch?.let { removeCallbacks(it) }
        pendingDrawerSearch = null
    }
    private fun createAppDrawer(): HomeAppDrawerView = HomeAppDrawerView(context, topSafe, bottomSafe,
            blurView = SearchBlurBackdropView(context),
            createGlassSurface = { radius -> HomeGlassFrame(context, backdrop, perf, shell, radius, 1.32f) },
            bindHomeIcon = { app, image, tile -> applyAppIconStyle(app, app.key, image, tile) },
            onLaunch = { app -> closeAppDrawer(false); launchApp(app.key) },
            onAppInfo = { app -> controller.appInfo(app.key) },
            onClose = { closeAppDrawer(true) },
            onSearch = {
                closeAppDrawer(true)
                cancelPendingDrawerSearch()
                val action = Runnable {
                    pendingDrawerSearch = null
                    if (active && appDrawer == null && searchOverlay == null && glassOverlay == null) openSearchSheet(false)
                }
                pendingDrawerSearch = action
                postDelayed(action, 210L)
            })
    private fun openAppDrawer(): HomeAppDrawerView {
        cancelPendingDrawerSearch()
        appDrawer?.let { return it }
        cancelPullSearch()
        removeCallbacks(warmDrawerTask)
        val cached = warmAppDrawer?.takeIf { it.measuredWidth == width && it.measuredHeight == height }
        warmAppDrawer = null
        val drawer = cached ?: createAppDrawer().also { it.updateApps(controller.apps) }
        appDrawer = drawer
        if (controller.apps.isEmpty()) controller.refreshApps()
        addView(drawer, LayoutParams(-1, -1))
        drawer.bringToFront()
        drawer.setDragProgress(0f)
        onBannerBackdropDirty?.invoke(true)
        return drawer
    }
    private fun closeAppDrawer(animated: Boolean) {
        val drawer = appDrawer ?: return
        appDrawer = null
        drawerGesture.cancel()
        drawerTouchId = MotionEvent.INVALID_POINTER_ID
        drawerOwnsTouch = false
        drawerVelocity?.recycle(); drawerVelocity = null
        parent?.requestDisallowInterceptTouchEvent(false)
        drawer.dismiss(animated) {
            removeView(drawer)
            onBannerBackdropDirty?.invoke(true)
            scheduleDrawerWarmup()
        }
    }
    private fun cancelHomeRecentsGesture() {
        recentsGesture.cancel()
        recentsSequence = false
        recentsOwnsTouch = false
        recentsTouchId = MotionEvent.INVALID_POINTER_ID
    }

    /** Hands a deliberate bottom-edge swipe to Android's native overview when Accessibility is enabled. */
    private fun handleHomeRecentsGesture(event: MotionEvent): Boolean {
        if (recentsOwnsTouch) {
            when (event.actionMasked) {
                MotionEvent.ACTION_UP -> {
                    val pointer = event.findPointerIndex(recentsTouchId).let { if (it >= 0) it else 0 }
                    val shouldOpen = recentsGesture.release(event.getX(pointer), event.getY(pointer))
                    recentsOwnsTouch = false
                    recentsSequence = false
                    recentsTouchId = MotionEvent.INVALID_POINTER_ID
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (shouldOpen && !SystemUiGuardService.showRecentApps()) {
                        openAppDrawer().settleOpen(0f)
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelHomeRecentsGesture()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    recentsGesture.cancel()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val pointer = event.findPointerIndex(recentsTouchId)
                    if (pointer >= 0) recentsGesture.move(event.getX(pointer), event.getY(pointer))
                    return true
                }
                else -> return true
            }
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                recentsTouchId = event.getPointerId(event.actionIndex)
                val eligible = pullSearchEligible() &&
                    SystemUiGuardService.isConnected &&
                    activeFolderItemDrag == null &&
                    !isPointOnFolderTile(event.x, event.y)
                val edgeBand = maxOf(bottomSafe, dp(24)).toFloat()
                recentsSequence = recentsGesture.down(
                    x = event.x,
                    y = event.y,
                    width = width,
                    height = height,
                    edgeBandPx = edgeBand,
                    enabled = eligible
                )
                if (!recentsSequence) recentsTouchId = MotionEvent.INVALID_POINTER_ID
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!recentsSequence) return false
                val pointer = event.findPointerIndex(recentsTouchId)
                if (pointer < 0 || !recentsGesture.move(event.getX(pointer), event.getY(pointer))) return false

                // A child may have received ACTION_DOWN; cancel it exactly once before overview owns the stream.
                recentsOwnsTouch = true
                resetOutsidePagerTouch()
                drawerGesture.cancel()
                drawerTouchId = MotionEvent.INVALID_POINTER_ID
                drawerVelocity?.recycle()
                drawerVelocity = null
                cancelPullSearch()
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!recentsSequence) return false
                recentsGesture.cancel()
                recentsSequence = false
                recentsTouchId = MotionEvent.INVALID_POINTER_ID
                return false
            }
            MotionEvent.ACTION_UP -> {
                if (!recentsSequence) return false
                val pointer = event.findPointerIndex(recentsTouchId).let { if (it >= 0) it else 0 }
                recentsGesture.release(event.getX(pointer), event.getY(pointer))
                recentsSequence = false
                recentsTouchId = MotionEvent.INVALID_POINTER_ID
                return false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!recentsSequence) return false
                recentsGesture.cancel()
                recentsSequence = false
                recentsTouchId = MotionEvent.INVALID_POINTER_ID
                return false
            }
        }
        return false
    }

    private fun handleDrawerGesture(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drawerVelocity?.recycle(); drawerVelocity = null
                drawerGesture.down(event.x, event.y, width, height, maxOf(bottomSafe, dp(24)),
                    pullSearchEligible() && !isPointOnFolderTile(event.x, event.y))
                if (drawerGesture.state == HomeAppDrawerGesture.State.TRACKING) {
                    drawerTouchId = event.getPointerId(event.actionIndex)
                    drawerVelocity = VelocityTracker.obtain().apply { addMovement(event) }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                drawerGesture.cancel(); drawerTouchId = MotionEvent.INVALID_POINTER_ID
                drawerVelocity?.recycle(); drawerVelocity = null
                if (drawerOwnsTouch) closeAppDrawer(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (drawerTouchId == MotionEvent.INVALID_POINTER_ID) return false
                val index = event.findPointerIndex(drawerTouchId)
                if (index < 0) {
                    drawerGesture.cancel(); drawerTouchId = MotionEvent.INVALID_POINTER_ID
                    drawerVelocity?.recycle(); drawerVelocity = null
                    if (drawerOwnsTouch) closeAppDrawer(true)
                    return false
                }
                drawerVelocity?.addMovement(event)
                if (drawerGesture.move(event.getX(index), event.getY(index))) {
                    val panel = openAppDrawer()
                    val p = drawerGesture.progress
                    panel.setDragProgress(p)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (drawerTouchId == MotionEvent.INVALID_POINTER_ID) return false
                drawerVelocity?.addMovement(event); drawerVelocity?.computeCurrentVelocity(1000)
                val velocity = drawerVelocity?.getYVelocity(drawerTouchId) ?: 0f
                val dragging = drawerGesture.state == HomeAppDrawerGesture.State.DRAGGING
                val shouldOpen = event.actionMasked == MotionEvent.ACTION_UP && drawerGesture.release(velocity / d)
                drawerGesture.cancel(); drawerTouchId = MotionEvent.INVALID_POINTER_ID
                drawerVelocity?.recycle(); drawerVelocity = null
                if (dragging) {
                    if (shouldOpen) {
                        appDrawer?.settleOpen(velocity)
                    } else closeAppDrawer(true)
                    return true
                }
            }
        }
        return false
    }
    /** Home pull-down-to-search: elastic crystal lens + live workspace depth, morphing into Spotlight glass search. */
    private fun handlePullSearch(event: MotionEvent): Boolean {
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                recyclePullVelocity()
                if(pullSearchEligible() && !isPointOnFolderTile(event.x, event.y)) {
                    val dockLimit = if (dock.top > topSafe + dp(120)) dock.top - dp(12) else (height * 0.78f).roundToInt()
                    val topLane = maxOf((height * 0.72f), dockLimit.toFloat())
                    pullGesture.down(event.x, event.y, width, topLane, true, edgeMarginFraction = 0.06f)
                    if(pullGesture.state==HomePullSearchGesture.State.TRACKING) {
                        pullTouchId=event.getPointerId(event.actionIndex)
                        pullVelocity = android.view.VelocityTracker.obtain().apply { addMovement(event) }
                        return false
                    }
                }
                pullTouchId=MotionEvent.INVALID_POINTER_ID
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if(pullGesture.state!=HomePullSearchGesture.State.IDLE) {
                    pullGesture.cancel(); cancelPullSearch(); pullTouchId=MotionEvent.INVALID_POINTER_ID
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if(pullTouchId==MotionEvent.INVALID_POINTER_ID) return false
                val index=event.findPointerIndex(pullTouchId)
                if(index<0) { cancelPullSearch(); return false }
                pullVelocity?.addMovement(event)
                val px = event.getX(index)
                val py = event.getY(index)
                if(pullGesture.state==HomePullSearchGesture.State.TRACKING) {
                    pullGesture.move(px, py)
                    // Only abort when HomePullSearchGesture explicitly rejected a horizontal/upward move.
                    if(pullGesture.state==HomePullSearchGesture.State.IDLE) {
                        cancelPullSearch()
                        pullTouchId=MotionEvent.INVALID_POINTER_ID
                        return false
                    }
                    if(pullGesture.state==HomePullSearchGesture.State.TRACKING) return false
                } else if(pullGesture.state==HomePullSearchGesture.State.PULLING) {
                    pullGesture.move(px, py)
                }
                if(pullGesture.state==HomePullSearchGesture.State.PULLING) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val open=pullGesture.progress>=.72f
                    pullSearch.setPull(pullGesture.progress,open)
                    pullSearch.show()
                    val pullDepth = (pullGesture.progress * 0.76f).coerceIn(0f, 0.80f)
                    setSearchPullDepth(pullDepth, animated = false, updatePullVeil = true)
                    searchButton.alpha = (1f - pullDepth * 1.15f).coerceIn(0f, 1f)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if(pullTouchId==MotionEvent.INVALID_POINTER_ID) return false
                val pulling=pullGesture.state==HomePullSearchGesture.State.PULLING
                var vy = 0f
                pullVelocity?.let { vt ->
                    vt.addMovement(event)
                    vt.computeCurrentVelocity(1000)
                    vy = vt.getYVelocity(pullTouchId)
                }
                // The visible ready/cancel indicator is the release contract, even for a fast flick.
                val distOpen = pullGesture.release()
                val open=event.actionMasked==MotionEvent.ACTION_UP && pulling && distOpen
                recyclePullVelocity()
                pullTouchId=MotionEvent.INVALID_POINTER_ID
                parent?.requestDisallowInterceptTouchEvent(false)
                if(open) openSearchFromPull(vy) else cancelPullSearch()
                // A tap in the gesture lane is still a normal tap, not a search.
                return pulling && event.actionMasked==MotionEvent.ACTION_UP
            }
        }
        return false
    }
    private fun openSearchFromPull(releaseVelocityPx: Float = 0f) {
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        pullOpenVelocityPx = releaseVelocityPx.coerceAtLeast(0f)
        pullSearch.handoffIntoSheet()
        pullGesture.cancel()
        recyclePullVelocity()
        pullTouchId=MotionEvent.INVALID_POINTER_ID
        pullOwnsTouch=false
        openSearchSheet(fromPull=true)
    }
    private fun cancelPullSearch() {
        val hadPull = pullSearch.visibility == VISIBLE || pullBlurScrim.visibility == VISIBLE ||
            pullGesture.state != HomePullSearchGesture.State.IDLE
        pullGesture.cancel()
        recyclePullVelocity()
        pullTouchId=MotionEvent.INVALID_POINTER_ID
        pullOwnsTouch=false
        pullSearch.hide()
        if(hadPull && searchOverlay==null && folderWindow==null) {
            setSearchPullDepth(0f, animated=true, updatePullVeil=true)
            searchButton.animate().cancel()
            searchButton.animate().translationY(0f).alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(360L).setInterpolator(spotlightSoftEase).start()
        } else if (searchOverlay == null) {
            pullBlurScrim.animate().cancel()
            pullBlurScrim.alpha = 0f
            pullBlurScrim.visibility = GONE
        }
        parent?.requestDisallowInterceptTouchEvent(false)
    }
    private fun setFolderDropTarget(targetId:String?) {
        if(hoveredFolderTargetId==targetId) return
        val prev=hoveredFolderTargetId
        hoveredFolderTargetId=targetId
        if(prev!=null) workspaceItems().firstOrNull { it.tag==prev }?.let { v ->
            v.translationZ=0f
            (v as? HomeEditItemView)?.setDropTargetExpanded(false)
            (v.parent as? View)?.invalidate()
        }
        if(targetId!=null) workspaceItems().firstOrNull { it.tag==targetId }?.let { v ->
            v.translationZ=dp(4).toFloat()
            (v as? HomeEditItemView)?.setDropTargetExpanded(true)
            (v.parent as? View)?.invalidate()
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }
    /** Lock-screen-style flying icon zoom into the exact 2x2 mini-slot + mini-icon bloom + jelly gulp. */
    private fun playFolderAbsorbAnimation(folderId:String, appKey:String?, dropPoint:Pair<Float,Float>?) {
        val wasPending=appKey!=null && pendingAbsorbSlot?.first==folderId && pendingAbsorbSlot?.second==appKey
        pendingAbsorbSlot=null
        val targetView=workspaceItems().firstOrNull { it.tag==folderId } as? HomeEditItemView ?: return
        val folderItem=controller.layout.items.firstOrNull { it.id==folderId }
        val allKeys=folderItem?.target?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
        val slotIdx=if(appKey!=null) allKeys.indexOf(appKey) else -1
        val slotView=if(slotIdx in 0..3) ((targetView.getChildAt(0) as? ViewGroup)?.getChildAt(0) as? GridLayout)?.getChildAt(slotIdx) else null
        targetView.playFolderAbsorbBounce()
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        val key=appKey
        val drawable=if(key!=null) controller.apps.find { it.key==key }?.iconFor(controller.iconMode)?.constantState?.newDrawable()?.mutate() else null
        if(drawable==null) {
            // Never leave a pending mini-icon stuck invisible when there is no drawable to fly.
            if(slotIdx in 0..3) animateFolderMiniSlotIn(targetView,slotIdx,0L)
            return
        }
        val iconSize=dp(58)
        val tLoc=IntArray(2); val hLoc=IntArray(2)
        getLocationInWindow(hLoc)
        val endCx: Float
        val endCy: Float
        if(slotView!=null && slotView.width>0 && slotView.height>0) {
            slotView.getLocationInWindow(tLoc)
            endCx=(tLoc[0]-hLoc[0])+slotView.width*0.5f
            endCy=(tLoc[1]-hLoc[1])+slotView.height*0.5f
        } else {
            targetView.getLocationInWindow(tLoc)
            val tileW=minOf(targetView.width.toFloat().coerceAtLeast(dp(60).toFloat()),dp(60).toFloat())
            val tileLeft=(tLoc[0]-hLoc[0])+(targetView.width-tileW)*0.5f
            val tileTop=(tLoc[1]-hLoc[1])+dp(2).toFloat()
            if(slotIdx in 0..3) {
                val col=slotIdx%2; val row=slotIdx/2
                endCx=tileLeft+dp(6)+(col+0.5f)*dp(24)
                endCy=tileTop+dp(6)+(row+0.5f)*dp(24)
            } else {
                endCx=(tLoc[0]-hLoc[0])+targetView.width*0.5f
                endCy=tileTop+tileW*0.5f
            }
        }
        val startCx=dropPoint?.first ?: endCx
        val startCy=dropPoint?.second ?: (endCy-dp(18))
        val targetScale=if(slotIdx in 0..3) (dp(20).toFloat()/iconSize.toFloat()).coerceIn(0.28f,0.44f) else 0.22f
        val ghostStyle=controller.resolvedIconStyle(key)
        val ghost=HomeSurfaceFrame(context,16f,matte=controller.iconMode==HomeIconMode.DARK).apply {
            isClickable=false; isFocusable=false
            elevation=dp(16).toFloat()
            setCustomFillColor(ghostStyle.tileColor)
            addView(ImageView(context).apply {
                setImageDrawable(drawable)
                scaleType=ImageView.ScaleType.FIT_CENTER
                val pad=if(ghostStyle.useMatteTile) dp(6) else 0
                setPadding(pad,pad,pad,pad)
                colorFilter=HomeIconTint.glyphFilterFor(ghostStyle)
            },LayoutParams(-1,-1))
        }
        addView(ghost,LayoutParams(iconSize,iconSize))
        layoutFloatingChild(ghost,iconSize,iconSize)
        ghost.translationX=startCx-iconSize*0.5f
        ghost.translationY=startCy-iconSize*0.5f
        ghost.scaleX=1.06f; ghost.scaleY=1.06f; ghost.alpha=0.98f
        ghost.animate()
            .translationX(endCx-iconSize*0.5f)
            .translationY(endCy-iconSize*0.5f)
            .scaleX(targetScale).scaleY(targetScale)
            .alpha(0f)
            .setDuration(240L)
            .setInterpolator(android.view.animation.AccelerateDecelerateInterpolator())
            .withEndAction { (ghost.parent as? ViewGroup)?.removeView(ghost) }
            .start()
        if(slotIdx in 0..3) {
            if(wasPending) animateFolderMiniSlotIn(targetView,slotIdx,125L)
            else if(slotView!=null) {
                slotView.animate().cancel()
                slotView.alpha=1f; slotView.scaleX=0.76f; slotView.scaleY=0.76f
                slotView.animate().scaleX(1f).scaleY(1f).setStartDelay(110L).setDuration(250L)
                    .setInterpolator(OvershootInterpolator(2.2f)).start()
            }
        }
    }
    /**
     * Liquid-glass drop settle matching the app's lock-screen / folder / reflow motion language:
     * zero 1-frame flash and zero rewind teleport — fades seamlessly from the ghost's exact live
     * opacity right inside its target cell with a soft, damped anisotropic spring breath and a
     * subtle clamped directional inertia nudge.
     */
    private fun animateDroppedItemLanding(
        view: View,
        itemId: String,
        fromAlpha: Float,
        moved: Boolean,
        residualTx: Float,
        residualTy: Float,
        dropPoint: Pair<Float,Float>?,
        grabOffset: Pair<Float,Float>?
    ) {
        if(!active) { restoreItemVisibility(view); return }
        if(view.width<=0 || view.height<=0) { restoreItemVisibility(view); return }
        val isWidget=controller.layout.items.firstOrNull { it.id==itemId }?.kind !in listOf("app","folder")
        cancelDropSprings()
        view.animate().cancel()
        view.translationX=0f; view.translationY=0f
        view.scaleX=1f; view.scaleY=1f
        // Combine any tiny live drag-ghost glide with a soft directional bias toward release,
        // tightly capped so the item settles organically INSIDE its cell instead of snapping back.
        val maxNudge=if(isWidget) dp(7).toFloat() else dp(11).toFloat()
        var nudgeX=residualTx.coerceIn(-maxNudge,maxNudge)
        var nudgeY=residualTy.coerceIn(-maxNudge,maxNudge)
        if(moved && dropPoint!=null && kotlin.math.abs(nudgeX)<0.5f && kotlin.math.abs(nudgeY)<0.5f) {
            val vLoc=IntArray(2); val hLoc=IntArray(2)
            view.getLocationInWindow(vLoc); getLocationInWindow(hLoc)
            val restCx=(vLoc[0]-hLoc[0])+view.width*0.5f
            val restCy=(vLoc[1]-hLoc[1])+view.height*0.5f
            val gx=grabOffset?.first ?: (view.width*0.5f)
            val gy=grabOffset?.second ?: (view.height*0.5f)
            val releaseCx=dropPoint.first+(view.width*0.5f-gx)
            val releaseCy=dropPoint.second+(view.height*0.5f-gy)
            nudgeX=((releaseCx-restCx)*0.16f).coerceIn(-maxNudge,maxNudge)
            nudgeY=((releaseCy-restCy)*0.16f).coerceIn(-maxNudge,maxNudge)
        }
        val baseScale=when {
            !moved -> if(isWidget) 0.965f else 0.94f
            isWidget -> 0.935f
            else -> 0.875f
        }
        // Subtle anisotropic squash along movement axis (same vocabulary as HomeReflowMotion).
        val mag=kotlin.math.hypot(nudgeX.toDouble(),nudgeY.toDouble()).toFloat()
        val bias=if(mag>1f && moved) ((mag/maxNudge).coerceIn(0f,1f)*(if(isWidget) 0.018f else 0.036f)) else 0f
        val ax=if(mag>1f) kotlin.math.abs(nudgeX)/mag else 0f
        val ay=if(mag>1f) kotlin.math.abs(nudgeY)/mag else 0f
        val startSx=(baseScale+bias*(ax-ay)).coerceIn(0.82f,1.03f)
        val startSy=(baseScale+bias*(ay-ax)).coerceIn(0.82f,1.03f)

        val editView=view as? HomeEditItemView
        val target: View = editView?.prepareDropSettleBody(startSx,startSy,nudgeX,nudgeY) ?: view.apply {
            scaleX=startSx; scaleY=startSy; translationX=nudgeX; translationY=nudgeY
        }
        // Seamless opacity blend directly from the live drag ghost's alpha (no 1-frame snap to 1.0).
        val startAlpha=fromAlpha.coerceIn(0.32f,1f)
        view.alpha=startAlpha
        view.translationZ=if(moved) dp(4).toFloat() else 0f
        if(startAlpha<0.99f) {
            view.animate().alpha(1f).setDuration(if(moved) 175L else 120L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.65f))
                .setListener(object : AnimatorListenerAdapter() {
                    private fun restore() {
                        view.animate().setListener(null)
                        if (dragId != itemId && !revealApplied && !entranceRunning) view.alpha = 1f
                    }
                    override fun onAnimationEnd(animation: Animator) = restore()
                    override fun onAnimationCancel(animation: Animator) = restore()
                }).start()
        }
        fun track(spring:SpringAnimation, goal:Float, clearZ:Boolean=false) {
            activeDropSprings.add(spring)
            spring.addUpdateListener { _, _, _ ->
                editView?.notifyBodyOverflow()
                if (target is HomeGlassFrame) target.invalidateIfMoved()
            }
            spring.addEndListener { _, _, _, _ ->
                activeDropSprings.remove(spring)
                editView?.notifyBodyOverflow()
                if (target is HomeGlassFrame) target.requestGlassRefresh()
                if(clearZ && activeDropSprings.isEmpty()) view.translationZ=0f
            }
            spring.animateToFinalPosition(goal)
        }
        val moveStiff=if(isWidget) 320f else 350f
        val moveDamp=if(isWidget) 0.78f else 0.72f
        val sxStiff=if(isWidget) 350f else 380f
        val syStiff=if(isWidget) 330f else 355f
        val scaleDamp=if(isWidget) 0.68f else 0.60f
        if(kotlin.math.abs(nudgeX)>0.4f) track(springFor(target,DynamicAnimation.TRANSLATION_X,moveStiff,moveDamp),0f)
        else target.translationX=0f
        if(kotlin.math.abs(nudgeY)>0.4f) track(springFor(target,DynamicAnimation.TRANSLATION_Y,moveStiff,moveDamp),0f)
        else target.translationY=0f
        track(springFor(target,DynamicAnimation.SCALE_X,sxStiff,scaleDamp),1f,clearZ=true)
        track(springFor(target,DynamicAnimation.SCALE_Y,syStiff,scaleDamp),1f,clearZ=true)
        if(moved) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
    private fun clearFolderDissolveGhosts() {
        if (activeFolderDissolveGhosts.isEmpty()) return
        val copy = activeFolderDissolveGhosts.toList()
        activeFolderDissolveGhosts.clear()
        copy.forEach { g ->
            g.animate().setListener(null)
            g.animate().cancel()
            if (g.parent === this) removeView(g)
        }
    }
    /** Lightweight frosted capsule dissolve played over a newly previewed folder when cancelled mid-drag. */
    private fun spawnFolderCancelDissolveGhost(folderView: View) {
        val tile = (folderView as? ViewGroup)?.getChildAt(0) ?: folderView
        val tw = tile.width
        val th = tile.height
        if (tw <= 2 || th <= 2) return
        val hLoc = IntArray(2); val tLoc = IntArray(2)
        getLocationInWindow(hLoc)
        tile.getLocationInWindow(tLoc)
        val left = (tLoc[0] - hLoc[0]).toFloat()
        val top = (tLoc[1] - hLoc[1]).toFloat()
        val ghost = View(context).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 18f * d
                setColor(Color.argb(122, 36, 40, 52))
                setStroke(maxOf(1, (1f * d).roundToInt()), Color.argb(92, 255, 255, 255))
            }
            translationX = left
            translationY = top
            pivotX = tw * 0.5f
            pivotY = th * 0.5f
            scaleX = 1.06f
            scaleY = 1.06f
            alpha = 0.92f
        }
        addView(ghost, LayoutParams(tw, th))
        activeFolderDissolveGhosts.add(ghost)
        var cleaned = false
        fun cleanup() {
            if (cleaned) return
            cleaned = true
            ghost.animate().setListener(null)
            activeFolderDissolveGhosts.remove(ghost)
            if (ghost.parent === this) removeView(ghost)
        }
        ghost.animate()
            .scaleX(0.72f).scaleY(0.72f)
            .alpha(0f)
            .setDuration(220L)
            .setInterpolator(sheetEase)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = cleanup()
                override fun onAnimationCancel(animation: Animator) = cleanup()
            }).start()
    }
    private fun clearFolderHover(restore:Boolean) {
        removeCallbacks(folderHover); removeCallbacks(reorderHover); folderDwell.clear(); hoverCell=null
        setFolderDropTarget(null)
        if(restore) {
            pendingAbsorbSlot=null
            val session = dragSession
            val prevFolderId = session?.groupedFolderId
            val wasExistingFolder = session?.groupedExisting == true
            val prevFolderItem = prevFolderId?.let { fid -> controller.layout.items.firstOrNull { it.id == fid } }
            val prevFolderView = prevFolderId?.let { fid -> workspaceItems().firstOrNull { it.tag == fid } }
            session?.clearFolderPreview()?.let { restored ->
                val wasMissing=dragId!=null && workspaceItems().none { it.tag==dragId }
                if (!wasExistingFolder && active && isAttachedToWindow && prevFolderView != null &&
                    prevFolderView.width > 0 && prevFolderView.height > 0) {
                    spawnFolderCancelDissolveGhost(prevFolderView)
                }
                applyEditLayout(restored)
                if (!wasExistingFolder && prevFolderItem != null) {
                    val restoredTargetId = restored.firstOrNull {
                        it.id != dragId && it.page == prevFolderItem.page && it.cell == prevFolderItem.cell
                    }?.id
                    if (restoredTargetId != null) {
                        val targetView = workspaceItems().firstOrNull { it.tag == restoredTargetId }
                        (targetView as? HomeEditItemView)?.playFolderCancelRestoreBounce()
                    }
                } else if (wasExistingFolder && prevFolderId != null) {
                    val folderView = workspaceItems().firstOrNull { it.tag == prevFolderId }
                    (folderView as? HomeEditItemView)?.playFolderCancelReleaseBounce()
                }
                if(wasMissing) {
                    workspaceItems().firstOrNull { it.tag==dragId }?.let { ghost ->
                        ghost.animate().cancel()
                        ghost.alpha=0.14f
                        ghost.animate().alpha(activeDragSourceAlpha()).setDuration(220L)
                            .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f)).start()
                        (ghost as? HomeEditItemView)?.playGhostAppearBounce(0.78f)
                    }
                }
            }
        }
    }
    private fun inFolderCenter(target:Pair<Int,Int>,x:Float,y:Float,existingFolder:Boolean=false):Boolean {
        val cw=if(target.first==-1) dock.width/4f else pager.width/4f
        val ch=if(target.first==-1) dock.height.toFloat() else pager.height/6f
        val left=if(target.first==-1) dock.left+target.second*cw else pager.left+target.second%4*cw
        val top=if(target.first==-1) dock.top.toFloat() else pager.top+target.second/4*ch
        val rx=if(existingFolder) .43f else .28f
        val ry=if(existingFolder) .45f else .30f
        return kotlin.math.abs(x-(left+cw/2))<cw*rx && kotlin.math.abs(y-(top+ch/2))<ch*ry
    }
    private fun previewDrag(x:Float,y:Float,dropping:Boolean=false) {
        val session=dragSession ?: return
        val item=session.draggedItem
        val target=dropTarget(item,x,y)
        val grouped=controller.layout.items.firstOrNull { it.id==session.groupedFolderId }
        if(grouped!=null) {
            if(target==(grouped.page to grouped.cell) && inFolderCenter(target,x,y,true)) return
            clearFolderHover(true)
        }
        val candidate=session.folderCandidate(target.first,target.second)
        val isExistingFolder=candidate?.kind=="folder"
        if(dropping && isExistingFolder && candidate!=null && inFolderCenter(target,x,y,true)) {
            // Direct drop onto an existing folder immediately absorbs the app inside
            // while holding the newly added 2x2 mini-slot hidden until the ghost arrives.
            clearFolderHover(false)
            pendingAbsorbSlot=candidate.id to item.target
            val merged=session.previewFolder(candidate.id,candidate.id)
            if(merged!=null) applyEditLayout(merged) else pendingAbsorbSlot=null
            return
        }
        if(!dropping && candidate!=null) {
            if(inFolderCenter(target,x,y,isExistingFolder)) {
                removeCallbacks(reorderHover)
                setFolderDropTarget(candidate.id)
                val old=folderDwell.targetId
                val remaining=folderDwell.enter(candidate.id,android.os.SystemClock.uptimeMillis())
                if(old!=candidate.id) { removeCallbacks(folderHover); postDelayed(folderHover,remaining) }
                hoverCell=target
            } else {
                setFolderDropTarget(null)
                val wasCenter=folderDwell.targetId!=null
                removeCallbacks(folderHover); folderDwell.clear()
                if(hoverCell!=target || wasCenter) { removeCallbacks(reorderHover); postDelayed(reorderHover,140L) }
                hoverCell=target
            }
        } else {
            clearFolderHover(false)
            session.preview(target.first,target.second)?.let { applyEditLayout(it) }
        }
        if(!dragMovedFromOrigin && dragOriginSlot!=null && target!=dragOriginSlot) {
            dragMovedFromOrigin=true
            workspaceItems().firstOrNull { it.tag==dragId }?.let { ghost ->
                ghost.animate().cancel()
                ghost.alpha=0.64f
                ghost.animate().alpha(activeDragSourceAlpha()).setDuration(230L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f)).start()
                (ghost as? HomeEditItemView)?.playGhostAppearBounce(0.88f)
            }
        }
    }
    private fun finishDrag(commit:Boolean) {
        val session=dragSession ?: return
        val endedId=dragId
        val droppedId=if(commit) dragId else null
        val moved=commit && dragMovedFromOrigin
        val startedOutsideEdit=dragStartedOutsideEdit
        val folderId=if(commit) session.groupedFolderId else null
        val intoExisting=commit && session.groupedExisting
        val absorbedKey=if(commit) session.groupedAppKey else null
        val dropPt=lastDragPoint
        val grab=dragGrabOffset
        val openMenuAfterHold=startedOutsideEdit && commit && !moved && folderId==null && active && endedId!=null
        val shouldSettleDrop=commit && active && folderId==null && droppedId!=null
        val liveDropped=if(shouldSettleDrop) findWorkspaceView(droppedId) else null
        val fromAlpha=liveDropped?.alpha ?: activeDragSourceAlpha()
        val residualTx=liveDropped?.translationX ?: 0f
        val residualTy=liveDropped?.translationY ?: 0f
        cancelDropSprings()
        dragGhostMotion.finish()
        clearFolderHover(false)
        if(!commit || !intoExisting) pendingAbsorbSlot=null
        if(!commit && (moved || session.baseline != controller.layout.items)) applyEditLayout(session.baseline)
        dragGhostMotion.finish()
        val pc = pager.childCount
        for (p in 0 until pc) {
            val pg = pager.getChildAt(p) as? ViewGroup ?: continue
            for (i in 0 until pg.childCount) {
                val v = pg.getChildAt(i)
                (v as? HomeEditItemView)?.cancelPullOpen()
                if(!shouldSettleDrop || v.tag!=droppedId) restoreItemVisibility(v)
            }
        }
        for (i in 0 until dock.childCount) {
            val v = dock.getChildAt(i)
            (v as? HomeEditItemView)?.cancelPullOpen()
            if(!shouldSettleDrop || v.tag!=droppedId) restoreItemVisibility(v)
        }
        if(endedId!=null) {
            lastDraggedItemId=endedId
            lastDragEndedAtMs=android.os.SystemClock.uptimeMillis()
        }
        dragId=null; dragSession=null; lastDragPoint=null; dragCommitted=false
        dragMovedFromOrigin=false; dragStartedOutsideEdit=false; dragOriginSlot=null; dragGrabOffset=null
        queuedDrop=null; queuedDragEnd=null
        edgeDirection=0; removeCallbacks(edgeScroll)
        // A software drag shadow or a temporary hidden/reparented folder must never leave
        // its cached display list flat or sampling its former wallpaper position.
        if (endedId != null && controller.layout.items.any { it.id == endedId && it.kind == "folder" }) {
            (findWorkspaceView(endedId) as? ViewGroup)?.getChildAt(0)
                ?.let { (it as? HomeGlassFrame)?.requestGlassRefresh() }
        }
        val layoutChanged = moved || folderId != null || session.baseline != controller.layout.items
        if (layoutChanged) {
            lastLayout=controller.layout.items.map { it.copy() }
            layoutRevision++; cellsDirty = true; dockLayoutDirty = true; prewarmDirty = true; jiggleParamsDirty = true
        }
        controller.endWorkspaceEdit()
        if(commit && layoutChanged) {
            // Suppress redundant full rebuild() triggered by controller.persist() since views are already synced.
            suppressPersistRebuild = true
            try {
                controller.persist()
            } finally {
                suppressPersistRebuild = false
            }
        }
        if(openMenuAfterHold) setEditing(false)
        if(layoutChanged) {
            populateVisiblePages(); requestLayout()
        }
        if(folderId!=null) {
            if(intoExisting) {
                if(active) post { playFolderAbsorbAnimation(folderId,absorbedKey,dropPt) }
                else {
                    pendingAbsorbSlot=null
                    val updated=controller.layout.items.firstOrNull { it.id==folderId }
                    val v=workspaceItems().firstOrNull { it.tag==folderId } as? ViewGroup
                    if(updated!=null && v!=null) updateFolderTileInPlace(v,updated)
                }
            } else {
                setEditing(false)
                controller.layout.items.firstOrNull { it.id==folderId }?.let { folder -> if(active) showFolder(folder) }
            }
        } else if(shouldSettleDrop && droppedId!=null) {
            // Start drop settle synchronously (frame 0) so the ghost NEVER flashes to alpha=1.0
            // or teleports backward on the frame after release.
            val targetView=workspaceItems().firstOrNull { it.tag==droppedId }
            if(targetView!=null) {
                animateDroppedItemLanding(targetView,droppedId,fromAlpha,moved,residualTx,residualTy,dropPt,grab)
            }
            if(openMenuAfterHold) {
                post {
                    val targetItem=controller.layout.items.firstOrNull { it.id==droppedId }
                    if(targetItem!=null && glassOverlay==null && dragId==null && active) {
                        showItemMenu(targetItem)
                    }
                }
            }
        }
    }
    private fun handleDrag(event: DragEvent): Boolean {
        if(!active) return false
        when(event.action) {
            DragEvent.ACTION_DRAG_STARTED -> return dragSession!=null && event.localState==dragId
            DragEvent.ACTION_DRAG_LOCATION -> {
                lastDragPoint=event.x to event.y
                val direction=if(event.x<dp(30)) -1 else if(event.x>width-dp(30)) 1 else 0
                if(direction!=edgeDirection) { removeCallbacks(edgeScroll); edgeDirection=direction; if(direction!=0) postDelayed(edgeScroll,if(controller.layout.items.find { it.id==dragId }?.kind in listOf("app","folder")) 500L else 1200L) }
                if(!pager.isMoving) previewDrag(event.x,event.y)
            }
            DragEvent.ACTION_DROP -> {
                if(dragSession==null) return false
                lastDragPoint=event.x to event.y
                dragCommitted=true
                if(pager.isMoving) {
                    // Resolve on the settled page. The drag shadow may be released
                    // during the edge-scroll animation.
                    queuedDrop=event.x to event.y
                } else previewDrag(event.x,event.y,true)
                return true
            }
            DragEvent.ACTION_DRAG_EXITED -> {
                clearFolderHover(true); lastDragPoint=null; queuedDrop=null
                edgeDirection=0; removeCallbacks(edgeScroll)
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                val commit=dragCommitted && event.result
                if(pager.isMoving || queuedDrop!=null) queuedDragEnd=commit
                else finishDrag(commit)
            }
        }
        return true
    }
    private fun beginWidgetResize(id: String) {
        pendingResizeCommit?.let { completeWidgetResize(it,true) }
        resizeSpring?.cancel(); reflowMotion.finish(); dragGhostMotion.finish(); cancelReveal(); resizeDelta=0f to 0f
        HomeEditItemView.interactiveBakeLimit = 1
        controller.beginWorkspaceEdit(); resizeSession=HomeEditSession(controller.layout,id)
        resizeBlocked=false; resizeBlockedSeq=0; resizeEngaged=false
        resizeTargetItem = controller.layout.items.firstOrNull { it.id == id }
        val activePage = pager.getChildAt(pager.currentPage.coerceIn(0, (pager.childCount - 1).coerceAtLeast(0))) as? ViewGroup
        val foundView = activePage?.let { p ->
            var match: View? = null
            for (i in 0 until p.childCount) {
                val c = p.getChildAt(i)
                if (c.tag == id) { match = c; break }
            }
            match
        } ?: workspaceItems().find { it.tag == id }
        resizeTargetView = foundView as? HomeEditItemView
        foundView?.apply {
            animate().cancel()
            translationX=0f; translationY=0f
            scaleX=1f; scaleY=1f
            pivotX=0f; pivotY=0f
            elevation=dp(12).toFloat()
            // The card itself is what follows the finger: no counter-scaled
            // content (which made the widget shrink into its own corner and
            // vanish) and no hardware layer (which blanked for a frame whenever
            // the layer was reallocated). Only real HomeGlassFrame descendants
            // re-record on scale; matte HomeBuiltinView & AppWidgetHostView stay
            // on pure RenderThread scaling (no 60–120Hz CPU Canvas redraws!).
            val resizing=this
            val body = (resizing as? ViewGroup)?.getChildAt(0)
            val needsGlassUpdate = body != null && body !is HomeSurfaceFrame && body !is ExternalWidgetGlassFrame
            resizeSpring=HomeResizeSpring(resizing).apply { onPresentation={ _, _ ->
                if (needsGlassUpdate) refreshGlassFramesOnly(resizing)
            } }
            (this as? HomeEditItemView)?.apply {
                resetBodyMotion()
                setResizeBlocked(false)
                setResizeCaption("${resizeSession?.anchor?.spanX ?: 1} × ${resizeSession?.anchor?.spanY ?: 1}")
            }
        }
        if (perf.isSamplingActive) syncPerfHomeContext()
    }
    private fun previewWidgetResize(dx: Float,dy: Float) {
        val session=resizeSession ?: return
        if(!resizeEngaged) {
            if(kotlin.math.abs(dx)<4f*d && kotlin.math.abs(dy)<4f*d) return
            resizeEngaged=true
        }
        resizeDelta=dx to dy
        val pw = pager.width
        val ph = pager.height
        val cw=pw/4f; val ch=ph/6f
        val previewLayout = session.preview(dx,dy,cw,ch)
        if (previewLayout != null) {
            applyEditLayout(previewLayout)
            resizeTargetItem = controller.layout.items.firstOrNull { it.id == session.id }
        }
        // No larger cell fits: bounce the frame along the blocked pull direction
        // whenever entering a blocked state or crossing into a deeper blocked step.
        val blockedNow=session.blocked
        val blockedSeqNow=session.blockedSeq
        val targetView = resizeTargetView?.takeIf { it.isAttachedToWindow && it.tag == session.id }
            ?: (workspaceItems().firstOrNull { it.tag==session.id } as? HomeEditItemView).also { resizeTargetView = it }
        if(blockedNow && (!resizeBlocked || blockedSeqNow!=resizeBlockedSeq)) {
            targetView?.bounceBlocked(session.blockedDirX.toFloat(),session.blockedDirY.toFloat())
        }
        resizeBlocked=blockedNow
        resizeBlockedSeq=blockedSeqNow
        targetView?.setResizeBlocked(blockedNow)
        val item = resizeTargetItem?.takeIf { it.id == session.id }
            ?: controller.layout.items.first { it.id==session.id }.also { resizeTargetItem = it }
        val gap=dp(12)
        val minW=cw-gap; val minH=ch-gap
        val maxW=item.spanX*cw-gap; val maxH=item.spanY*ch-gap
        val shiftCols=(session.anchor.cell%4)-(item.cell%4)
        val shiftRows=(session.anchor.cell/4)-(item.cell/4)
        val resist=if(blockedNow) .20f else .28f
        val reachX=cw*(if(blockedNow) .40f else .55f)
        val reachY=ch*(if(blockedNow) .40f else .55f)
        // Resistance at the reserved edge: the widget stretches with the finger
        // and elastically rebounds back to the last valid cell on release.
        fun rubber(raw:Float,min:Float,max:Float,reach:Float):Float = when {
            raw<min -> min-(min-raw)*resist/(1f+(min-raw)/reach)
            raw>max -> max+(raw-max)*resist/(1f+(raw-max)/reach)
            else -> raw
        }
        val w=rubber((session.anchor.spanX+shiftCols)*cw-gap+dx,minW,maxW,reachX)
        val h=rubber((session.anchor.spanY+shiftRows)*ch-gap+dy,minH,maxH,reachY)
        resizeSpring?.target(w,h)
        val caption=if(blockedNow) "${item.spanX} × ${item.spanY} • لا مساحة" else "${item.spanX} × ${item.spanY}"
        targetView?.setResizeCaption(caption)
    }
    private fun shouldRebuildFolderTile(existing: View?, item: HomeItem): Boolean {
        if(existing==null || item.kind!="folder") return false
        val group=existing as? ViewGroup ?: return false
        if(group.getChildAt(0)?.tag != item.target) return true
        return group.getChildAt(1)?.tag != "${item.customTitle}\u0000${item.titleColor}"
    }
    private fun applyEditLayout(result: List<HomeItem>) {
        val views=workspaceItems().associateBy { it.tag }
        val activePageView = pager.getChildAt(pager.currentPage.coerceIn(0, (pager.childCount - 1).coerceAtLeast(0)))
        val prevById = HashMap<String, HomeItem>(controller.layout.items.size * 2 + 4)
        for (i in 0 until controller.layout.items.size) {
            val prev = controller.layout.items[i]
            prevById[prev.id] = prev
        }
        val movedIds = HashSet<Any?>(16)
        for (i in 0 until result.size) {
            val next = result[i]
            val old = prevById[next.id]
            if (old == null || old.page != next.page || old.cell != next.cell || old.spanX != next.spanX || old.spanY != next.spanY) {
                movedIds.add(next.id)
                if (next.inDock || old?.inDock == true) dockLayoutDirty = true
            }
        }
        // Scope FLIP reflow capture strictly to dock/active-page or actually-moved tiles
        // instead of measuring & resetting 100+ stationary icons on hidden off-screen pages.
        reflowMotion.capture(views.values.filter {
            it.tag != resizeSession?.id && it.tag != dragId &&
                (it.tag in movedIds || it.parent === activePageView || it.parent === dock)
        })
        val activeGhost=if(dragId!=null) views[dragId] else null
        if(activeGhost!=null && result.any { it.id==dragId }) dragGhostMotion.capture(listOf(activeGhost))
        else dragGhostMotion.finish()
        val retained=result.map { it.id }.toSet()
        views.filterKeys { it !in retained }.values.forEach {
            it.animate().cancel()
            val oldParent = it.parent as? ViewGroup
            oldParent?.removeView(it)
            (oldParent as? HomePageView)?.glassFramesDirty = true
        }
        controller.layout.items.clear(); controller.layout.items.addAll(result.map { it.copy() })
        layoutRevision++; cellsDirty = true; jiggleParamsDirty = true
        if (resizeSession == null) prewarmDirty = true
        val resizedOnlyCurrentPage = resizeSession != null && movedIds.isNotEmpty() && run {
            val cur = pager.currentPage
            var samePage = true
            for (i in 0 until result.size) {
                val next = result[i]
                if (next.id in movedIds && next.page != cur) { samePage = false; break }
            }
            samePage
        }
        ensurePages(controller.layout.pageCount)
        for(item in controller.layout.items) {
            val existing=views[item.id]
            val folderChanged=shouldRebuildFolderTile(existing,item)
            if(folderChanged && existing is ViewGroup) {
                // Refresh mini-icons & label in place so active hover/absorb scale bounces stay unclipped and smooth.
                updateFolderTileInPlace(existing,item)
            }
            val view=if(existing!=null) existing
                else if(item.inDock || kotlin.math.abs(item.page-pager.currentPage)<=1)
                    makeItem(item).apply { if(item.id==dragId) alpha=activeDragSourceAlpha() }
                else continue
            val parent=if(item.inDock) dock else pager.getChildAt(item.page) as? FrameLayout
            if(parent==null) continue
            if (item.kind == "folder" && item.id in movedIds) {
                ((view as? ViewGroup)?.getChildAt(0) as? HomeGlassFrame)?.requestGlassRefresh()
            }
            if(view.parent!==parent) {
                val oldParent = view.parent as? ViewGroup
                oldParent?.removeView(view)
                (oldParent as? HomePageView)?.glassFramesDirty = true
                parent.addView(view,LayoutParams(1,1))
                (parent as? HomePageView)?.glassFramesDirty = true
                if (item.kind == "app") {
                    ((view as? ViewGroup)?.getChildAt(1) as? TextView)?.visibility = if (item.inDock) GONE else VISIBLE
                    (view as? HomeEditItemView)?.invalidateAppSprite()
                } else if (item.kind == "folder") {
                    ((view as? ViewGroup)?.getChildAt(0) as? HomeGlassFrame)?.requestGlassRefresh()
                }
            }
        }
        if (resizedOnlyCurrentPage) {
            layoutCells(onlyPageIndex = pager.currentPage)
            pager.getChildAt(pager.currentPage)?.requestLayout()
            pager.requestLayout()
        } else {
            layoutCells()
        }
        requestLayout()
    }
    private fun finishWidgetResize(commit: Boolean) {
        val session=resizeSession ?: return
        pendingResizeCommit?.let { completeWidgetResize(it,true); return }
        if(!commit || !resizeEngaged) { completeWidgetResize(session.baseline,false); return }
        val result=session.settled(resizeDelta.first,resizeDelta.second,pager.width/4f,pager.height/6f)
            ?: controller.layout.items.map { it.copy() }
        val final=result.first { it.id==session.id }
        // Reserve the final cells now, then let the spring carry the already
        // presented size elastically into that exact rectangle. This also covers
        // a release that rounds up to a larger span than the last MOVE reserved.
        pendingResizeCommit=result
        applyEditLayout(result)
        val spring=resizeSpring
        val wasBlocked=resizeBlocked
        val blockedDirX=session.blockedDirX; val blockedDirY=session.blockedDirY
        if(spring==null) completeWidgetResize(result,true)
        else {
            spring.onSettled={ pendingResizeCommit?.let { completeWidgetResize(it,true) } }
            val (rawVx,rawVy)=spring.releaseVelocity()
            // Releasing from a blocked stretch snaps back with a crisp elastic recoil.
            val releaseVx=if(wasBlocked && blockedDirX>0) minOf(rawVx,-340f*d) else rawVx
            val releaseVy=if(wasBlocked && blockedDirY>0) minOf(rawVy,-340f*d) else rawVy
            post { spring.target(final.spanX*pager.width/4f-dp(12),final.spanY*pager.height/6f-dp(12),true,releaseVx,releaseVy) }
        }
    }
    private fun completeWidgetResize(result:List<HomeItem>,commit:Boolean) {
        val resizedId=resizeSession?.id
        val cachedTarget = resizeTargetView?.takeIf { it.tag == resizedId }
        resizeSpring?.cancel(); resizeSpring=null
        resizeBlocked=false; resizeBlockedSeq=0; resizeEngaged=false
        val layoutAlreadyApplied = controller.layout.items == result
        if (!layoutAlreadyApplied) {
            applyEditLayout(result)
        }
        pendingResizeCommit=null
        val targetView: View? = cachedTarget ?: resizedId?.let { id -> workspaceItems().firstOrNull { it.tag == id } }
        targetView?.let { view ->
            view.elevation = 0f
            (view as? HomeEditItemView)?.apply { setResizeBlocked(false); resetBodyMotion() }
            val card=(view as? ViewGroup)?.getChildAt(0) as? ViewGroup
            card?.getChildAt(0)?.apply { scaleX=1f; scaleY=1f }
        }
        resizeTargetView = null
        resizeTargetItem = null
        lastLayout=controller.layout.items.map { it.copy() }
        if (!layoutAlreadyApplied) {
            layoutRevision++; cellsDirty = true; jiggleParamsDirty = true
        }
        controller.endWorkspaceEdit()
        if(commit) {
            // Notify ONLY the single resized AppWidget via Binder IPC instead of every widget on all pages.
            targetView?.let { v ->
                findWidget(v)?.updateAppWidgetSize(
                    Bundle(),
                    (v.layoutParams.width/d).toInt(), (v.layoutParams.height/d).toInt(),
                    (v.layoutParams.width/d).toInt(), (v.layoutParams.height/d).toInt()
                )
            }
            // Keep resizeSession non-null across persist() so controller.onChanged skips a redundant rebuild().
            controller.persist()
        }
        resizeSession=null
        if (!pager.isMoving) HomeEditItemView.interactiveBakeLimit = HomeEditItemView.MAX_SPRITE_BAKES_PER_FRAME
        if (!layoutAlreadyApplied) {
            populateVisiblePages(); requestLayout()
        }
        refreshLiveGlass()
        if (perf.isSamplingActive) syncPerfHomeContext()
        scheduleSpritePrewarm()
    }
    private fun dropTarget(item: HomeItem, x: Float, y: Float): Pair<Int, Int> {
        if (y >= dock.top && item.kind in listOf("app", "folder")) return -1 to ((x - dock.left) / (dock.width / 4f).coerceAtLeast(1f)).toInt().coerceIn(0,3)
        val cw = (pager.width / 4f).coerceAtLeast(1f)
        val ch = (pager.height / 6f).coerceAtLeast(1f)
        // Preserve the user's exact fingertip grab offset on multi-cell widgets so
        // touching the lower-right side of a widget never teleports its anchor cell toward the finger.
        if (item.spanX > 1 || item.spanY > 1) {
            val grab = if (item.id == dragId) dragGrabOffset else null
            val topLeftX = if (grab != null) x - grab.first else x - (item.spanX * cw) * 0.5f
            val topLeftY = if (grab != null) y - grab.second else y - (item.spanY * ch) * 0.5f
            val col = ((topLeftX - pager.left) / cw).roundToInt().coerceIn(0, 4 - item.spanX)
            val row = ((topLeftY - pager.top) / ch).roundToInt().coerceIn(0, 6 - item.spanY)
            return pager.currentPage to row * 4 + col
        }
        val col = ((x - pager.left) / cw).toInt().coerceIn(0, 4 - item.spanX)
        val row = ((y - pager.top) / ch).toInt().coerceIn(0, 6 - item.spanY)
        return pager.currentPage to row * 4 + col
    }
    private fun layoutCells(pageWidth: Int = pager.width, pageHeight: Int = pager.height, onlyPageIndex: Int = -1) {
        if (pageWidth <= 0 || pageHeight <= 0) return
        val cw = pageWidth / 4f; val ch = pageHeight / 6f; val gap = dp(6)
        // v1.9.97: one policy decides the icon size per orientation (portrait 62 dp,
        // landscape 54 dp) so the grid stays proportional instead of hugging 64 dp everywhere.
        val maxIcon = (HomeLandscapePolicy.iconSizeDp(pageWidth, pageHeight) * d).toInt()
            .coerceAtMost(dp(64))
        val labelH = dp(20); val minIcon = dp(24)
        layoutItemsById.clear()
        val allItems = controller.layout.items
        for (k in 0 until allItems.size) {
            val it = allItems[k]
            if (it.page >= 0 && (onlyPageIndex < 0 || it.page == onlyPageIndex)) layoutItemsById[it.id] = it
        }
        val startP = if (onlyPageIndex in 0 until pager.childCount) onlyPageIndex else 0
        val endP = if (onlyPageIndex in 0 until pager.childCount) onlyPageIndex else pager.childCount - 1
        for (pageIndex in startP..endP) {
            val page = pager.getChildAt(pageIndex) as FrameLayout
            for (i in 0 until page.childCount) {
                val v = page.getChildAt(i)
                // A transiently missing item must never delete its icon; the
                // populate pass owns removal, and a real removal rebuilds anyway.
                val item = layoutItemsById[v.tag]?.takeIf { it.page == pageIndex } ?: continue
                val lp = v.layoutParams as FrameLayout.LayoutParams
                val nw = (cw * item.spanX).toInt() - gap * 2; val nh = (ch * item.spanY).toInt() - gap * 2
                val left = (item.cell % 4 * cw).toInt() + gap; val top = (item.cell / 4 * ch).toInt() + gap
                val wantGrav = Gravity.TOP or Gravity.START
                if (lp.width != nw || lp.height != nh || lp.leftMargin != left || lp.topMargin != top || lp.gravity != wantGrav) {
                    lp.width = nw; lp.height = nh; lp.leftMargin = left; lp.topMargin = top; lp.marginStart = left; lp.gravity = wantGrav; v.layoutParams = lp
                    if (item.kind == "widget" && resizeSession==null) findWidget(v)?.updateAppWidgetSize(Bundle(), (nw/d).toInt(), (nh/d).toInt(), (nw/d).toInt(), (nh/d).toInt())
                }
                if (item.kind == "app" || item.kind == "folder") {
                    val icon = (v as ViewGroup).getChildAt(0); val size = minOf(maxIcon, nw, nh - labelH).coerceAtLeast(minIcon)
                    val ilp = icon.layoutParams as FrameLayout.LayoutParams
                    if (ilp.width != size) { ilp.width = size; ilp.height = size; icon.layoutParams = ilp }
                }
            }
        }
        if (onlyPageIndex < 0 || (pageWidth == lastCellsPageW && pageHeight == lastCellsPageH)) {
            cellsDirty = false
            lastCellsPageW = pageWidth
            lastCellsPageH = pageHeight
        }
    }
    private fun findWidget(v: View): AppWidgetHostView? {
        if (v is AppWidgetHostView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findWidget(v.getChildAt(i))?.let { return it }
        return null
    }
    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w); val height = MeasureSpec.getSize(h)
        setMeasuredDimension(width, height)
        // v1.9.97: a fixed 236 dp reservation swallowed a landscape phone's ~360 dp of height, so
        // the page collapsed and the icons/widgets overlapped the dock. The reservation is now
        // proportional (never more than ~a third), which keeps the grid usable in landscape.
        val reserved = minOf(dp(236), (height * 0.34f).toInt())
        val pageH = (height - topSafe - bottomSafe - reserved).coerceAtLeast(dp(120))
        val pageW = (width - dp(24)).coerceAtLeast(1)
        // Assign grid geometry BEFORE the page's children are measured. Updating
        // LayoutParams after FrameLayout.onLayout otherwise leaves 1px first frames.
        if (cellsDirty || pageW != lastCellsPageW || pageH != lastCellsPageH) {
            layoutCells(pageW, pageH)
        }
        if (pager.isLayoutRequested || pager.measuredWidth != pageW || pager.measuredHeight != pageH) {
            pager.measure(MeasureSpec.makeMeasureSpec(pageW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(pageH, MeasureSpec.EXACTLY))
        }
        val dockW = (width - dp(32)).coerceAtLeast(1)
        // v1.9.97: the dock follows the same proportional rule (96 dp is a quarter of a
        // landscape phone's height).
        val dockH = minOf(dp(96), (height * 0.18f).toInt()).coerceAtLeast(dp(64))
        // Persist real slot LayoutParams on every dock child BEFORE dock.measure() so
        // FrameLayout.onMeasure()/onLayout() never collapses icons to (0,0,1,1) on top-left.
        syncDockChildLayoutParams(dockW, dockH)
        if (dock.isLayoutRequested || dock.measuredWidth != dockW || dock.measuredHeight != dockH) {
            dock.measure(MeasureSpec.makeMeasureSpec(dockW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dockH, MeasureSpec.EXACTLY))
        }
        val toolsH = dp(34)
        if (tools.isLayoutRequested || tools.measuredHeight != toolsH) {
            tools.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(toolsH, MeasureSpec.EXACTLY))
        }
        val dotsH = dp(22)
        if (dots.isLayoutRequested || dots.measuredWidth != width || dots.measuredHeight != dotsH) {
            dots.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dotsH, MeasureSpec.EXACTLY))
        }
        // v1.9.98 (iOS 27): the idle search pill is a short capsule, not a wide button.
        val sbW = dp(126); val sbH = dp(34)
        if (searchButton.isLayoutRequested || searchButton.measuredWidth != sbW || searchButton.measuredHeight != sbH) {
            searchButton.measure(MeasureSpec.makeMeasureSpec(sbW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(sbH, MeasureSpec.EXACTLY))
        }
        val psW = dp(168); val psH = dp(54)
        if (pullBlurScrim.visibility != GONE &&
            (pullBlurScrim.isLayoutRequested || pullBlurScrim.measuredWidth != width || pullBlurScrim.measuredHeight != height)
        ) {
            pullBlurScrim.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
        if (pullSearch.isLayoutRequested || pullSearch.measuredWidth != psW || pullSearch.measuredHeight != psH) {
            pullSearch.measure(MeasureSpec.makeMeasureSpec(psW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(psH, MeasureSpec.EXACTLY))
        }
        if (perfRecChip.visibility != GONE) {
            val chipH = dp(26)
            if (perfRecChip.isLayoutRequested || perfRecChip.measuredHeight != chipH) {
                perfRecChip.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(chipH, MeasureSpec.EXACTLY))
            }
        }
        glassOverlay?.let { go ->
            if (go.isLayoutRequested || go.measuredWidth != width || go.measuredHeight != height) {
                go.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(height,MeasureSpec.EXACTLY))
            }
        }
        searchOverlay?.let { so ->
            if (so.isLayoutRequested || so.measuredWidth != width || so.measuredHeight != height) {
                so.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            }
        }
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (!isFloatingOverlayChild(child)) continue
            val lp = child.layoutParams
            val cw = if (lp != null && lp.width > 0) lp.width else width
            val ch = if (lp != null && lp.height > 0) lp.height else height
            child.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY))
        }
    }
    private fun isFloatingOverlayChild(v: View): Boolean =
        v !== pager && v !== dock && v !== tools && v !== dots &&
            v !== searchButton && v !== pullBlurScrim && v !== pullSearch && v !== perfRecChip && v !== glassOverlay && v !== searchOverlay

    /** Measure and lay out a transient floating ghost positioned via translationX/translationY. */
    private fun layoutFloatingChild(child: View, w: Int, h: Int) {
        val sw = w.coerceAtLeast(1)
        val sh = h.coerceAtLeast(1)
        child.measure(MeasureSpec.makeMeasureSpec(sw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(sh, MeasureSpec.EXACTLY))
        child.layout(0, 0, sw, sh)
    }
    private fun findDockItemByTag(tag: Any?): HomeItem? {
        val allItems = controller.layout.items
        for (k in 0 until allItems.size) {
            val cand = allItems[k]
            if (cand.inDock && cand.id == tag) return cand
        }
        return null
    }
    /** Keeps every dock child's FrameLayout.LayoutParams synced to its exact LTR slot & icon size. */
    private fun syncDockChildLayoutParams(dockW: Int, dockH: Int) {
        if (dockW <= 0 || dockH <= 0 || dock.childCount == 0) return
        val cw = dockW / 4
        val size = minOf(dp(64), cw - dp(10)).coerceAtLeast(1)
        val wantGrav = Gravity.TOP or Gravity.START
        val vt = (dockH - size) / 2
        for (i in 0 until dock.childCount) {
            val v = dock.getChildAt(i)
            val item = findDockItemByTag(v.tag) ?: continue
            val slot = item.cell.coerceIn(0, 3)
            val vl = slot * cw + (cw - size) / 2
            val existing = v.layoutParams as? FrameLayout.LayoutParams
            val lp = existing ?: FrameLayout.LayoutParams(size, size, wantGrav)
            if (existing == null || lp.width != size || lp.height != size ||
                lp.leftMargin != vl || lp.topMargin != vt || lp.gravity != wantGrav
            ) {
                lp.width = size
                lp.height = size
                lp.leftMargin = vl
                lp.marginStart = vl
                lp.topMargin = vt
                lp.rightMargin = 0
                lp.marginEnd = 0
                lp.bottomMargin = 0
                lp.gravity = wantGrav
                if (existing == null) v.layoutParams = lp
            }
        }
    }
    private fun hasMisplacedDockChild(dockW: Int, dockH: Int): Boolean {
        if (dockW <= 0 || dockH <= 0 || dock.childCount == 0) return false
        val cw = dockW / 4
        val size = minOf(dp(64), cw - dp(10)).coerceAtLeast(1)
        val vt = (dockH - size) / 2
        for (i in 0 until dock.childCount) {
            val v = dock.getChildAt(i)
            val item = findDockItemByTag(v.tag) ?: continue
            val vl = item.cell.coerceIn(0, 3) * cw + (cw - size) / 2
            if (v.left != vl || v.top != vt || v.width != size || v.height != size) return true
        }
        return false
    }
    private fun layoutIfNeeded(v: View, l: Int, t: Int, r: Int, b: Int) {
        if (v.isLayoutRequested || v.left != l || v.top != t || v.right != r || v.bottom != b) {
            v.layout(l, t, r, b)
        }
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val dockWasRequested = dock.isLayoutRequested
        layoutIfNeeded(pager, dp(12), topSafe + dp(56), width - dp(12), topSafe + dp(56) + pager.measuredHeight)
        val dockL = dp(16)
        val dockT = height - bottomSafe - dp(104)
        val dockR = width - dp(16)
        val dockB = height - bottomSafe - dp(8)
        val dockChanged = dock.left != dockL || dock.top != dockT || dock.right != dockR || dock.bottom != dockB
        syncDockChildLayoutParams((dockR - dockL).coerceAtLeast(1), (dockB - dockT).coerceAtLeast(1))
        layoutIfNeeded(dock, dockL, dockT, dockR, dockB)
        layoutIfNeeded(searchButton, (width - dp(98))/2, dock.top - dp(42), (width + dp(98))/2, dock.top - dp(10))
        layoutIfNeeded(dots, 0, searchButton.top - dp(23), width, searchButton.top - dp(1))
        layoutIfNeeded(tools, width - tools.measuredWidth - dp(12), topSafe + dp(14), width - dp(12), topSafe + dp(48))
        if (perfRecChip.visibility != GONE) {
            layoutIfNeeded(perfRecChip, dp(12), topSafe + dp(18), dp(12) + perfRecChip.measuredWidth, topSafe + dp(18) + perfRecChip.measuredHeight)
        }
        if (pullBlurScrim.visibility != GONE) {
            layoutIfNeeded(pullBlurScrim, 0, 0, width, height)
        }
        layoutIfNeeded(pullSearch, (width-dp(168))/2, topSafe+dp(10)-dp(74), (width+dp(168))/2, topSafe+dp(10)-dp(20))
        if (dockLayoutDirty || dockChanged || changed || dockWasRequested || hasMisplacedDockChild(dock.width, dock.height)) {
            dockLayoutDirty = false
            val cw = dock.width / 4; val size = minOf(dp(64), cw - dp(10)).coerceAtLeast(1)
            val vt = (dock.height - size) / 2
            for (i in 0 until dock.childCount) {
                val v = dock.getChildAt(i)
                val item = findDockItemByTag(v.tag) ?: continue
                if (v.isLayoutRequested || v.measuredWidth != size || v.measuredHeight != size) {
                    v.measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY))
                }
                val vl = item.cell.coerceIn(0, 3) * cw + (cw - size) / 2
                layoutIfNeeded(v, vl, vt, vl + size, vt + size)
            }
        }
        if (cellsDirty || pager.width != lastCellsPageW || pager.height != lastCellsPageH) {
            layoutCells()
        }
        searchOverlay?.let { layoutIfNeeded(it, 0, 0, width, height) }
        reflowMotion.afterLayout(); dragGhostMotion.afterLayout(); resizeSpring?.apply()
        glassOverlay?.let { layoutIfNeeded(it, 0, 0, width, height) }
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (!isFloatingOverlayChild(child)) continue
            val lp = child.layoutParams
            val mw = child.measuredWidth.takeIf { it > 0 } ?: (lp?.width?.takeIf { it > 0 } ?: 1)
            val mh = child.measuredHeight.takeIf { it > 0 } ?: (lp?.height?.takeIf { it > 0 } ?: 1)
            if (child.measuredWidth <= 0 || child.measuredHeight <= 0) {
                child.measure(MeasureSpec.makeMeasureSpec(mw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(mh, MeasureSpec.EXACTLY))
            }
            child.layout(0, 0, mw, mh)
        }
        if (prewarmed && prewarmDirty) {
            prewarmDirty = false
            prewarmTree(this)
        }
    }
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        // Pull claiming is handled in dispatchTouchEvent so a child (including
        // a widget host) cannot opt out via requestDisallowInterceptTouchEvent.
        return super.onInterceptTouchEvent(event)
    }
    private var outsidePagerDown: MotionEvent? = null
    private var outsidePagerOwnsTouch = false
    private var outsidePagerEditTile = false
    private fun resetOutsidePagerTouch() {
        outsidePagerDown?.recycle(); outsidePagerDown = null
        outsidePagerOwnsTouch = false; outsidePagerEditTile = false
    }
    private fun beginOutsidePagerTouch(event: MotionEvent) {
        resetOutsidePagerTouch()
        if (!active || appDrawer != null || searchOverlay != null || glassOverlay != null ||
            folderWindow != null || dragId != null || resizeSession != null || pager.childCount < 2) return
        val inPager = event.x >= pager.left && event.x < pager.right && event.y >= pager.top && event.y < pager.bottom
        if (inPager) return
        outsidePagerDown = MotionEvent.obtain(event)
        if (editing && event.x >= dock.left && event.x < dock.right && event.y >= dock.top && event.y < dock.bottom) {
            val x = event.x - dock.left; val y = event.y - dock.top
            outsidePagerEditTile = (0 until dock.childCount).any { i ->
                val v = dock.getChildAt(i)
                x >= v.left && x < v.right && y >= v.top && y < v.bottom
            }
        }
    }
    private fun forwardOutsidePagerEvent(event: MotionEvent) {
        val local = MotionEvent.obtain(event)
        local.offsetLocation(-pager.left.toFloat(), -pager.top.toFloat())
        pager.onTouchEvent(local)
        local.recycle()
    }
    private fun claimOutsidePagerSwipe(event: MotionEvent): Boolean {
        val down = outsidePagerDown ?: return false
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN || dragId != null || resizeSession != null ||
            appDrawer != null || searchOverlay != null || glassOverlay != null) {
            resetOutsidePagerTouch(); return false
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            resetOutsidePagerTouch(); return false
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE) return false
        val dx = event.x - down.x; val dy = event.y - down.y
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        if (kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) > kotlin.math.abs(dx)) {
            resetOutsidePagerTouch(); return false
        }
        if (kotlin.math.abs(dx) <= slop || kotlin.math.abs(dx) <= kotlin.math.abs(dy) * 1.2f) return false
        if (outsidePagerEditTile) {
            val elapsed = (event.eventTime - down.eventTime).coerceAtLeast(1L)
            val speed = kotlin.math.abs(dx) * 1000f / elapsed
            if (!pager.isFastEditPageSwipe(dx, dy, speed)) return false
        }
        // Cancel the original dock/button target, preserving taps and vertical
        // search/drawer gestures until horizontal paging is unambiguous.
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        super.dispatchTouchEvent(cancel); cancel.recycle()
        drawerGesture.cancel(); drawerTouchId = MotionEvent.INVALID_POINTER_ID
        drawerVelocity?.recycle(); drawerVelocity = null
        cancelHomeRecentsGesture()
        cancelPullSearch()
        forwardOutsidePagerEvent(down)
        forwardOutsidePagerEvent(event)
        outsidePagerDown?.recycle(); outsidePagerDown = null
        outsidePagerOwnsTouch = true
        parent?.requestDisallowInterceptTouchEvent(true)
        return true
    }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // The fading home cannot launch an app after the screen has re-locked.
        if(!active) return false
        lastTouchInHomeX = event.x
        lastTouchInHomeY = event.y
        if (perf.isSamplingActive) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    perfTouchDownMs = android.os.SystemClock.elapsedRealtime()
                    perfTouchDownX = event.x
                    perfTouchDownY = event.y
                    perf.recordInteraction("touch_down", "edit=$editing,p=${pager.currentPage}", event.x, event.y)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dur = if (perfTouchDownMs > 0L) (android.os.SystemClock.elapsedRealtime() - perfTouchDownMs).toDouble() else Double.NaN
                    val dist = kotlin.math.hypot((event.x - perfTouchDownX).toDouble(), (event.y - perfTouchDownY).toDouble()).roundToInt()
                    val act = if (event.actionMasked == MotionEvent.ACTION_UP) "touch_up" else "touch_cancel"
                    perf.recordInteraction(act, "dist=${dist}px,p=${pager.currentPage}", event.x, event.y, extraMs = dur)
                    perfTouchDownMs = 0L
                }
            }
        }
        if (activeFolderItemDrag != null) {
            resetOutsidePagerTouch()
            return handleFolderItemDragEvent(event)
        }
        if (outsidePagerOwnsTouch) {
            forwardOutsidePagerEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                resetOutsidePagerTouch(); parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) beginOutsidePagerTouch(event)
        if (drawerOwnsTouch) {
            handleDrawerGesture(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL ||
                drawerGesture.state == HomeAppDrawerGesture.State.IDLE) drawerOwnsTouch = false
            return true
        }
        if (handleHomeRecentsGesture(event)) return true
        if (appDrawer == null && !recentsSequence && handleDrawerGesture(event) && drawerGesture.state == HomeAppDrawerGesture.State.DRAGGING) {
            resetOutsidePagerTouch()
            drawerOwnsTouch = true
            cancelPullSearch()
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        if(pullOwnsTouch) {
            handlePullSearch(event)
            if(event.actionMasked==MotionEvent.ACTION_UP || event.actionMasked==MotionEvent.ACTION_CANCEL ||
                pullGesture.state==HomePullSearchGesture.State.IDLE) {
                pullOwnsTouch=false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }
        val claimed=handlePullSearch(event)
        if(claimed && pullGesture.state==HomePullSearchGesture.State.PULLING) {
            resetOutsidePagerTouch()
            // Cancel the child stream exactly once, then own the rest of the
            // pull at this level. This path works over icons, widgets and pages.
            pullOwnsTouch=true
            val cancel=MotionEvent.obtain(event)
            cancel.action=MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        if (claimOutsidePagerSwipe(event)) return true
        return super.dispatchTouchEvent(event)
    }
    fun close() { resetOutsidePagerTouch(); cancelHomeRecentsGesture(); removeCallbacks(warmDrawerTask); warmAppDrawer = null; controller.onWidgetAdded = {}; cancelPendingDrawerSearch(); closeAppDrawer(false); clearFolderDissolveGhosts(); cancelFolderItemDrag(); closeGlassSheet(); cancelPullSearch(); finishWidgetResize(false); resizeSpring?.cancel(); resizeSpring=null; finishDrag(false); reflowMotion.finish(); setActive(false); removeCallbacks(settled); removeCallbacks(tick); removeCallbacks(edgeScroll); pager.stop() }
    init { rebuild() }
    override fun onDetachedFromWindow() { resetOutsidePagerTouch(); cancelHomeRecentsGesture(); removeCallbacks(warmDrawerTask); warmAppDrawer = null; removeCallbacks(warmSpotlightTask); removeCallbacks(warmBlurBackdropTask); cancelPendingDrawerSearch(); closeAppDrawer(false); stopJiggleLoop(animateReset = false); clearFolderDissolveGhosts(); removeCallbacks(deferredWidgetListen); idlePrewarmPosted = false; releaseBannerBlurBuffers(); resetMenuAnchorTransform(); cancelFolderItemDrag(); closeGlassSheet(); cancelPullSearch(); finishDrag(false); finishWidgetResize(false); resizeSpring?.cancel(); resizeSpring=null; reflowMotion.finish(); removeCallbacks(settled); cancelReveal(); removeCallbacks(tick); removeCallbacks(edgeScroll); pager.stop(); super.onDetachedFromWindow() }
}

/**
 * Software-safe, pre-rasterized opaque drag shadow so long-pressed apps, folders
 * and widgets stay crisp under the finger on OEM shells (including MIUI/HyperOS)
 * even when the source view uses AGSL glass shaders.
 */
private class SafeDragShadowBuilder(
    view: View,
    private val touchX: Float = view.width * 0.5f,
    private val touchY: Float = view.height * 0.5f
) : View.DragShadowBuilder(view) {
    private val shadowW=view.width
    private val shadowH=view.height
    private var srcRect: Rect? = null
    private val shadowBitmap: Bitmap? = run {
        if(shadowW<=0 || shadowH<=0) { srcRect = null; return@run null }
        val editTile = view as? HomeEditItemView
        val cached = if (editTile != null && !editTile.hasEditOverlayChrome()) editTile.cachedAppSpriteIfReady() else null
        if (cached != null) {
            val pad = editTile!!.spritePadPx
            if (pad + shadowW <= cached.width && pad + shadowH <= cached.height) {
                srcRect = Rect(pad, pad, pad + shadowW, pad + shadowH)
                return@run cached
            }
        }
        srcRect = null
        val scale=minOf(1f,768f/maxOf(shadowW,shadowH))
        val bw=maxOf(1,(shadowW*scale).roundToInt())
        val bh=maxOf(1,(shadowH*scale).roundToInt())
        runCatching {
            Bitmap.createBitmap(bw,bh,Bitmap.Config.ARGB_8888).also { bmp ->
                val c=Canvas(bmp)
                c.scale(bw.toFloat()/shadowW,bh.toFloat()/shadowH)
                val previous = HomeGlassFrame.dragShadowSnapshotMode
                HomeGlassFrame.dragShadowSnapshotMode = true
                try { view.draw(c) } finally { HomeGlassFrame.dragShadowSnapshotMode = previous }
            }
        }.getOrNull()
    }
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst=RectF()
    override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
        if(shadowBitmap==null || shadowW<=0 || shadowH<=0) {
            super.onProvideShadowMetrics(outShadowSize,outShadowTouchPoint)
            return
        }
        val lift=1.03f
        val sw=maxOf(1,(shadowW*lift).roundToInt())
        val sh=maxOf(1,(shadowH*lift).roundToInt())
        outShadowSize.set(sw,sh)
        // Anchor the drag shadow directly under the user's exact touch point so big widgets never jump.
        val px=(touchX*lift).roundToInt().coerceIn(0,sw)
        val py=(touchY*lift).roundToInt().coerceIn(0,sh)
        outShadowTouchPoint.set(px,py)
    }
    override fun onDrawShadow(canvas: Canvas) {
        val bmp=shadowBitmap
        if(bmp==null || bmp.isRecycled) { super.onDrawShadow(canvas); return }
        dst.set(0f,0f,canvas.width.toFloat(),canvas.height.toFloat())
        canvas.drawBitmap(bmp,srcRect,dst,paint)
    }
}

/** Fast O(w*h) separable sliding-window alpha-only box blur for soft icon silhouette drop shadows. */
internal fun alphaBlurPass(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
    if(w<=0 || h<=0 || radius<=0 || src.size<w*h || dst.size<w*h) return
    val span=radius*2+1
    for(y in 0 until h) {
        val row=y*w
        var sum=0
        for(i in -radius..radius) sum+=src[row+i.coerceIn(0,w-1)]
        for(x in 0 until w) {
            dst[row+x]=sum/span
            sum+=src[row+(x+radius+1).coerceIn(0,w-1)]-src[row+(x-radius).coerceIn(0,w-1)]
        }
    }
    for(x in 0 until w) {
        var sum=0
        for(i in -radius..radius) sum+=dst[i.coerceIn(0,h-1)*w+x]
        for(y in 0 until h) {
            src[y*w+x]=sum/span
            sum+=dst[(y+radius+1).coerceIn(0,h-1)*w+x]-dst[(y-radius).coerceIn(0,h-1)*w+x]
        }
    }
}

/**
 * Hardware-safe ImageView for folder icons that bakes a subtle, soft black
 * shape-following drop shadow once per size/drawable change so white icons
 * remain legible over bright white wallpapers without a dark box behind them.
 */
private class FolderMiniIconView(context: Context, private var shadowStrength: Float = 0.52f) : androidx.appcompat.widget.AppCompatImageView(context) {
    private val d=resources.displayMetrics.density
    private val shadowPaint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowDst=RectF()
    private var shadowBmp: Bitmap?=null
    private var shadowPad=0
    private var shadowDirty=true

    fun setShadowStrength(strength: Float) {
        if(kotlin.math.abs(shadowStrength-strength)>0.01f) {
            shadowStrength=strength
            shadowDirty=true
            invalidate()
        }
    }
    override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) {
        super.setImageDrawable(drawable)
        shadowDirty=true
        invalidate()
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if(w!=oldw || h!=oldh) shadowDirty=true
    }
    private fun recycleShadow() {
        shadowBmp?.let { if(!it.isRecycled) it.recycle() }
        shadowBmp=null
    }
    private fun ensureShadow() {
        if(!shadowDirty) return
        shadowDirty=false
        recycleShadow()
        val dr=drawable ?: return
        val cw=width-paddingLeft-paddingRight
        val ch=height-paddingTop-paddingBottom
        if(cw<=2 || ch<=2 || shadowStrength<=0.01f) return
        // Bound internal shadow raster resolution so both tiny 24dp and 64dp folder icons stay <0.1ms.
        val scale=minOf(1f,72f/maxOf(cw,ch))
        val sw=maxOf(4,(cw*scale).roundToInt())
        val sh=maxOf(4,(ch*scale).roundToInt())
        val blurRad=maxOf(1,minOf(4,(1.8f*d*scale).roundToInt()))
        val padPx=blurRad*2+2
        shadowPad=(padPx/scale).roundToInt()
        val bw=sw+padPx*2; val bh=sh+padPx*2
        shadowBmp=runCatching {
            val bmp=Bitmap.createBitmap(bw,bh,Bitmap.Config.ARGB_8888)
            val c=Canvas(bmp)
            val saved=Rect(dr.bounds)
            val iw=dr.intrinsicWidth; val ih=dr.intrinsicHeight
            val drawW: Int; val drawH: Int
            if(iw>0 && ih>0) {
                val fit=minOf(sw.toFloat()/iw,sh.toFloat()/ih)
                drawW=maxOf(1,(iw*fit).roundToInt()); drawH=maxOf(1,(ih*fit).roundToInt())
            } else { drawW=sw; drawH=sh }
            val ox=padPx+(sw-drawW)/2; val oy=padPx+(sh-drawH)/2
            dr.setBounds(ox,oy,ox+drawW,oy+drawH)
            dr.draw(c)
            dr.bounds=saved
            val pixels=IntArray(bw*bh)
            bmp.getPixels(pixels,0,bw,0,0,bw,bh)
            val alpha=IntArray(bw*bh) { (pixels[it] ushr 24) and 0xff }
            val scratch=IntArray(bw*bh)
            repeat(2) { alphaBlurPass(alpha,scratch,bw,bh,blurRad) }
            // Lift thin monochrome outlines (shields, speakers, glyphs) so white icons stay
            // crisp over pure white wallpaper while capping solid icons to a gentle soft shadow.
            val gain=(shadowStrength*1.65f*256f).roundToInt()
            val maxAlpha=(shadowStrength*245f).roundToInt().coerceIn(0,150)
            for(i in pixels.indices) {
                val a=((alpha[i]*gain) shr 8).coerceIn(0,maxAlpha)
                pixels[i]=a shl 24
            }
            bmp.setPixels(pixels,0,bw,0,0,bw,bh)
            bmp
        }.getOrNull()
    }
    override fun onDraw(canvas: Canvas) {
        ensureShadow()
        val bmp=shadowBmp?.takeIf { !it.isRecycled }
        if(bmp!=null) {
            val dy=1.0f*d
            shadowDst.set(
                (paddingLeft-shadowPad).toFloat(),
                (paddingTop-shadowPad).toFloat()+dy,
                (width-paddingRight+shadowPad).toFloat(),
                (height-paddingBottom+shadowPad).toFloat()+dy
            )
            canvas.drawBitmap(bmp,null,shadowDst,shadowPaint)
        }
        super.onDraw(canvas)
    }
    override fun onDetachedFromWindow() {
        recycleShadow()
        shadowDirty=true
        super.onDetachedFromWindow()
    }
}

/** Gentle integer vibrancy lift so blurred bokeh clouds glow cleanly like iOS 26. */
internal fun boostSaturationInPlace(pixels: IntArray, sat: Float) {
    val scale=(sat*256f).roundToInt()
    for(i in pixels.indices) {
        val c=pixels[i]
        val r=(c ushr 16) and 0xff
        val g=(c ushr 8) and 0xff
        val b=c and 0xff
        val luma=(r*54+g*183+b*19) ushr 8
        val nr=(luma+(((r-luma)*scale) shr 8)).coerceIn(0,255)
        val ng=(luma+(((g-luma)*scale) shr 8)).coerceIn(0,255)
        val nb=(luma+(((b-luma)*scale) shr 8)).coerceIn(0,255)
        pixels[i]=(0xff shl 24) or (nr shl 16) or (ng shl 8) or nb
    }
}

/** Fast O(w*h) separable sliding-window box blur pass (horizontal + vertical, clamped edges). */
internal fun boxBlurPass(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int, saturation: Float? = null) {
    if(w<=0 || h<=0 || radius<=0 || src.size<w*h || dst.size<w*h) return
    val span=radius*2+1
    val saturationScale=saturation?.let { (it*256f).roundToInt() }
    for(y in 0 until h) {
        val row=y*w
        var rSum=0; var gSum=0; var bSum=0
        for(i in -radius..radius) {
            val c=src[row+i.coerceIn(0,w-1)]
            rSum+=(c ushr 16) and 0xff
            gSum+=(c ushr 8) and 0xff
            bSum+=c and 0xff
        }
        for(x in 0 until w) {
            dst[row+x]=(0xff shl 24) or ((rSum/span) shl 16) or ((gSum/span) shl 8) or (bSum/span)
            val addC=src[row+(x+radius+1).coerceIn(0,w-1)]
            val subC=src[row+(x-radius).coerceIn(0,w-1)]
            rSum+=((addC ushr 16) and 0xff)-((subC ushr 16) and 0xff)
            gSum+=((addC ushr 8) and 0xff)-((subC ushr 8) and 0xff)
            bSum+=(addC and 0xff)-(subC and 0xff)
        }
    }
    for(x in 0 until w) {
        var rSum=0; var gSum=0; var bSum=0
        for(i in -radius..radius) {
            val c=dst[i.coerceIn(0,h-1)*w+x]
            rSum+=(c ushr 16) and 0xff
            gSum+=(c ushr 8) and 0xff
            bSum+=c and 0xff
        }
        for(y in 0 until h) {
            val index=y*w+x
            val r=rSum/span
            val g=gSum/span
            val b=bSum/span
            if(saturationScale==null) {
                src[index]=(0xff shl 24) or (r shl 16) or (g shl 8) or b
            } else {
                val luma=(r*54+g*183+b*19) ushr 8
                val nr=(luma+(((r-luma)*saturationScale) shr 8)).coerceIn(0,255)
                val ng=(luma+(((g-luma)*saturationScale) shr 8)).coerceIn(0,255)
                val nb=(luma+(((b-luma)*saturationScale) shr 8)).coerceIn(0,255)
                src[index]=(0xff shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
            val addC=dst[(y+radius+1).coerceIn(0,h-1)*w+x]
            val subC=dst[(y-radius).coerceIn(0,h-1)*w+x]
            rSum+=((addC ushr 16) and 0xff)-((subC ushr 16) and 0xff)
            gSum+=((addC ushr 8) and 0xff)-((subC ushr 8) and 0xff)
            bSum+=(addC and 0xff)-(subC and 0xff)
        }
    }
}

/** Geometry for a folder window that springs out of (or back into) its icon. */
internal data class FolderOpenTransform(
    val startScale:Float, val startDx:Float, val startDy:Float, val pivotX:Float, val pivotY:Float
)
internal fun folderOpenTransform(
    anchorX:Float, anchorY:Float, anchorWidth:Float, anchorHeight:Float,
    restX:Float, restY:Float, panelWidth:Float, panelHeight:Float
): FolderOpenTransform {
    val anchorCx=anchorX+anchorWidth/2f; val anchorCy=anchorY+anchorHeight/2f
    val restCx=restX+panelWidth/2f; val restCy=restY+panelHeight/2f
    val scale=(anchorWidth/panelWidth).coerceIn(.14f,.62f)
    // Center pivot avoids double-applying the anchor offset through both scale and
    // translation, so at progress=0 the panel's visual center sits directly over the
    // folder icon and overshoot past 1.0 blooms symmetrically from screen center.
    return FolderOpenTransform(
        scale, anchorCx-restCx, anchorCy-restCy,
        panelWidth/2f, panelHeight/2f
    )
}

/** Immutable per-view start state captured when the settle begins. */
internal data class HomeEntranceItem(
    val view: View,
    val weight: Float,
    val startAlpha: Float,
    val startScale: Float,
    val startLift: Float
)
