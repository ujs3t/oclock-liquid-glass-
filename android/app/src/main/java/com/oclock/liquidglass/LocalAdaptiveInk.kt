package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Local foreground adaptation for transparent glass. Reads a tiny grid from the existing
 * CPU backdrop, never screenshots the UI (which would feed the text back into the decision).
 * One observer per surface, sampling at most every 80 ms, no bitmap allocation or idle timer.
 */
internal class LocalAdaptiveInk(
    private val owner: View,
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val blurred: Boolean = false,
    private val overlay: () -> Int = { Color.TRANSPARENT }
) : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    private class Binding(val view: View, val apply: (Int) -> Unit) {
        var white: Boolean? = null
        var candidate: Boolean? = null
        var candidateSince = 0L
        var color = Color.WHITE
        var animator: ValueAnimator? = null
    }
    private val bindings = ArrayList<Binding>()
    private val bounds = RectF()
    private val visible = Rect()
    private val samples = DoubleArray(21)
    private var lastSample = -80L
    private var observer: ViewTreeObserver? = null

    init {
        owner.addOnAttachStateChangeListener(this)
        if (owner.isAttachedToWindow) onViewAttachedToWindow(owner)
    }

    fun bind(view: View = owner, apply: (Int) -> Unit): LocalAdaptiveInk {
        bindings.add(Binding(view, apply))
        return this
    }

    fun text(view: TextView, secondary: Boolean = false): LocalAdaptiveInk = bind(view) { color ->
        // Keep secondary information readable: the old 68% alpha was too weak on photos.
        val ink = if (secondary) (color and 0x00ffffff) or (238 shl 24) else color
        if (view.currentTextColor != ink) {
            view.setTextColor(ink)
            val white = Color.red(color) > 128
            val shadow = if (white) 0xB0000000.toInt() else 0x90FFFFFF.toInt()
            view.setShadowLayer(1.5f * view.resources.displayMetrics.density, 0f, 0f, shadow)
        }
    }

    override fun onViewAttachedToWindow(v: View) {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        observer = owner.viewTreeObserver.also { it.addOnPreDrawListener(this) }
        lastSample = -80L
    }

    override fun onViewDetachedFromWindow(v: View) {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        observer = null
        bindings.forEach { it.animator?.cancel(); it.animator = null; it.white = null }
    }

    override fun onPreDraw(): Boolean {
        if (!owner.isShown || !owner.getGlobalVisibleRect(visible)) return true
        val now = SystemClock.uptimeMillis()
        if (now - lastSample < 80L) {
            bindings.forEach { if (it.white != null && it.view.isShown) it.apply(it.color) }
            return true
        }
        lastSample = now
        var root: View = owner
        while (root.getTag(R.id.adaptive_ink_root) != true) {
            root = root.parent as? View ?: return true
        }
        val wall = backdrop.wallBitmap ?: return true
        val blur = if (blurred) backdrop.blurredBitmap else null
        val comp = backdrop.compositedBitmap
        val bitmap = blur ?: comp ?: wall
        if (bitmap.isRecycled || bitmap.config == android.graphics.Bitmap.Config.HARDWARE) return true
        val zoom = backdrop.wallScaleX / maxOf(root.width.toFloat() / wall.width, root.height.toFloat() / wall.height)
        val sx = when {
            blur != null -> backdrop.blurredScaleX
            comp != null -> root.width.toFloat() / bitmap.width * zoom
            else -> backdrop.wallScaleX
        }
        val sy = when {
            blur != null -> backdrop.blurredScaleY
            comp != null -> root.height.toFloat() / bitmap.height * zoom
            else -> backdrop.wallScaleY
        }
        if (sx <= 0f || sy <= 0f) return true
        val left = when {
            blur != null -> backdrop.blurredLeft
            comp != null -> root.width * (1f - zoom) * 0.5f
            else -> backdrop.wallLeft
        }
        val top = when {
            blur != null -> backdrop.blurredTop
            comp != null -> root.height * (1f - zoom) * 0.5f
            else -> backdrop.wallTop
        }
        val tint = overlay()
        val tintAlpha = Color.alpha(tint) / 255f
        for (binding in bindings) {
            val view = binding.view
            if (!view.isShown || view.width <= 0 || view.height <= 0 || !view.getGlobalVisibleRect(visible)) continue
            bounds.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
            // Sample the actual text rather than the unused width of a MATCH_PARENT label.
            if (view is TextView) {
                val layout = view.layout
                if (layout != null && layout.lineCount > 0) {
                    var l = view.width.toFloat()
                    var r = 0f
                    for (i in 0 until layout.lineCount) {
                        l = minOf(l, layout.getLineLeft(i))
                        r = maxOf(r, layout.getLineRight(i))
                    }
                    if (r > l) bounds.set(l + view.totalPaddingLeft, view.totalPaddingTop.toFloat(),
                        r + view.totalPaddingLeft, (layout.height + view.totalPaddingTop).toFloat())
                }
            }
            var node = view
            while (node !== root) {
                node.matrix.mapRect(bounds)
                val parent = node.parent as? View ?: break
                bounds.offset((node.left - parent.scrollX).toFloat(), (node.top - parent.scrollY).toFloat())
                node = parent
            }
            if (!bounds.intersect(0f, 0f, root.width.toFloat(), root.height.toFloat())) continue
            for (i in samples.indices) {
                val x = bounds.left + bounds.width() * ((i % 7 + 0.5f) / 7f)
                val y = bounds.top + bounds.height() * ((i / 7 + 0.5f) / 3f)
                val pixel = bitmap.getPixel(((x - left) / sx).toInt().coerceIn(0, bitmap.width - 1),
                    ((y - top) / sy).toInt().coerceIn(0, bitmap.height - 1))
                val color = if (tintAlpha == 0f) pixel else Color.rgb(
                    (Color.red(pixel) * (1f - tintAlpha) + Color.red(tint) * tintAlpha).roundToInt(),
                    (Color.green(pixel) * (1f - tintAlpha) + Color.green(tint) * tintAlpha).roundToInt(),
                    (Color.blue(pixel) * (1f - tintAlpha) + Color.blue(tint) * tintAlpha).roundToInt())
                samples[i] = InkContrast.luminance(color)
            }
            val next = InkContrast.chooseWhite(samples, binding.white)
            if (binding.white == null) {
                binding.white = next
                binding.color = if (next) Color.WHITE else InkContrast.DARK
            } else if (next != binding.white) {
                if (binding.candidate != next) {
                    binding.candidate = next
                    binding.candidateSince = now
                } else if (now - binding.candidateSince >= 120L) {
                    binding.animator?.cancel()
                    binding.white = next
                    binding.candidate = null
                    binding.animator = ValueAnimator.ofArgb(binding.color, if (next) Color.WHITE else InkContrast.DARK).apply {
                        duration = 180L
                        addUpdateListener {
                            binding.color = it.animatedValue as Int
                            binding.apply(binding.color)
                            owner.invalidate()
                        }
                        start()
                    }
                }
                // Keep drawing just until the candidate is confirmed, not forever while idle.
                owner.postInvalidateDelayed(80L)
            } else {
                binding.candidate = null
            }
            // Also repairs global theme updates that would otherwise overwrite local ink.
            binding.apply(binding.color)
        }
        return true
    }
}
