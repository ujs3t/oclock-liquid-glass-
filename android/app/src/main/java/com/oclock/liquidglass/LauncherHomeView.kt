package com.oclock.liquidglass

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.appwidget.AppWidgetHostView
import android.content.ClipData
import android.content.Context
import android.graphics.*
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.*
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.util.Locale
import kotlin.math.roundToInt

/** Native home workspace, not a mock grid: real apps, persistent drops and real AppWidgetHost children. */
internal class LauncherHomeView(context: Context, private val controller: LauncherController,
    private val backdrop: LiquidGlassShaders.BackdropState, private val perf: PerfMonitor, private val shell: View,
    private val customize: () -> Unit, private val lock: () -> Unit, private val music: () -> Pair<String, Boolean>,
    private val toggleMusic: () -> Unit, private val notify: (String) -> Unit) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private fun dp(n: Int) = (n * d).roundToInt()
    private var topSafe = 0; private var bottomSafe = 0; private var ink = Color.WHITE
    private var editing = false; private var active = false; private var dragId: String? = null
    private var resizeSession: HomeEditSession? = null
    private val reflowMotion=HomeReflowMotion()
    private var resizeSpring: HomeResizeSpring?=null
    private var resizeDelta=0f to 0f
    private var pendingResizeCommit: List<HomeItem>?=null
    private var glassOverlay: FrameLayout?=null
    private var appearanceRefresh: (() -> Unit)?=null
    private var dragSession: HomeDragSession?=null
    private var dragCommitted=false
    private val folderDwell=HomeFolderDwell()
    private var hoverCell:Pair<Int,Int>?=null
    private val folderHover=Runnable {
        val session=dragSession
        val point=lastDragPoint
        if(session!=null && point!=null && active && !pager.isMoving && folderDwell.ready(android.os.SystemClock.uptimeMillis())) {
            val target=dropTarget(session.draggedItem,point.first,point.second)
            val candidate=session.folderCandidate(target.first,target.second)
            if(candidate!=null && candidate.id==folderDwell.targetId && inFolderCenter(target,point.first,point.second)) {
                session.previewFolder(candidate.id,"folder:${java.util.UUID.randomUUID()}")?.let { result ->
                    applyEditLayout(result)
                    workspaceItems().firstOrNull { it.tag==session.groupedFolderId }?.apply {
                        scaleX=.84f; scaleY=.84f; alpha=.65f
                        animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320L).setInterpolator(OvershootInterpolator(.6f)).start()
                    }
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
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
    private var edgeDirection = 0
    private val settled = Runnable {
        if(!pager.isMoving && resizeSession==null) {
            populateVisiblePages(); lastDragPoint?.let { if(dragSession!=null) previewDrag(it.first,it.second) }; refreshGlass()
        }
    }
    private val pager = HomeWorkspacePager(context) { updateDots(); populateVisiblePages() }
    private val dock = HomeGlassFrame(context, backdrop, perf, shell, 34f)
    private val dots = TextView(context)
    private val tools = LinearLayout(context)
    private val searchButton: TextView
    private var lastLayout: List<HomeItem>? = null
    private var revealPending = false
    private var searchOverlay: FrameLayout? = null
    private var refreshSearch: (() -> Unit)? = null
    private var lastMusic: Pair<String, Boolean>? = null
    private var dragRect: RectF? = null
    private val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; color = 0xaaffffff.toInt() }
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
        isClickable = true; isFocusable = true; clipChildren = false; layoutDirection = LAYOUT_DIRECTION_LTR
        setWillNotDraw(false)
        addView(pager)
        dots.gravity = Gravity.CENTER; dots.textSize = 12f; dots.contentDescription = "صفحات الشاشة الرئيسية"
        addView(dots)
        tools.gravity = Gravity.CENTER; tools.orientation = LinearLayout.HORIZONTAL
        tools.addView(chip("＋") { showAddMenu() })
        tools.addView(chip("تعديل") { setEditing(!editing) })
        tools.addView(chip("OClock Home  ⌄") { showHomeMenu() })
        tools.getChildAt(0).visibility=GONE
        addView(tools)
        searchButton = chip("⌕  بحث") { showSearch() }
        addView(searchButton)
        addView(dock)
        setOnLongClickListener { showHomeMenu(); true }
        setOnDragListener { _, event -> handleDrag(event) }
        pager.onSettled = { removeCallbacks(settled); post(settled) }
        controller.onChanged = { if(resizeSession==null) rebuild(); refreshSearch?.invoke(); appearanceRefresh?.invoke() }
        controller.onChooseWidget={ showProviderGallery() }
        controller.onIconsChanged = { refreshAppIcons(); refreshSearch?.invoke(); appearanceRefresh?.invoke() }
        controller.onAppearanceChanged = {
            finishWidgetResize(false); cancelReveal(); lastLayout=null; rebuild(); refreshSearch?.invoke(); appearanceRefresh?.invoke()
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
    fun applyInsets(top: Int, bottom: Int) { topSafe = top; bottomSafe = bottom; requestLayout() }
    fun applyInk(color: Int) {
        if (ink == color) return
        ink = color; dots.setTextColor(color); searchButton.setTextColor(color)
        for (i in 0 until tools.childCount) (tools.getChildAt(i) as? TextView)?.setTextColor(color)
        lastLayout=null; rebuild()
    }
    fun setActive(value: Boolean) {
        if (value == active) return
        active = value; controller.setVisible(value); removeCallbacks(tick)
        if (value) { rebuild(); post(tick) }
        else { closeGlassSheet(); finishDrag(false); finishWidgetResize(false); resizeSpring?.cancel(); resizeSpring=null; reflowMotion.finish(); cancelReveal(); closeSearch(); removeCallbacks(edgeScroll); edgeDirection = 0; dragId = null; dragRect = null; pager.stop() }
    }
    fun resetHome() {
        closeGlassSheet(); closeSearch(); if (editing) setEditing(false); pager.showPage(0)
    }
    fun goHome(): Boolean {
        if(glassOverlay!=null) { closeGlassSheet(); return true }
        if (searchOverlay != null) { closeSearch(); return true }
        if (editing) { setEditing(false); return true }
        if (pager.currentPage != 0) { pager.showPage(0); return true }
        return false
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
                val tile=wrapper.getChildAt(0) as? ViewGroup ?: continue
                val image=tile.getChildAt(0) as? ImageView ?: continue
                val glyph=app.iconFor(controller.iconMode)
                if(image.tag!==glyph) { image.setImageDrawable(glyph.constantState?.newDrawable()?.mutate()); image.tag=glyph }
                (wrapper.getChildAt(1) as? TextView)?.text=app.label
                view.contentDescription=app.label+"؛ اضغط مطولًا للنقل"
            } else if(item.kind=="folder") {
                val tile=wrapper.getChildAt(0) as? ViewGroup ?: continue
                val grid=tile.getChildAt(0) as? ViewGroup ?: continue
                val keys=item.target.split('\n').take(4)
                for(i in keys.indices) {
                    val image=grid.getChildAt(i) as? ImageView ?: continue
                    val icon=apps[keys[i]]?.iconFor(controller.iconMode) ?: continue
                    if(image.tag!==icon) { image.setImageDrawable(icon.constantState?.newDrawable()?.mutate()); image.tag=icon }
                }
            }
        }
    }
    private val reveal=Runnable {
        if(active) {
            val page=pager.getChildAt(pager.currentPage) as? ViewGroup
            if(page!=null) for(i in 0 until page.childCount) {
                val v=page.getChildAt(i); val item=controller.layout.items.find { it.id==v.tag }
                val row=(item?.cell ?: 0)/4; val col=(item?.cell ?: 0)%4
                v.animate().cancel(); v.alpha=0f; v.translationY=dp(38+row*3).toFloat(); v.scaleX=.88f; v.scaleY=.88f
                v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .withLayer().withEndAction { refreshMaterial(v) }.setStartDelay((35+row*22+col*13).toLong()).setDuration(520L).setInterpolator(OvershootInterpolator(.48f)).start()
            }
            dock.alpha=0f; dock.translationY=dp(100).toFloat(); dock.scaleX=.88f; dock.scaleY=.88f
            dock.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).withLayer().withEndAction { refreshMaterial(dock) }.setStartDelay(0L).setDuration(640L).setInterpolator(OvershootInterpolator(.55f)).start()
            dots.alpha=0f; dots.animate().alpha(1f).setStartDelay(230L).setDuration(280L).start()
            searchButton.alpha=0f; searchButton.animate().alpha(1f).setStartDelay(180L).setDuration(300L).start()
        }
    }
    fun revealFromUnlock() {
        cancelReveal()
        if(width>0 && pager.width>0) post(reveal) else revealPending=true
    }
    private fun cancelReveal() {
        revealPending=false; removeCallbacks(reveal)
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
        if(v is HomeGlassFrame || v is HomeBuiltinView) v.invalidate()
        if(v is ViewGroup) for(i in 0 until v.childCount) refreshMaterial(v.getChildAt(i))
    }
    fun refreshGlass() { if(active && !pager.isMoving && resizeSession==null) { refreshMaterial(pager); refreshMaterial(dock) } }
    private fun setEditing(value: Boolean) {
        if(!value) finishWidgetResize(false)
        editing=value; workspaceItems().forEach { it.invalidate() }; tools.getChildAt(0).visibility=if(value) VISIBLE else GONE
        (tools.getChildAt(1) as TextView).text=if(value) "تم" else "تعديل"
        requestLayout()
    }
    private fun ensurePages(count: Int) {
        val target = count.coerceIn(1, LauncherLayout.MAX_PAGES)
        while (pager.childCount < target) pager.addView(FrameLayout(context))
        while (pager.childCount > target) pager.removeViewAt(pager.childCount - 1)
    }
    private fun rebuild() {
        if (dragId != null) return
        val snapshot=controller.layout.items.map { it.copy() }
        if (lastLayout==snapshot && pager.childCount>0) { refreshAppIcons(); return }
        lastLayout=snapshot
        resizeSpring?.cancel(); resizeSpring=null
        reflowMotion.finish(); cancelReveal()
        ensurePages(controller.layout.pageCount)
        for (i in 0 until pager.childCount) (pager.getChildAt(i) as FrameLayout).removeAllViews()
        populateVisiblePages(); rebuildDock(); updateDots(); requestLayout()
        pager.showPage(pager.currentPage, false)
    }
    private fun populateVisiblePages() {
        if (pager.childCount == 0) return
        for (i in 0 until pager.childCount) {
            val page = pager.getChildAt(i) as FrameLayout
            if (kotlin.math.abs(i - pager.currentPage) > 1) { page.removeAllViews(); continue }
            val present=(0 until page.childCount).map { page.getChildAt(it).tag }.toSet()
            controller.layout.items.filter { it.page==i && it.id !in present }.forEach { item ->
                page.addView(makeItem(item).apply { if(item.id==dragId) alpha=0f },FrameLayout.LayoutParams(1,1))
            }
        }
        layoutCells()
    }
    private fun rebuildDock() {
        dock.removeAllViews()
        controller.layout.items.filter { it.inDock }.forEach { dock.addView(makeItem(it), FrameLayout.LayoutParams(1, 1)) }
    }
    private fun updateDots() {
        dots.text = if (pager.childCount > 9) "${pager.currentPage + 1} / ${pager.childCount}" else (0 until pager.childCount).joinToString(" ") { if (it == pager.currentPage) "●" else "·" }
        dots.contentDescription = "صفحة ${pager.currentPage + 1} من ${pager.childCount}"
    }
    private fun makeItem(item: HomeItem): View {
        val wrapper = HomeEditItemView(context, { editing }, item.kind !in listOf("app","folder"),
            beginResize={ beginWidgetResize(item.id) }, resize={ dx,dy -> previewWidgetResize(dx,dy) },
            endResize={ commit -> finishWidgetResize(commit) }, remove={ if(item.kind=="app") showItemMenu(item) else controller.remove(item) })
        wrapper.tag = item.id; wrapper.clipChildren = false; wrapper.isClickable = true
        val app = controller.apps.find { it.key == item.target }
        if (item.kind == "app") {
            val icon = HomeSurfaceFrame(context,18f,matte=controller.iconMode==HomeIconMode.DARK)
            val image = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                val pad=if(controller.iconMode==HomeIconMode.DARK) dp(7) else 0
                setPadding(pad,pad,pad,pad)
                val glyph=app?.iconFor(controller.iconMode)
                setImageDrawable(glyph?.constantState?.newDrawable()?.mutate())
                tag=glyph
                setLayerType(View.LAYER_TYPE_NONE, null)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            icon.addView(image, LayoutParams(-1, -1)); wrapper.addView(icon, LayoutParams(dp(64), dp(64), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            val label = TextView(context).apply {
                text = app?.label ?: item.target.substringBefore('/').substringAfterLast('.')
                setTextColor(ink); textSize = 11f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER; setShadowLayer(3*d, 0f, d, if (ink == Color.BLACK) 0x66ffffff else 0xaa000000.toInt())
                visibility = if (item.inDock) GONE else VISIBLE
            }
            wrapper.addView(label, LayoutParams(-1, dp(19), Gravity.BOTTOM))
            wrapper.contentDescription = "${app?.label ?: "تطبيق غير متاح"}؛ اضغط مطولًا للنقل"
        } else if (item.kind == "folder") {
            val tile = HomeGlassFrame(context,backdrop,perf,shell,18f)
            val grid = GridLayout(context).apply { columnCount = 2; setPadding(dp(6),dp(6),dp(6),dp(6)) }
            item.target.split('\n').take(4).forEach { key ->
                grid.addView(ImageView(context).apply {
                    val drawable = controller.apps.find { it.key == key }?.iconFor(controller.iconMode)
                    setImageDrawable(drawable?.constantState?.newDrawable()?.mutate()); tag=drawable
                    scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(2), dp(2), dp(2), dp(2))
                }, GridLayout.LayoutParams().apply { width = dp(24); height = dp(24) })
            }
            tile.addView(grid, LayoutParams(-1,-1)); wrapper.addView(tile, LayoutParams(dp(60),dp(60),Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            wrapper.addView(TextView(context).apply { text = "مجلد"; textSize=11f; gravity=Gravity.CENTER; setTextColor(ink); if(item.inDock) visibility=GONE }, LayoutParams(-1,dp(19),Gravity.BOTTOM))
            wrapper.contentDescription = "مجلد تطبيقات؛ اضغط للفتح أو مطولًا للنقل"
        } else {
            val card = HomeSurfaceFrame(context,27f)
            val content = if (item.kind == "widget") controller.widgetView(item) ?: TextView(context).apply {
                text = "الويدجت غير متاح\nاضغط للتعديل أو الإزالة"; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            } else HomeBuiltinView(context, item.kind, music).apply { this.ink = Color.WHITE }
            card.addView(content, LayoutParams(-1, -1)); wrapper.addView(card, LayoutParams(-1, -1))
            wrapper.contentDescription = "ويدجت ${item.kind}؛ فعّل التعديل لنقله"
            card.isClickable = false
        }
        wrapper.setOnClickListener {
            if (!active) return@setOnClickListener
            if (editing) { if(item.kind in listOf("app","folder")) showItemMenu(item) } else when (item.kind) {
                "app" -> launchApp(item.target)
                "folder" -> showFolder(item)
                "music" -> toggleMusic()
                "calendar" -> try { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("content://com.android.calendar/time/${System.currentTimeMillis()}"))) } catch (_: Exception) { notify("التاريخ الحالي معروض؛ لا يوجد تطبيق تقويم متاح") }
                "clock" -> try { context.startActivity(android.content.Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)) } catch (_: Exception) { notify("لا يوجد تطبيق منبه متاح") }
                else -> showItemMenu(item)
            }
        }
        wrapper.setOnLongClickListener {
            val wasEditing=editing
            setEditing(true)
            if(!wasEditing && item.kind !in listOf("app","folder")) return@setOnLongClickListener true
            reflowMotion.finish(); cancelReveal()
            controller.beginWorkspaceEdit()
            dragId=item.id; dragSession=HomeDragSession(controller.layout,item.id); dragCommitted=false
            if(wrapper.startDragAndDrop(ClipData.newPlainText("home-item",item.id),DragShadowBuilder(wrapper),item.id,0)) {
                wrapper.alpha=0f // The system drag shadow follows the finger; keep only a layout placeholder.
            } else { dragId=null; dragSession=null; controller.endWorkspaceEdit() }
            true
        }
        wrapper.setOnTouchListener { v, ev ->
            if (item.kind == "app" && !editing) when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.94f).scaleY(0.94f).setStartDelay(0L).setDuration(90L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setStartDelay(0L).setDuration(240L).setInterpolator(OvershootInterpolator(0.5f)).start()
            }
            false
        }
        return wrapper
    }
    private fun showFolder(item: HomeItem) {
        showFolderContents(item)
    }
    private fun showItemMenu(item: HomeItem) {
        if (item.kind == "folder") {
            AlertDialog.Builder(context).setTitle("المجلد").setItems(arrayOf("فتح المجلد", "إزالة المجلد من الرئيسية")) { _, which ->
                if (which == 0) showFolder(item) else controller.remove(item)
            }.setNegativeButton("إلغاء", null).show(); return
        }
        val choices = if (item.kind == "app") arrayOf("إزالة من الرئيسية فقط", "معلومات التطبيق", "إنشاء مجلد مع عدة تطبيقات", "إلغاء تثبيت التطبيق") else arrayOf("تعديل الحجم والمكان", "إزالة الويدجت")
        AlertDialog.Builder(context).setTitle(if (item.kind == "app") controller.apps.find { it.key == item.target }?.label ?: "تطبيق" else "الويدجت")
            .setItems(choices) { _, index ->
                if(item.kind !in listOf("app","folder")) {
                    if(index==1) controller.remove(item) else { setEditing(true); notify("اسحب المقبض المنحني لتغيير الحجم، أو اسحب جسم الويدجت لنقله") }
                }
                else if (index == 0) controller.remove(item)
                else if (item.kind == "app") {
                    if (index == 1) controller.appInfo(item.target)
                    else if(index==3) controller.uninstall(item.target)
                    else showFolderPicker(null,item.target)
                }
            }.setNegativeButton("إلغاء", null).show()
    }
    private fun showHomeMenu() {
        val body=openGlassSheet("إعدادات الشاشة الرئيسية")
        val scroll=ScrollView(context); val list=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        val options=listOf<Pair<String,()->Unit>>(
            "◐  مظهر الأيقونات" to { showAppearanceMenu() },
            "▦  إضافة ويدجت" to { showWidgetGallery() },
            "▧  إنشاء مجلد زجاجي" to { showFolderPicker() },
            "↔  ترتيب الأيقونات" to { closeGlassSheet(); setEditing(true) },
            "⌕  تطبيقات الجهاز والبحث" to { closeGlassSheet(); showSearch() },
            "⌂  تعيين كشاشة رئيسية" to { closeGlassSheet(); controller.requestDefaultHome() },
            "◈  تخصيص الخلفية والقفل" to { closeGlassSheet(); customize() },
            "▣  قفل واجهة OClock" to { closeGlassSheet(); lock() })
        options.forEach { (label,action) ->
            list.addView(sheetButton(label,action),LinearLayout.LayoutParams(-1,dp(58)).apply { bottomMargin=dp(10) })
        }
        scroll.addView(list); body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
    }
    private fun showAppearanceMenu() {
        val body=openGlassSheet("مظهر الأيقونات")
        body.addView(TextView(context).apply {
            text="معاينة مباشرة • يُحفظ اختيارك تلقائيًا\nالأيقونات ثابتة، والدّوك والمجلدات زجاجية"
            textSize=14f; setTextColor(Color.WHITE); setShadowLayer(3*d,0f,d,Color.BLACK)
        },LinearLayout.LayoutParams(-1,dp(64)))
        val scroll=ScrollView(context); val list=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        val indicators=mutableMapOf<HomeIconMode,TextView>()
        val cards=mutableMapOf<HomeIconMode,View>()
        val images=mutableMapOf<HomeIconMode,List<ImageView>>()
        HomeIconMode.entries.forEach { mode ->
            val card=HomeGlassFrame(context,backdrop,perf,shell,24f)
            val column=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),dp(12),dp(16),dp(12)); setBackgroundColor(0x33000000) }
            val title=TextView(context).apply { textSize=17f; setTextColor(Color.WHITE); setShadowLayer(3*d,0f,d,Color.BLACK) }
            indicators[mode]=title; cards[mode]=card
            column.addView(title,LinearLayout.LayoutParams(-1,dp(40)))
            val row=LinearLayout(context).apply { gravity=Gravity.CENTER; importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
            images[mode]=(0..2).map {
                val tile=HomeSurfaceFrame(context,18f,mode==HomeIconMode.DARK)
                val image=ImageView(context).apply { scaleType=ImageView.ScaleType.FIT_CENTER; val pad=if(mode==HomeIconMode.DARK) dp(7) else 0; setPadding(pad,pad,pad,pad) }
                tile.addView(image,LayoutParams(-1,-1))
                row.addView(tile,LinearLayout.LayoutParams(dp(64),dp(64)).apply { setMargins(dp(7),dp(5),dp(7),dp(5)) })
                image
            }
            column.addView(row,LinearLayout.LayoutParams(-1,dp(80)))
            card.addView(column,LayoutParams(-1,-1)); card.isFocusable=true
            card.setOnClickListener { controller.setIconMode(mode) }
            list.addView(card,LinearLayout.LayoutParams(-1,dp(150)).apply { bottomMargin=dp(16) })
        }
        scroll.addView(list); body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        var shown:HomeIconMode?=null
        appearanceRefresh={
            val changed=shown!=null && shown!=controller.iconMode
            HomeIconMode.entries.forEach { mode ->
                val selected=controller.iconMode==mode
                val label=if(mode==HomeIconMode.DARK) "داكن • شعار أبيض" else "ألوان أصلية • بدون خلفية إضافية"
                indicators.getValue(mode).text=if(selected) "✓  $label" else "○  $label"
                cards.getValue(mode).apply {
                    isSelected=selected; contentDescription="$label؛ ${if(selected) "محدد" else "غير محدد"}"
                    if(changed) {
                        animate().cancel(); alpha=.70f; scaleX=.96f; scaleY=.96f
                        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(320L).setInterpolator(OvershootInterpolator(.5f)).start()
                    }
                }
                images.getValue(mode).forEachIndexed { index,image ->
                    val icon=controller.apps.getOrNull(index)?.iconFor(mode)
                    if(image.tag!==icon) { image.setImageDrawable(icon?.constantState?.newDrawable()); image.tag=icon }
                }
            }
            shown=controller.iconMode
        }
        appearanceRefresh?.invoke()
    }
    private fun showAddMenu() { showWidgetGallery() }
    private fun closeGlassSheet(animated:Boolean=false) {
        appearanceRefresh=null
        val overlay=glassOverlay ?: return
        glassOverlay=null; overlay.animate().cancel()
        if(animated) {
            overlay.animate().alpha(0f).translationY(dp(28).toFloat()).setDuration(180L).withEndAction { removeView(overlay) }.start()
        } else removeView(overlay)
    }
    private fun openGlassSheet(title:String): LinearLayout {
        closeGlassSheet(); closeSearch()
        val overlay=FrameLayout(context).apply { isClickable=true; setBackgroundColor(0x55000000); setOnClickListener { closeGlassSheet(true) } }
        val panel=HomeGlassFrame(context,backdrop,perf,shell,30f).apply { isClickable=true }
        val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),dp(16),dp(16),dp(16)); setBackgroundColor(0x33000000) }
        val header=LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL }
        header.addView(TextView(context).apply { text=title; textSize=21f; setTextColor(Color.WHITE); setShadowLayer(3*d,0f,d,Color.BLACK) },LinearLayout.LayoutParams(0,dp(52),1f))
        header.addView(chip("تم") { closeGlassSheet(true) }.apply { setTextColor(Color.WHITE) })
        body.addView(header); panel.addView(body,LayoutParams(-1,-1))
        overlay.addView(panel,LayoutParams(-1,-1).apply { setMargins(dp(12),topSafe+dp(58),dp(12),bottomSafe+dp(14)) })
        glassOverlay=overlay; addView(overlay,LayoutParams(-1,-1))
        panel.translationY=dp(65).toFloat(); panel.scaleX=.94f; panel.scaleY=.94f; panel.alpha=0f
        panel.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(380).setInterpolator(OvershootInterpolator(.55f)).start()
        requestLayout(); return body
    }
    private fun sheetButton(label:String,action:()->Unit):TextView = chip(label,action).apply {
        setTextColor(Color.WHITE); textSize=15f; minimumHeight=dp(50); setShadowLayer(3*d,0f,d,Color.BLACK)
    }
    private fun showFolderPicker(folder:HomeItem?=null,initial:String?=null) {
        val apps=controller.apps
        if(apps.isEmpty()) { notify("انتظر تحميل قائمة التطبيقات ثم حاول مجددًا"); return }
        val selected=(folder?.target?.split('\n') ?: listOfNotNull(initial)).toMutableSet()
        val body=openGlassSheet(if(folder==null) "مجلد زجاجي جديد" else "تطبيقات المجلد")
        val status=TextView(context).apply { setTextColor(Color.WHITE); textSize=14f }
        fun status() { status.text="${selected.size} تطبيق • اختر تطبيقين أو أكثر" }; status()
        body.addView(status,LinearLayout.LayoutParams(-1,dp(34)))
        val list=ListView(context).apply { divider=null; cacheColorHint=Color.TRANSPARENT }
        list.adapter=object:BaseAdapter() {
            override fun getCount()=apps.size
            override fun getItem(p:Int)=apps[p]
            override fun getItemId(p:Int)=p.toLong()
            override fun getView(p:Int,reuse:View?,parent:ViewGroup?):View {
                val app=apps[p]
                val row=(reuse as? LinearLayout) ?: LinearLayout(context).apply {
                    gravity=Gravity.CENTER_VERTICAL; setPadding(dp(4),dp(5),dp(4),dp(5))
                    addView(ImageView(context),LinearLayout.LayoutParams(dp(44),dp(44)))
                    addView(TextView(context).apply { setTextColor(Color.WHITE); textSize=16f; setPadding(dp(12),0,0,0) },LinearLayout.LayoutParams(0,dp(48),1f))
                    addView(CheckBox(context).apply { isClickable=false; isFocusable=false; buttonTintList=android.content.res.ColorStateList.valueOf(Color.WHITE) })
                }
                (row.getChildAt(0) as ImageView).setImageDrawable(app.iconFor(controller.iconMode).constantState?.newDrawable())
                (row.getChildAt(1) as TextView).text=app.label
                (row.getChildAt(2) as CheckBox).isChecked=app.key in selected
                row.setOnClickListener { if(!selected.add(app.key)) selected.remove(app.key); notifyDataSetChanged(); status() }
                return row
            }
        }
        body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        body.addView(sheetButton("حفظ المجلد") {
            if(selected.size<2) notify("اختر تطبيقين على الأقل")
            else if(controller.layout.folder(selected.toList(),folder?.id ?: "folder:${java.util.UUID.randomUUID()}",pager.currentPage)) {
                closeGlassSheet(); controller.persist()
            } else notify("لا توجد مساحة للمجلد في الشاشة الرئيسية")
        },LinearLayout.LayoutParams(-1,dp(54)))
    }
    private fun showFolderContents(item:HomeItem) {
        val body=openGlassSheet("مجلد التطبيقات")
        val scroll=ScrollView(context); val grid=GridLayout(context).apply { columnCount=3 }
        val keys=item.target.split('\n').filter { it.isNotBlank() }
        keys.forEach { key ->
            val app=controller.apps.find { it.key==key }
            val cell=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; setPadding(dp(5),dp(12),dp(5),dp(12)) }
            cell.addView(ImageView(context).apply { setImageDrawable(app?.iconFor(controller.iconMode)?.constantState?.newDrawable()); scaleType=ImageView.ScaleType.FIT_CENTER },LinearLayout.LayoutParams(dp(54),dp(54)))
            cell.addView(TextView(context).apply { text=app?.label ?: "تطبيق غير متاح"; textSize=12f; gravity=Gravity.CENTER; setTextColor(Color.WHITE); maxLines=2; setShadowLayer(3*d,0f,d,Color.BLACK) },LinearLayout.LayoutParams(-1,dp(40)))
            cell.setOnClickListener { launchApp(key); closeGlassSheet() }
            cell.setOnLongClickListener { controller.appInfo(key); true }
            grid.addView(cell,GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED),GridLayout.spec(GridLayout.UNDEFINED,1f)).apply { width=0; height=dp(126) })
        }
        scroll.addView(grid); body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        body.addView(sheetButton("إضافة / إزالة تطبيقات المجلد") { showFolderPicker(item) },LinearLayout.LayoutParams(-1,dp(54)))
    }
    private fun showWidgetGallery() {
        val body=openGlassSheet("معرض الويدجت")
        val scroll=ScrollView(context); val list=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        val kinds=listOf("calendar" to "التقويم", "clock" to "الساعة", "battery" to "بطارية الهاتف", "year" to "تقدم السنة", "music" to "الموسيقى")
        kinds.forEach { (kind,label) ->
            val card=HomeGlassFrame(context,backdrop,perf,shell,24f)
            val row=LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL; setPadding(dp(10),dp(8),dp(10),dp(8)) }
            row.addView(HomeBuiltinView(context,kind,music).apply { ink=Color.WHITE; importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO },LinearLayout.LayoutParams(dp(150),dp(112)))
            row.addView(TextView(context).apply { text="$label\n＋ إضافة"; textSize=18f; setTextColor(Color.WHITE); gravity=Gravity.CENTER; setShadowLayer(3*d,0f,d,Color.BLACK) },LinearLayout.LayoutParams(0,dp(112),1f))
            card.addView(row,LayoutParams(-1,-1)); card.setOnClickListener { closeGlassSheet(); controller.addBuiltin(kind,pager.currentPage) }
            list.addView(card,LinearLayout.LayoutParams(-1,dp(132)).apply { bottomMargin=dp(12) })
        }
        list.addView(sheetButton("ويدجت التطبيقات المثبّتة  ›") { controller.chooseWidget() },LinearLayout.LayoutParams(-1,dp(60)))
        list.addView(sheetButton("إضافة تطبيق من المكتبة  ›") { closeGlassSheet(); showSearch() },LinearLayout.LayoutParams(-1,dp(60)))
        scroll.addView(list); body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
    }
    private fun showProviderGallery() {
        val body=openGlassSheet("ويدجت التطبيقات")
        val owner=glassOverlay
        val status=TextView(context).apply { text="جارٍ تحميل الويدجت…"; setTextColor(Color.WHITE); gravity=Gravity.CENTER }
        body.addView(status,LinearLayout.LayoutParams(-1,dp(44)))
        controller.loadWidgetProviders { providers ->
            if(glassOverlay!==owner) return@loadWidgetProviders
            status.text=if(providers.isEmpty()) "لا توجد ويدجت متاحة لهذا المستخدم" else "اختر ويدجت لمعاينة إعداداته وإضافته"
            val list=ListView(context).apply { divider=null; cacheColorHint=Color.TRANSPARENT }
            list.adapter=object:BaseAdapter() {
                override fun getCount()=providers.size
                override fun getItem(p:Int)=providers[p]
                override fun getItemId(p:Int)=p.toLong()
                override fun getView(p:Int,reuse:View?,parent:ViewGroup?):View {
                    val info=providers[p]
                    val row=(reuse as? LinearLayout) ?: LinearLayout(context).apply {
                        gravity=Gravity.CENTER_VERTICAL; setPadding(dp(8),dp(12),dp(8),dp(12))
                        addView(ImageView(context),LinearLayout.LayoutParams(dp(52),dp(52)))
                        addView(TextView(context).apply { setTextColor(Color.WHITE); textSize=16f; setPadding(dp(14),0,dp(8),0) },LinearLayout.LayoutParams(0,dp(70),1f))
                        addView(sheetButton("＋") {})
                    }
                    (row.getChildAt(0) as ImageView).setImageDrawable(runCatching { info.loadIcon(context,resources.displayMetrics.densityDpi) }.getOrNull())
                    (row.getChildAt(1) as TextView).text=info.loadLabel(context.packageManager).toString()+"\n${info.minWidth} × ${info.minHeight}"
                    val add={ closeGlassSheet(); controller.beginWidget(info) }
                    row.setOnClickListener { add() }; row.getChildAt(2).setOnClickListener { add() }
                    return row
                }
            }
            body.addView(list,LinearLayout.LayoutParams(-1,0,1f)); requestLayout()
        }
    }
    private fun showSearch() {
        if (searchOverlay != null) return
        controller.refreshApps()
        val overlay = FrameLayout(context).apply { setBackgroundColor(0xe6101520.toInt()); isClickable = true }
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), topSafe + dp(70), dp(22), bottomSafe + dp(20)) }
        val header = LinearLayout(context)
        val input = EditText(context).apply { hint = "بحث في تطبيقات الجهاز"; textSize = 17f; setSingleLine(); setTextColor(Color.WHITE); setHintTextColor(0xffaab6c7.toInt()); inputType = android.text.InputType.TYPE_CLASS_TEXT }
        header.addView(input, LinearLayout.LayoutParams(0, dp(52), 1f)); header.addView(chip("تم") { closeSearch() }.apply { setTextColor(Color.WHITE) })
        body.addView(header)
        val list = ListView(context).apply { divider = null; setBackgroundColor(Color.TRANSPARENT) }
        body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f)); overlay.addView(body, LayoutParams(-1, -1))
        var filtered = controller.apps
        val adapter = object : BaseAdapter() {
            override fun getCount() = filtered.size
            override fun getItem(position: Int) = filtered[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
                val app = getItem(position)
                val row = (convert as? LinearLayout) ?: LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(64); setPadding(0, dp(6), 0, dp(6))
                    addView(ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(dp(44), dp(44)))
                    addView(TextView(context).apply { textSize = 15f; setTextColor(Color.WHITE); setPadding(dp(14),0,dp(6),0); maxLines = 2 }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(chip("＋") {}.apply { setTextColor(Color.WHITE) })
                }
                (row.getChildAt(0) as ImageView).setImageDrawable(app.iconFor(controller.iconMode).constantState?.newDrawable()?.mutate() ?: app.iconFor(controller.iconMode))
                (row.getChildAt(1) as TextView).text = app.label
                row.getChildAt(2).setOnClickListener { controller.addApp(app, pager.currentPage) }
                row.setOnClickListener { launchApp(app.key); closeSearch() }
                row.setOnLongClickListener { controller.appInfo(app.key); true }
                return row
            }
        }
        list.adapter = adapter
        fun results(query: String) {
            filtered = controller.apps.filter { it.label.lowercase(Locale.getDefault()).contains(query.lowercase(Locale.getDefault())) || it.component.packageName.contains(query, true) }
            adapter.notifyDataSetChanged()
        }
        input.addTextChangedListener(object : TextWatcher { override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {} ; override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { results(s?.toString() ?: "") }; override fun afterTextChanged(s: Editable?) {} })
        refreshSearch = { results(input.text.toString()) }
        searchOverlay = overlay; addView(overlay, LayoutParams(-1, -1)); overlay.alpha = 0f
        overlay.animate().alpha(1f).setDuration(180L).start(); results("")
        input.requestFocus()
    }
    private fun closeSearch() {
        searchOverlay?.let { view ->
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(view.windowToken, 0)
            removeView(view)
        }; searchOverlay = null; refreshSearch = null
    }
    private fun clearFolderHover(restore:Boolean) {
        removeCallbacks(folderHover); removeCallbacks(reorderHover); folderDwell.clear(); hoverCell=null
        if(restore) dragSession?.clearFolderPreview()?.let { applyEditLayout(it) }
    }
    private fun inFolderCenter(target:Pair<Int,Int>,x:Float,y:Float):Boolean {
        val cw=if(target.first==-1) dock.width/4f else pager.width/4f
        val ch=if(target.first==-1) dock.height.toFloat() else pager.height/6f
        val left=if(target.first==-1) dock.left+target.second*cw else pager.left+target.second%4*cw
        val top=if(target.first==-1) dock.top.toFloat() else pager.top+target.second/4*ch
        return kotlin.math.abs(x-(left+cw/2))<cw*.28f && kotlin.math.abs(y-(top+ch/2))<ch*.30f
    }
    private fun previewDrag(x:Float,y:Float,dropping:Boolean=false) {
        val session=dragSession ?: return
        val item=session.draggedItem
        val target=dropTarget(item,x,y)
        val grouped=controller.layout.items.firstOrNull { it.id==session.groupedFolderId }
        if(grouped!=null) {
            if(target==(grouped.page to grouped.cell) && inFolderCenter(target,x,y)) return
            clearFolderHover(true)
        }
        val candidate=session.folderCandidate(target.first,target.second)
        if(!dropping && candidate!=null) {
            if(inFolderCenter(target,x,y)) {
                removeCallbacks(reorderHover)
                val old=folderDwell.targetId
                val remaining=folderDwell.enter(candidate.id,android.os.SystemClock.uptimeMillis())
                if(old!=candidate.id) { removeCallbacks(folderHover); postDelayed(folderHover,remaining) }
                hoverCell=target
            } else {
                val wasCenter=folderDwell.targetId!=null
                removeCallbacks(folderHover); folderDwell.clear()
                if(hoverCell!=target || wasCenter) { removeCallbacks(reorderHover); postDelayed(reorderHover,140L) }
                hoverCell=target
            }
        } else {
            clearFolderHover(false)
            session.preview(target.first,target.second)?.let { applyEditLayout(it) }
        }
        val cellW=pager.width/4f; val cellH=pager.height/6f
        dragRect=if(target.first==-1) RectF(dock.left+dock.width/4f*target.second,dock.top.toFloat(),dock.left+dock.width/4f*(target.second+1),dock.bottom.toFloat())
            else RectF(pager.left+target.second%4*cellW,pager.top+target.second/4*cellH,
                pager.left+(target.second%4+item.spanX)*cellW,pager.top+(target.second/4+item.spanY)*cellH)
        invalidate()
    }
    private fun finishDrag(commit:Boolean) {
        val session=dragSession ?: return
        val folderId=if(commit) session.groupedFolderId else null
        clearFolderHover(false)
        if(!commit) applyEditLayout(session.baseline)
        workspaceItems().forEach { it.alpha=1f }
        dragId=null; dragSession=null; dragRect=null; lastDragPoint=null; dragCommitted=false
        edgeDirection=0; removeCallbacks(edgeScroll)
        lastLayout=controller.layout.items.map { it.copy() }
        controller.endWorkspaceEdit()
        if(commit) controller.persist()
        populateVisiblePages(); requestLayout(); invalidate()
        if(folderId!=null) {
            setEditing(false)
            controller.layout.items.firstOrNull { it.id==folderId }?.let { folder -> if(active) showFolder(folder) }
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
                previewDrag(event.x,event.y,true)
                dragCommitted=true
                return true
            }
            DragEvent.ACTION_DRAG_EXITED -> { clearFolderHover(true); lastDragPoint=null; edgeDirection=0; removeCallbacks(edgeScroll); dragRect=null; invalidate() }
            DragEvent.ACTION_DRAG_ENDED -> finishDrag(dragCommitted && event.result)
        }
        return true
    }
    private fun beginWidgetResize(id: String) {
        pendingResizeCommit?.let { completeWidgetResize(it,true) }
        resizeSpring?.cancel(); reflowMotion.finish(); cancelReveal(); resizeDelta=0f to 0f
        controller.beginWorkspaceEdit(); resizeSession=HomeEditSession(controller.layout,id)
        workspaceItems().find { it.tag==id }?.apply { elevation=dp(12).toFloat(); resizeSpring=HomeResizeSpring(this) }
    }
    private fun previewWidgetResize(dx: Float,dy: Float) {
        val session=resizeSession ?: return
        resizeDelta=dx to dy
        session.preview(dx,dy,pager.width/4f,pager.height/6f)?.let { applyEditLayout(it) }
        val item=controller.layout.items.first { it.id==session.id }
        val cw=pager.width/4f; val ch=pager.height/6f; val gap=dp(12)
        val w=(session.anchor.spanX*cw-gap+dx).coerceIn(cw-gap,item.spanX*cw-gap)
        val h=(session.anchor.spanY*ch-gap+dy).coerceIn(ch-gap,item.spanY*ch-gap)
        resizeSpring?.target(w,h)
    }
    private fun applyEditLayout(result: List<HomeItem>) {
        val views=workspaceItems().associateBy { it.tag }
        reflowMotion.capture(views.values.filter { it.tag!=resizeSession?.id })
        val retained=result.map { it.id }.toSet()
        views.filterKeys { it !in retained }.values.forEach { it.animate().cancel(); (it.parent as? ViewGroup)?.removeView(it) }
        controller.layout.items.clear(); controller.layout.items.addAll(result.map { it.copy() })
        ensurePages(controller.layout.pageCount)
        for(item in controller.layout.items) {
            val view=views[item.id] ?: if(item.inDock || kotlin.math.abs(item.page-pager.currentPage)<=1)
                makeItem(item).apply { if(item.id==dragId) alpha=0f } else continue
            val parent=if(item.inDock) dock else pager.getChildAt(item.page) as FrameLayout
            if(view.parent!==parent) { (view.parent as? ViewGroup)?.removeView(view); parent.addView(view,LayoutParams(1,1)) }
        }
        layoutCells(); requestLayout()
    }
    private fun finishWidgetResize(commit: Boolean) {
        val session=resizeSession ?: return
        pendingResizeCommit?.let { completeWidgetResize(it,true); return }
        if(!commit) { completeWidgetResize(session.baseline,false); return }
        val result=session.settled(resizeDelta.first,resizeDelta.second,pager.width/4f,pager.height/6f)
            ?: controller.layout.items.map { it.copy() }
        val final=result.first { it.id==session.id }
        // Keep the larger reservation until the release spring has contracted. Neighbors cannot
        // enter those cells prematurely, and the widget does not jump to a smaller grid size on UP.
        pendingResizeCommit=result
        val spring=resizeSpring
        if(spring==null) completeWidgetResize(result,true)
        else {
            spring.onSettled={ pendingResizeCommit?.let { completeWidgetResize(it,true) } }
            spring.target(final.spanX*pager.width/4f-dp(12),final.spanY*pager.height/6f-dp(12),true)
        }
    }
    private fun completeWidgetResize(result:List<HomeItem>,commit:Boolean) {
        resizeSpring?.cancel(); resizeSpring=null
        applyEditLayout(result); resizeSession=null; pendingResizeCommit=null
        workspaceItems().forEach { it.elevation=0f }
        lastLayout=controller.layout.items.map { it.copy() }
        controller.endWorkspaceEdit()
        if(commit) {
            workspaceItems().forEach { v -> findWidget(v)?.updateAppWidgetSize(Bundle(),(v.layoutParams.width/d).toInt(),(v.layoutParams.height/d).toInt(),(v.layoutParams.width/d).toInt(),(v.layoutParams.height/d).toInt()) }
            controller.persist()
        }
        populateVisiblePages(); requestLayout(); refreshGlass()
    }
    private fun dropTarget(item: HomeItem, x: Float, y: Float): Pair<Int, Int> {
        if (y >= dock.top && item.kind in listOf("app", "folder")) return -1 to ((x - dock.left) / (dock.width / 4f).coerceAtLeast(1f)).toInt().coerceIn(0,3)
        val col = ((x - pager.left) / (pager.width / 4f).coerceAtLeast(1f)).toInt().coerceIn(0, 4 - item.spanX)
        val row = ((y - pager.top) / (pager.height / 6f).coerceAtLeast(1f)).toInt().coerceIn(0, 6 - item.spanY)
        return pager.currentPage to row * 4 + col
    }
    private fun layoutCells(pageWidth: Int = pager.width, pageHeight: Int = pager.height) {
        if (pageWidth <= 0 || pageHeight <= 0) return
        for (pageIndex in 0 until pager.childCount) {
            val page = pager.getChildAt(pageIndex) as FrameLayout
            for (i in 0 until page.childCount) {
                val v = page.getChildAt(i); val item = controller.layout.items.find { it.id == v.tag } ?: continue
                val cw = pageWidth / 4f; val ch = pageHeight / 6f; val gap = dp(6)
                val lp = v.layoutParams as FrameLayout.LayoutParams
                val nw = (cw * item.spanX).toInt() - gap * 2; val nh = (ch * item.spanY).toInt() - gap * 2
                val left = (item.cell % 4 * cw).toInt() + gap; val top = (item.cell / 4 * ch).toInt() + gap
                if (lp.width != nw || lp.height != nh || lp.leftMargin != left || lp.topMargin != top) {
                    lp.width = nw; lp.height = nh; lp.leftMargin = left; lp.topMargin = top; v.layoutParams = lp
                    if (item.kind == "widget" && resizeSession==null) findWidget(v)?.updateAppWidgetSize(Bundle(), (nw/d).toInt(), (nh/d).toInt(), (nw/d).toInt(), (nh/d).toInt())
                }
                if (item.kind in listOf("app", "folder")) {
                    val icon = (v as ViewGroup).getChildAt(0); val size = minOf(dp(64), nw, nh - dp(20)).coerceAtLeast(dp(24))
                    val ilp = icon.layoutParams as FrameLayout.LayoutParams
                    if (ilp.width != size) { ilp.width = size; ilp.height = size; icon.layoutParams = ilp }
                }
            }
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
        val pageH = (height - topSafe - bottomSafe - dp(236)).coerceAtLeast(dp(120))
        val pageW = (width - dp(24)).coerceAtLeast(1)
        // Assign grid geometry BEFORE the page's children are measured. Updating
        // LayoutParams after FrameLayout.onLayout otherwise leaves 1px first frames.
        layoutCells(pageW, pageH)
        pager.measure(MeasureSpec.makeMeasureSpec(pageW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(pageH, MeasureSpec.EXACTLY))
        dock.measure(MeasureSpec.makeMeasureSpec((width - dp(32)).coerceAtLeast(1), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dp(96), MeasureSpec.EXACTLY))
        tools.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(dp(34), MeasureSpec.EXACTLY))
        dots.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dp(22), MeasureSpec.EXACTLY))
        searchButton.measure(MeasureSpec.makeMeasureSpec(dp(112), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dp(32), MeasureSpec.EXACTLY))
        glassOverlay?.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(height,MeasureSpec.EXACTLY))
        searchOverlay?.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        pager.layout(dp(12), topSafe + dp(56), width - dp(12), topSafe + dp(56) + pager.measuredHeight)
        dock.layout(dp(16), height - bottomSafe - dp(104), width - dp(16), height - bottomSafe - dp(8))
        searchButton.layout((width - dp(112))/2, dock.top - dp(42), (width + dp(112))/2, dock.top - dp(10))
        dots.layout(0, searchButton.top - dp(23), width, searchButton.top - dp(1))
        tools.layout(width - tools.measuredWidth - dp(12), topSafe + dp(14), width - dp(12), topSafe + dp(48))
        for (i in 0 until dock.childCount) {
            val v = dock.getChildAt(i); val item = controller.layout.items.find { it.id == v.tag } ?: continue
            val cw = dock.width / 4; val size = minOf(dp(64), cw - dp(10))
            v.measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY))
            v.layout(item.cell * cw + (cw-size)/2, (dock.height-size)/2, item.cell*cw + (cw+size)/2, (dock.height+size)/2)
        }
        layoutCells(); searchOverlay?.layout(0,0,width,height)
        reflowMotion.afterLayout(); resizeSpring?.apply()
        glassOverlay?.layout(0,0,width,height)
        if(revealPending) { revealPending=false; post(reveal) }
    }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // The fading home cannot launch an app after the screen has re-locked.
        return active && super.dispatchTouchEvent(event)
    }
    override fun dispatchDraw(canvas: Canvas) { super.dispatchDraw(canvas); dragRect?.let { canvas.drawRoundRect(it, dp(18).toFloat(), dp(18).toFloat(), highlight) } }
    fun close() { closeGlassSheet(); finishWidgetResize(false); resizeSpring?.cancel(); resizeSpring=null; finishDrag(false); reflowMotion.finish(); setActive(false); removeCallbacks(settled); removeCallbacks(tick); removeCallbacks(edgeScroll); pager.stop() }
    init { rebuild() }
    override fun onDetachedFromWindow() { closeGlassSheet(); finishDrag(false); finishWidgetResize(false); resizeSpring?.cancel(); resizeSpring=null; reflowMotion.finish(); removeCallbacks(settled); cancelReveal(); removeCallbacks(tick); removeCallbacks(edgeScroll); pager.stop(); super.onDetachedFromWindow() }
}
