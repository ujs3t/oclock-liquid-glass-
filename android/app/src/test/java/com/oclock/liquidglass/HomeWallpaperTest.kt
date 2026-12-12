package com.oclock.liquidglass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class HomeWallpaperTest {
    private fun reset(): Context {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("lock_glass_native_v1", Context.MODE_PRIVATE).edit().clear().commit()
        context.filesDir.resolve("custom_wall.jpg").delete()
        context.filesDir.resolve("custom_home_wall.jpg").delete()
        StateStore.clearRamCaches()
        return context
    }

    @Test fun oldSettingsDefaultToSharingAndPreserveLockWallpaper() {
        val context = reset()
        context.getSharedPreferences("lock_glass_native_v1", 0).edit()
            .putString("config", """{"wall":"dusk","depth":true}""").commit()
        val cfg = StateStore(context).load()
        assertTrue(cfg.homeWallpaperShared)
        assertEquals("dusk", cfg.wall)
        assertTrue(cfg.depth)
    }

    @Test fun independentPresetAndModeSurviveReloadWithoutChangingLock() {
        val store = StateStore(reset())
        val cfg = LockConfig(wall = "dusk", depth = true, homeWallpaperShared = false, homeWall = "aurora")
        store.save(cfg)
        val loaded = store.load()
        assertFalse(loaded.homeWallpaperShared)
        assertEquals("aurora", loaded.homeWall)
        assertEquals("dusk", loaded.wall)
        assertTrue(loaded.depth)
        loaded.homeWallpaperShared = true
        store.save(loaded)
        assertTrue(store.load().homeWallpaperShared)
        assertEquals("aurora", store.load().homeWall)
    }

    @Test fun customHomeImageIsSavedSeparatelyAndReloadedAfterCacheClear() {
        val context = reset()
        val store = StateStore(context)
        val lock = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val home = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        assertTrue(store.saveCustomWall(lock))
        assertTrue(store.saveCustomHomeWall(home))
        store.save(LockConfig(wall = "custom", hasCustomWall = true, homeWallpaperShared = false,
            homeWall = "custom", hasCustomHomeWall = true))
        StateStore.clearRamCaches()
        val fresh = StateStore(context)
        val loaded = fresh.load()
        assertTrue(loaded.hasCustomWall)
        assertTrue(loaded.hasCustomHomeWall)
        assertEquals("custom", loaded.homeWall)
        assertTrue(Color.red(fresh.loadCustomWall()!!.getPixel(1, 1)) > 200)
        assertTrue(Color.blue(fresh.loadCustomHomeWall()!!.getPixel(1, 1)) > 200)
        context.filesDir.resolve("custom_home_wall.jpg").delete()
        assertEquals("angel", fresh.load().homeWall)
        assertEquals("custom", fresh.load().wall)
    }
}
