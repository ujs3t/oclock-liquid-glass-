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
import android.view.animation.PathInterpolator
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

/** Vertical, recycled app library over the same cached wallpaper blur used by Spotlight. */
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
        setPadding(dp(16), topInset + dp(12), dp(16), bottomInset + dp(8))
        clipChildren = false; clipToPadding = false
    }
    private val rail = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(5), 0, dp(5))
    }
    private val title = TextView(context).apply {
        text = "مكتبة التطبيقات"; setTextColor(Color.WHITE); textSize = 23f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); gravity = Gravity.END
    }
    private val subtitle = TextView(context).apply {
        setTextColor(0xB8FFFFFF.toInt()); textSize = 12f; gravity = Gravity.END
    }
    private val list = ListView(context).apply {
        tag = "appDrawerList"; divider = null; dividerHeight = 0
        setPadding(dp(8), dp(7), dp(8), dp(16)); clipToPadding = false
        isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        background = surface(0x1EFFFFFF, 24)
    }
    private var allApps: List<LaunchableApp> = emptyList()
    private var shownApps: List<LaunchableApp> = emptyList()
    private var selected: String? = null
    private var lettersByKey: Map<String, String> = emptyMap()
    private fun letterOf(app: LaunchableApp) = lettersByKey[app.key] ?: letter(app.label)

    private class RowHolder(val root: LinearLayout, val heading: TextView, val icon: ImageView,
                            val tile: HomeSurfaceFrame, val label: TextView)
    private val adapter = object : BaseAdapter() {
        override fun getCount() = shownApps.size
        override fun getItem(position: Int) = shownApps[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val holder = (convertView?.tag as? RowHolder) ?: run {
                val root = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = AbsListView.LayoutParams(-1, -2)
                }
                val heading = TextView(context).apply {
                    setTextColor(0xAEFFFFFF.toInt()); textSize = 12f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    setPadding(dp(12), 0, dp(12), 0)
                }
                root.addView(heading, LinearLayout.LayoutParams(-1, dp(27)))
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL; layoutDirection = LAYOUT_DIRECTION_RTL
                    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(9), dp(4), dp(9), dp(4))
                    background = surface(0x10FFFFFF, 19)
                }
                val tile = HomeSurfaceFrame(context, 15f, matte = false)
                val icon = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                tile.addView(icon, FrameLayout.LayoutParams(-1, -1))
                row.addView(tile, LinearLayout.LayoutParams(dp(52), dp(52)))
                val label = TextView(context).apply {
                    setTextColor(Color.WHITE); textSize = 15f; maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(dp(10), 0, dp(12), 0)
                }
                row.addView(label, LinearLayout.LayoutParams(0, -1, 1f))
                root.addView(row, LinearLayout.LayoutParams(-1, dp(64)).apply { bottomMargin = dp(4) })
                RowHolder(root, heading, icon, tile, label).also { root.tag = it }
            }
            val app = shownApps[position]
            val group = letterOf(app)
            holder.heading.visibility = if (position == 0 || letterOf(shownApps[position - 1]) != group) VISIBLE else GONE
            holder.heading.text = group
            holder.label.text = app.label
            bindHomeIcon(app, holder.icon, holder.tile)
            holder.root.contentDescription = app.label
            return holder.root
        }
    }

    init {
        tag = "appDrawer"; isClickable = true; isFocusable = true
        clipChildren = false; clipToPadding = false
        blurView.tag = "appDrawerBlur"
        blurView.isClickable = false
        addView(blurView, LayoutParams(-1, -1))
        addView(content, LayoutParams(-1, -1))

        val handle = View(context).apply { background = surface(0x78FFFFFF, 4); contentDescription = "إغلاق مكتبة التطبيقات"; setOnClickListener { onClose() } }
        content.addView(handle, LinearLayout.LayoutParams(dp(38), dp(4)).apply { gravity = Gravity.CENTER; bottomMargin = dp(14) })
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val close = TextView(context).apply {
            text = "×"; textSize = 25f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = surface(0x2CFFFFFF, 22); contentDescription = "إغلاق مكتبة التطبيقات"; setOnClickListener { onClose() }
        }
        header.addView(close, LinearLayout.LayoutParams(dp(42), dp(42)))
        val heading = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(title); addView(subtitle) }
        header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(header, LinearLayout.LayoutParams(-1, dp(58)))

        val search = LinearLayout(context).apply {
            tag = "appDrawerSearch"; orientation = LinearLayout.HORIZONTAL; layoutDirection = LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), 0)
            background = surface(0x2AFFFFFF, 24); contentDescription = "البحث في التطبيقات"; setOnClickListener { onSearch() }
        }
        search.addView(MenuIconTile(context, MenuGlyph.SEARCH).apply { setGlyphTint(0xCFFFFFFF.toInt()) }, LinearLayout.LayoutParams(dp(19), dp(19)))
        search.addView(TextView(context).apply {
            text = "البحث في التطبيقات"; textSize = 14f; setTextColor(0xD2FFFFFF.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(9), 0)
        }, LinearLayout.LayoutParams(0, -1, 1f))
        content.addView(search, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8); bottomMargin = dp(12) })

        val browsing = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP }
        val railScroll = ScrollView(context).apply {
            tag = "appDrawerAlphabet"; isVerticalScrollBarEnabled = false
            background = surface(0x24FFFFFF, 22); isFillViewport = false
            addView(rail, LayoutParams(-1, -2))
        }
        browsing.addView(railScroll, LinearLayout.LayoutParams(dp(38), -1).apply { marginEnd = dp(8) })
        browsing.addView(list, LinearLayout.LayoutParams(0, -1, 1f))
        content.addView(browsing, LinearLayout.LayoutParams(-1, 0, 1f))
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ -> shownApps.getOrNull(position)?.let(onLaunch) }
        list.setOnItemLongClickListener { _, _, position, _ -> shownApps.getOrNull(position)?.let(onAppInfo); true }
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
            setStartVelocity(velocityY.coerceIn(-dp(750).toFloat(), 0f) * .16f)
            start()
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
        subtitle.text = if (selected == null) "${allApps.size} تطبيق • اضغط مطولاً على حرف" else "تطبيقات ${selected} • اضغط الكل للعودة"
        adapter.notifyDataSetChanged(); list.setSelection(0)
        rail.removeAllViews()
        fun addLetter(text: String, isActive: Boolean, click: () -> Unit, longClick: (() -> Unit)? = null) {
            val tab = TextView(context).apply {
                this.text = text; textSize = if (text == "الكل") 10f else 12f; gravity = Gravity.CENTER
                setTextColor(if (isActive) Color.WHITE else 0xC3FFFFFF.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                background = surface(if (isActive) 0x48FFFFFF else Color.TRANSPARENT, 14)
                contentDescription = if (text == "الكل") "كل التطبيقات" else "حرف $text، اضغط مطولاً لعرض تطبيقاته"
                tag = "appDrawerLetter:$text"
                setOnClickListener { click() }
                if (longClick != null) setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); longClick(); true }
            }
            rail.addView(tab, LinearLayout.LayoutParams(dp(32), dp(32)))
        }
        addLetter("الكل", selected == null, { selected = null; render() })
        allApps.map { letterOf(it) }.distinct().forEach { key ->
            addLetter(key, selected == key, {
                if (selected != null) { selected = null; render() }
                val index = allApps.indexOfFirst { letterOf(it) == key }
                if (index >= 0) list.setSelection(index)
            }, { selected = key; render() })
        }
    }
}
