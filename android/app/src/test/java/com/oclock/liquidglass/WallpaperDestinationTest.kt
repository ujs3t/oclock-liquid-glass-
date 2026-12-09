package com.oclock.liquidglass

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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
}
