package com.oclock.liquidglass

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/** Fixed wallpaper-wide legibility. Only applied on theme changes or when new content is bound. */
internal object WallpaperInk {
    private var ink = Color.WHITE
    private var dim = Color.WHITE
    var shadowColor = Color.TRANSPARENT
        private set

    fun setTheme(colors: AdaptiveColors) {
        ink = colors.uiInk
        dim = colors.uiDim
        shadowColor = colors.uiShadowColor
    }

    fun applyTextTree(view: View) {
        if (view is TextView) {
            val color = view.currentTextColor
            val channels = intArrayOf(Color.red(color), Color.green(color), Color.blue(color))
            val ownBackground = view.background as? GradientDrawable
            val solidBadge = (ownBackground?.color?.defaultColor?.let { Color.alpha(it) } ?: 0) >= 220
            // Keep semantic accent labels (e.g. red mute) and dark-on-white count badges.
            if (!solidBadge && channels.maxOrNull()!! - channels.minOrNull()!! <= 32) {
                view.setTextColor(if (Color.alpha(color) < 245) dim else ink)
                val radius = if (shadowColor == Color.TRANSPARENT || ink == Color.BLACK) 0f else 2.5f * view.resources.displayMetrics.density
                view.setShadowLayer(radius, 0f, 0f, shadowColor)
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyTextTree(view.getChildAt(i))
        }
    }
}
