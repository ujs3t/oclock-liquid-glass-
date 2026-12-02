package com.oclock.liquidglass

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager

/** Per-install cosmetic calibration. Never hardware detection and never authorizes authentication. */
internal object BiometricFeedbackSettings {
    private fun prefs(context: Context) = context.getSharedPreferences("biometric_feedback", Context.MODE_PRIVATE)
    fun anchor(context: Context, rotation: Int): BiometricExperiencePolicy.Anchor {
        val p = prefs(context)
        val placement = runCatching { BiometricExperiencePolicy.Placement.valueOf(p.getString("placement", "SYSTEM") ?: "SYSTEM") }
            .getOrDefault(BiometricExperiencePolicy.Placement.SYSTEM)
        return BiometricExperiencePolicy.anchor(placement, p.getFloat("x", 0.5f), p.getFloat("y", 0.5f),
            p.getInt("rotation", rotation), rotation)
    }
    @Suppress("DEPRECATION")
    private fun rotation(activity: Activity) = activity.windowManager.defaultDisplay.rotation
    fun show(activity: Activity, coordinateSpace: View) {
        val profile = BiometricDeviceProfile.inspect(activity)
        AlertDialog.Builder(activity)
            .setTitle("البصمة وتأثير الفتح")
            .setMessage(profile.description() + "\n\nالتأثير يبدأ بعد نجاح التحقّق، وليس عند لمس حساس لا يرسل لنا أحداث اللمس. موضع يدوي اختياري للتأثير فقط؛ لا يحرك حساس الهاتف. اختر موضع التأثير من الزر أدناه.")
            .setPositiveButton("موضع التأثير") { _, _ -> choose(activity, coordinateSpace) }
            .setNegativeButton("تم", null)
            .show()
    }
    private fun choose(activity: Activity, coordinateSpace: View) {
        val placements = BiometricExperiencePolicy.Placement.values()
        val options = arrayOf("محايد · النظام يدير الحساس", "حافة اليسار · ضبط يدوي", "حافة اليمين · ضبط يدوي", "داخل الشاشة · ضبط يدوي")
        AlertDialog.Builder(activity).setTitle("مكان تأثير النجاح فقط")
            .setItems(options) { _, index ->
                val placement = placements[index]
                if (placement == BiometricExperiencePolicy.Placement.SYSTEM) {
                    prefs(activity).edit().clear().apply()
                } else calibrate(activity, coordinateSpace, placement)
            }.setNegativeButton("إلغاء", null).show()
    }
    private fun calibrate(activity: Activity, coordinateSpace: View, placement: BiometricExperiencePolicy.Placement) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(CalibrationView(activity) { x, y ->
            val rootLocation = IntArray(2)
            coordinateSpace.getLocationOnScreen(rootLocation)
            val normalizedX = (x - rootLocation[0]) / coordinateSpace.width.coerceAtLeast(1)
            val normalizedY = (y - rootLocation[1]) / coordinateSpace.height.coerceAtLeast(1)
            prefs(activity).edit().putString("placement", placement.name)
                .putFloat("x", normalizedX).putFloat("y", normalizedY).putInt("rotation", rotation(activity)).apply()
            dialog.dismiss()
        })
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.7f }
        }
        dialog.show()
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    }
    private class CalibrationView(context: Context, private val save: (Float, Float) -> Unit) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        init {
            isClickable = true
            contentDescription = "ضبط تجميلي يدوي: المس نقطة التأثير، أو استخدم رجوع للإلغاء. لا يبدأ هذا فحص بصمة"
        }
        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(0xbb0a1020.toInt())
            p.color = Color.WHITE
            p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            p.textAlign = Paint.Align.CENTER
            p.textSize = 16f * resources.displayMetrics.scaledDensity
            canvas.drawText("المس مكان تأثير النجاح", width / 2f, height * 0.3f, p)
            p.textSize = 12f * resources.displayMetrics.scaledDensity
            canvas.drawText("للحافة: المس بمستوى الزر · رجوع للإلغاء", width / 2f, height * 0.3f + 32f * resources.displayMetrics.density, p)
        }
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_UP && width > 0 && height > 0) {
                performClick()
                save(event.rawX, event.rawY)
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick(); return true }
    }
}
