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

    @Test fun onlyChoicesThatChangeHomeAreMirroredToAndroidSystemWallpaper() {
        assertFalse(WallpaperDestinationPlan.forChoice(WallpaperDestination.LOCK, true).mirrorToAndroidHome)
        assertTrue(WallpaperDestinationPlan.forChoice(WallpaperDestination.HOME, true).mirrorToAndroidHome)
        assertTrue(WallpaperDestinationPlan.forChoice(WallpaperDestination.BOTH, false).mirrorToAndroidHome)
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

    @Test fun switchIsTheKubeReferencePortedVerbatim() {
        // Geometry: the reference 160×67 track / 146×92 thumb, scaled to 65dp for readability, exactly.
        assertEquals(65f, LiquidGlassSwitchView.TRACK_W_DP, 0.001f)
        assertEquals(67f / 160f * 65f, LiquidGlassSwitchView.TRACK_H_DP, 0.001f)
        assertEquals(146f / 160f * 65f, LiquidGlassSwitchView.THUMB_W_DP, 0.001f)
        assertEquals(92f / 160f * 65f, LiquidGlassSwitchView.THUMB_H_DP, 0.001f)
        assertEquals(57.9f / 160f * 65f, LiquidGlassSwitchView.TRAVEL_DP, 0.001f)
        // Rest and pressed constants are untouched from kube.io.
        assertEquals(0.65f, LiquidGlassSwitchView.BASE_SCALE, 0.0001f)
        assertEquals(0.90f, LiquidGlassSwitchView.ACTIVE_SCALE, 0.0001f)
        assertEquals(0.1f, LiquidGlassSwitchView.ALPHA_ACTIVE, 0.0001f)
        assertEquals(55.651619f, LiquidGlassSwitchView.MAX_DISPLACEMENT, 0.00001f)
        assertEquals(1000f, LiquidGlassSwitchView.POS_STIFFNESS, 0.001f)
        assertEquals(2000f, LiquidGlassSwitchView.SCALE_STIFFNESS, 0.001f)
        assertEquals(80f, LiquidGlassSwitchView.SPRING_DAMPING, 0.001f)
        // The thumb is a wide capsule (146×92), never a circle when pressed...
        assertTrue(LiquidGlassSwitchView.thumbWidthDp(1f) >
            LiquidGlassSwitchView.thumbHeightDp(1f) * 1.55f)
        // ...and the two ends of the travel are fully inside the view, on every axis. This is the
        // rule that stops the hard vertical cut when the disc is dragged to the end.
        val viewW = LiquidGlassSwitchView.VIEW_W_DP
        val viewH = LiquidGlassSwitchView.VIEW_H_DP
        val trackLeft = (viewW - LiquidGlassSwitchView.TRACK_W_DP) * 0.5f +
            LiquidGlassSwitchView.TRACK_SHIFT_DP
        val ratio = 51.05f / LiquidGlassSwitchView.TRACK_REF_W
        val startCentre = trackLeft + ratio * LiquidGlassSwitchView.TRACK_W_DP
        for (pos in listOf(0f, 1f)) {
            for (scale in listOf(LiquidGlassSwitchView.BASE_SCALE, LiquidGlassSwitchView.ACTIVE_SCALE)) {
                val halfW = LiquidGlassSwitchView.thumbWidthDp(scale) * 0.5f
                val halfH = LiquidGlassSwitchView.thumbHeightDp(scale) * 0.5f
                val cx = startCentre + pos * LiquidGlassSwitchView.TRAVEL_DP
                assertTrue("left edge must stay inside", cx - halfW >= 0f)
                assertTrue("right edge must stay inside", cx + halfW <= viewW)
                assertTrue("top edge must stay inside", viewH * 0.5f - halfH >= 0f)
                assertTrue("bottom edge must stay inside", viewH * 0.5f + halfH <= viewH)
            }
        }
        // Rubber band matches the reference ÷22, colour matches #94949F77 → #3BBF4EEE.
        assertEquals(-0.1f / 22f, LiquidGlassSwitchView.rubberBand(-0.1f), 0.0001f)
        assertEquals(1f + 0.22f / 22f, LiquidGlassSwitchView.rubberBand(1.22f), 0.0001f)
        assertEquals(148, Color.red(LiquidGlassSwitchView.trackColorAt(0f)))
        assertEquals(119, Color.alpha(LiquidGlassSwitchView.trackColorAt(0f)))
        assertEquals(59, Color.red(LiquidGlassSwitchView.trackColorAt(1f)))
        assertEquals(191, Color.green(LiquidGlassSwitchView.trackColorAt(1f)))
        assertEquals(238, Color.alpha(LiquidGlassSwitchView.trackColorAt(1f)))
        // White at rest, glass only while it travels.
        assertEquals(0f, LiquidGlassSwitchView.glassAmount(LiquidGlassSwitchView.ALPHA_REST), 0.0001f)
        assertEquals(1f, LiquidGlassSwitchView.glassAmount(LiquidGlassSwitchView.ALPHA_ACTIVE), 0.0001f)
        assertTrue(LiquidGlassSwitchView.glassAmount(0.55f) in 0.3f..0.7f)
    }

    @Test fun refractionEdgeIsWideAndSoftAndTheBorderStrokeIsGone() {
        // The edge band is wide (it used to be a 1px stroke).
        assertEquals(11.4f, LiquidGlassSwitchView.REFRACTION_EDGE_DP, 0.001f)
        // The bend falls off monotonically from the rim inward and reaches zero at the centre.
        val edge = LiquidGlassSwitchView.refractionFoldAlpha(0f, 1f)
        val mid = LiquidGlassSwitchView.refractionFoldAlpha(0.5f, 1f)
        val inner = LiquidGlassSwitchView.refractionFoldAlpha(1f, 1f)
        assertTrue(edge > mid)
        assertTrue(mid > inner)
        assertEquals(0f, inner, 0.001f)
        // With no glass there is no bend at all.
        assertEquals(0f, LiquidGlassSwitchView.refractionFoldAlpha(0f, 0f), 0.001f)
    }

    @Test fun switchRendersWithoutClippingItsCapsule() {
        val context = RuntimeEnvironment.getApplication()
        val sw = LiquidGlassSwitchView(context)
        val dens = context.resources.displayMetrics.density
        sw.measure(
            View.MeasureSpec.makeMeasureSpec((LiquidGlassSwitchView.VIEW_W_DP * dens).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((LiquidGlassSwitchView.VIEW_H_DP * dens).toInt(), View.MeasureSpec.EXACTLY)
        )
        sw.layout(0, 0, sw.measuredWidth, sw.measuredHeight)
        val bmp = Bitmap.createBitmap(sw.width, sw.height, Bitmap.Config.ARGB_8888)
        sw.setChecked(false, animated = false)
        sw.draw(Canvas(bmp))
        sw.setChecked(true, animated = false)
        sw.draw(Canvas(bmp))
        assertEquals(View.LAYER_TYPE_NONE, sw.layerType)
        // The rail is centred with a small shift, and the view is wider than the track so the
        // capsule always fits.
        assertTrue(LiquidGlassSwitchView.VIEW_W_DP > LiquidGlassSwitchView.TRACK_W_DP)
        assertTrue(LiquidGlassSwitchView.VIEW_H_DP > LiquidGlassSwitchView.TRACK_H_DP)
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
        // Seven rows remain after the lock-screen weather toggle was removed in 1.9.53.
        assertEquals(7, switches)
    }
}
