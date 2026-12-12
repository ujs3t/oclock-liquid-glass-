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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class LauncherVisualTest {
    @Test fun insetLegacyBackplateIsRemovedBeforeRoundedMasking() {
        val pixels=IntArray(32*32)
        for(y in 5..26) for(x in 5..26) pixels[y*32+x]=Color.GRAY
        for(y in 11..20) for(x in 11..20) pixels[y*32+x]=Color.WHITE
        val alpha=LauncherIconStyler.mask(pixels,32,32)
        assertEquals(0,alpha[5*32+5]); assertEquals(0,alpha[7*32+16])
        assertEquals(255,alpha[16*32+16]); assertEquals(0,alpha[0])
    }
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun originalArtworkHasAnAntialiasedRoundedSquareMaskAtHigherResolution() {
        val activity=Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val icon=LauncherIconStyler.original(activity.get().resources,android.graphics.drawable.ColorDrawable(Color.BLUE)).bitmap
            assertEquals(192,icon.width); assertEquals(192,icon.height)
            assertEquals(0,Color.alpha(icon.getPixel(0,0)))
            assertEquals(Color.BLUE,icon.getPixel(96,96))
            assertEquals(255,Color.alpha(icon.getPixel(96,1)))
        } finally { activity.pause().stop().destroy() }
    }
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
}
