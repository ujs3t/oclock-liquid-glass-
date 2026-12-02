package com.oclock.liquidglass

import android.app.Activity
import android.graphics.Color
import android.graphics.RectF
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class LauncherVisualTest {
    @Test fun whiteLegacyBackplateIsRemovedButBlackLogoBecomesAnOpaqueGlyph() {
        val pixels=IntArray(25) { Color.WHITE }; pixels[12]=Color.BLACK
        val alpha=LauncherIconStyler.mask(pixels,5,5)
        assertEquals(0,alpha[0]); assertEquals(0,alpha[24]); assertEquals(255,alpha[12])
    }
    @Test fun transparentForegroundKeepsItsSilhouetteWithoutCreatingAWhiteSquare() {
        val pixels=IntArray(25); pixels[12]=Color.RED; pixels[13]=Color.RED
        val alpha=LauncherIconStyler.mask(pixels,5,5)
        assertEquals(0,alpha[0]); assertEquals(255,alpha[12]); assertEquals(255,alpha[13])
    }
    @Test fun enclosedBackplateHolesStayTransparentInsteadOfFillingTheLogo() {
        val pixels=IntArray(49) { Color.WHITE }
        for(y in 1..5) for(x in 1..5) pixels[y*7+x]=Color.BLACK
        pixels[3*7+3]=Color.WHITE
        val alpha=LauncherIconStyler.mask(pixels,7,7)
        assertEquals(0,alpha[0]); assertEquals(0,alpha[3*7+3]); assertEquals(255,alpha[2*7+2])
    }
    @Test fun roundedLegacyBackplateAlsoDisappearsWhenCornersAreTransparent() {
        val pixels=IntArray(25) { Color.WHITE }
        pixels[0]=0; pixels[4]=0; pixels[20]=0; pixels[24]=0; pixels[12]=Color.BLACK
        val alpha=LauncherIconStyler.mask(pixels,5,5)
        assertEquals(0,alpha[0]); assertEquals(0,alpha[2]); assertEquals(255,alpha[12])
    }
    @Test fun legacyAntialiasCoverageIsSmoothRatherThanThresholded() {
        val pixels=IntArray(25) { Color.WHITE }; pixels[12]=Color.BLACK; pixels[13]=Color.rgb(230,230,230)
        val alpha=LauncherIconStyler.mask(pixels,5,5)
        assertTrue(alpha[13] in 1..254); assertEquals(255,alpha[12]); assertEquals(0,alpha[0])
    }
    @Test fun launchMorphRunsExactlyOnceAndCancellationCannotLaunchAfterScreenOff() {
        val activityController=Robolectric.buildActivity(Activity::class.java).setup(); val activity=activityController.get()
        val root=FrameLayout(activity); activity.setContentView(root)
        val view=HomeAppLaunchView(activity,LiquidGlassShaders.BackdropState()); root.addView(view,FrameLayout.LayoutParams(-1,-1))
        root.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY)); root.layout(0,0,400,800)
        var count=0
        try {
            view.start(RectF(30f,100f,94f,164f),null) { count++; true }
            view.start(RectF(0f,0f,64f,64f),null) { count++; true }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400)); assertEquals(1,count)
            view.cancel(); assertFalse(view.running)
            view.start(RectF(30f,100f,94f,164f),null) { count++; true }
            view.cancel()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2)); assertEquals(1,count); assertFalse(view.running)
        } finally { view.cancel(); activityController.pause().stop().destroy() }
    }
}
