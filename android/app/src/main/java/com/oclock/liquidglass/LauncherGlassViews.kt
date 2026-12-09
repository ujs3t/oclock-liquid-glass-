package com.oclock.liquidglass

import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.widget.FrameLayout
import kotlin.math.*

/**
 * Launcher Liquid Glass: a clear, physically curved lens with a soft frosted
 * interior, directional specular rim and restrained chromatic dispersion.
 *
 * It deliberately keeps the same one-source optical contract as the lock
 * screen: no per-card blur pass, no closed perimeter stroke, and a shared
 * ShortcutInnerLight profile on top. One sharp wallpaper sample + the already
 * prepared soft backdrop keeps scrolling and resizing on the RenderThread.
 */
internal open class HomeGlassFrame(context: Context, private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor, protected val shell: View, private val radiusDp: Float = 26f,
    private val opticalPower: Float = 1f) : FrameLayout(context) {
    /** Per-instance AGSL shader so dock & multiple folder tiles never clobber each other's uniforms. */
    private var instanceShader: RuntimeShader? = null
    private var instanceLightShader: RuntimeShader? = null
    private fun activeShader(): RuntimeShader? {
        if (Build.VERSION.SDK_INT < 33) return null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return instanceShader ?: runCatching { RuntimeShader(HOME_GLASS) }.getOrNull()
                ?.also { instanceShader = it }
        }
        return runCatching { RuntimeShader(HOME_GLASS) }.getOrNull()
    }
    private val loc=IntArray(2); private val root=IntArray(2)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect=RectF()
    private val d=resources.displayMetrics.density
    private val lens=HomeLensFallback(backdrop,shell,opticalPower)
    /** Softer lens reserved for broad dock/search capsules, not folder glass. */
    internal var softRefraction = false
        set(value) { if (field != value) { field = value; invalidate() } }
    private var innerLight: Bitmap?=null
    // The wallpaper sample is baked into this view's display list, so the lens
    // must know the exact window rectangle and accumulated scale it is part of.
    protected var gx=0f; protected var gy=0f; protected var gsx=1f; protected var gsy=1f
    // Last transform actually committed to a real hardware/fallback draw (never mutated when an
    // off-screen check skips invalidate(), preventing folders entering the viewport from staying stale).
    private var lastDrawnGx = Float.NaN
    private var lastDrawnGy = Float.NaN
    private var lastDrawnGsx = 1f
    private var lastDrawnGsy = 1f
    private var hasDrawnOnce = false
    private var lastShaderRef: Any? = null
    private var lastFrostRef: Any? = null
    private var lastWallLeft = Float.NaN
    private var lastWallTop = Float.NaN
    private var lastWallScaleX = Float.NaN
    private var drawnWithGlass = false
    private var needsGlassRefresh = false
    private var pendingGlassRedraw=false
    private var lastTransformCheckMs=Long.MIN_VALUE
    private var cachedPagerResolved=false
    private var cachedPager: HomeWorkspacePager?=null
    private var cachedPagerPage: View?=null
    private var observer: android.view.ViewTreeObserver?=null
    private fun isOnOffscreenPagerPage(): Boolean {
        var pager = cachedPager
        var page = cachedPagerPage
        if (!cachedPagerResolved || (pager != null && page?.parent !== pager)) {
            cachedPagerResolved = true
            pager = null; page = null
            var cur: View? = this
            while (cur != null && cur !== shell) {
                val p = cur.parent as? View ?: break
                if (p is HomeWorkspacePager) {
                    pager = p; page = cur; break
                }
                cur = p
            }
            cachedPager = pager; cachedPagerPage = page
        }
        if (pager == null || page == null) return false
        val pw = pager.width
        if (pw <= 0) return false
        val sx = pager.scrollX
        return page.right + page.translationX < sx - 16f || page.left + page.translationX > sx + pw + 16f
    }
    private val transformWatch=android.view.ViewTreeObserver.OnPreDrawListener {
        // Dragging a folder, paging, the folder spring and the widget resize all
        // move an ancestor without re-recording this child. Skip hidden / off-screen
        // pager pages, already-queued redraws, duplicate same-frame checks, and pure jiggle rotation.
        if(tracksWindowTransform && isShown && width>0 && height>0 && !pendingGlassRedraw && !isOnOffscreenPagerPage()) {
            val frameMs = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
            if (frameMs != lastTransformCheckMs) {
                lastTransformCheckMs = frameMs
                perf.notePreDrawCheck()
                if(transformChanged() && isWithinShellViewport()) {
                    pendingGlassRedraw=true
                    perf.noteGlassInvalidate()
                    invalidate()
                }
            }
        }
        true
    }
    /** Translucent overlay glass does not sample screen-space wallpaper, so skip per-frame invalidation. */
    protected open val tracksWindowTransform: Boolean get()=true
    private fun isWithinShellViewport(): Boolean {
        val sw=shell.width.toFloat(); val sh=shell.height.toFloat()
        return sw<=0f || sh<=0f ||
            (gx + width * gsx >= -12f && gx <= sw + 12f && gy + height * gsy >= -12f && gy <= sh + 12f)
    }
    /**
     * Mark this glass frame dirty with zero immediate GPU cost while off-screen; if it is already
     * visible inside the viewport it invalidates right away, otherwise it self-refreshes on the
     * very first frame it scrolls into view.
     */
    internal fun requestGlassRefresh(immediateIfVisible: Boolean = true) {
        needsGlassRefresh = true
        lastTransformCheckMs = Long.MIN_VALUE
        if (immediateIfVisible && isAttachedToWindow && isShown && width > 0 && height > 0 && !isOnOffscreenPagerPage()) {
            pendingGlassRedraw = true
            invalidate()
        }
    }
    /** Invalidate only if this card is visible, actually moved/scaled, and not already queued for this frame. */
    internal fun invalidateIfMoved() {
        if(!tracksWindowTransform || !isShown || width<=0 || height<=0 || pendingGlassRedraw) return
        lastTransformCheckMs = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
        if(transformChanged() && isWithinShellViewport()) {
            pendingGlassRedraw=true
            perf.noteGlassInvalidate()
            invalidate()
        }
    }
    protected fun readTransform() {
        // Compute un-rotated sub-pixel bounds relative to shell so edit-mode jiggle
        // rotation (±2.25°) never shifts corner (0,0) and never causes false 120Hz shader redraws.
        var px=0f; var py=0f
        var sx=1f; var sy=1f
        var v: View?=this
        while(v!=null && v!==shell) {
            val vsx = v.scaleX
            val vsy = v.scaleY
            if (vsx == 1f && vsy == 1f) {
                px += v.left + v.translationX
                py += v.top + v.translationY
            } else {
                px = (px - v.pivotX) * vsx + v.pivotX + v.left + v.translationX
                py = (py - v.pivotY) * vsy + v.pivotY + v.top + v.translationY
                sx *= v.scaleX
                sy *= v.scaleY
            }
            val p = v.parent as? View
            if (p != null) {
                px -= p.scrollX
                py -= p.scrollY
            }
            v = p
        }
        if (v === shell) {
            gx = px; gy = py
        } else {
            getLocationInWindow(loc); shell.getLocationInWindow(root)
            gx=(loc[0]-root[0]).toFloat(); gy=(loc[1]-root[1]).toFloat()
        }
        gsx=sx; gsy=sy
    }
    private fun transformChanged(): Boolean {
        val px = gx; val py = gy; val psx = gsx; val psy = gsy
        readTransform()
        val curShader: Any? = backdrop.compositedShader ?: backdrop.wallShader
        val curFrost: Any? = backdrop.blurredShader
        val hasWallSource = curShader != null || backdrop.wallBitmap != null
        val backdropChanged = needsGlassRefresh ||
            (hasWallSource && !drawnWithGlass) ||
            (hasDrawnOnce && (curShader !== lastShaderRef || curFrost !== lastFrostRef)) ||
            (!lastWallLeft.isNaN() && (
                backdrop.wallLeft != lastWallLeft ||
                    backdrop.wallTop != lastWallTop ||
                    backdrop.wallScaleX != lastWallScaleX
                ))
        if (backdropChanged) return true
        val refX = if (hasDrawnOnce && !lastDrawnGx.isNaN()) lastDrawnGx else px
        val refY = if (hasDrawnOnce && !lastDrawnGy.isNaN()) lastDrawnGy else py
        val refSx = if (hasDrawnOnce && !lastDrawnGx.isNaN()) lastDrawnGsx else psx
        val refSy = if (hasDrawnOnce && !lastDrawnGy.isNaN()) lastDrawnGsy else psy
        return abs(gx - refX) > 0.4f || abs(gy - refY) > 0.4f ||
            abs(gsx - refSx) > 0.004f || abs(gsy - refSy) > 0.004f
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        cachedPagerResolved = false
        if (hasDrawnOnce) needsGlassRefresh = true
        pendingGlassRedraw = false
        lastTransformCheckMs = Long.MIN_VALUE
        observer=viewTreeObserver?.also { it.addOnPreDrawListener(transformWatch) }
        if (width > 0 && height > 0) invalidate()
    }
    override fun onDetachedFromWindow() {
        cachedPagerResolved = false
        cachedPager = null; cachedPagerPage = null
        pendingGlassRedraw = false
        observer?.let { ob -> runCatching { ob.removeOnPreDrawListener(transformWatch) } }
        observer=null
        super.onDetachedFromWindow()
    }
    init { setWillNotDraw(false); clipChildren=true; clipToOutline=true
        paint.isDither=true
        outlineProvider=object: android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0,0,view.width,view.height,radiusDp*d) }
        }
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        rect.set(0f,0f,w.toFloat(),h.toFloat())
        if (hasDrawnOnce) needsGlassRefresh = true
        lastTransformCheckMs = Long.MIN_VALUE
        if(tracksWindowTransform) lens.resize(w,h,radiusDp*d,d)
        innerLight=if(drawsInnerLightSheet && !HomeInnerLight.usesGpuShader()) HomeInnerLight.bitmap(w,h,radiusDp*d,d) else null
    }
    /** Compile the AGSL program and build the shared inner-light sprite before the reveal. */
    fun prewarm() {
        if(width<=0 || height<=0) return
        if(Build.VERSION.SDK_INT>=33) {
            activeShader()
            if (instanceLightShader == null) instanceLightShader = HomeInnerLight.createGpuShader()
            HomeInnerLight.prewarmGpuShader()
        }
        if(drawsInnerLightSheet && !HomeInnerLight.usesGpuShader() && innerLight==null) {
            innerLight=HomeInnerLight.bitmap(width,height,radiusDp*d,d)
        }
        lens.resize(width,height,radiusDp*d,d)
    }
    override fun onDraw(canvas: Canvas) {
        // Never wipe pending hardware redraws or lastDrawn* state during software pre-blur snapshots.
        if(!canvas.isHardwareAccelerated && fastBlurSnapshotMode) {
            super.onDraw(canvas)
            val previousColor = paint.color
            paint.shader=null; paint.color=0x2cffffff
            canvas.drawRoundRect(rect,radiusDp*d,radiusDp*d,paint)
            paint.color = previousColor
            return
        }
        // Drag-shadow bitmaps are software snapshots, not the live hardware display list.
        // They must not consume a pending live refresh or claim a transform was drawn.
        val shadowSnapshot = !canvas.isHardwareAccelerated && dragShadowSnapshotMode
        if (!shadowSnapshot) {
            pendingGlassRedraw=false
            needsGlassRefresh=false
        }
        val timing = perf.isSamplingActive
        val t0 = if (timing) android.os.SystemClock.elapsedRealtimeNanos() else 0L
        super.onDraw(canvas)
        readTransform()
        val x=gx; val y=gy
        val sx=if(gsx>.02f) gsx else 1f; val sy=if(gsy>.02f) gsy else 1f
        val source=backdrop.compositedShader ?: backdrop.wallShader
        val frost=backdrop.blurredShader
        if (!shadowSnapshot) {
            hasDrawnOnce = true
            lastDrawnGx = x; lastDrawnGy = y; lastDrawnGsx = gsx; lastDrawnGsy = gsy
            lastShaderRef = source
            lastFrostRef = frost
            lastWallLeft = backdrop.wallLeft
            lastWallTop = backdrop.wallTop
            lastWallScaleX = backdrop.wallScaleX
        }
        val material = if (Build.VERSION.SDK_INT >= 33 && source != null && canvas.isHardwareAccelerated) activeShader() else null
        if (Build.VERSION.SDK_INT >= 33 && material != null && source != null) {
            material.setInputShader("wall",source)
            material.setInputShader("frost",frost ?: source)
            material.setFloatUniform("hasFrost",if(frost!=null) 1f else 0f)
            material.setFloatUniform("origin",x,y); material.setFloatUniform("size",width.toFloat(),height.toFloat())
            material.setFloatUniform("radius",radiusDp*d); material.setFloatUniform("density",d)
            material.setFloatUniform("power",opticalPower)
            material.setFloatUniform("softRim", if (softRefraction) 1f else 0f)
            // Screen-space sampling: a card that is being scaled by a spring or a
            // drag still refracts the wallpaper pixel that is physically behind it.
            material.setFloatUniform("scl",sx,sy)
            // Snapshot/fallback draws use translucent colors on this same Paint.
            // A shader inherits Paint alpha, so reset it before every live lens draw.
            paint.color = Color.WHITE
            paint.shader=material; canvas.drawRect(rect,paint); paint.shader=null
            if (!shadowSnapshot) drawnWithGlass = true
        } else if(backdrop.wallBitmap!=null) {
            lens.draw(canvas,x,y,sx,sy,softRefraction)
            if (!shadowSnapshot) drawnWithGlass = true
        } else {
            paint.shader=null; paint.color=0x30ffffff
            canvas.drawRoundRect(rect,radiusDp*d,radiusDp*d,paint)
            if (!shadowSnapshot) drawnWithGlass = false
        }
        if (timing) {
            perf.noteGlassDraw()
            perf.recordWork("home.glassDraw", (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
        }
    }
    /** The crystal variant owns its own inner rim inside the shader. */
    protected open val drawsInnerLightSheet: Boolean get()=true
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // Soft, directional INSIDE light with transparent outermost edge. No closed outline.
        if(drawsInnerLightSheet && width>0 && height>0 && (canvas.isHardwareAccelerated || !fastBlurSnapshotMode)) {
            val cached = innerLight
            val lightSh = if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated) {
                instanceLightShader ?: HomeInnerLight.createGpuShader()?.also { instanceLightShader = it }
            } else null
            val lightAlpha = if (softRefraction) 120 else 255
            if (cached != null && !cached.isRecycled && !canvas.isHardwareAccelerated) {
                val previousAlpha = paint.alpha
                paint.alpha = lightAlpha; canvas.drawBitmap(cached, null, rect, paint); paint.alpha = previousAlpha
            } else if (!HomeInnerLight.drawWithShader(canvas, rect, radiusDp*d, d, paint, alpha = lightAlpha, shaderOverride = lightSh)) {
                val previousAlpha = paint.alpha
                paint.alpha = lightAlpha
                (cached ?: HomeInnerLight.bitmap(width, height, radiusDp*d, d).also { innerLight = it })
                    ?.let { canvas.drawBitmap(it, null, rect, paint) }
                paint.alpha = previousAlpha
            }
        }
    }
    companion object {
        /** Skip 6-ring CPU lens ray paths & inner-light allocation during tiny pre-blur software snapshots. */
        internal var fastBlurSnapshotMode: Boolean = false
        /** A full-quality software drag shadow must not overwrite live hardware draw bookkeeping. */
        internal var dragShadowSnapshotMode: Boolean = false
        private const val HOME_GLASS="""
            uniform shader wall;
            uniform shader frost;
            uniform float hasFrost;
            uniform float2 origin;
            uniform float2 size;
            uniform float radius;
            uniform float density;
            uniform float power;
            uniform float softRim;
            uniform float2 scl;
            half4 main(float2 p) {
                float2 h=size*0.5;
                float r=min(radius,min(h.x,h.y));
                float2 q=abs(p-h)-h+r;
                float dd=length(max(q,0.0))+min(max(q.x,q.y),0.0)-r;
                float aa=1.0-smoothstep(-0.8,0.8,dd);
                if(aa<0.001) return half4(0.0);
                float2 signP=sign(p-h);
                float2 n=(q.x>0.0 && q.y>0.0) ? signP*normalize(max(q,0.001)) : (q.x>q.y ? float2(signP.x,0.0) : float2(0.0,signP.y));
                // Keep the optical band inside even a small, resized capsule.
                float band=min(18.0*density, min(h.x,h.y)*0.9);
                float depth=-dd;
                float disp=0.0;
                float edge=0.0;
                if(depth<band) {
                    float u=clamp(depth/band,0.001,0.999);
                    float a=1.0-u;
                    float base=max(0.001,1.0-a*a*a*a);
                    float slope=a*a*a/pow(base,0.75);
                    float snz=inversesqrt(slope*slope+1.0);
                    float eta=0.685;
                    float fac=eta*snz-sqrt(max(0.0,1.0-eta*eta*(1.0-snz*snz)));
                    disp=(-band*pow(base,0.25)/(-eta+fac*snz))*(-fac*slope*snz)*max(0.65,power);
                    // Fade across the entire bevel. A long plateau ending exactly
                    // at radius=band makes an inset square in small folder lenses.
                    edge=1.0-smoothstep(0.0,band,depth);
                }
                // Ease refraction in from the outer boundary and out at the
                // inner boundary; do not abruptly pull sharp wallpaper across it.
                float rimBlend=smoothstep(0.0,band*0.38,depth)*edge;
                float bendAmount=mix(edge,rimBlend*0.48,softRim);
                float2 basePos=origin+p*scl-n*disp*bendAmount+(p-h)*0.045*(1.0-edge);
                half3 sharp=wall.eval(basePos).rgb;
                // Chromatic separation is optical, confined to the refracting rim.
                float ca=(0.55+0.018*abs(disp))*density*edge*mix(1.0,0.22,softRim);
                half3 color=(ca>0.02)
                    ? half3(wall.eval(basePos+n*ca).r,sharp.g,wall.eval(basePos-n*ca).b)
                    : sharp;
                // The prepared soft backdrop gives small cards an iOS-like body
                // without paying for a blur kernel per card per frame.
                if(hasFrost>0.5) {
                    float2 frostPos=origin+p*scl-n*disp*bendAmount*0.35;
                    half3 soft=frost.eval(frostPos).rgb;
                    color=mix(color,soft,(0.16+softRim*(0.24+0.28*edge))*hasFrost);
                }
                if(power>1.01) {
                    // The dock is a thicker lens: split the rim into RGB, bend the
                    // wallpaper along the capsule and add a restrained specular lift.
                    // Dispersion belongs to the rounded rim, not the entire
                    // middle of a wide dock; edge already follows the exact SDF.
                    float dockBand=edge*mix(1.0,0.18,softRim);
                    float split=(0.7+0.05*abs(disp))*density*dockBand;
                    float wave=sin((p.x-p.y)*0.055/density)*density*0.8*dockBand;
                    float2 dir=normalize(n+float2(0.0001,0.0));
                    float2 tangent=float2(-dir.y,dir.x);
                    float2 bend=tangent*wave;
                    half3 dispersed=half3(wall.eval(basePos+dir*split+bend).r,color.g,wall.eval(basePos-dir*split-bend).b);
                    color=mix(color,dispersed,mix(1.0,0.18,softRim));
                    color=mix(color,half3(1.0),0.025*dockBand);
                }
                // Directional liquid-glass specular and a faint top sheen.
                float specBand=2.4*density;
                if(depth<specBand) {
                    float2 lightDir=normalize(float2(-0.45,-0.82));
                    float ndl=clamp(dot(n,lightDir)*0.5+0.5,0.0,1.0);
                    float spec=pow(ndl,7.0)*(1.0-smoothstep(0.0,specBand,depth));
                    color=mix(color,half3(1.0),clamp(spec*mix(0.58,0.22,softRim),0.0,0.72));
                }
                float top=pow(1.0-clamp(p.y/max(size.y,1.0),0.0,1.0),2.0);
                color=mix(color,half3(1.0),0.048+0.064*top);
                float bottom=smoothstep(h.y*0.45,h.y,p.y);
                color*=1.0-0.08*bottom;
                return half4(color*aa,aa);
            }
        """
    }
}

/**
 * Folder (and sheet) crystal that is byte-for-byte the lock-screen shortcut
 * recipe: the same [LiquidGlassCardHelper] configuration used by
 * `ShortcutCircleButton` for the camera and torch buttons — bezel 11.5dp,
 * thickness 17.5dp, ior 1.52, crystal mode, the ShortcutInnerLight profile
 * (0.96 / 0.3 / 76° / fade 1) and crystalBlur 0.22 — only the outline is a
 * rounded rectangle instead of a disc.
 *
 * The lens is drawn at its unscaled size and the ancestor scale expands it back
 * to the on-screen rectangle, so a springing or dragging window still refracts
 * the wallpaper that is physically behind it.
 */
internal class HomeShortcutGlassFrame(context: Context, backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor, shell: View, radiusDp: Float = 30f,
    private val translucentOverlay: Boolean = false) :
    HomeGlassFrame(context, backdrop, perf, shell, radiusDp) {
    private val dens=resources.displayMetrics.density
    private val crystalRadius=radiusDp*dens
    private val helper=LiquidGlassCardHelper(
        backdrop = backdrop,
        perf = perf,
        radiusDp = radiusDp,
        bezelDp = 11.5f,
        thickDp = 17.5f,
        ior = 1.52f,
        shadowInt = 0f,
        innerShadow = 0f,
        useBlurredBackdrop = false,
        crystalGlassMode = true,
        clockInnerOp = ShortcutInnerLight.OPACITY,
        clockInnerThick = ShortcutInnerLight.THICKNESS,
        clockInnerAngleDeg = ShortcutInnerLight.ANGLE,
        clockInnerFade = ShortcutInnerLight.FADE,
        clockInnerColor = Color.WHITE,
        crystalBlur = .22f
    )
    private val rootLoc=IntArray(2)
    private val folderShader by lazy { if(Build.VERSION.SDK_INT>=33) RuntimeShader(FOLDER_GLASS_AGSL) else null }
    private var snapBitmap: Bitmap?=null
    private var snapShader: BitmapShader?=null
    private var snapScreenW=1f; private var snapScreenH=1f
    private val snapMatrix=Matrix()
    private val snapLocalMatrix=Matrix()
    private val snapPaint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val snapRings=Array(5) { Path() }
    private val snapOuter=RectF()
    private val veilPaint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val glowPaint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val veilRect=RectF()
    private val rimInnerRect=RectF()
    private val glowRing=Path().apply { fillType=Path.FillType.EVEN_ODD }
    private val rimRing=Path().apply { fillType=Path.FillType.EVEN_ODD }
    private var backdropBlend=1f
    init {
        if(translucentOverlay) {
            // The 4x RGSS SDF shader draws smooth anti-aliased glass edges directly;
            // disable hard outline clipping so no synthetic perimeter rim shows.
            clipToOutline=false
        }
    }
    /** Attach (or clear) the cached blurred workspace snapshot for real Liquid Glass refraction. */
    fun setBackdropSnapshot(bmp: Bitmap?, screenW: Int, screenH: Int) {
        if(bmp==null || bmp.isRecycled || bmp.width<=0 || bmp.height<=0 || screenW<=0 || screenH<=0) {
            snapBitmap=null; snapShader=null
            invalidate()
            return
        }
        snapBitmap=bmp
        snapScreenW=screenW.toFloat(); snapScreenH=screenH.toFloat()
        snapMatrix.reset()
        snapMatrix.setScale(snapScreenW/bmp.width.toFloat(),snapScreenH/bmp.height.toFloat())
        snapShader=BitmapShader(bmp,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP).apply {
            setLocalMatrix(snapMatrix)
        }
        invalidate()
    }
    /** Matches the overlay blur progress (0..1) so glass refraction matches the live bloom. */
    fun setBackdropBlend(fraction: Float) {
        backdropBlend=fraction.coerceIn(0f,1f)
    }
    override val tracksWindowTransform: Boolean get()=!translucentOverlay
    override val drawsInnerLightSheet: Boolean get()=false
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        if(!translucentOverlay || w<=0 || h<=0) return
        val wf=w.toFloat(); val hf=h.toFloat()
        val r=min(crystalRadius,min(wf,hf)*0.5f)
        veilRect.set(0f,0f,wf,hf)
        for(i in snapRings.indices) {
            val a=i*3.0f*dens; val b=(i+1)*3.0f*dens
            snapOuter.set(a,a,wf-a,hf-a); rimInnerRect.set(b,b,wf-b,hf-b)
            snapRings[i].reset(); snapRings[i].fillType=Path.FillType.EVEN_ODD
            snapRings[i].addRoundRect(snapOuter,max(0f,r-a),max(0f,r-a),Path.Direction.CW)
            if(rimInnerRect.width()>0f && rimInnerRect.height()>0f) {
                snapRings[i].addRoundRect(rimInnerRect,max(0f,r-b),max(0f,r-b),Path.Direction.CW)
            }
        }
        veilPaint.shader=LinearGradient(
            0f,0f,wf*0.28f,hf,
            intArrayOf(0x22ffffff,0x0cffffff,0x18ffffff),
            floatArrayOf(0f,0.48f,1f),
            Shader.TileMode.CLAMP
        )
        // Thin, crisp directional inner rim for API 26-32 fallback using the exact
        // ShortcutInnerLight.THICKNESS (0.3) / ANGLE (76°) recipe (zero closed stroke).
        val glowInset=2.6f*dens
        glowRing.reset()
        glowRing.addRoundRect(veilRect,r,r,Path.Direction.CW)
        if(wf>glowInset*2f && hf>glowInset*2f) {
            rimInnerRect.set(glowInset,glowInset,wf-glowInset,hf-glowInset)
            glowRing.addRoundRect(rimInnerRect,max(0f,r-glowInset),max(0f,r-glowInset),Path.Direction.CW)
        }
        glowPaint.shader=LinearGradient(
            wf*0.38f,0f,wf*0.62f,hf,
            intArrayOf(0x38ffffff,0x00ffffff,0x00ffffff,0x30ffffff),
            floatArrayOf(0f,0.22f,0.78f,1f),
            Shader.TileMode.CLAMP
        )
        val inset=max(0.75f*dens,(ShortcutInnerLight.THICKNESS*4.8f+0.45f)*dens)
        rimRing.reset()
        rimRing.addRoundRect(veilRect,r,r,Path.Direction.CW)
        if(wf>inset*2f && hf>inset*2f) {
            rimInnerRect.set(inset,inset,wf-inset,hf-inset)
            rimRing.addRoundRect(rimInnerRect,max(0f,r-inset),max(0f,r-inset),Path.Direction.CW)
        }
        rimPaint.shader=LinearGradient(
            wf*0.38f,0f,wf*0.62f,hf,
            intArrayOf(0xe0ffffff.toInt(),0x00ffffff,0x00ffffff,0xc8ffffff.toInt()),
            floatArrayOf(0f,0.18f,0.82f,1f),
            Shader.TileMode.CLAMP
        )
    }
    override fun onDraw(canvas: Canvas) {
        if(width<=1 || height<=1) return
        if(translucentOverlay) {
            val wf=width.toFloat(); val hf=height.toFloat()
            val r=min(crystalRadius,min(wf,hf)*0.5f)
            val bmp=snapBitmap?.takeIf { !it.isRecycled }
            val sh=snapShader
            val sx=if(scaleX>0.02f) scaleX else 1f
            val sy=if(scaleY>0.02f) scaleY else 1f
            val visLeft=left+translationX+pivotX*(1f-sx)
            val visTop=top+translationY+pivotY*(1f-sy)
            if(Build.VERSION.SDK_INT>=33 && bmp!=null && sh!=null && canvas.isHardwareAccelerated) {
                val mat=folderShader
                if(mat!=null) {
                    sh.setLocalMatrix(snapMatrix)
                    mat.setInputShader("uSnap",sh)
                    mat.setFloatUniform("uOrigin",visLeft,visTop)
                    mat.setFloatUniform("uSize",wf,hf)
                    mat.setFloatUniform("uScale",sx,sy)
                    mat.setFloatUniform("uRadius",r)
                    mat.setFloatUniform("uDensity",dens)
                    mat.setFloatUniform("uBlend",backdropBlend)
                    val ang=Math.toRadians(ShortcutInnerLight.ANGLE.toDouble())
                    mat.setFloatUniform("uLightDir",cos(ang).toFloat(),sin(ang).toFloat())
                    snapPaint.shader=mat
                    snapPaint.alpha=255
                    canvas.drawRect(veilRect,snapPaint)
                    snapPaint.shader=null
                    return
                }
            }
            if(bmp!=null && sh!=null) {
                val bx=snapScreenW/bmp.width.toFloat()
                val by=snapScreenH/bmp.height.toFloat()
                snapLocalMatrix.reset()
                snapLocalMatrix.setScale(bx/sx,by/sy)
                snapLocalMatrix.postTranslate(-visLeft/sx,-visTop/sy)
                sh.setLocalMatrix(snapLocalMatrix)
                snapPaint.shader=sh
                snapPaint.alpha=(165f+backdropBlend*90f).roundToInt().coerceIn(0,255)
                canvas.drawRoundRect(veilRect,r,r,snapPaint)
                for(i in snapRings.indices) {
                    val mag=1f+(snapRings.size-i)*0.036f
                    snapLocalMatrix.reset()
                    snapLocalMatrix.setScale(bx/sx,by/sy)
                    snapLocalMatrix.postTranslate(-visLeft/sx,-visTop/sy)
                    snapLocalMatrix.postScale(mag,mag,wf*0.5f,hf*0.5f)
                    sh.setLocalMatrix(snapLocalMatrix)
                    canvas.drawPath(snapRings[i],snapPaint)
                }
                snapPaint.shader=null
                snapPaint.alpha=255
                snapPaint.color=0x34000000
                canvas.drawRoundRect(veilRect,r,r,snapPaint)
            }
            canvas.drawRoundRect(veilRect,r,r,veilPaint)
            canvas.drawPath(glowRing,glowPaint)
            canvas.drawPath(rimRing,rimPaint)
            return
        }
        if(!canvas.isHardwareAccelerated) {
            veilRect.set(0f,0f,width.toFloat(),height.toFloat())
            veilPaint.shader=null
            veilPaint.color=0x2cffffff
            val r=min(crystalRadius,min(width,height)*0.5f)
            canvas.drawRoundRect(veilRect,r,r,veilPaint)
            return
        }
        shell.getLocationInWindow(rootLoc)
        readTransform()
        val sx=if(gsx>.02f) gsx else 1f
        val sy=if(gsy>.02f) gsy else 1f
        helper.drawRect(this,canvas,
            glassBgColor=0x0affffff,
            localLeft=0f,localTop=0f,
            localW=width/sx,localH=height/sy,
            radiusPx=crystalRadius/min(sx,sy),
            originX=gx-rootLoc[0],originY=gy-rootLoc[1])
    }
    companion object {
        /**
         * Exact lock-screen ShortcutCircleButton (flashlight & camera) Crystal Liquid
         * Glass optics & unified thin sharp white inner shadow (bezelDp=11.5, thickDp=17.5,
         * ior=1.52, crystalBlur=0.22, fill=18/255, clockInnerThick=0.3, angle=76°, fade=1.0)
         * ported directly from CARD_AGSL over the cached blurred workspace snapshot.
         */
        private const val FOLDER_GLASS_AGSL="""
            uniform shader uSnap;
            uniform float2 uOrigin;
            uniform float2 uSize;
            uniform float2 uScale;
            uniform float uRadius;
            uniform float uDensity;
            uniform float uBlend;
            uniform float2 uLightDir;

            float sdRoundBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + r;
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            half4 main(float2 fragCoord) {
                float2 halfSz = uSize * 0.5;
                float r = min(uRadius, min(halfSz.x, halfSz.y));
                float2 p = fragCoord - halfSz;
                float dd = sdRoundBox(p, halfSz, r);
                if (dd > 1.2) return half4(0.0);

                // 4x RGSS outer edge supersampling (exact CARD_AGSL pattern).
                float maskA = 1.0;
                float mSum = 4.0;
                float d0 = dd; float d1 = dd; float d2 = dd; float d3 = dd;
                float m0 = 1.0; float m1 = 1.0; float m2 = 1.0; float m3 = 1.0;
                bool nearEdge = dd > -2.5;
                if (nearEdge) {
                    d0 = sdRoundBox(p + float2( 0.375,  0.125), halfSz, r);
                    d1 = sdRoundBox(p + float2(-0.375, -0.125), halfSz, r);
                    d2 = sdRoundBox(p + float2( 0.125, -0.375), halfSz, r);
                    d3 = sdRoundBox(p + float2(-0.125,  0.375), halfSz, r);
                    m0 = smoothstep(0.65, -0.65, d0);
                    m1 = smoothstep(0.65, -0.65, d1);
                    m2 = smoothstep(0.65, -0.65, d2);
                    m3 = smoothstep(0.65, -0.65, d3);
                    mSum = m0 + m1 + m2 + m3;
                    maskA = mSum * 0.25;
                    if (maskA <= 0.0005) return half4(0.0);
                }

                // Exact analytical unit SDF normal (identical to CARD_AGSL).
                float2 bEff = max(float2(0.0), halfSz - r);
                float2 qN = abs(p) - bEff;
                float2 sgn = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
                float2 n = (qN.x > 0.0 && qN.y > 0.0)
                    ? sgn * normalize(max(qN, 0.0001))
                    : (qN.x > qN.y ? float2(sgn.x, 0.0) : float2(0.0, sgn.y));

                float dens = max(1.0, uDensity);
                float depthPx = max(0.0, -dd);
                // Flashlight / camera button optical parameters: bezel=11.5dp, thick=17.5dp, ior=1.52.
                // Clamp bezel strictly inside corner radius r so the analytical SDF normal n is
                // always C1-continuous inside the refracting band and NEVER touches the interior
                // rounded-rect skeleton diagonals (eliminates any "X" refraction crease at every scale).
                float uBezel = min(11.5 * dens, max(2.0 * dens, r * 0.88));
                float uThick = 17.5 * dens;
                float disp = 0.0;
                if (dd < 0.0 && depthPx < uBezel) {
                    float u = clamp(depthPx / max(1.0, uBezel), 0.0, 0.996);
                    float omU = 1.0 - u;
                    float omU3 = omU * omU * omU;
                    float base4 = max(0.0001, 1.0 - omU3 * omU);
                    float hVal = pow(base4, 0.25) * uThick;
                    float slope = (omU3 / pow(base4, 0.75)) * uThick / max(1.0, uBezel);
                    float sl = length(float2(-slope, 1.0));
                    float snx = -slope / sl;
                    float snz = 1.0 / sl;
                    float eta = 1.0 / 1.52;
                    float sin2 = eta * eta * (1.0 - snz * snz);
                    if (sin2 <= 1.0) {
                        float fac = eta * snz - sqrt(1.0 - sin2);
                        float tx = fac * snx;
                        float ty = -eta + fac * snz;
                        if (abs(ty) > 0.0001) disp = (-hVal / ty) * tx;
                    }
                    // Smooth C2 rolloff into the flat interior so no bevel ring edge appears.
                    float bezelTaper = 1.0 - smoothstep(uBezel * 0.56, uBezel, depthPx);
                    disp *= bezelTaper;
                }

                // Seamless refraction: curved Snell bevel along outer rim + C-infinity smooth radial
                // interior magnification (zero discontinuous nearest-edge normal offset in the center).
                float2 normP = p / max(halfSz, float2(1.0));
                float r2 = clamp(dot(normP, normP), 0.0, 2.0);
                float2 lensSwell = -p * (0.018 * (1.0 - 0.35 * smoothstep(0.0, 1.4, r2)));
                float2 bevelVec = -n * (disp * 1.65);
                float2 dispVec = bevelVec + lensSwell;
                float2 samplePos = uOrigin + (fragCoord + dispVec) * uScale;
                float2 prism = bevelVec * 0.055 * uScale;
                float3 sharpCol = float3(
                    uSnap.eval(samplePos + prism).r,
                    uSnap.eval(samplePos).g,
                    uSnap.eval(samplePos - prism).b
                );
                // Isotropic 8-tap rotated ring frost (0.22 blend matching ShortcutCircleButton)
                // without horizontal/vertical cross-axis ghosting.
                float baseFrost = 0.22;
                float2 blurPos = uOrigin + (fragCoord + bevelVec * 0.45 + lensSwell) * uScale;
                float bRad = mix(4.2, 10.5, baseFrost) * dens * max(uScale.x, uScale.y);
                float c1 = 0.9239 * bRad;
                float s1 = 0.3827 * bRad;
                float3 blurCol = uSnap.eval(blurPos).rgb * 0.24
                    + (uSnap.eval(blurPos + float2( c1,  s1)).rgb
                     + uSnap.eval(blurPos + float2(-c1, -s1)).rgb
                     + uSnap.eval(blurPos + float2(-s1,  c1)).rgb
                     + uSnap.eval(blurPos + float2( s1, -c1)).rgb
                     + uSnap.eval(blurPos + float2( s1,  c1)).rgb
                     + uSnap.eval(blurPos + float2(-s1, -c1)).rgb
                     + uSnap.eval(blurPos + float2(-c1,  s1)).rgb
                     + uSnap.eval(blurPos + float2( c1, -s1)).rgb) * 0.095;
                float interiorMask = smoothstep(1.5 * dens, 8.5 * dens, depthPx);
                float blurBlend = mix(baseFrost * 0.35, baseFrost, interiorMask);
                float3 col = mix(sharpCol, blurCol, blurBlend);

                // Match ShortcutCircleButton tone curve + whiteGuard + topGlow + crystal fill (18/255).
                float lum = dot(col, float3(0.2126, 0.7152, 0.0722));
                col = clamp((lum + (col - lum) * 1.18) * 1.03, 0.0, 1.0);
                float whiteGuard = smoothstep(0.84, 1.0, lum);
                col = mix(col, float3(0.91, 0.94, 0.98), whiteGuard * 0.12);
                float uvY = clamp(fragCoord.y / max(1.0, uSize.y), 0.0, 1.0);
                float topGlow = pow(max(0.0001, 1.0 - clamp(uvY * 1.25, 0.0, 1.0)), 1.7) * 0.085;
                col = mix(col, float3(1.0), topGlow);
                float fillOp = 18.0 / 255.0;
                col = mix(col, float3(1.0), fillOp);

                // Exact lock-screen flashlight & camera unified white inner shadow:
                // thin (0.3), sharp, directional (76°), fading strictly to 0.0 on unlit sides.
                float clockInnerThick = 0.3;
                float fallLimit = max(0.75 * dens, (clockInnerThick * 4.8 + 0.45) * dens);
                if (depthPx < fallLimit + 0.75) {
                    float expDec = mix(2.40, 1.72, fillOp);
                    float decay;
                    if (nearEdge) {
                        float dec0 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d0) / fallLimit, 0.0, 1.0)), expDec) * m0;
                        float dec1 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d1) / fallLimit, 0.0, 1.0)), expDec) * m1;
                        float dec2 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d2) / fallLimit, 0.0, 1.0)), expDec) * m2;
                        float dec3 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d3) / fallLimit, 0.0, 1.0)), expDec) * m3;
                        decay = (dec0 + dec1 + dec2 + dec3) / max(0.001, mSum);
                    } else {
                        decay = pow(max(0.0001, 1.0 - clamp(depthPx / fallLimit, 0.0, 1.0)), expDec);
                    }
                    float k = abs(dot(n, uLightDir));
                    float lit = pow(max(0.0001, clamp((k - 0.24) / 0.76, 0.0, 1.0)), 1.75);
                    float rimStrength = mix(0.96, 1.00, fillOp);
                    float rimA = clamp(lit * decay * rimStrength, 0.0, 0.94);
                    col = mix(col, float3(1.0), rimA);
                    col = clamp(col + float3(1.0) * (rimA * 0.28 * 0.18), 0.0, 1.0);
                }

                float outA = maskA * mix(0.86, 1.0, uBlend);
                return half4(half3(col * outA), half(outA));
            }
        """
    }
}

/**
 * Single optical inner-light contract shared by the lock-screen camera/torch
 * buttons, launcher glass, folder/dock surfaces and icon mattes.
 *
 * The constants mirror the lock-screen notification glass recipe: 100% opacity,
 * 0.3 thickness, a 76° key light and full directional fade; exponential decay,
 * RGSS edge integration and the small crystal lift keep it soft, never a stroke.
 */
internal object ShortcutInnerLight {
    const val OPACITY=1f
    const val THICKNESS=.3f
    const val ANGLE=76f
    const val FADE=1f
    const val CRYSTAL_FILL=18f/255f
    private val dirX=cos(Math.toRadians(ANGLE.toDouble())).toFloat()
    private val dirY=sin(Math.toRadians(ANGLE.toDouble())).toFloat()
    fun alpha(depth:Float,nx:Float,ny:Float,density:Float):Float {
        if(depth<=0f) return 0f
        val limit=(THICKNESS*4.8f+.45f)*density
        if(depth>=limit) return 0f
        val fill=CRYSTAL_FILL
        val exponent=2.40f+(1.72f-2.40f)*fill
        val decay=(1f-depth/limit).coerceIn(0f,1f).pow(exponent)
        val k=abs(nx*dirX+ny*dirY)
        val lit=((k-.24f)/.76f).coerceIn(0f,1f).pow(1.75f)
        val directional=(1f-FADE)+FADE*lit
        val rimStrength=.96f+.04f*fill
        val rim=(directional*decay*OPACITY*rimStrength).coerceIn(0f,.94f)
        val crystalLift=rim*.28f*.18f
        return (rim+crystalLift).coerceIn(0f,.94f)
    }
}

/** Shared, size-bounded soft-light sprites. Generated only for a new geometry, never per frame. */
internal object HomeInnerLight {
    private val cache=object: LruCache<String,Bitmap>(16*1024*1024) { override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount }
    internal fun clearCache() { cache.evictAll() }
    private val SAMPLE_OFFSETS = floatArrayOf(-.375f, 0f, .375f)
    private val DIR_X = cos(Math.toRadians(ShortcutInnerLight.ANGLE.toDouble())).toFloat()
    private val DIR_Y = sin(Math.toRadians(ShortcutInnerLight.ANGLE.toDouble())).toFloat()
    private var sharedLightShader: RuntimeShader? = null
    private const val INNER_LIGHT_AGSL = """
        uniform float2 uSize;
        uniform float uRadius;
        uniform float uDensity;
        uniform float2 uDir;
        uniform float uAlpha;

        float sampleAlphaAt(float2 pt, float2 halfSz, float r, float limit) {
            float2 p = pt - halfSz;
            float2 q = abs(p) - halfSz + r;
            float2 e = max(q, 0.0);
            float dist = length(e) + min(max(q.x, q.y), 0.0) - r;
            float depth = -dist;
            if (depth <= 0.0 || depth >= limit) return 0.0;
            float2 sgn = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
            float2 n = (q.x > 0.0 && q.y > 0.0)
                ? sgn * (e / max(0.001, length(e)))
                : (q.x > q.y ? float2(sgn.x, 0.0) : float2(0.0, sgn.y));
            float fill = 18.0 / 255.0;
            float exponent = 2.40 + (1.72 - 2.40) * fill;
            float decay = pow(max(0.0001, clamp(1.0 - depth / limit, 0.0, 1.0)), exponent);
            float k = abs(dot(n, uDir));
            float lit = pow(max(0.0001, clamp((k - 0.24) / 0.76, 0.0, 1.0)), 1.75);
            float rim = clamp(lit * decay * (0.96 + 0.04 * fill), 0.0, 0.94);
            float scA = clamp(rim + rim * 0.28 * 0.18, 0.0, 0.94);
            float u = clamp(pt.x / max(1.0, uSize.x), 0.0, 1.0);
            float v = clamp(pt.y / max(1.0, uSize.y), 0.0, 1.0);
            float corner = pow(max(0.0001, (1.0 - u) * (1.0 - v) + u * v), 0.7);
            return clamp(scA * (0.55 + 0.45 * corner), 0.0, 240.0 / 255.0);
        }

        half4 main(float2 fragCoord) {
            float2 halfSz = uSize * 0.5;
            float r = min(uRadius, min(halfSz.x, halfSz.y));
            float limit = (0.3 * 4.8 + 0.45) * max(1.0, uDensity);
            float2 p = fragCoord - halfSz;
            float2 q = abs(p) - halfSz + r;
            float dd = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            if (dd > 1.2 || -dd > limit + 1.2) return half4(0.0);
            float sum =
                sampleAlphaAt(fragCoord + float2(-0.375, -0.375), halfSz, r, limit) +
                sampleAlphaAt(fragCoord + float2( 0.0,   -0.375), halfSz, r, limit) +
                sampleAlphaAt(fragCoord + float2( 0.375, -0.375), halfSz, r, limit) +
                sampleAlphaAt(fragCoord + float2(-0.375,  0.0  ), halfSz, r, limit) +
                sampleAlphaAt(fragCoord,                          halfSz, r, limit) +
                sampleAlphaAt(fragCoord + float2( 0.375,  0.0  ), halfSz, r, limit) +
                sampleAlphaAt(fragCoord + float2(-0.375,  0.375), halfSz, r, limit) +
                sampleAlphaAt(fragCoord + float2( 0.0,    0.375), halfSz, r, limit) +
                sampleAlphaAt(fragCoord + float2( 0.375,  0.375), halfSz, r, limit);
            float a = (sum * (1.0 / 9.0)) * uAlpha;
            return half4(half(a), half(a), half(a), half(a));
        }
    """
    fun usesGpuShader(): Boolean = Build.VERSION.SDK_INT >= 33
    private fun acquireGpuShader(): RuntimeShader? {
        if (Build.VERSION.SDK_INT < 33) return null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return sharedLightShader ?: runCatching { RuntimeShader(INNER_LIGHT_AGSL) }.getOrNull()
                ?.also { sharedLightShader = it }
        }
        return runCatching { RuntimeShader(INNER_LIGHT_AGSL) }.getOrNull()
    }
    fun createGpuShader(): RuntimeShader? {
        if (Build.VERSION.SDK_INT < 33) return null
        return runCatching { RuntimeShader(INNER_LIGHT_AGSL) }.getOrNull()
    }
    fun prewarmGpuShader() {
        if (Build.VERSION.SDK_INT >= 33) acquireGpuShader()
    }
    /**
     * Draw exact 3x3 supersampled directional white inner light directly on GPU on API 33+
     * (zero CPU pixel loop, zero multi-megabyte bitmap allocation during widget resize),
     * falling back to the cached border-scanned sprite on software canvases or API 26–32.
     */
    fun draw(canvas: Canvas, rect: RectF, radius: Float, density: Float, paint: Paint, alpha: Int = 255): Boolean =
        drawWithShader(canvas, rect, radius, density, paint, alpha, null)
    fun drawWithShader(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        density: Float,
        paint: Paint,
        alpha: Int = 255,
        shaderOverride: RuntimeShader? = null
    ): Boolean {
        val rw = rect.width(); val rh = rect.height()
        if (rw <= 1f || rh <= 1f || alpha <= 0) return true
        if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated) {
            val sh = shaderOverride ?: acquireGpuShader()
            if (sh != null) {
                sh.setFloatUniform("uSize", rw, rh)
                sh.setFloatUniform("uRadius", radius)
                sh.setFloatUniform("uDensity", density)
                sh.setFloatUniform("uDir", DIR_X, DIR_Y)
                sh.setFloatUniform("uAlpha", alpha.coerceIn(0, 255) / 255f)
                val prevShader = paint.shader
                val prevAlpha = paint.alpha
                paint.shader = sh
                paint.alpha = 255
                if (rect.left != 0f || rect.top != 0f) {
                    val sv = canvas.save()
                    canvas.translate(rect.left, rect.top)
                    canvas.drawRect(0f, 0f, rw, rh, paint)
                    canvas.restoreToCount(sv)
                } else {
                    canvas.drawRect(0f, 0f, rw, rh, paint)
                }
                paint.shader = prevShader
                paint.alpha = prevAlpha
                return true
            }
        }
        return false
    }
    fun alphaAt(x:Float,y:Float,w:Float,h:Float,radius:Float,softness:Float): Int {
        val r=min(radius,min(w,h)*.5f)
        val px=x-w*.5f; val py=y-h*.5f
        val qx=abs(px)-w*.5f+r; val qy=abs(py)-h*.5f+r
        val ex=max(qx,0f); val ey=max(qy,0f)
        val distance=sqrt(ex*ex+ey*ey)+min(max(qx,qy),0f)-r
        val depth=-distance
        if(depth<=0f || depth>softness*6) return 0
        val nx:Float; val ny:Float
        if(qx>0 && qy>0) { val len=sqrt(ex*ex+ey*ey).coerceAtLeast(.001f); nx=sign(px)*ex/len; ny=sign(py)*ey/len }
        else if(qx>qy) { nx=sign(px); ny=0f } else { nx=0f; ny=sign(py) }
        // Same directional profile as the lock-screen controls. A restrained
        // corner response keeps the diagonal light readable without a vignette.
        val u=(x/w).coerceIn(0f,1f); val v=(y/h).coerceIn(0f,1f)
        val corner=((1-u)*(1-v)+u*v).pow(.7f)
        val cornerGain=.55f+.45f*corner
        return (ShortcutInnerLight.alpha(depth,nx,ny,softness/.65f)*cornerGain*255).roundToInt().coerceIn(0,240)
    }
    /** Pixel-area integration (3x3 supersampling): a noticeably softer, jaggies-free white inner light. */
    fun sampledAlpha(x:Float,y:Float,w:Float,h:Float,r:Float,density:Float,footprint:Float=1f):Int {
        var sum=0
        val soft = .65f * density
        val offsets = SAMPLE_OFFSETS
        for(oy in offsets) for(ox in offsets) {
            sum+=alphaAt(x+ox*footprint,y+oy*footprint,w,h,r,soft)
        }
        return (sum/9f).roundToInt()
    }
    private fun nearEdge(x:Float,y:Float,w:Float,h:Float,radius:Float,span:Float):Boolean {
        val r=min(radius,min(w,h)*.5f)
        val qx=abs(x-w*.5f)-w*.5f+r; val qy=abs(y-h*.5f)-h*.5f+r
        val ex=max(qx,0f); val ey=max(qy,0f)
        val depth=-(sqrt(ex*ex+ey*ey)+min(max(qx,qy),0f)-r)
        return depth>=-span && depth<=span
    }
    fun bitmap(width:Int,height:Int,r:Float,density:Float): Bitmap? {
        if(width<=0 || height<=0) return null
        val key="v4:$width:$height:${r.roundToInt()}:${(density*100).roundToInt()}"
        cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        // Full-resolution sprites (no downscale below view size); the 2048px cap only bounds huge frames.
        val scale=min(1f,2048f/max(width,height)); val w=max(1,(width*scale).roundToInt()); val h=max(1,(height*scale).roundToInt())
        val pixels=IntArray(w*h)
        val wf = width.toFloat(); val hf = height.toFloat()
        val effR = min(r, min(wf, hf) * 0.5f)
        val invScale = 1f / scale
        val span=(ShortcutInnerLight.THICKNESS*4.8f+.45f)*density+invScale
        val edgeSkipPx = ceil((span + 0.5f) * scale).toInt()
        val cornerSkipPx = ceil((effR + span + 0.5f) * scale).toInt()
        for(y in 0 until h) {
            val py = (y + .5f) * invScale
            val rowOff = y * w
            val inTopOrBottomEdge = py <= span + 0.5f || py >= hf - span - 0.5f
            val skipMargin = when {
                inTopOrBottomEdge -> w
                py < effR + span || py > hf - effR - span -> cornerSkipPx
                else -> edgeSkipPx
            }
            var x = 0
            while (x < w) {
                if (x >= skipMargin && x < w - skipMargin) {
                    x = w - skipMargin
                    continue
                }
                val px = (x + .5f) * invScale
                if (nearEdge(px, py, wf, hf, effR, span)) {
                    val a = sampledAlpha(px,py,wf,hf,effR,density,invScale)
                    if (a != 0) pixels[rowOff + x] = (a shl 24) or 0x00ffffff
                }
                x++
            }
        }
        return Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888).also {
            it.prepareToDraw()
            cache.put(key,it)
        }
    }
}

/** Cheap, sharp three-band geometric lens for API 26–32. No JNI rasterization or blurred copy. */
private class HomeLensFallback(private val backdrop: LiquidGlassShaders.BackdropState,private val shell: View,private val opticalPower:Float=1f) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val base=Matrix(); private val refracted=Matrix()
    private val rect=RectF(); private val outer=RectF(); private val inner=RectF()
    private val rings=Array(6) { Path() }
    private var bitmap:Bitmap?=null; private var shader:BitmapShader?=null
    private var w=0f; private var h=0f; private var radius=0f
    fun resize(width:Int,height:Int,r:Float,density:Float) {
        w=width.toFloat(); h=height.toFloat(); radius=r; rect.set(0f,0f,w,h)
        for(i in rings.indices) {
            val a=i*2.4f*density; val b=(i+1)*2.4f*density
            outer.set(a,a,w-a,h-a); inner.set(b,b,w-b,h-b)
            rings[i].reset(); rings[i].fillType=Path.FillType.EVEN_ODD
            rings[i].addRoundRect(outer,max(0f,r-a),max(0f,r-a),Path.Direction.CW)
            if(inner.width()>0 && inner.height()>0) rings[i].addRoundRect(inner,max(0f,r-b),max(0f,r-b),Path.Direction.CW)
        }
    }
    fun draw(canvas:Canvas,x:Float,y:Float,nodeScaleX:Float,nodeScaleY:Float,softRim:Boolean=false) {
        val wall=backdrop.wallBitmap ?: return
        val source=backdrop.compositedBitmap ?: wall
        if(bitmap!==source) { bitmap=source; shader=BitmapShader(source,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP) }
        val cover=max(shell.width.toFloat()/wall.width,shell.height.toFloat()/wall.height).coerceAtLeast(.001f)
        val zoom=backdrop.wallScaleX/cover
        val sx:Float; val sy:Float; val left:Float; val top:Float
        if(source!==wall) { sx=shell.width.toFloat()/source.width*zoom; sy=shell.height.toFloat()/source.height*zoom; left=(shell.width-source.width*sx)/2; top=(shell.height-source.height*sy)/2 }
        else { sx=backdrop.wallScaleX; sy=backdrop.wallScaleY; left=backdrop.wallLeft; top=backdrop.wallTop }
        // Convert the wallpaper→screen mapping into wallpaper→local coordinates
        // for the scale the card is currently drawn at (identity when untouched).
        val nx=if(nodeScaleX>.02f) nodeScaleX else 1f
        val ny=if(nodeScaleY>.02f) nodeScaleY else 1f
        base.reset(); base.setScale(sx/nx,sy/ny); base.postTranslate((left-x)/nx,(top-y)/ny)
        val material=shader ?: return
        // The preceding fallback frame ends with a translucent sheen. Never
        // let that alpha turn the next wallpaper/refraction pass transparent.
        paint.color = Color.WHITE
        material.setLocalMatrix(base); paint.shader=material; canvas.drawRoundRect(rect,radius,radius,paint)
        for(i in rings.indices) {
            refracted.set(base)
            val mag=1f+(6-i)*.028f*opticalPower*(if (softRim) .3f else 1f)
            refracted.postScale(mag,mag,w/2,h/2); material.setLocalMatrix(refracted)
            // Fallback rings are blended over the base image rather than drawn
            // as opaque steps; even small rounded lenses keep a soft interior.
            paint.alpha = if (softRim) (26 + i * 6) else (100 - i * 12).coerceAtLeast(28)
            canvas.drawPath(rings[i],paint)
        }
        paint.shader=null; paint.color=0x10ffffff; canvas.drawRoundRect(rect,radius,radius,paint)
    }
}
