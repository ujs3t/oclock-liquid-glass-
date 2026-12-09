package com.oclock.liquidglass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class WallpaperDestinationTest {
    @Test fun homeOnlyKeepsLockAndDepthRegardlessOfPreviousMode() {
        for (shared in listOf(true, false)) {
            val cfg = LockConfig(wall = "dusk", depth = true, hasCustomSubject = true,
                homeWallpaperShared = shared, homeWall = "aurora")
            val plan = WallpaperDestinationPlan.forChoice(WallpaperDestination.HOME, shared)
            plan.applyTo(cfg, "custom")
            assertEquals("dusk", cfg.wall)
            assertTrue(cfg.depth)
            assertTrue(cfg.hasCustomSubject)
            assertEquals("custom", cfg.homeWall)
            assertTrue(cfg.hasCustomHomeWall)
            assertFalse(cfg.homeWallpaperShared)
        }
    }

    @Test fun lockOnlyPreservesPreviousSharedWallpaperOrExistingIndependentHome() {
        val shared = LockConfig(wall = "custom", hasCustomWall = true, depth = true, hasCustomSubject = true)
        val plan = WallpaperDestinationPlan.forChoice(WallpaperDestination.LOCK, true)
        assertTrue(plan.preserveSharedHome)
        plan.applyTo(shared, "dusk")
        assertEquals("dusk", shared.wall)
        assertEquals("custom", shared.homeWall)
        assertTrue(shared.hasCustomHomeWall)
        assertFalse(shared.homeWallpaperShared)
        assertFalse(shared.depth)
        assertFalse(shared.hasCustomSubject)
        val separate = LockConfig(wall = "angel", homeWallpaperShared = false, homeWall = "aurora")
        val separatePlan = WallpaperDestinationPlan.forChoice(WallpaperDestination.LOCK, false)
        assertFalse(separatePlan.preserveSharedHome)
        separatePlan.applyTo(separate, "dusk")
        assertEquals("aurora", separate.homeWall)
    }

    @Test fun bothSharesNewImageAndNeverAutomaticallyEnablesDepth() {
        val cfg = LockConfig(wall = "angel", depth = true, hasCustomSubject = true,
            homeWallpaperShared = false, homeWall = "aurora")
        WallpaperDestinationPlan.forChoice(WallpaperDestination.BOTH, false).applyTo(cfg, "custom")
        assertTrue(cfg.homeWallpaperShared)
        assertEquals("custom", cfg.wall)
        assertTrue(cfg.hasCustomWall)
        assertFalse(cfg.depth)
        assertFalse(cfg.hasCustomSubject)
    }

    @Test fun stagedImageDoesNotReplaceLivePhotoUntilCommitted() {
        val context = RuntimeEnvironment.getApplication()
        StateStore.clearRamCaches()
        val store = StateStore(context)
        val red = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val blue = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        assertTrue(store.saveCustomWall(red))
        val stage = store.stageWallpaperImage(blue)!!
        StateStore.clearRamCaches()
        assertTrue(Color.red(store.loadCustomWall()!!.getPixel(1, 1)) > 200)
        assertTrue(store.commitWallpaperImage(stage, blue, home = false))
        StateStore.clearRamCaches()
        assertTrue(Color.blue(store.loadCustomWall()!!.getPixel(1, 1)) > 200)
    }
    @Test fun destinationPanelOffersThreeChoicesAndCancelWithoutApplying() {
        val context = RuntimeEnvironment.getApplication()
        val callbacks = Proxy.newProxyInstance(EditorSheetView.EditorCallbacks::class.java.classLoader,
            arrayOf(EditorSheetView.EditorCallbacks::class.java)) { _, _, _ -> null } as EditorSheetView.EditorCallbacks
        val editor = EditorSheetView(context, LockConfig(), PerfMonitor(context),
            LiquidGlassShaders.BackdropState(), { null }, { Typeface.DEFAULT }, callbacks)
        val preview = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        var chosen: WallpaperDestination? = null
        var cancelled = 0
        fun findText(root: View, label: String): TextView? {
            if (root is TextView && root.text.toString() == label) return root
            if (root is ViewGroup) for (i in 0 until root.childCount) {
                val found = findText(root.getChildAt(i), label)
                if (found != null) return found
            }
            return null
        }
        editor.showWallpaperDestination(preview, { chosen = it }, { cancelled++ })
        assertNotNull(findText(editor, "شاشة القفل"))
        assertNotNull(findText(editor, "الشاشة الرئيسية"))
        assertNotNull(findText(editor, "كلاهما"))
        assertTrue((findText(editor, "الشاشة الرئيسية")!!.parent as View).performClick())
        assertEquals(WallpaperDestination.HOME, chosen)
        assertEquals(0, cancelled)
        editor.showWallpaperDestination(preview, { chosen = it }, { cancelled++ })
        assertTrue(editor.dismissWallpaperDestination())
        assertEquals(1, cancelled)
        assertEquals(WallpaperDestination.HOME, chosen)
        assertFalse(editor.dismissWallpaperDestination())
    }

    @Test fun depthControlsFollowCustomizerOrigin() {
        val context = RuntimeEnvironment.getApplication()
        val callbacks = Proxy.newProxyInstance(EditorSheetView.EditorCallbacks::class.java.classLoader,
            arrayOf(EditorSheetView.EditorCallbacks::class.java)) { _, _, _ -> null } as EditorSheetView.EditorCallbacks
        val editor = EditorSheetView(context, LockConfig(), PerfMonitor(context),
            LiquidGlassShaders.BackdropState(), { FrameLayout(context) }, { Typeface.DEFAULT }, callbacks)
        editor.setLockDepthControlsVisible(false)
        editor.ensureBodiesBuilt()
        val field = EditorSheetView::class.java.getDeclaredField("lockDepthControls").apply { isAccessible = true }
        val controls = field.get(editor) as View
        assertEquals(View.GONE, controls.visibility)
        editor.setLockDepthControlsVisible(true)
        assertEquals(View.VISIBLE, controls.visibility)
    }
    @Test fun wallpaperActionsStayOnOneRowAndOnlyLockActionsHideOnHome() {
        val context = RuntimeEnvironment.getApplication()
        val events = mutableListOf<String>()
        val callbacks = Proxy.newProxyInstance(EditorSheetView.EditorCallbacks::class.java.classLoader,
            arrayOf(EditorSheetView.EditorCallbacks::class.java)) { _, method, _ -> events.add(method.name); null } as EditorSheetView.EditorCallbacks
        val editor = EditorSheetView(context, LockConfig(), PerfMonitor(context),
            LiquidGlassShaders.BackdropState(), { FrameLayout(context) }, { Typeface.DEFAULT }, callbacks)
        editor.ensureBodiesBuilt()
        editor.setLockDepthControlsVisible(true)
        val field = EditorSheetView::class.java.getDeclaredField("wallpaperActionsRow").apply { isAccessible = true }
        val row = field.get(editor) as LinearLayout
        assertEquals(3, row.childCount)
        row.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.AT_MOST))
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        val tops = (0 until 3).map { row.getChildAt(it).top }.toSet()
        assertEquals(1, tops.size)
        for (i in 0 until 3) {
            val child = row.getChildAt(i)
            assertEquals(View.VISIBLE, child.visibility)
            assertTrue(child.width > 0 && child.left >= 0 && child.right <= 320)
            assertTrue(child.performClick())
        }
        assertEquals(listOf("onPickCustomWall", "onExtractAiDepth", "onPickManualSubject"), events)
        editor.setLockDepthControlsVisible(false)
        assertEquals(View.VISIBLE, row.getChildAt(0).visibility)
        assertEquals(View.GONE, row.getChildAt(1).visibility)
        assertEquals(View.GONE, row.getChildAt(2).visibility)
    }

    @Test fun foregroundDisappearsContinuouslyWhenUnlockingToHome() {
        assertEquals(1f, LockDepthVisibility.alphaForHomeReveal(0f), 0.001f)
        assertEquals(0.5f, LockDepthVisibility.alphaForHomeReveal(0.5f), 0.001f)
        assertEquals(0f, LockDepthVisibility.alphaForHomeReveal(1f), 0.001f)
        assertEquals(0f, LockDepthVisibility.alphaForHomeReveal(2f), 0.001f)
    }
    @Test fun switchTapLongPressAndSlowDragOnlyRequestToggles() {
        val context = RuntimeEnvironment.getApplication()
        val sw = LiquidGlassSwitchView(context)
        sw.measure(View.MeasureSpec.makeMeasureSpec((LiquidGlassSwitchView.VIEW_W_DP * context.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((LiquidGlassSwitchView.VIEW_H_DP * context.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY))
        sw.layout(0, 0, sw.measuredWidth, sw.measuredHeight)
        var requests = 0
        var grabs = 0
        sw.onToggleRequest = { requests++ }
        sw.onGrabHaptic = { grabs++ }
        val y = sw.height * 0.5f
        // A quick tap asks the owner for a toggle but never flips itself.
        sw.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 4f, y, 0))
        sw.dispatchTouchEvent(MotionEvent.obtain(0, 20, MotionEvent.ACTION_UP, 4f, y, 0))
        assertEquals(1, requests)
        assertFalse(sw.isChecked)
        // Long press registers a grab (haptic) without toggling on its own.
        sw.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 4f, y, 0))
        shadowOf(android.os.Looper.getMainLooper()).idleFor(360, TimeUnit.MILLISECONDS)
        assertEquals(1, grabs)
        assertEquals(1, requests)
        sw.dispatchTouchEvent(MotionEvent.obtain(0, 500, MotionEvent.ACTION_UP, 4f, y, 0))
        assertEquals(2, requests)
        assertEquals(1, grabs)
        // Slow drag right then release flips only through the owner request.
        sw.setChecked(true, animated = false)
        sw.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, sw.width * 0.75f, y, 0))
        sw.dispatchTouchEvent(MotionEvent.obtain(0, 120, MotionEvent.ACTION_MOVE, sw.width * 0.70f, y, 0))
        sw.dispatchTouchEvent(MotionEvent.obtain(0, 240, MotionEvent.ACTION_MOVE, sw.width * 0.20f, y, 0))
        sw.dispatchTouchEvent(MotionEvent.obtain(0, 300, MotionEvent.ACTION_UP, sw.width * 0.20f, y, 0))
        assertEquals(3, requests)
    }

    @Test fun knobFollowsTheReferenceBubbleTimeline() {
        // A tap inflates the knob, holds, then shrinks at the far end.
        assertEquals(1f, LiquidGlassSwitchView.scaleAt(0f), 0.001f)
        assertTrue(LiquidGlassSwitchView.scaleAt(0.05f) > 1f)
        assertEquals(LiquidGlassSwitchView.TAP_SCALE, LiquidGlassSwitchView.scaleAt(0.15f), 0.02f)
        assertEquals(LiquidGlassSwitchView.TAP_SCALE, LiquidGlassSwitchView.scaleAt(0.5f), 0.001f)
        assertEquals(LiquidGlassSwitchView.TAP_SCALE, LiquidGlassSwitchView.scaleAt(0.85f), 0.02f)
        assertEquals(1f, LiquidGlassSwitchView.scaleAt(1f), 0.001f)
        // iPhone geometry: circular knob inside a 31dp track, and at 1.45× it overflows it.
        assertEquals(LiquidGlassSwitchView.TRACK_H_DP, LiquidGlassSwitchView.KNOB_DP + 6f, 0.01f)
        assertTrue(LiquidGlassSwitchView.knobDiameterDp(LiquidGlassSwitchView.TAP_SCALE) >
            LiquidGlassSwitchView.TRACK_H_DP)
        assertEquals(1f, LiquidGlassSwitchView.scaleFromEdge(0f), 0.01f)
        assertEquals(1f, LiquidGlassSwitchView.scaleFromEdge(1f), 0.01f)
        assertEquals(LiquidGlassSwitchView.TAP_SCALE, LiquidGlassSwitchView.scaleFromEdge(0.5f), 0.02f)
        // The view leaves room for the overflow.
        assertTrue(LiquidGlassSwitchView.VIEW_H_DP >=
            LiquidGlassSwitchView.knobDiameterDp(LiquidGlassSwitchView.TAP_SCALE))
    }

    @Test fun switchDrawsWhiteKnobAtRestAndNeverSamplesTheDarkSheet() {
        val context = RuntimeEnvironment.getApplication()
        val sw = LiquidGlassSwitchView(context)
        val dens = context.resources.displayMetrics.density
        sw.measure(View.MeasureSpec.makeMeasureSpec((LiquidGlassSwitchView.VIEW_W_DP * dens).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((LiquidGlassSwitchView.VIEW_H_DP * dens).toInt(), View.MeasureSpec.EXACTLY))
        sw.layout(0, 0, sw.measuredWidth, sw.measuredHeight)
        sw.setChecked(false, animated = false)
        val bmp = Bitmap.createBitmap(sw.width, sw.height, Bitmap.Config.ARGB_8888)
        sw.draw(Canvas(bmp))
        // The knob rests on the left: some pixel inside it must be opaque and bright white,
        // and no pixel there may be dark (the v1.9.21 brown-knob regression).
        val trackLeft = sw.width * 0.5f - LiquidGlassSwitchView.TRACK_W_DP * dens * 0.5f
        val cx = trackLeft + (3f + LiquidGlassSwitchView.KNOB_DP * 0.5f) * dens
        val cy = sw.height * 0.5f
        val half = LiquidGlassSwitchView.KNOB_DP * dens * 0.5f
        var brightest = 0
        var darkest = 255
        var y = (cy - half * 0.5f).roundToInt()
        while (y <= (cy + half * 0.5f).roundToInt()) {
            var x = (cx - half * 0.5f).roundToInt()
            while (x <= (cx + half * 0.5f).roundToInt()) {
                val p = bmp.getPixel(x, y)
                val lum = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
                if (Color.alpha(p) == 255) {
                    brightest = maxOf(brightest, lum)
                    darkest = minOf(darkest, lum)
                }
                x++
            }
            y++
        }
        assertTrue("knob centre should be white, brightest=$brightest", brightest >= 240)
        assertTrue("knob must not be dark, darkest=$darkest", darkest >= 180)
        // On: the track behind the knob is Apple green.
        sw.setChecked(true, animated = false)
        sw.draw(Canvas(bmp))
        val onPx = bmp.getPixel((sw.width * 0.5f).roundToInt(), sw.height / 2)
        assertTrue(Color.green(onPx) > Color.red(onPx) && Color.green(onPx) > Color.blue(onPx))
    }

    @Test fun everyToggleRowUsesTheLiquidGlassSwitch() {
        val context = RuntimeEnvironment.getApplication()
        val callbacks = Proxy.newProxyInstance(EditorSheetView.EditorCallbacks::class.java.classLoader,
            arrayOf(EditorSheetView.EditorCallbacks::class.java)) { _, _, _ -> null } as EditorSheetView.EditorCallbacks
        val editor = EditorSheetView(context, LockConfig(), PerfMonitor(context),
            LiquidGlassShaders.BackdropState(), { FrameLayout(context) }, { Typeface.DEFAULT }, callbacks)
        editor.ensureBodiesBuilt()
        var switches = 0
        fun scan(v: View) {
            if (v is LiquidGlassSwitchView) switches++
            if (v is ViewGroup) for (i in 0 until v.childCount) scan(v.getChildAt(i))
        }
        scan(editor)
        assertEquals(8, switches)
    }
}
