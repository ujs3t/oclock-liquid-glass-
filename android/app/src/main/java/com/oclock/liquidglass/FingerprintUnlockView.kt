package com.oclock.liquidglass

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView

/** Optional retry action inside PIN fallback, never the primary lock-screen unlock step. */
class FingerprintUnlockView(context: Context, onRequest: () -> Unit) : FrameLayout(context) {
    private val label = TextView(context).apply {
        text = "إعادة البصمة"
        textSize = 11f
        gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        setTextColor(Color.WHITE)
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    init {
        contentDescription = "إعادة محاولة التحقق الحيوي عبر النظام"
        isClickable = true
        isFocusable = true
        background = GradientDrawable().apply {
            setColor(0x12ffffff)
            cornerRadius = 24 * resources.displayMetrics.density
        }
        addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        setOnClickListener { onRequest() }
    }
    fun setInk(value: Int) { label.setTextColor(value) }
    fun state(value: String) {
        label.text = when (value) {
            "scanning" -> "بانتظار النظام"
            "success" -> "تم التحقّق"
            else -> "إعادة البصمة"
        }
        isEnabled = value != "scanning" && value != "success"
        alpha = if (value == "scanning") 0.65f else 1f
    }
}
