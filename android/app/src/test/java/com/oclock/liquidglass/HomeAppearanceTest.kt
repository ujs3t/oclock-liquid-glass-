package com.oclock.liquidglass

import android.app.Activity
import android.content.ComponentName
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class HomeAppearanceTest {
    @Test fun rimUsesPixelAreaCoverageInsteadOfAStairSteppedCenterSample() {
        var different=0
        for(y in 0..25) for(x in 0..25) {
            val center=HomeInnerLight.alphaAt(x+.5f,y+.5f,64f,64f,18f,.65f)
            val covered=HomeInnerLight.sampledAlpha(x+.5f,y+.5f,64f,64f,18f,1f)
            assertTrue(covered in 0..240)
            if(covered!=center) different++
        }
        assertTrue("Curved edge pixels must integrate subpixel coverage",different>10)
        assertEquals(0,HomeInnerLight.sampledAlpha(32f,32f,64f,64f,18f,1f))
    }
    @Test fun catalogReconciliationWaitsForWorkspaceTransactionToEnd() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        val repo=LauncherRepository(activity); repo.prefs.edit().clear().commit()
        val controller=LauncherController(activity) {}
        try {
            controller.beginWorkspaceEdit()
            val executor=LauncherController::class.java.getDeclaredField("executor").apply { isAccessible=true }.get(controller) as java.util.concurrent.ExecutorService
            executor.submit {}.get(10,java.util.concurrent.TimeUnit.SECONDS)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(repo.prefs.getBoolean("seeded",false))
            controller.endWorkspaceEdit()
            assertTrue(repo.prefs.getBoolean("seeded",false))
        } finally { controller.close(); repo.prefs.edit().clear().commit(); ac.pause().stop().destroy() }
    }
    @Test fun originalArtworkKeepsTransparencyAndInteriorColor() {
        val pixels=IntArray(32*32)
        val blue=Color.rgb(20,80,180)
        for(y in 4..27) for(x in 4..27) pixels[y*32+x]=blue
        val styled=LauncherIconStyler.originalWithInnerLight(pixels,32,32)
        assertEquals(blue,styled[16*32+16])
        for(i in pixels.indices) assertEquals(Color.alpha(pixels[i]),Color.alpha(styled[i]))
        assertTrue(Color.red(styled[4*32+4])>Color.red(blue))
        assertTrue(Color.red(styled[27*32+27])>Color.red(blue))
        assertTrue(Color.red(styled[4*32+4])>Color.red(styled[4*32+27]))
        assertEquals(blue,pixels[4*32+4])
    }
    @Test fun appearanceSwitchPersistsWithoutChangingSavedArrangementOrDiscoveringAgain() {
        val activityController=Robolectric.buildActivity(Activity::class.java).setup()
        val activity=activityController.get()
        val repo=LauncherRepository(activity); repo.prefs.edit().clear().commit()
        val layout=LauncherLayout(mutableListOf(HomeItem("a","app","pkg/Main",-1,2)))
        repo.save(layout)
        val first=LauncherController(activity) {}
        var second: LauncherController?=null
        try {
            assertEquals(HomeIconMode.DARK,first.iconMode)
            var changes=0; first.onAppearanceChanged={ changes++ }
            first.setIconMode(HomeIconMode.ORIGINAL); first.setIconMode(HomeIconMode.ORIGINAL)
            assertEquals(1,changes)
            assertTrue(first.apps.isEmpty())
            second=LauncherController(activity) {}
            assertEquals(HomeIconMode.ORIGINAL,second.iconMode)
            assertEquals(layout.items,second.layout.items)
            assertEquals(HomeIconMode.DARK,HomeIconMode.restore("invalid"))
            val white=ColorDrawable(Color.WHITE); val color=ColorDrawable(Color.BLUE)
            val app=LaunchableApp(ComponentName("pkg","Main"),"App",white,color)
            assertSame(white,app.iconFor(HomeIconMode.DARK))
            assertSame(color,app.iconFor(HomeIconMode.ORIGINAL))
        } finally {
            first.close(); second?.close(); repo.prefs.edit().clear().commit()
            activityController.pause().stop().destroy()
        }
    }
    @Test fun matteLightFadesTowardOppositeCornersAndHasNoPerimeterStroke() {
        fun light(x:Float,y:Float)=HomeInnerLight.alphaAt(x,y,100f,100f,22f,2f)
        assertTrue(light(22f,2f)>light(78f,2f))
        assertTrue(light(78f,98f)>light(22f,98f))
        assertEquals(0,light(22f,0f)); assertEquals(0,light(78f,100f))
        assertEquals(0,light(50f,50f))
    }
}
