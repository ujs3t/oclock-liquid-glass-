package com.oclock.liquidglass

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** A vertically scrolling four-column library over Spotlight's cached wallpaper blur. */
internal class HomeAppDrawerView(
    context: Context,
    topInset: Int,
    bottomInset: Int,
    private val blurView: View,
    private val createGlassSurface: (Float) -> FrameLayout,
    private val bindHomeIcon: (LaunchableApp, ImageView, HomeSurfaceFrame) -> Unit,
    private val onLaunch: (LaunchableApp) -> Unit,
    private val onAppInfo: (LaunchableApp) -> Unit,
    private val onClose: () -> Unit,
    private val onSearch: () -> Unit
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()
    // The same soft motion curve used by the site's touch interactions.
    private val softEase = PathInterpolator(.22f, .85f, .32f, 1f)
    private val closeEase = PathInterpolator(.22f, .85f, .32f, 1f)
    private var settling: SpringAnimation? = null
    private fun surface(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private val content = LinearLayout(context).apply {
        tag = "appDrawerContent"; orientation = LinearLayout.VERTICAL
        setPadding(dp(10), topInset + dp(10), dp(10), bottomInset + dp(4))
        clipChildren = false; clipToPadding = false
    }
    private val rail = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
    }
    private val railMarker = View(context).apply {
        tag = "appDrawerAlphabetMarker"
        background = surface(0x38FFFFFF, 13)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val railContainer = FrameLayout(context).apply {
        addView(railMarker, LayoutParams(dp(26), dp(27), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        addView(rail, LayoutParams(-1, -2))
    }
    private val railScroll = ScrollView(context).apply {
        tag = "appDrawerAlphabet"; isVerticalScrollBarEnabled = false; isFillViewport = false
        addView(railContainer, LayoutParams(-1, -2))
    }
    private var markerKey = "الكل"
    private var markerSpring: SpringAnimation? = null
    private val categories = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; layoutDirection = LAYOUT_DIRECTION_RTL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val grid = GridView(context).apply {
        tag = "appDrawerGrid"; numColumns = 4; stretchMode = GridView.STRETCH_COLUMN_WIDTH
        layoutDirection = LAYOUT_DIRECTION_RTL
        verticalSpacing = dp(10); horizontalSpacing = 0
        setPadding(0, dp(10), 0, dp(20)); clipToPadding = false
        isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
    }
    private var allApps: List<LaunchableApp> = emptyList()
    private var categoryApps: List<LaunchableApp> = emptyList()
    private var shownApps: List<LaunchableApp> = emptyList()
    private var selected: String? = null
    private var previewLetter: String? = null
    private var previewActive = false
    private var previewFade: android.animation.ValueAnimator? = null
    private val letterBubble = createGlassSurface(22f).apply {
        tag = "appDrawerLetterBubble"; visibility = INVISIBLE; alpha = 0f
        isClickable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val bubbleLabel = TextView(context).apply {
        textSize = 27f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f; private var downY = 0f
    private var dismissCandidate = false; private var dismissDragging = false
    private var dismissVelocity: VelocityTracker? = null
    private var selectedCategory: String? = null
    private var lettersByKey: Map<String, String> = emptyMap()
    private var categoryByPackage: Map<String, String> = emptyMap()
    private var categoryPackages: Set<String> = emptySet()
    private var categoryGeneration = 0
    private fun letterOf(app: LaunchableApp) = lettersByKey[app.key] ?: letter(app.label)

    /** Fixed column-local geometry, independent of RTL and GridView recycling. */
    private class DrawerAppCell(context: Context) : ViewGroup(context) {
        private val density = resources.displayMetrics.density
        private fun dp(v: Int) = (v * density).roundToInt()
        init { layoutDirection = LAYOUT_DIRECTION_LTR; clipChildren = true; clipToPadding = true }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(0)
            val h = resolveSize(dp(106), heightMeasureSpec)
            setMeasuredDimension(w, h)
            if (childCount >= 2) {
                val iconSize = minOf(dp(60), w)
                getChildAt(0).measure(MeasureSpec.makeMeasureSpec(iconSize, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(iconSize, MeasureSpec.EXACTLY))
                getChildAt(1).measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(dp(42), MeasureSpec.EXACTLY))
            }
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            if (childCount < 2) return
            val icon = getChildAt(0); val label = getChildAt(1)
            val x = (width - icon.measuredWidth) / 2
            icon.layout(x, 0, x + icon.measuredWidth, icon.measuredHeight)
            label.layout(0, dp(60), width, dp(60) + label.measuredHeight)
        }
    }
    private class TileHolder(val root: DrawerAppCell, val icon: ImageView,
                             val tile: HomeSurfaceFrame, val label: TextView)
    private val adapter = object : BaseAdapter() {
        override fun getCount() = shownApps.size
        override fun getItem(position: Int) = shownApps[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val holder = (convertView?.tag as? TileHolder) ?: run {
                val root = DrawerAppCell(context).apply {
                    layoutParams = AbsListView.LayoutParams(-1, dp(106))
                }
                val tile = HomeSurfaceFrame(context, 17f, matte = false)
                val icon = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                tile.addView(icon, FrameLayout.LayoutParams(-1, -1))
                root.addView(tile, ViewGroup.LayoutParams(dp(60), dp(60)))
                val label = TextView(context).apply {
                    setTextColor(Color.WHITE); textSize = 12f; maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    layoutDirection = LAYOUT_DIRECTION_LTR
                    textDirection = TEXT_DIRECTION_FIRST_STRONG
                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
                    }
                    hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
                    setPadding(dp(2), dp(6), dp(2), 0)
                }
                root.addView(label, ViewGroup.LayoutParams(-1, dp(42)))
                TileHolder(root, icon, tile, label).also { root.tag = it }
            }
            val app = shownApps[position]
            if (holder.label.text.toString() != app.label) {
                holder.label.text = app.label
                // A recycled label must be remeasured before GridView repositions it.
                holder.root.requestLayout()
            }
            bindHomeIcon(app, holder.icon, holder.tile)
            holder.root.contentDescription = app.label
            holder.root.alpha = if (previewLetter == null || letterOf(app) == previewLetter) 1f else .27f
            return holder.root
        }
    }
    init {
        tag = "appDrawer"; isClickable = true; isFocusable = true
        clipChildren = false; clipToPadding = false
        blurView.tag = "appDrawerBlur"; blurView.isClickable = false
        addView(blurView, LayoutParams(-1, -1))
        addView(content, LayoutParams(-1, -1))
        letterBubble.addView(bubbleLabel, LayoutParams(-1, -1))
        addView(letterBubble, LayoutParams(dp(68), dp(68), Gravity.TOP or Gravity.LEFT))
        val handle = View(context).apply {
            background = surface(0x78FFFFFF, 4); contentDescription = "إغلاق مكتبة التطبيقات"
            setOnClickListener { onClose() }
        }
        content.addView(handle, LinearLayout.LayoutParams(dp(38), dp(4)).apply { gravity = Gravity.CENTER; bottomMargin = dp(10) })
        val search = createGlassSurface(25f).apply {
            (this as? HomeGlassFrame)?.softRefraction = true
            tag = "appDrawerSearch"; contentDescription = "البحث في التطبيقات"
            isClickable = true; isFocusable = true
            setOnClickListener { onSearch() }
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> view.animate().scaleX(.97f).scaleY(.94f)
                        .setDuration(150L).setInterpolator(softEase).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f)
                        .setDuration(420L).setInterpolator(softEase).start()
                }
                false
            }
        }
        val searchContent = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; layoutDirection = LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(58), 0)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        searchContent.addView(MenuIconTile(context, MenuGlyph.SEARCH).apply { setGlyphTint(0xE4FFFFFF.toInt()) },
            LinearLayout.LayoutParams(dp(20), dp(20)))
        searchContent.addView(TextView(context).apply {
            text = "البحث في التطبيقات"; textSize = 15f; setTextColor(0xE0FFFFFF.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(10), 0)
        }, LinearLayout.LayoutParams(0, -1, 1f))
        search.addView(searchContent, LayoutParams(-1, -1))
        search.addView(TextView(context).apply {
            text = "×"; textSize = 24f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            contentDescription = "إغلاق مكتبة التطبيقات"; setOnClickListener { onClose() }
        }, LayoutParams(dp(48), -1, Gravity.LEFT or Gravity.CENTER_VERTICAL))
        content.addView(search, LinearLayout.LayoutParams(-1, dp(50)).apply { leftMargin = dp(6); rightMargin = dp(6) })

        val categoryScroll = HorizontalScrollView(context).apply {
            tag = "appDrawerCategories"; isHorizontalScrollBarEnabled = false; isFillViewport = false
            layoutDirection = LAYOUT_DIRECTION_RTL
            addView(categories, LayoutParams(-2, -1))
        }
        content.addView(categoryScroll, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })
        val browsing = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP }
        browsing.addView(railScroll, LinearLayout.LayoutParams(dp(26), -1))
        browsing.addView(grid, LinearLayout.LayoutParams(0, -1, 1f))
        content.addView(browsing, LinearLayout.LayoutParams(-1, 0, 1f))
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ -> shownApps.getOrNull(position)?.let(onLaunch) }
        grid.setOnItemLongClickListener { _, _, position, _ -> shownApps.getOrNull(position)?.let(onAppInfo); true }
        grid.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                updateRailForVisibleSection(first, visible, total)
            }
        })
        rail.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> moveRailMarker(markerKey, false) }
        updateApps(emptyList())
    }
    /** Finger-driven content translation with a stationary cached blur; no full-screen render effect. */
    fun setDragProgress(value: Float) {
        settling?.cancel(); settling = null
        content.animate().cancel(); blurView.animate().cancel()
        val p = value.coerceIn(0f, 1f)
        // Begin entirely below the viewport instead of popping most of the
        // opaque grid into view as soon as the gesture crosses touch slop.
        val travel = if (height > 0) height else resources.displayMetrics.heightPixels
        content.translationY = travel.coerceAtLeast(dp(180)) * (1f - p)
        // Do not animate alpha/scale on the entire recycled grid: it forces a
        // screen-sized offscreen layer and causes visible frame drops on phones.
        content.scaleX = 1f; content.scaleY = 1f; content.alpha = 1f
        blurView.alpha = (p * 1.12f).coerceIn(0f, 1f)
        // Interactive reveal: apps rise in slightly as the drawer is pulled up.
        val gridParallax = dp(72) * (1f - p) * (1f - p)
        grid.translationY = gridParallax
        applyInteractiveGridReveal(p)
    }

    private fun applyInteractiveGridReveal(progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        val childCount = grid.childCount
        if (childCount <= 0) return
        val columns = grid.numColumns.coerceAtLeast(1)
        val first = grid.firstVisiblePosition
        for (i in 0 until childCount) {
            val child = grid.getChildAt(i) ?: continue
            val row = i / columns
            // Rows appear progressively as the drawer opens.
            val rowStart = 0.08f + row * 0.055f
            val rowP = ((p - rowStart) / 0.32f).coerceIn(0f, 1f)
            val eased = rowP * rowP * (3f - 2f * rowP)
            val app = shownApps.getOrNull(first + i)
            val baseAlpha = if (previewLetter == null || (app != null && letterOf(app) == previewLetter)) 1f else .27f
            child.alpha = baseAlpha * (0.35f + 0.65f * eased)
            child.translationY = dp(18) * (1f - eased)
            val s = 0.96f + 0.04f * eased
            child.scaleX = s
            child.scaleY = s
        }
    }

    fun settleOpen(velocityY: Float) {
        settling?.cancel()
        settling = SpringAnimation(content, DynamicAnimation.TRANSLATION_Y).apply {
            spring = SpringForce(0f).apply { stiffness = 320f; dampingRatio = .84f }
            setStartVelocity(velocityY.coerceIn(-dp(900).toFloat(), 0f) * .18f)
            addUpdateListener { _, _, _ ->
                val travel = if (height > 0) height else resources.displayMetrics.heightPixels
                val fullTravel = travel.coerceAtLeast(dp(180)).toFloat()
                val p = if (fullTravel <= 0f) 1f else (1f - (content.translationY / fullTravel)).coerceIn(0f, 1f)
                blurView.alpha = (p * 1.12f).coerceIn(0f, 1f)
                grid.translationY = dp(72) * (1f - p) * (1f - p)
                applyInteractiveGridReveal(p)
            }
            addEndListener { _, _, _, _ ->
                blurView.alpha = 1f
                grid.translationY = 0f
                resetGridReveal()
            }
            start()
        }
        blurView.animate().alpha(1f).setStartDelay(0L).setDuration(260L).setInterpolator(softEase).start()
    }

    private fun resetGridReveal() {
        val childCount = grid.childCount
        val first = grid.firstVisiblePosition
        for (i in 0 until childCount) {
            val child = grid.getChildAt(i) ?: continue
            val app = shownApps.getOrNull(first + i)
            val baseAlpha = if (previewLetter == null || (app != null && letterOf(app) == previewLetter)) 1f else .27f
            child.alpha = baseAlpha
            child.translationY = 0f
            child.scaleX = 1f
            child.scaleY = 1f
        }
    }
    fun dismiss(animated: Boolean, done: () -> Unit) {
        settling?.cancel(); settling = null
        finishLetterPreview()
        content.animate().cancel(); blurView.animate().cancel()
        if (!animated || !isAttachedToWindow) { done(); return }
        // Slide the opaque content off-screen while the cached blur lifts away.
        // A single coordinated end action avoids a lingering invisible overlay.
        letterBubble.animate().cancel(); letterBubble.visibility = INVISIBLE
        content.animate().translationY(height.toFloat().coerceAtLeast(dp(180).toFloat()))
            .setStartDelay(0L).setDuration(250L).setInterpolator(closeEase).withEndAction(done).start()
        blurView.animate().alpha(0f).setStartDelay(0L).setDuration(210L).setInterpolator(closeEase).start()
    }
    override fun onDetachedFromWindow() {
        categoryGeneration++
        markerSpring?.cancel(); markerSpring = null
        previewFade?.cancel(); previewFade = null
        dismissVelocity?.recycle(); dismissVelocity = null
        super.onDetachedFromWindow()
    }
    companion object {
        private val combiningMarks = Regex("\\p{Mn}+")
        private val categoryExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "app-library-categories").apply { isDaemon = true }
        }
        internal fun letter(label: String): String {
            val normalized = Normalizer.normalize(label.trim(), Normalizer.Form.NFD)
                .replace(combiningMarks, "").replace("ـ", "")
                .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ٱ', 'ا')
                .uppercase(Locale.ROOT)
            val ch = normalized.firstOrNull { it.isLetterOrDigit() } ?: return "#"
            return if (ch.isDigit()) "#" else ch.toString()
        }
        internal fun categoryLabel(category: Int): String? = when (category) {
            ApplicationInfo.CATEGORY_GAME -> "ألعاب"
            ApplicationInfo.CATEGORY_SOCIAL -> "تواصل"
            ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_IMAGE -> "ترفيه"
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> "الإنتاجية"
            ApplicationInfo.CATEGORY_NEWS -> "الأخبار"
            ApplicationInfo.CATEGORY_MAPS -> "الخرائط"
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> "تسهيلات"
            else -> null
        }
    }
    fun updateApps(apps: List<LaunchableApp>) {
        lettersByKey = apps.associate { it.key to letter(it.label) }
        allApps = apps.sortedWith(compareBy<LaunchableApp>({ letterOf(it) }, { it.label.lowercase(Locale.ROOT) }, { it.key }))
        if (selected != null && allApps.none { letterOf(it) == selected }) selected = null
        val packages = apps.map { it.component.packageName }.toSet()
        if (packages != categoryPackages) {
            categoryPackages = packages
            categoryByPackage = emptyMap(); selectedCategory = null
            val generation = ++categoryGeneration
            val pm = context.packageManager
            categoryExecutor.execute {
                val found = HashMap<String, String>()
                for (pkg in packages) {
                    val info = try { @Suppress("DEPRECATION") pm.getApplicationInfo(pkg, 0) } catch (_: Exception) { null }
                    val label = info?.let { categoryLabel(it.category) }
                    if (label != null) found[pkg] = label
                }
                post { if (generation == categoryGeneration && isAttachedToWindow) { categoryByPackage = found; renderCategories() } }
            }
        }
        render()
    }
    private fun renderCategories() {
        categories.removeAllViews()
        val labels = listOf("تواصل", "ترفيه", "ألعاب", "الإنتاجية", "الأخبار", "الخرائط", "تسهيلات")
        fun tab(label: String, category: String?) {
            val selectedNow = selectedCategory == category
            val tab = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                contentDescription = if (category == null) "كل التطبيقات" else "تطبيقات $label"
                tag = "appDrawerCategory:$label"
                setOnClickListener { selectedCategory = category; selected = null; render() }
            }
            tab.addView(TextView(context).apply {
                text = label; textSize = 14f; gravity = Gravity.CENTER
                setTextColor(if (selectedNow) Color.WHITE else 0xADFFFFFF.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }, LinearLayout.LayoutParams(-2, dp(35)))
            tab.addView(View(context).apply { background = surface(if (selectedNow) Color.WHITE else Color.TRANSPARENT, 2) },
                LinearLayout.LayoutParams(dp(28), dp(2)))
            categories.addView(tab, LinearLayout.LayoutParams(-2, -1).apply { marginStart = dp(16); marginEnd = dp(8) })
        }
        tab("الكل", null)
        labels.filter { it in categoryByPackage.values }.forEach { tab(it, it) }
    }
    private fun updateRailForVisibleSection(first: Int, visible: Int, total: Int) {
        if (previewActive || total == 0 || visible == 0) return
        val atStart = first == 0 && !grid.canScrollVertically(-1)
        val key = if (atStart) "الكل" else shownApps.getOrNull(first)?.let(::letterOf) ?: "الكل"
        moveRailMarker(key, true)
    }

    /** One reusable indicator follows the visible section without rebuilding the rail. */
    private fun moveRailMarker(key: String, animated: Boolean) {
        val tab = rail.findViewWithTag<View>("appDrawerLetter:$key") ?: return
        val changed = markerKey != key
        markerKey = key
        if (tab.height == 0) return
        val target = tab.top.toFloat()
        if (!animated || !isAttachedToWindow) {
            markerSpring?.cancel(); markerSpring = null
            railMarker.translationY = target
        } else if (changed) {
            val spring = markerSpring ?: SpringAnimation(railMarker, DynamicAnimation.TRANSLATION_Y).apply {
                spring = SpringForce().apply { stiffness = 460f; dampingRatio = .68f }
            }.also { markerSpring = it }
            spring.animateToFinalPosition(target)
        }
        if (changed && !previewActive && railScroll.height > 0) {
            val top = tab.top; val bottom = tab.bottom
            val scroll = railScroll.scrollY
            if (top < scroll || bottom > scroll + railScroll.height) {
                railScroll.smoothScrollTo(0, (top - (railScroll.height - tab.height) / 2).coerceAtLeast(0))
            }
        }
    }
    /** Highlight the letter without filtering away other tiles; release restores the full grid. */
    private fun beginLetterPreview(key: String) {
        if (previewLetter == key && previewActive) return
        previewActive = true
        previewLetter = key
        moveRailMarker(key, true)
        val index = categoryApps.indexOfFirst { letterOf(it) == key }
        if (index >= 0) grid.setSelection(index - index % 4)
        bubbleLabel.text = key
        val tab = rail.findViewWithTag<View>("appDrawerLetter:$key")
        if (tab != null) {
            val at = IntArray(2); val root = IntArray(2)
            tab.getLocationInWindow(at); getLocationInWindow(root)
            val y = (at[1] - root[1] + tab.height / 2f - dp(34)).coerceIn(0f, (height - dp(68)).coerceAtLeast(0).toFloat())
            letterBubble.translationX = dp(38).toFloat()
            if (letterBubble.visibility == VISIBLE) letterBubble.animate().translationY(y).setDuration(200L).setInterpolator(softEase).start()
            else {
                letterBubble.translationY = y; letterBubble.visibility = VISIBLE
                letterBubble.scaleX = .78f; letterBubble.scaleY = .78f; letterBubble.alpha = 0f
                letterBubble.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setStartDelay(0L).setDuration(360L).setInterpolator(softEase).start()
            }
        }
        animatePreviewAlpha(true)
    }
    private fun updatePreviewFromRawY(rawY: Float) {
        val at = IntArray(2)
        for (i in 0 until rail.childCount) {
            val child = rail.getChildAt(i)
            val text = (child.tag as? String)?.removePrefix("appDrawerLetter:") ?: continue
            if (text == "الكل") continue
            child.getLocationOnScreen(at)
            if (rawY >= at[1] && rawY < at[1] + child.height) { beginLetterPreview(text); return }
        }
    }
    private fun animatePreviewAlpha(active: Boolean) {
        previewFade?.cancel()
        val start = if (active) 0f else 1f
        val end = if (active) 1f else 0f
        previewFade = android.animation.ValueAnimator.ofFloat(start, end).apply {
            duration = 180L; interpolator = softEase
            addUpdateListener { animation ->
                val amount = animation.animatedValue as Float
                for (i in 0 until grid.childCount) {
                    val app = shownApps.getOrNull(grid.firstVisiblePosition + i) ?: continue
                    val matches = previewLetter != null && letterOf(app) == previewLetter
                    grid.getChildAt(i).alpha = if (matches) 1f else 1f - .73f * amount
                }
            }
            start()
        }
    }
    private fun finishLetterPreview() {
        if (!previewActive && letterBubble.visibility != VISIBLE) return
        previewActive = false
        animatePreviewAlpha(false)
        previewLetter = null
        letterBubble.animate().cancel()
        letterBubble.animate().alpha(0f).scaleX(.86f).scaleY(.86f).setDuration(230L)
            .setInterpolator(softEase).withEndAction { if (!previewActive) letterBubble.visibility = INVISIBLE }.start()
    }
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; dismissDragging = false
                dismissVelocity?.recycle(); dismissVelocity = VelocityTracker.obtain().apply { addMovement(event) }
                val rootLoc = IntArray(2); val gridLoc = IntArray(2)
                getLocationInWindow(rootLoc); grid.getLocationInWindow(gridLoc)
                val gridTop = (gridLoc[1] - rootLoc[1]).toFloat()
                // Keep the alphabet rail and the grid's own scrolling independent.
                dismissCandidate = event.x > dp(38) && (event.y < gridTop || !grid.canScrollVertically(-1))
            }
            MotionEvent.ACTION_MOVE -> if (dismissCandidate && !previewActive) {
                dismissVelocity?.addMovement(event)
                val dx = event.x - downX; val dy = event.y - downY
                if (dy > touchSlop * 1.3f && dy > kotlin.math.abs(dx) * 1.25f && !grid.canScrollVertically(-1)) {
                    dismissDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                if (kotlin.math.abs(dx) > touchSlop && kotlin.math.abs(dx) > kotlin.math.abs(dy)) dismissCandidate = false
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                dismissCandidate = false; dismissVelocity?.recycle(); dismissVelocity = null
            }
        }
        return super.onInterceptTouchEvent(event)
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // When a DOWN lands on an empty area, this view itself is the touch
        // target and ViewGroup no longer calls onInterceptTouchEvent for moves.
        if (!dismissDragging && event.actionMasked == MotionEvent.ACTION_MOVE) onInterceptTouchEvent(event)
        if (!dismissDragging) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                dismissCandidate = false; dismissVelocity?.recycle(); dismissVelocity = null
            }
            return super.onTouchEvent(event)
        }
        dismissVelocity?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dy = (event.y - downY).coerceAtLeast(0f)
                setDragProgress((1f - dy / dp(250).toFloat()).coerceIn(0f, 1f))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dy = (event.y - downY).coerceAtLeast(0f)
                dismissVelocity?.computeCurrentVelocity(1000)
                val vy = dismissVelocity?.yVelocity ?: 0f
                dismissVelocity?.recycle(); dismissVelocity = null
                dismissDragging = false; dismissCandidate = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP && (dy > dp(90) || (dy > dp(35) && vy > 900f * density))) onClose()
                else settleOpen(0f)
                return true
            }
        }
        return true
    }

    private fun render() {
        finishLetterPreview()
        categoryApps = selectedCategory?.let { cat -> allApps.filter { categoryByPackage[it.component.packageName] == cat } } ?: allApps
        if (selected != null && categoryApps.none { letterOf(it) == selected }) selected = null
        shownApps = selected?.let { key -> categoryApps.filter { letterOf(it) == key } } ?: categoryApps
        adapter.notifyDataSetChanged(); grid.setSelection(0)
        renderCategories()
        markerSpring?.cancel(); markerSpring = null
        markerKey = "الكل"; railMarker.translationY = 0f
        rail.removeAllViews()
        fun addLetter(text: String, click: () -> Unit, longClick: (() -> Unit)? = null) {
            val tab = TextView(context).apply {
                this.text = text; textSize = if (text == "الكل") 10f else 11f; gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                contentDescription = if (text == "الكل") "كل التطبيقات" else "حرف $text، اضغط مطولاً لعرض تطبيقاته"
                tag = "appDrawerLetter:$text"
                setOnClickListener { click() }
                if (longClick != null) {
                    setOnLongClickListener {
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        parent?.requestDisallowInterceptTouchEvent(true)
                        longClick(); true
                    }
                    setOnTouchListener { _, event ->
                        if (previewActive) {
                            when (event.actionMasked) {
                                MotionEvent.ACTION_MOVE -> updatePreviewFromRawY(event.rawY)
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    parent?.requestDisallowInterceptTouchEvent(false)
                                    finishLetterPreview()
                                }
                            }
                            true
                        } else false
                    }
                }
            }
            rail.addView(tab, LinearLayout.LayoutParams(dp(26), dp(27)))
        }
        addLetter("الكل", { selected = null; render() })
        categoryApps.map { letterOf(it) }.distinct().forEach { key ->
            addLetter(key, {
                if (selected != null) { selected = null; render() }
                val index = categoryApps.indexOfFirst { letterOf(it) == key }
                if (index >= 0) grid.setSelection(index - index % 4)
                moveRailMarker(key, true)
            }, { beginLetterPreview(key) })
        }
    }
}
