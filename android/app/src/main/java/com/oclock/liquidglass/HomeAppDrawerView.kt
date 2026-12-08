package com.oclock.liquidglass

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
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
    private val bindHomeIcon: (LaunchableApp, ImageView, HomeSurfaceFrame) -> Unit,
    private val onLaunch: (LaunchableApp) -> Unit,
    private val onAppInfo: (LaunchableApp) -> Unit,
    private val onClose: () -> Unit,
    private val onSearch: () -> Unit
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()
    private val softEase = PathInterpolator(.20f, .72f, .24f, 1f)
    private val closeEase = PathInterpolator(.34f, .06f, .22f, 1f)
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
    private var selectedCategory: String? = null
    private var lettersByKey: Map<String, String> = emptyMap()
    private var categoryByPackage: Map<String, String> = emptyMap()
    private var categoryPackages: Set<String> = emptySet()
    private var categoryGeneration = 0
    private fun letterOf(app: LaunchableApp) = lettersByKey[app.key] ?: letter(app.label)

    private class TileHolder(val root: LinearLayout, val icon: ImageView,
                             val tile: HomeSurfaceFrame, val label: TextView)
    private val adapter = object : BaseAdapter() {
        override fun getCount() = shownApps.size
        override fun getItem(position: Int) = shownApps[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val holder = (convertView?.tag as? TileHolder) ?: run {
                val root = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    layoutParams = AbsListView.LayoutParams(-1, dp(106))
                }
                val tile = HomeSurfaceFrame(context, 17f, matte = false)
                val icon = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                tile.addView(icon, FrameLayout.LayoutParams(-1, -1))
                root.addView(tile, LinearLayout.LayoutParams(dp(60), dp(60)))
                val label = TextView(context).apply {
                    setTextColor(Color.WHITE); textSize = 12f; maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(dp(2), dp(6), dp(2), 0)
                }
                root.addView(label, LinearLayout.LayoutParams(-1, dp(42)))
                TileHolder(root, icon, tile, label).also { root.tag = it }
            }
            val app = shownApps[position]
            holder.label.text = app.label
            bindHomeIcon(app, holder.icon, holder.tile)
            holder.root.contentDescription = app.label
            return holder.root
        }
    }
    init {
        tag = "appDrawer"; isClickable = true; isFocusable = true
        clipChildren = false; clipToPadding = false
        blurView.tag = "appDrawerBlur"; blurView.isClickable = false
        addView(blurView, LayoutParams(-1, -1))
        addView(content, LayoutParams(-1, -1))
        val handle = View(context).apply {
            background = surface(0x78FFFFFF, 4); contentDescription = "إغلاق مكتبة التطبيقات"
            setOnClickListener { onClose() }
        }
        content.addView(handle, LinearLayout.LayoutParams(dp(38), dp(4)).apply { gravity = Gravity.CENTER; bottomMargin = dp(10) })
        val search = LinearLayout(context).apply {
            tag = "appDrawerSearch"; orientation = LinearLayout.HORIZONTAL; layoutDirection = LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL; background = surface(0x42FFFFFF, 26)
            contentDescription = "البحث في التطبيقات"; setOnClickListener { onSearch() }
        }
        search.addView(MenuIconTile(context, MenuGlyph.SEARCH).apply { setGlyphTint(0xE4FFFFFF.toInt()) },
            LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(17) })
        search.addView(TextView(context).apply {
            text = "البحث في التطبيقات"; textSize = 15f; setTextColor(0xE0FFFFFF.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(10), 0)
        }, LinearLayout.LayoutParams(0, -1, 1f))
        search.addView(TextView(context).apply {
            text = "×"; textSize = 24f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            contentDescription = "إغلاق مكتبة التطبيقات"; setOnClickListener { onClose() }
        }, LinearLayout.LayoutParams(dp(48), -1))
        content.addView(search, LinearLayout.LayoutParams(-1, dp(50)).apply { leftMargin = dp(6); rightMargin = dp(6) })

        val categoryScroll = HorizontalScrollView(context).apply {
            tag = "appDrawerCategories"; isHorizontalScrollBarEnabled = false; isFillViewport = false
            layoutDirection = LAYOUT_DIRECTION_RTL
            addView(categories, LayoutParams(-2, -1))
        }
        content.addView(categoryScroll, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })
        val browsing = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP }
        val railScroll = ScrollView(context).apply {
            tag = "appDrawerAlphabet"; isVerticalScrollBarEnabled = false; isFillViewport = false
            addView(rail, LayoutParams(-1, -2))
        }
        browsing.addView(railScroll, LinearLayout.LayoutParams(dp(26), -1))
        browsing.addView(grid, LinearLayout.LayoutParams(0, -1, 1f))
        content.addView(browsing, LinearLayout.LayoutParams(-1, 0, 1f))
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ -> shownApps.getOrNull(position)?.let(onLaunch) }
        grid.setOnItemLongClickListener { _, _, position, _ -> shownApps.getOrNull(position)?.let(onAppInfo); true }
        updateApps(emptyList())
    }
    /** Finger-driven content translation with a stationary cached blur; no full-screen render effect. */
    fun setDragProgress(value: Float) {
        settling?.cancel(); settling = null
        content.animate().cancel(); blurView.animate().cancel()
        val p = value.coerceIn(0f, 1f)
        content.translationY = dp(180) * (1f - p)
        content.scaleX = .97f + .03f * p; content.scaleY = .97f + .03f * p
        content.alpha = (.25f + .75f * p).coerceIn(0f, 1f)
        blurView.alpha = (.18f + .82f * p).coerceIn(0f, 1f)
    }
    fun settleOpen(velocityY: Float) {
        settling?.cancel()
        settling = SpringAnimation(content, DynamicAnimation.TRANSLATION_Y).apply {
            spring = SpringForce(0f).apply { stiffness = 145f; dampingRatio = .82f }
            setStartVelocity(velocityY.coerceIn(-dp(750).toFloat(), 0f) * .16f); start()
        }
        content.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0L).setDuration(410L).setInterpolator(softEase).start()
        blurView.animate().alpha(1f).setStartDelay(0L).setDuration(430L).setInterpolator(softEase).start()
    }
    fun dismiss(animated: Boolean, done: () -> Unit) {
        settling?.cancel(); settling = null
        content.animate().cancel(); blurView.animate().cancel()
        if (!animated || !isAttachedToWindow) { done(); return }
        content.animate().translationY(dp(115).toFloat()).scaleX(.97f).scaleY(.97f).alpha(0f)
            .setStartDelay(0L).setDuration(330L).setInterpolator(closeEase).start()
        blurView.animate().alpha(0f).setStartDelay(0L).setDuration(370L).setInterpolator(closeEase)
            .withEndAction(done).start()
    }
    override fun onDetachedFromWindow() {
        categoryGeneration++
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
    private fun render() {
        categoryApps = selectedCategory?.let { cat -> allApps.filter { categoryByPackage[it.component.packageName] == cat } } ?: allApps
        if (selected != null && categoryApps.none { letterOf(it) == selected }) selected = null
        shownApps = selected?.let { key -> categoryApps.filter { letterOf(it) == key } } ?: categoryApps
        adapter.notifyDataSetChanged(); grid.setSelection(0)
        renderCategories()
        rail.removeAllViews()
        fun addLetter(text: String, isActive: Boolean, click: () -> Unit, longClick: (() -> Unit)? = null) {
            val tab = TextView(context).apply {
                this.text = text; textSize = if (text == "الكل") 10f else 11f; gravity = Gravity.CENTER
                setTextColor(if (isActive) Color.WHITE else 0xC3FFFFFF.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                background = surface(if (isActive) 0x38FFFFFF else Color.TRANSPARENT, 12)
                contentDescription = if (text == "الكل") "كل التطبيقات" else "حرف $text، اضغط مطولاً لعرض تطبيقاته"
                tag = "appDrawerLetter:$text"
                setOnClickListener { click() }
                if (longClick != null) setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); longClick(); true }
            }
            rail.addView(tab, LinearLayout.LayoutParams(dp(26), dp(27)))
        }
        addLetter("الكل", selected == null, { selected = null; render() })
        categoryApps.map { letterOf(it) }.distinct().forEach { key ->
            addLetter(key, selected == key, {
                if (selected != null) { selected = null; render() }
                val index = categoryApps.indexOfFirst { letterOf(it) == key }
                if (index >= 0) grid.setSelection(index)
            }, { selected = key; render() })
        }
    }
}
