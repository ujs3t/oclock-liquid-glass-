package com.oclock.liquidglass

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.TextView

/** Optional retry action inside PIN fallback, never the primary lock-screen unlock step. */
class FingerprintUnlockView(context: Context, onRequest: () -> Unit) : TextView(context) {
    init {
        text = "إعادة البصمة"
        textSize = 11f
        gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        setTextColor(Color.WHITE)
        contentDescription = "إعادة محاولة التحقق الحيوي عبر النظام"
        isClickable = true
        isFocusable = true
        background = GradientDrawable().apply {
            setColor(0x12ffffff)
            cornerRadius = 24 * resources.displayMetrics.density
        }
        setOnClickListener { onRequest() }
    }
    fun setInk(value: Int) { setTextColor(value) }
    fun state(value: String) {
        text = when (value) {
            "scanning" -> "بانتظار النظام"
            "success" -> "تم التحقّق"
            else -> "إعادة البصمة"
        }
        isEnabled = value != "scanning" && value != "success"
        alpha = if (value == "scanning") 0.65f else 1f
    }
}
