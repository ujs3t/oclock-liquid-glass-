package com.oclock.liquidglass

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

/** Scrollable, recycled app library with a pinned alphabetical rail. */
internal class HomeAppDrawerView(
    context: Context,
    topInset: Int,
    bottomInset: Int,
    private val iconMode: () -> HomeIconMode,
    private val onLaunch: (LaunchableApp) -> Unit,
    private val onAppInfo: (LaunchableApp) -> Unit,
    private val onClose: () -> Unit,
    private val onSearch: () -> Unit
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()
    private fun pill(color: Int, radius: Int = 24) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private val rail = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val title = TextView(context).apply {
        text = "مكتبة التطبيقات"; setTextColor(Color.WHITE); textSize = 24f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    private val subtitle = TextView(context).apply {
        setTextColor(0xB9FFFFFF.toInt()); textSize = 12f; gravity = Gravity.END
    }
    private val grid = GridView(context).apply {
        tag = "appDrawerGrid"; numColumns = 4; horizontalSpacing = dp(4); verticalSpacing = dp(8)
        stretchMode = GridView.STRETCH_COLUMN_WIDTH; setPadding(dp(10), dp(8), dp(10), bottomInset + dp(25))
        clipToPadding = false; isVerticalScrollBarEnabled = false; selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
    }
    private var allApps: List<LaunchableApp> = emptyList()
    private var shownApps: List<LaunchableApp> = emptyList()
    private var selected: String? = null
    private var lettersByKey: Map<String, String> = emptyMap()
    private fun letterOf(app: LaunchableApp) = lettersByKey[app.key] ?: letter(app.label)
    private val adapter = object : BaseAdapter() {
        override fun getCount() = shownApps.size
        override fun getItem(position: Int) = shownApps[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val tile = (convertView as? LinearLayout) ?: LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                layoutParams = android.widget.AbsListView.LayoutParams(-1, dp(112))
                addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(58), dp(58)))
                addView(TextView(context).apply {
                    setTextColor(Color.WHITE); textSize = 12f; gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(3), dp(7), dp(3), 0)
                }, LinearLayout.LayoutParams(-1, dp(48)))
            }
            val app = shownApps[position]
            (tile.getChildAt(0) as ImageView).setImageDrawable(app.iconFor(iconMode()))
            (tile.getChildAt(1) as TextView).text = app.label
            tile.contentDescription = app.label
            return tile
        }
    }
    init {
        tag = "appDrawer"; isClickable = true; isFocusable = true
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFA222834.toInt(), 0xFC111722.toInt(), 0xFE0A0E17.toInt()))
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, topInset + dp(12), 0, 0)
        }
        addView(body, LayoutParams(-1, -1))
        val handle = View(context).apply { background = pill(0x72FFFFFF, 4); contentDescription = "إغلاق مكتبة التطبيقات"; setOnClickListener { onClose() } }
        body.addView(handle, LinearLayout.LayoutParams(dp(42), dp(4)).apply { gravity = Gravity.CENTER; bottomMargin = dp(16) })
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        val close = TextView(context).apply {
            text = "×"; textSize = 25f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = pill(0x3DFFFFFF); contentDescription = "إغلاق مكتبة التطبيقات"; setOnClickListener { onClose() }
        }
        header.addView(close, LinearLayout.LayoutParams(dp(42), dp(42)))
        val heading = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(title); addView(subtitle) }
        header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(header, LinearLayout.LayoutParams(-1, dp(58)))
        val search = TextView(context).apply {
            tag = "appDrawerSearch"; text = "⌕    البحث في التطبيقات"; textSize = 15f; gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(dp(18), 0, dp(18), 0); setTextColor(0xD7FFFFFF.toInt()); background = pill(0x26FFFFFF)
            contentDescription = "البحث في التطبيقات"; setOnClickListener { onSearch() }
        }
        body.addView(search, LinearLayout.LayoutParams(-1, dp(46)).apply { setMargins(dp(20), dp(10), dp(20), dp(12)) })
        val railScroll = HorizontalScrollView(context).apply {
            tag = "appDrawerAlphabet"; isHorizontalScrollBarEnabled = false; isFillViewport = false
            setPadding(dp(16), 0, dp(16), 0); clipToPadding = false
            addView(rail, LayoutParams(-2, -1))
        }
        body.addView(railScroll, LinearLayout.LayoutParams(-1, dp(44)))
        body.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ -> shownApps.getOrNull(position)?.let(onLaunch) }
        grid.setOnItemLongClickListener { _, _, position, _ ->
            shownApps.getOrNull(position)?.let { onAppInfo(it) }; true
        }
        updateApps(emptyList())
    }
    companion object {
        private val combiningMarks = Regex("\\p{Mn}+")
        internal fun letter(label: String): String {
            val normalized = Normalizer.normalize(label.trim(), Normalizer.Form.NFD)
                .replace(combiningMarks, "").replace("ـ", "")
                .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ٱ', 'ا')
                .uppercase(Locale.ROOT)
            val ch = normalized.firstOrNull { it.isLetterOrDigit() } ?: return "#"
            return if (ch.isDigit()) "#" else ch.toString()
        }
    }
    fun updateApps(apps: List<LaunchableApp>) {
        lettersByKey = apps.associate { it.key to letter(it.label) }
        allApps = apps.sortedWith(compareBy<LaunchableApp>({ letterOf(it) }, { it.label.lowercase(Locale.ROOT) }, { it.key }))
        if (selected != null && allApps.none { letterOf(it) == selected }) selected = null
        render()
    }
    private fun render() {
        shownApps = selected?.let { key -> allApps.filter { letterOf(it) == key } } ?: allApps
        subtitle.text = if (selected == null) "${allApps.size} تطبيق • اضغط مطولاً على حرف لتصفية التطبيقات" else "تطبيقات ${selected} • اضغط الكل للعودة"
        adapter.notifyDataSetChanged(); grid.setSelection(0)
        rail.removeAllViews()
        fun addLetter(text: String, isActive: Boolean, click: () -> Unit, longClick: (() -> Unit)? = null) {
            val tab = TextView(context).apply {
                this.text = text; textSize = 14f; gravity = Gravity.CENTER
                setTextColor(if (isActive) Color.WHITE else 0xB9FFFFFF.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                background = pill(if (isActive) 0x4AFFFFFF else Color.TRANSPARENT, 18)
                contentDescription = if (text == "الكل") "كل التطبيقات" else "حرف $text، اضغط مطولاً لعرض تطبيقاته"
                tag = "appDrawerLetter:$text"
                setOnClickListener { click() }
                if (longClick != null) setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); longClick(); true }
            }
            rail.addView(tab, LinearLayout.LayoutParams(if (text == "الكل") dp(52) else dp(38), dp(36)).apply { marginEnd = dp(3) })
        }
        addLetter("الكل", selected == null, { selected = null; render() })
        allApps.map { letterOf(it) }.distinct().forEach { key ->
            addLetter(key, selected == key, {
                if (selected != null) { selected = null; render() }
                val index = allApps.indexOfFirst { letterOf(it) == key }
                if (index >= 0) grid.smoothScrollToPosition(index)
            }, { selected = key; render() })
        }
    }
}
