package com.oclock.liquidglass

import android.annotation.SuppressLint
import android.view.animation.PathInterpolator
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
    private var reflowFrom: Map<View, Pair<Float,Float>>? = null
    private var edgeDirection = 0
    private val settled = Runnable {
        if(!pager.isMoving && resizeSession==null) { populateVisiblePages(); refreshGlass() }
    }
    private val pager = HomeWorkspacePager(context) { updateDots(); populateVisiblePages() }
    private val dock = HomeGlassFrame(context, backdrop, perf, shell, 34f)
    private val dots = TextView(context)
    private val tools = LinearLayout(context)
    private val searchButton: TextView
    private val appLaunch = HomeAppLaunchView(context, backdrop)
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
                ensurePages(maxOf(controller.layout.pageCount, next + 1)); pager.showPage(next)
            }
            postDelayed(this, 850L)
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
        addView(appLaunch, LayoutParams(-1,-1))
        setOnLongClickListener { showHomeMenu(); true }
        setOnDragListener { _, event -> handleDrag(event) }
        pager.onSettled = { removeCallbacks(settled); post(settled) }
        controller.onChanged = { if(resizeSession==null) rebuild(); refreshSearch?.invoke() }
        controller.onIconsChanged = { refreshAppIcons(); refreshSearch?.invoke() }
        controller.onAppearanceChanged = {
            finishWidgetResize(false); cancelReveal(); lastLayout=null; rebuild(); refreshSearch?.invoke()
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
        if (value) { appLaunch.cancel(); rebuild(); post(tick) }
        else { finishWidgetResize(false); reflowFrom=null; cancelReveal(); appLaunch.cancel(); closeSearch(); removeCallbacks(edgeScroll); edgeDirection = 0; dragId = null; dragRect = null; pager.stop() }
    }
    fun resetHome() {
        closeSearch(); if (editing) setEditing(false); pager.showPage(0)
    }
    fun goHome(): Boolean {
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
    private fun launchApp(key: String, source: View) {
        if(!active || appLaunch.running) return
        val local=IntArray(2); val root=IntArray(2)
        val tile=if(source is ViewGroup) source.getChildAt(0) ?: source else source
        tile.getLocationInWindow(local); getLocationInWindow(root)
        val left=(local[0]-root[0]).toFloat(); val top=(local[1]-root[1]).toFloat()
        val bounds=RectF(left,top,left+tile.width,top+tile.height)
        appLaunch.bringToFront()
        appLaunch.start(bounds,controller.apps.find { it.key==key }?.iconFor(controller.iconMode)) { controller.launch(key,source) }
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
        cancelReveal()
        ensurePages(controller.layout.pageCount)
        for (i in 0 until pager.childCount) (pager.getChildAt(i) as FrameLayout).removeAllViews()
        populateVisiblePages(); rebuildDock(); updateDots(); requestLayout()
        pager.showPage(pager.currentPage, false)
    }
    private fun populateVisiblePages() {
        if (pager.childCount == 0) return
        for (i in 0 until pager.childCount) {
            val page = pager.getChildAt(i) as FrameLayout
            if(pager.isMoving && i!=pager.currentPage) continue
            if (kotlin.math.abs(i - pager.currentPage) > 1) { page.removeAllViews(); continue }
            if (page.childCount == 0) controller.layout.items.filter { it.page == i }.forEach { item ->
                page.addView(makeItem(item), FrameLayout.LayoutParams(1, 1))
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
            endResize={ commit -> finishWidgetResize(commit) }, remove={ controller.remove(item) })
        wrapper.tag = item.id; wrapper.clipChildren = false; wrapper.isClickable = true
        val app = controller.apps.find { it.key == item.target }
        if (item.kind == "app") {
            val icon = HomeSurfaceFrame(context,22f,matte=controller.iconMode==HomeIconMode.DARK)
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
            val tile = HomeSurfaceFrame(context,22f)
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
                "app" -> launchApp(item.target, wrapper)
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
            dragId = item.id
            if (!wrapper.startDragAndDrop(ClipData.newPlainText("home-item", item.id), DragShadowBuilder(wrapper), item.id, 0)) dragId = null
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
        val keys = item.target.split('\n').filter { it.isNotBlank() }
        val labels = keys.map { key -> controller.apps.find { it.key == key }?.label ?: key.substringBefore('/').substringAfterLast('.') }
        AlertDialog.Builder(context).setTitle("مجلد التطبيقات")
            .setItems(labels.toTypedArray()) { _, index -> controller.launch(keys[index]) }
            .setNeutralButton("إخراج تطبيق") { _, _ ->
                AlertDialog.Builder(context).setTitle("نقل إلى الصفحة").setItems(labels.toTypedArray()) { _, index ->
                    val key = keys[index]
                    if (controller.layout.items.any { it.id == key } || controller.layout.add(HomeItem(key,"app",key), pager.currentPage)) {
                        val rest = keys.filter { it != key }
                        val position = controller.layout.items.indexOfFirst { it.id == item.id }
                        if (position >= 0) { if (rest.isEmpty()) controller.layout.items.removeAt(position) else controller.layout.items[position] = item.copy(target = rest.joinToString("\n")) }
                        controller.persist()
                    } else notify("لا توجد مساحة على الصفحات")
                }.setNegativeButton("إلغاء",null).show()
            }.setNegativeButton("تم", null).show()
    }
    private fun showItemMenu(item: HomeItem) {
        if (item.kind == "folder") {
            AlertDialog.Builder(context).setTitle("المجلد").setItems(arrayOf("فتح المجلد", "إزالة المجلد من الرئيسية")) { _, which ->
                if (which == 0) showFolder(item) else controller.remove(item)
            }.setNegativeButton("إلغاء", null).show(); return
        }
        val choices = if (item.kind == "app") arrayOf("إزالة من الرئيسية فقط", "معلومات التطبيق", "إنشاء مجلد مع تطبيق آخر") else arrayOf("تعديل الحجم والمكان", "إزالة الويدجت")
        AlertDialog.Builder(context).setTitle(if (item.kind == "app") controller.apps.find { it.key == item.target }?.label ?: "تطبيق" else "الويدجت")
            .setItems(choices) { _, index ->
                if(item.kind !in listOf("app","folder")) {
                    if(index==1) controller.remove(item) else { setEditing(true); notify("اسحب المقبض المنحني لتغيير الحجم، أو اسحب جسم الويدجت لنقله") }
                }
                else if (index == 0) controller.remove(item)
                else if (item.kind == "app") {
                    if (index == 1) controller.appInfo(item.target)
                    else {
                        val others = controller.layout.items.filter { it.kind == "app" && it.id != item.id }
                        AlertDialog.Builder(context).setTitle("اختر التطبيق الثاني")
                            .setItems(others.map { other -> controller.apps.find { it.key == other.target }?.label ?: other.target }.toTypedArray()) { _, n ->
                                if (controller.layout.group(item.id, others[n].id, "folder:" + java.util.UUID.randomUUID())) controller.persist()
                            }.setNegativeButton("إلغاء", null).show()
                    }
                }
            }.setNegativeButton("إلغاء", null).show()
    }
    private fun showHomeMenu() {
        AlertDialog.Builder(context).setTitle("الشاشة الرئيسية الزجاجية")
            .setItems(arrayOf("إضافة ويدجت", "ترتيب الأيقونات", "تطبيقات الجهاز والبحث", "تعيين كشاشة رئيسية", "تخصيص الخلفية والقفل", "قفل واجهة OClock", "مظهر الأيقونات • داكن / ألوان أصلية")) { _, index ->
                when (index) { 0 -> showAddMenu(); 1 -> setEditing(true); 2 -> showSearch(); 3 -> controller.requestDefaultHome(); 4 -> customize(); 5 -> lock(); 6 -> showAppearanceMenu() }
            }.setNegativeButton("رجوع", null).show()
    }
    private fun showAppearanceMenu() {
        val modes=arrayOf("داكن • شعار أبيض وخلفية داكنة", "ألوان أصلية • بدون خلفية إضافية")
        AlertDialog.Builder(context).setTitle("مظهر الأيقونات • الزجاج للدّوك فقط")
            .setSingleChoiceItems(modes,controller.iconMode.ordinal) { dialog,index ->
                controller.setIconMode(HomeIconMode.entries[index]); dialog.dismiss()
            }.setNegativeButton("رجوع",null).show()
    }
    private fun showAddMenu() {
        AlertDialog.Builder(context).setTitle("إضافة إلى الصفحة")
            .setItems(arrayOf("التقويم", "ساعة عقارب", "بطارية الهاتف", "تقدم السنة", "الموسيقى", "ويدجت تطبيقات أندرويد", "إضافة تطبيق من المكتبة")) { _, index ->
                if (index == 5) controller.chooseWidget() else if (index == 6) showSearch() else controller.addBuiltin(listOf("calendar", "clock", "battery", "year", "music")[index], pager.currentPage)
            }.setNegativeButton("إلغاء", null).show()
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
                row.setOnClickListener { launchApp(app.key, row); closeSearch() }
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
    private fun handleDrag(event: DragEvent): Boolean {
        if (!active) return false
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> return event.localState is String && controller.layout.items.any { it.id == event.localState }
            DragEvent.ACTION_DRAG_LOCATION -> {
                val item = controller.layout.items.find { it.id == dragId } ?: return true
                val direction = if (event.x < dp(30)) -1 else if (event.x > width - dp(30)) 1 else 0
                if (direction != edgeDirection) { removeCallbacks(edgeScroll); edgeDirection = direction; if (direction != 0) postDelayed(edgeScroll, 600L) }
                val target = dropTarget(item, event.x, event.y)
                val cellW = pager.width / 4f; val cellH = pager.height / 6f
                dragRect = if (target.first == -1) RectF(dock.left + dock.width / 4f * target.second, dock.top.toFloat(), dock.left + dock.width / 4f * (target.second+1), dock.bottom.toFloat())
                    else RectF(pager.left + target.second % 4 * cellW, pager.top + target.second / 4 * cellH,
                        pager.left + (target.second % 4 + item.spanX) * cellW, pager.top + (target.second / 4 + item.spanY) * cellH)
                invalidate()
            }
            DragEvent.ACTION_DROP -> {
                val item = controller.layout.items.find { it.id == dragId } ?: return false
                val target = dropTarget(item, event.x, event.y)
                val moved = if(item.kind in listOf("app","folder")) controller.layout.move(item.id, target.first, target.second)
                    else HomeEditSession.reflow(controller.layout.items,item.id,target.first,target.second,item.spanX,item.spanY)?.let { result ->
                        applyEditLayout(result); true
                    } ?: false
                dragId = null
                if(moved) applyEditLayout(controller.layout.items.map { it.copy() })
                if (moved) { lastLayout=controller.layout.items.map { it.copy() }; controller.persist() } else notify("المكان مشغول أو غير مناسب لحجم العنصر")
                rebuild(); return moved
            }
            DragEvent.ACTION_DRAG_ENDED -> { dragId = null; dragRect = null; edgeDirection = 0; removeCallbacks(edgeScroll); rebuild(); invalidate() }
        }
        return true
    }
    private fun beginWidgetResize(id: String) {
        cancelReveal(); resizeSession=HomeEditSession(controller.layout,id)
        workspaceItems().find { it.tag==id }?.apply { elevation=dp(12).toFloat() }
    }
    private fun previewWidgetResize(dx: Float,dy: Float) {
        val session=resizeSession ?: return
        val result=session.preview(dx,dy,pager.width/4f,pager.height/6f) ?: return
        applyEditLayout(result)
    }
    private fun applyEditLayout(result: List<HomeItem>) {
        val views=workspaceItems().associateBy { it.tag }
        reflowFrom=views.values.filter { it.tag!=resizeSession?.id }.associateWith { it.x to it.y }
        controller.layout.items.clear(); controller.layout.items.addAll(result.map { it.copy() })
        ensurePages(controller.layout.pageCount)
        for(item in controller.layout.items) {
            val view=views[item.id] ?: continue
            val parent=if(item.inDock) dock else pager.getChildAt(item.page) as FrameLayout
            if(view.parent!==parent) { reflowFrom=reflowFrom?.minus(view); (view.parent as? ViewGroup)?.removeView(view); parent.addView(view,LayoutParams(1,1)) }
        }
        layoutCells(); requestLayout()
    }
    private fun finishWidgetResize(commit: Boolean) {
        val session=resizeSession ?: return
        if(!commit) applyEditLayout(session.baseline)
        resizeSession=null
        workspaceItems().forEach { it.elevation=0f }
        lastLayout=controller.layout.items.map { it.copy() }
        if(commit) {
            // Provider binder/options update happens once on release, never for each MOVE.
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
        appLaunch.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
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
        layoutCells(); appLaunch.layout(0,0,width,height); searchOverlay?.layout(0,0,width,height)
        reflowFrom?.let { positions ->
            reflowFrom=null
            for((view,position) in positions) {
                val dx=position.first-view.left; val dy=position.second-view.top
                if(kotlin.math.abs(dx)+kotlin.math.abs(dy)>1f) {
                    view.animate().cancel(); view.translationX=dx; view.translationY=dy
                    view.animate().translationX(0f).translationY(0f).withLayer().setStartDelay(0L).setDuration(190L)
                        .setInterpolator(PathInterpolator(.2f,.85f,.25f,1f)).withEndAction { refreshMaterial(view) }.start()
                }
            }
        }
        if(revealPending) { revealPending=false; post(reveal) }
    }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // The fading home cannot launch an app after the screen has re-locked.
        return active && super.dispatchTouchEvent(event)
    }
    override fun dispatchDraw(canvas: Canvas) { super.dispatchDraw(canvas); dragRect?.let { canvas.drawRoundRect(it, dp(18).toFloat(), dp(18).toFloat(), highlight) } }
    fun close() { setActive(false); removeCallbacks(settled); removeCallbacks(tick); removeCallbacks(edgeScroll); pager.stop() }
    init { rebuild() }
    override fun onDetachedFromWindow() { finishWidgetResize(false); removeCallbacks(settled); cancelReveal(); appLaunch.cancel(); removeCallbacks(tick); removeCallbacks(edgeScroll); pager.stop(); super.onDetachedFromWindow() }
}
