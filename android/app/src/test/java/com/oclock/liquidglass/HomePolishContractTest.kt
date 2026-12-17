package com.oclock.liquidglass

import android.app.Activity
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Contract tests for the unlock reveal polish, live swipe glass opt-out,
 * prewarm sequencing, the compact anchored item menu, the reference-style
 * folder grid and the shared inner-light constants.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], manifest=Config.NONE, qualifiers="w400dp-h860dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class HomePolishContractTest {
    @Test fun pagerReportsRealScrollDeltasAndLivePagesSkipHardwareFreeze() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        try {
            val pager=HomeWorkspacePager(activity) { _ -> }
            val pageA=FrameLayout(activity).apply { setLayerType(View.LAYER_TYPE_HARDWARE,null) }
            val pageB=FrameLayout(activity).apply { setLayerType(View.LAYER_TYPE_HARDWARE,null) }
            pager.addView(pageA,FrameLayout.LayoutParams(400,300))
            pager.addView(pageB,FrameLayout.LayoutParams(400,300))
            pager.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(300,View.MeasureSpec.EXACTLY))
            pager.layout(0,0,400,300)
            pager.shouldCachePage={ false }
            var deltas=0
            pager.onScrolled={ deltas++ }
            pager.showPage(1,true)
            assertTrue(pager.isMoving)
            (0 until pager.childCount).forEach { assertEquals("live page $it must stay unfrozen",View.LAYER_TYPE_NONE,pager.getChildAt(it).layerType) }
            pager.showPage(0,false)
            assertFalse(pager.isMoving)
            (0 until pager.childCount).forEach { assertEquals(View.LAYER_TYPE_NONE,pager.getChildAt(it).layerType) }
            val onScrollChanged=HomeWorkspacePager::class.java.getDeclaredMethod("onScrollChanged",Int::class.javaPrimitiveType,Int::class.javaPrimitiveType,Int::class.javaPrimitiveType,Int::class.javaPrimitiveType).apply { isAccessible=true }
            onScrollChanged.invoke(pager,12,0,0,0)
            assertEquals(1,deltas)
            onScrollChanged.invoke(pager,12,0,12,0)
            assertEquals("same offset must not report",1,deltas)
            onScrollChanged.invoke(pager,20,0,12,0)
            assertEquals(2,deltas)
        } finally { ac.pause().stop().destroy() }
    }
    @Test fun longPressAndReturnKeepSelectedLastWorkspacePage() = fixture { home, controller, apps, traverse ->
        controller.layout.items.clear()
        controller.layout.items.add(HomeItem("first", "app", apps[0].key, page = 0))
        controller.layout.items.add(HomeItem("last", "app", apps[1].key, page = 2))
        method("rebuild").invoke(home)
        traverse()
        val pager = home.getChildAt(0) as HomeWorkspacePager
        assertEquals(3, pager.childCount)
        pager.showPage(2, animated = false)
        assertEquals(2 * pager.width, pager.scrollX)

        val longPress = LauncherHomeView::class.java.declaredMethods
            .first { it.name.startsWith("handleEmptySpaceLongPress") && it.parameterCount == 0 }
            .apply { isAccessible = true }
        longPress.invoke(home)
        assertTrue("a long press should enter Home edit mode", field("editing").getBoolean(home))
        assertEquals("edit mode must stay on the page where the gesture began", 2, pager.currentPage)
        assertTrue("Back exits edit mode", home.goHome())
        assertFalse(field("editing").getBoolean(home))
        assertEquals("exiting edit mode must keep the selected page", 2, pager.currentPage)
        assertFalse("idle Back must not reset a later page to page zero", home.goHome())
        assertEquals(2, pager.currentPage)

        home.resetHome() // Android can redeliver ACTION_MAIN/CATEGORY_HOME on return.
        assertEquals("returning to the launcher must retain its selected workspace page", 2, pager.currentPage)
        assertEquals(2 * pager.width, pager.scrollX)
    }

    @Test fun prepareUnlockRevealPrewarmsWithLayoutAndRetriesOnlyOnceWithoutIt() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        activity.getSharedPreferences("glass_home_v1",0).edit().clear().commit()
        val controller=LauncherController(activity) {}; val perf=PerfMonitor(activity)
        val shell=FrameLayout(activity)
        val view=LauncherHomeView(activity,controller,LiquidGlassShaders.BackdropState(),perf,shell,{},{},{ "" to false },{},{})
        // Not attached yet: nothing to warm, so a single pending retry is posted instead of crashing.
        assertEquals(0,view.width)
        view.prepareUnlockReveal()
        assertFalse(field("prewarmed").getBoolean(view))
        assertTrue(field("prewarmPending").getBoolean(view))
        view.prepareUnlockReveal()
        assertTrue(field("prewarmPending").getBoolean(view))
        try {
            activity.setContentView(shell); shell.addView(view,FrameLayout.LayoutParams(-1,-1)); view.visibility=View.VISIBLE
            shell.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(860,View.MeasureSpec.EXACTLY))
            shell.layout(0,0,400,860)
            view.prepareUnlockReveal()
            assertTrue(field("prewarmed").getBoolean(view))
            view.prepareUnlockReveal()
            assertTrue(field("prewarmed").getBoolean(view))
        } finally { view.close(); controller.close(); perf.shutdown(); ac.pause().stop().destroy() }
    }
    @Test fun itemMenuIsAnchoredCompactGlassAndKeepsEveryCommand() {
        fixture { home,controller,apps,traverse ->
            val item=controller.layout.items.first { it.id=="a" }
            method("showItemMenu",HomeItem::class.java).invoke(home,item)
            traverse()
            val overlay=field("glassOverlay").get(home) as FrameLayout
            val panel=overlay.getChildAt(0) as MenuDragPanel
            // #1D1E20 frosted Liquid Glass panel emerging physically from the tapped icon/folder center:
            // custom glass renderer, droplet morph spring starting right at the anchor, real elevation, crisp header icon.
            assertTrue("menu panel must render live Liquid Glass instead of a flat static background",panel.background == null)
            assertEquals("menu surface color must be exact #1D1E20",0xFF1D1E20.toInt(),panel.baseSurfaceColor)
            assertFalse("menu must use dark #1D1E20 Liquid Glass surface",panel.isLightGlass)
            assertTrue("menu morph should start emerging from the icon anchor bud",panel.morphProgress < 0.5f)
            assertTrue("menu must physically start traveling from the tapped icon center, not static thin air",
                kotlin.math.abs(panel.translationY - panel.restTranslationY) > 1f ||
                    kotlin.math.abs(panel.translationX - panel.restTranslationX) > 1f)
            assertTrue("menu must cast a real drop shadow",panel.elevation>0f)
            panel.applyMorphProgress(1f)
            assertEquals(panel.restTranslationX,panel.translationX,0.01f)
            assertEquals(panel.restTranslationY,panel.translationY,0.01f)
            assertTrue("settled Liquid Glass menu must elevate cleanly",panel.elevation>=20f)
            assertEquals("menuSpring",overlay.tag)
            assertTrue("menu header must show the app icon",descendants(overlay).any { it is android.widget.ImageView })
            assertTrue("menu rows must use inline minimalist MenuIconTile strokes",descendants(overlay).count { it is MenuIconTile } >= 5)
            val anchor=descendants(home).first { it.tag=="a" }
            method("positionMenu",View::class.java,View::class.java).invoke(home,panel,anchor)
            val margin=10f
            assertTrue("panel must stay on screen horizontally",panel.translationX in margin..(400f-252f-margin))
            assertTrue("panel must stay on screen vertically",panel.translationY in 0f..860f)
            assertEquals(252f/2f,panel.pivotX,0.01f)
            val labels=descendants(overlay).filterIsInstance<TextView>().map { it.text.toString() }
            listOf("إزالة الاختصار من الرئيسية","معلومات التطبيق","إنشاء مجلد زجاجي مع عدة تطبيقات","تعديل الشاشة الرئيسية","إلغاء تثبيت التطبيق","إغلاق").forEach { expected ->
                assertTrue("menu lost its '$expected' command",labels.contains(expected))
            }
            val removeRow=descendants(overlay).first { it.contentDescription=="إزالة الاختصار من الرئيسية" }
            removeRow.performClick()
            assertTrue(controller.layout.items.none { it.id=="a" })
        }
    }
    @Test fun folderContentsRenderThreeByThreeIosPagesWithBigNameAndNoDotsForOnePage() {
        fixture { home,controller,apps,traverse ->
            val keys=listOf(apps[0].key,apps[1].key)
            val folder=HomeItem("f","folder",keys.joinToString("\n"))
            method("showFolderContents",HomeItem::class.java).invoke(home,folder)
            traverse()
            val overlay=field("glassOverlay").get(home) as FrameLayout
            val texts=descendants(overlay).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue("large folder name must sit above the panel",texts.contains("A وB"))
            val grid=descendants(overlay).filterIsInstance<GridLayout>().single()
            assertEquals(3,grid.columnCount)
            assertEquals(2,grid.childCount)
            val dots=descendants(overlay).first { it.tag=="folderDots" }
            assertEquals(View.GONE,dots.visibility)
            val pager=descendants(overlay).filterIsInstance<HomeWorkspacePager>().single()
            assertEquals(1,pager.childCount)
            val title=method("folderTitle",HomeItem::class.java,List::class.java).invoke(home,folder,keys) as String
            assertEquals("A وB",title)
        }
    }
    @Test fun folderWithMoreThanNineAppsPagesIntoIosStyleDots() {
        fixtureWithApps((1..11).map { "A$it" }) { home,controller,apps,traverse ->
            val folder=HomeItem("f","folder",apps.joinToString("\n") { it.key })
            method("showFolderContents",HomeItem::class.java).invoke(home,folder)
            traverse()
            val overlay=field("glassOverlay").get(home) as FrameLayout
            val pager=descendants(overlay).filterIsInstance<HomeWorkspacePager>().single()
            assertEquals(2,pager.childCount)
            val grids=descendants(overlay).filterIsInstance<GridLayout>()
            assertEquals(2,grids.size)
            assertEquals(9,grids[0].childCount)
            assertEquals(2,grids[1].childCount)
            val dots=descendants(overlay).first { it.tag=="folderDots" } as ViewGroup
            assertEquals(View.VISIBLE,dots.visibility)
            assertEquals(2,dots.childCount)
        }
    }
    @Test fun folderWindowSpringsOutOfIconAndSettlesAsElevatedCenteredGlass() {
        fixture { home,controller,apps,traverse ->
            val folder=HomeItem("f","folder",apps.joinToString("\n") { it.key })
            controller.layout.items.add(folder)
            method("rebuild").invoke(home)
            traverse(); traverse()
            method("showFolderContents",HomeItem::class.java).invoke(home,folder)
            traverse()
            val overlay=field("glassOverlay").get(home) as FrameLayout
            assertEquals("folder:f",overlay.tag)
            val panel=descendants(overlay).filterIsInstance<HomeGlassFrame>().single()
            assertTrue("folder window must sit above the workspace",panel.elevation>0f)
            val anchorView=descendants(home).first { it.tag=="f" }
            val a=IntArray(2); val h=IntArray(2)
            anchorView.getLocationInWindow(a); home.getLocationInWindow(h)
            val pw=panel.measuredWidth.toFloat(); val ph=panel.measuredHeight.toFloat()
            val restX=(home.width-pw)/2f; val restY=(home.height-ph)/2f
            val t=folderOpenTransform((a[0]-h[0]).toFloat(),(a[1]-h[1]).toFloat(),anchorView.width.toFloat(),anchorView.height.toFloat(),restX,restY,pw,ph)
            // Springs never run under the paused looper, so the panel still sits at the anchor pose.
            assertEquals(t.startScale,panel.scaleX,1e-4f)
            assertEquals(t.startScale,panel.scaleY,1e-4f)
            assertEquals(t.startDx,panel.translationX,1e-3f)
            assertEquals(t.startDy,panel.translationY,1e-3f)
            assertEquals(t.pivotX,panel.pivotX,1e-3f)
            assertEquals(t.pivotY,panel.pivotY,1e-3f)
            val grid=descendants(overlay).filterIsInstance<GridLayout>().single()
            assertEquals(3,grid.columnCount)
        }
    }
    @Test fun folderOpenTransformSpringsFromAnchorToCenterGeometry() {
        val t=folderOpenTransform(anchorX=20f,anchorY=600f,anchorWidth=54f,anchorHeight=54f,restX=10f,restY=200f,panelWidth=340f,panelHeight=300f)
        assertEquals(54f/340f,t.startScale,1e-4f)
        assertEquals(-133f,t.startDx,1e-3f)
        assertEquals(277f,t.startDy,1e-3f)
        // Center pivot guarantees the scaled panel's visual center sits directly over the anchor icon.
        assertEquals(170f,t.pivotX,1e-3f)
        assertEquals(150f,t.pivotY,1e-3f)
        val visualCx=10f+t.startDx+t.pivotX+(170f-t.pivotX)*t.startScale
        val visualCy=200f+t.startDy+t.pivotY+(150f-t.pivotY)*t.startScale
        assertEquals(47f,visualCx,1e-3f)
        assertEquals(627f,visualCy,1e-3f)
        val clamped=folderOpenTransform(anchorX=-500f,anchorY=-500f,anchorWidth=1f,anchorHeight=1f,restX=10f,restY=10f,panelWidth=200f,panelHeight=200f)
        assertEquals(100f,clamped.pivotX,0f)
        assertEquals(100f,clamped.pivotY,0f)
        assertEquals(.14f,clamped.startScale,1e-4f)
        assertTrue(clamped.startDx<0f)
    }
    @Test fun folderOpensGraduallyWithElasticBloomAndRewindsSmoothlyOnClose() {
        fixture { home,controller,apps,traverse ->
            val folder=HomeItem("f","folder",apps.joinToString("\n") { it.key },cell=20)
            controller.layout.items.add(folder)
            method("rebuild").invoke(home)
            traverse(); traverse()
            method("showFolderContents",HomeItem::class.java).invoke(home,folder)
            traverse()
            val window=field("folderWindow").get(home)!!
            val spring=window.javaClass.getDeclaredMethod("getSpring").apply { isAccessible=true }.invoke(window) as LauncherHomeView.FolderProgressSpring
            val overlay=field("glassOverlay").get(home) as FrameLayout
            val panel=descendants(overlay).filterIsInstance<HomeGlassFrame>().single()
            val anchorView=descendants(home).first { it.tag=="f" }
            assertEquals(0f,field("lastBlurFraction").getFloat(home),1e-4f)
            assertEquals(1f,anchorView.alpha,1e-4f)

            // Mid-flight (~160ms): visibly en route to center with gradual partial blur.
            spring.advanceForTest(0.16f)
            val midBlur=field("lastBlurFraction").getFloat(home)
            assertTrue("blur must ramp gradually, was $midBlur",midBlur>0.12f && midBlur<0.85f)
            assertTrue("panel must still be traveling upward",panel.translationY>10f)
            assertTrue("panel must still be growing",panel.scaleX>0.3f && panel.scaleX<0.95f)

            // Peak bloom (~500ms total): underdamped spring overshoots slightly past 1.0.
            var peakScale=panel.scaleX
            repeat(24) {
                spring.advanceForTest(1f/60f)
                if(panel.scaleX>peakScale) peakScale=panel.scaleX
            }
            assertTrue("open spring must preserve elastic bloom, peak=$peakScale",peakScale>1.015f)
            spring.advanceForTest(1.0f)
            assertEquals(1f,panel.scaleX,0.005f)
            assertEquals(0f,panel.translationY,0.5f)
            assertEquals(1f,field("lastBlurFraction").getFloat(home),0.005f)

            // Pressing Back (goHome) rewinds smoothly instead of removing the overlay instantly.
            assertTrue(home.goHome())
            assertSame("overlay must remain attached while reverse animation runs",home,overlay.parent)
            assertTrue("reverse close spring must be running",spring.isRunning)
            spring.advanceForTest(0.16f)
            val closeBlur=field("lastBlurFraction").getFloat(home)
            assertTrue("close blur must fade gradually, was $closeBlur",closeBlur>0.08f && closeBlur<0.85f)
            assertTrue("panel must shrink back during close",panel.scaleX<0.9f)

            // Interrupting mid-close catches the exact same overlay and reverses it back to open.
            method("showFolderContents",HomeItem::class.java).invoke(home,folder)
            assertSame(overlay,field("glassOverlay").get(home))
            spring.advanceForTest(1.2f)
            assertEquals(1f,panel.scaleX,0.005f)

            // Complete close removes overlay, clears blur and restores the anchor icon.
            assertTrue(home.goHome())
            spring.advanceForTest(1.2f)
            assertNull("overlay must be removed after close settles",overlay.parent)
            assertEquals(0f,field("lastBlurFraction").getFloat(home),1e-4f)
            assertEquals(1f,anchorView.alpha,1e-4f)
        }
    }
    @Test fun folderKeepsFixedThreeByThreeCardSizeRegardlessOfAppCount() {
        fixtureWithApps((1..11).map { "A$it" }) { home,_,apps,traverse ->
            val twoFolder=HomeItem("f2","folder",apps.take(2).joinToString("\n") { it.key })
            method("showFolderContents",HomeItem::class.java).invoke(home,twoFolder)
            traverse()
            val smallOverlay=field("glassOverlay").get(home) as FrameLayout
            val smallPanel=descendants(smallOverlay).filterIsInstance<HomeGlassFrame>().single()
            val smallW=smallPanel.measuredWidth; val smallH=smallPanel.measuredHeight
            val smallGrid=descendants(smallOverlay).filterIsInstance<GridLayout>().single()
            assertEquals(3,smallGrid.columnCount)
            assertEquals(3,smallGrid.rowCount)
            assertEquals(2,smallGrid.childCount)
            assertTrue("fixed 3x3 card should stay taller than wide like iOS 26",smallH>smallW)

            // Draw translucent overlay + cached bokeh backdrop onto a software canvas without errors.
            val window=field("folderWindow").get(home)!!
            val spring=window.javaClass.getDeclaredMethod("getSpring").apply { isAccessible=true }.invoke(window) as LauncherHomeView.FolderProgressSpring
            spring.advanceForTest(1.0f)
            val canvasBmp=android.graphics.Bitmap.createBitmap(400,860,android.graphics.Bitmap.Config.ARGB_8888)
            smallOverlay.draw(android.graphics.Canvas(canvasBmp))
            canvasBmp.recycle()

            val nineFolder=HomeItem("f9","folder",apps.take(9).joinToString("\n") { it.key })
            method("showFolderContents",HomeItem::class.java).invoke(home,nineFolder)
            traverse()
            val fullPanel=descendants(field("glassOverlay").get(home) as FrameLayout).filterIsInstance<HomeGlassFrame>().single()
            assertEquals("2-app folder width must match 9-app folder",fullPanel.measuredWidth,smallW)
            assertEquals("2-app folder height must match 9-app folder",fullPanel.measuredHeight,smallH)

            val elevenFolder=HomeItem("f11","folder",apps.joinToString("\n") { it.key })
            method("showFolderContents",HomeItem::class.java).invoke(home,elevenFolder)
            traverse()
            val pagedPanel=descendants(field("glassOverlay").get(home) as FrameLayout).filterIsInstance<HomeGlassFrame>().single()
            assertEquals("multi-page folder width must match single-page folder",fullPanel.measuredWidth,pagedPanel.measuredWidth)
            assertEquals("multi-page folder height must match single-page folder",fullPanel.measuredHeight,pagedPanel.measuredHeight)
        }
    }
    @Test fun boxBlurPassSmoothsImpulseCleanlyAndPreservesOpaqueAlpha() {
        val w=12; val h=12
        val src=IntArray(w*h) { 0xff000000.toInt() }
        val dst=IntArray(w*h)
        src[6*w+6]=0xffff8844.toInt()
        boxBlurPass(src,dst,w,h,2)
        val center=src[6*w+6]
        val neighbor=src[6*w+7]
        assertEquals(0xff,(center ushr 24) and 0xff)
        assertTrue("impulse red channel spreads to neighbor",((neighbor ushr 16) and 0xff)>0)
        assertTrue("impulse peak softens after blur",((center ushr 16) and 0xff)<0xff)
    }
    @Test fun finishDragCancelsPendingFadeAndKeepsSelectedItemVisible() {
        fixture { home,controller,_,traverse ->
            field("active").setBoolean(home,true)
            val target=descendants(home).first { it.tag=="a" }
            field("dragId").set(home,"a")
            field("dragSession").set(home,HomeDragSession(controller.layout,"a"))
            controller.beginWorkspaceEdit()
            // Simulate a mid-flight alpha/scale animation competing with quick release.
            target.alpha=0.22f
            target.scaleX=0.92f; target.scaleY=0.92f
            target.animate().alpha(0f).setDuration(200L).start()
            method("finishDrag",Boolean::class.javaPrimitiveType!!).invoke(home,false)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
            traverse()
            assertEquals(1f,target.alpha,1e-4f)
            assertEquals(1f,target.scaleX,1e-4f)
        assertEquals(1f,target.scaleY,1e-4f)
        assertNull(field("dragId").get(home))
        }
    }
    @Test fun boostSaturationInPlaceEnhancesColorAndKeepsNeutralAndAlpha() {
        val pixels=intArrayOf(0xff808080.toInt(), 0xffc06040.toInt())
        boostSaturationInPlace(pixels,1.26f)
        assertEquals(0xff808080.toInt(),pixels[0])
        val r=(pixels[1] ushr 16) and 0xff
        val b=pixels[1] and 0xff
        assertEquals(0xff,(pixels[1] ushr 24) and 0xff)
        assertTrue("red should intensify above 0xc0, got $r",r>0xc0)
        assertTrue("blue should separate below 0x40, got $b",b<0x40)
    }
    @Test fun closingFolderDoesNotReplayAnchorPressSquish() {
        fixture { home,controller,apps,traverse ->
            val folder=HomeItem("f","folder",apps.joinToString("\n") { it.key },cell=8)
            controller.layout.items.add(folder)
            method("rebuild").invoke(home)
            traverse(); traverse()
            val anchor=descendants(home).first { it.tag=="f" } as HomeEditItemView
            val anchorTile=anchor.getChildAt(0)
            method("showFolderContents",HomeItem::class.java).invoke(home,folder)
            traverse()
            val window=field("folderWindow").get(home)!!
            val spring=window.javaClass.getDeclaredMethod("getSpring").apply { isAccessible=true }.invoke(window) as LauncherHomeView.FolderProgressSpring
            spring.advanceForTest(1.2f)
            assertTrue(home.goHome())
            spring.advanceForTest(1.2f)
            assertEquals("anchor tile must settle cleanly at 1.0 without press squish",1f,anchorTile.scaleX,1e-4f)
            assertEquals("anchor tile must settle cleanly at 1.0 without press squish",1f,anchorTile.scaleY,1e-4f)
            anchor.playFolderLandBounce()
            assertEquals(1f,anchorTile.scaleX,1e-4f)
            assertEquals(1f,anchorTile.scaleY,1e-4f)
        }
    }
    @Test fun droppingAppOntoExistingFolderAbsorbsItImmediatelyWithoutOpeningModal() {
        fixtureWithApps(listOf("A","B","C")) { home,controller,apps,traverse ->
            controller.layout.items.clear()
            controller.layout.items.add(HomeItem("f1","folder","${apps[0].key}\n${apps[1].key}",cell=1))
            controller.layout.items.add(HomeItem("c","app",apps[2].key,cell=0))
            method("rebuild").invoke(home)
            traverse(); traverse()
            val pager=home.getChildAt(0) as HomeWorkspacePager
            val fx=pager.left+pager.width/4f*1.5f
            val fy=pager.top+pager.height/12f
            field("active").setBoolean(home,true)
            field("dragId").set(home,"c")
            field("dragSession").set(home,HomeDragSession(controller.layout,"c"))
            controller.beginWorkspaceEdit()
            field("lastDragPoint").set(home,fx to fy)
            // Direct drop onto existing folder without waiting for dwell timer.
            method("previewDrag",Float::class.javaPrimitiveType!!,Float::class.javaPrimitiveType!!,Boolean::class.javaPrimitiveType!!).invoke(home,fx,fy,true)
            method("finishDrag",Boolean::class.javaPrimitiveType!!).invoke(home,true)
            traverse()
            assertNull("absorbing into existing folder stays on home screen",field("glassOverlay").get(home))
            val updated=controller.layout.items.single()
            assertEquals("f1",updated.id)
            assertEquals(listOf(apps[0].key,apps[1].key,apps[2].key),updated.target.split('\n'))
            val folderTile=(descendants(home).first { it.tag=="f1" } as ViewGroup).getChildAt(0)
            assertEquals("mini-icon tile tag must reflect updated folder target",updated.target,folderTile.tag)
        }
    }
    @Test fun multiCellWidgetDropTargetPreservesFingertipGrabOffset() {
        fixture { home,controller,_,traverse ->
            val wItem=HomeItem("w1","clock","",page=0,cell=0,spanX=2,spanY=2)
            controller.layout.items.add(wItem)
            method("rebuild").invoke(home)
            traverse(); traverse()
            val pager=home.getChildAt(0) as HomeWorkspacePager
            val cw=pager.width/4f; val ch=pager.height/6f
            // Grab near the lower-right resize corner of the 2x2 widget at cell 0.
            val grabX=cw*1.82f; val grabY=ch*1.82f
            field("dragId").set(home,"w1")
            field("dragGrabOffset").set(home,grabX to grabY)
            @Suppress("UNCHECKED_CAST")
            val target=method("dropTarget",HomeItem::class.java,Float::class.javaPrimitiveType!!,Float::class.javaPrimitiveType!!)
                .invoke(home,wItem,pager.left+grabX,pager.top+grabY) as Pair<Int,Int>
            assertEquals("grabbing lower-right corner must keep widget anchored at cell 0",0 to 0,target)
        }
    }
    @Test fun widgetResizeIgnoresMicroJitterInsideDeadzoneBeforeEngaging() {
        fixture { home,controller,_,traverse ->
            controller.layout.items.clear()
            controller.layout.items.add(HomeItem("w1","clock","",page=0,cell=0,spanX=2,spanY=2))
            method("rebuild").invoke(home)
            traverse(); traverse()
            method("beginWidgetResize",String::class.java).invoke(home,"w1")
            // 2px micro-jitter (at mdpi d=1) stays under the 4dp deadzone and must not grow the widget.
            method("previewWidgetResize",Float::class.javaPrimitiveType!!,Float::class.javaPrimitiveType!!).invoke(home,2f,2f)
            assertFalse(field("resizeEngaged").getBoolean(home))
            val item=controller.layout.items.single()
            assertEquals(2,item.spanX)
            assertEquals(2,item.spanY)
            method("finishWidgetResize",Boolean::class.javaPrimitiveType!!).invoke(home,true)
            assertEquals(2,controller.layout.items.single().spanX)
        }
    }
    @Test fun dragGhostSpringSlidesWithJellyStretchAndResetsOnSettle() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        val root=FrameLayout(activity); activity.setContentView(root)
        val ghost=View(activity); root.addView(ghost,FrameLayout.LayoutParams(80,80))
        root.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY))
        root.layout(0,0,400,800)
        val motion=HomeReflowMotion(omega=12.6f,zeta=.60f,jellyStretch=.14f,maxOvershoot=1.14f)
        try {
            motion.capture(listOf(ghost))
            (ghost.layoutParams as FrameLayout.LayoutParams).leftMargin=200
            ghost.layout(200,0,280,80)
            motion.afterLayout()
            assertTrue("ghost spring should start moving immediately",motion.isRunning)
            assertEquals(-200f,ghost.translationX,0.5f)
            motion.advanceForTest(0.10f)
            assertTrue("horizontal motion stretches scaleX above scaleY",ghost.scaleX>ghost.scaleY)
            motion.advanceForTest(1.4f)
            assertFalse("ghost spring must settle cleanly",motion.isRunning)
            assertEquals(0f,ghost.translationX,0.01f)
            assertEquals(1f,ghost.scaleX,0.01f)
            assertEquals(1f,ghost.scaleY,0.01f)
        } finally { motion.finish(); ac.pause().stop().destroy() }
    }
    @Test fun folderTileStaysUnclippedAndUpdatesInPlaceWithoutReplacingWrapper() {
        fixtureWithApps(listOf("A","B","C")) { home,controller,apps,traverse ->
            controller.layout.items.clear()
            controller.layout.items.add(HomeItem("f1","folder","${apps[0].key}\n${apps[1].key}",cell=1))
            controller.layout.items.add(HomeItem("c","app",apps[2].key,cell=0))
            method("rebuild").invoke(home)
            traverse(); traverse()
            val pager=home.getChildAt(0) as HomeWorkspacePager
            val page=pager.getChildAt(0) as ViewGroup
            val dockView=field("dock").get(home) as ViewGroup
            val originalWrapper=descendants(home).first { it.tag=="f1" } as ViewGroup
            val originalTile=originalWrapper.getChildAt(0) as ViewGroup
            assertFalse("page must not clip expanding folder tiles",page.clipChildren)
            assertFalse("dock must not clip expanding folder tiles",dockView.clipChildren)
            assertFalse("folder wrapper must not clip expanding tile",originalWrapper.clipChildren)
            assertFalse("folder tile disables hard outline clipping during hover bounce",originalTile.clipToOutline)
            val fx=pager.left+pager.width/4f*1.5f; val fy=pager.top+pager.height/12f
            field("active").setBoolean(home,true); field("dragId").set(home,"c")
            field("dragSession").set(home,HomeDragSession(controller.layout,"c"))
            controller.beginWorkspaceEdit(); field("lastDragPoint").set(home,fx to fy)
            method("previewDrag",Float::class.javaPrimitiveType!!,Float::class.javaPrimitiveType!!,Boolean::class.javaPrimitiveType!!).invoke(home,fx,fy,true)
            traverse()
            val afterWrapper=descendants(home).first { it.tag=="f1" } as ViewGroup
            assertSame("updating folder apps must preserve wrapper & tile in place",originalWrapper,afterWrapper)
            assertEquals(3,(originalTile.getChildAt(0) as GridLayout).childCount)
        }
    }
    @Test fun alphaBlurPassSoftensGlyphAlphaCleanlyForFolderIconShadows() {
        val w=11; val h=11
        val src=IntArray(w*h)
        val dst=IntArray(w*h)
        src[5*w+5]=255
        alphaBlurPass(src,dst,w,h,2)
        assertTrue("alpha spreads to neighboring halo pixel",src[5*w+6]>0)
        assertTrue("center peak softens into smooth shadow",src[5*w+5] in 1..254)
        assertEquals("far corner remains transparent",0,src[0])
    }
    @Test fun shortcutInnerLightMatchesLockScreenRecipeAndSpritesAreCached() {
        assertEquals(1f,ShortcutInnerLight.OPACITY,0f)
        assertEquals(.3f,ShortcutInnerLight.THICKNESS,1e-7f)
        assertEquals(76f,ShortcutInnerLight.ANGLE,1e-7f)
        assertEquals(1f,ShortcutInnerLight.FADE,0f)
        assertEquals(18f/255f,ShortcutInnerLight.CRYSTAL_FILL,1e-7f)
        assertNull(HomeInnerLight.bitmap(0,0,8f,1f))
        val first=HomeInnerLight.bitmap(24,24,8f,1f)
        val second=HomeInnerLight.bitmap(24,24,8f,1f)
        assertSame("identical geometry must hit the shared sprite cache",first,second)
    }
    @Test fun tappingReusedFolderTileAfterAddingMoreThanFourAppsOpensAllApps() {
        fixtureWithApps((1..7).map { "App$it" }) { home,controller,apps,traverse ->
            home.setActive(true)
            controller.layout.items.clear()
            // Start as a 2-app folder so makeItem captures the initial 2-app HomeItem instance.
            val initial=HomeItem("f1","folder","${apps[0].key}\n${apps[1].key}",page=0,cell=0)
            controller.layout.items.add(initial)
            apps.drop(2).forEachIndexed { idx, app ->
                controller.layout.items.add(HomeItem("a${idx+3}","app",app.key,page=0,cell=idx+1))
            }
            method("rebuild").invoke(home)
            traverse(); traverse()
            val pager=home.getChildAt(0) as HomeWorkspacePager
            val page0=pager.getChildAt(0) as ViewGroup
            val originalWrapper=(0 until page0.childCount).map { page0.getChildAt(it) }.first { it.tag=="f1" }

            // Drop apps 3, 4, 5, 6, 7 into the same folder sequentially via HomeDragSession.
            for (i in 3..7) {
                val session=HomeDragSession(controller.layout,"a$i")
                val merged=session.previewFolder("f1","f1")!!
                method("applyEditLayout",List::class.java).invoke(home,merged)
                controller.persist()
            }
            val sameWrapper=(0 until page0.childCount).map { page0.getChildAt(it) }.first { it.tag=="f1" }
            assertSame("folder wrapper is reused across in-place merges",originalWrapper,sameWrapper)
            assertEquals(7,controller.layout.items.single { it.id=="f1" }.target.split('\n').size)

            // Tapping the reused wrapper must resolve liveItem() and display all 7 apps, not only the first 2.
            sameWrapper.performClick()
            traverse()
            val overlay=descendants(home).first { it.tag=="folder:f1" }
            val folderPager=descendants(overlay).filterIsInstance<HomeWorkspacePager>().single()
            val grid=descendants(folderPager.getChildAt(0)).filterIsInstance<GridLayout>().single()
            assertEquals("all 7 merged apps must remain visible in the open folder",7,grid.childCount)
        }
    }
    @Test fun folderCustomTitleAndColorPersistAndRenderAcrossClosedAndOpenViews() {
        fixtureWithApps(listOf("One","Two","Three")) { home,controller,apps,traverse ->
            home.setActive(true)
            val tint=0xffff6b6b.toInt()
            controller.layout.items.clear()
            controller.layout.items.add(
                HomeItem("f1","folder",apps.joinToString("\n") { it.key },page=0,cell=0,customTitle="ألعابي",titleColor=tint)
            )
            controller.persist()

            // Round-trip through LauncherRepository.
            val reloaded=LauncherRepository(home.context).load()
            val saved=reloaded.items.single { it.id=="f1" }
            assertEquals("ألعابي",saved.customTitle)
            assertEquals(tint,saved.titleColor)

            // Verify closed folder tile label text/color and preserved tile.tag contract.
            method("rebuild").invoke(home)
            traverse(); traverse()
            val pager=home.getChildAt(0) as HomeWorkspacePager
            val page0=pager.getChildAt(0) as ViewGroup
            val wrapper=(0 until page0.childCount).map { page0.getChildAt(it) }.first { it.tag=="f1" } as ViewGroup
            assertEquals(saved.target,wrapper.getChildAt(0).tag)
            val closedLabel=wrapper.getChildAt(1) as TextView
            assertEquals("ألعابي",closedLabel.text.toString())
            assertEquals(tint,closedLabel.currentTextColor)

            // Verify open folder floating title reflects the same custom title & color.
            method("showFolder",HomeItem::class.java).invoke(home,saved)
            traverse()
            val overlay=descendants(home).first { it.tag=="folder:f1" }
            val openTitle=descendants(overlay).filterIsInstance<TextView>().first { it.text.toString()=="ألعابي" }
            assertEquals(tint,openTitle.currentTextColor)
        }
    }
    @Test fun folderEditMenuOpensNameAndColorOnlyEditorWithoutAlteringApps() {
        fixtureWithApps((1..5).map { "Item$it" }) { home,controller,apps,traverse ->
            home.setActive(true)
            val keys=apps.joinToString("\n") { it.key }
            val folder=HomeItem("f1","folder",keys,page=0,cell=0)
            controller.layout.items.clear()
            controller.layout.items.add(folder)
            method("rebuild").invoke(home)
            traverse(); traverse()

            // Menu offers "تعديل المجلد" and no longer offers "تعديل التطبيقات".
            method("showItemMenu",HomeItem::class.java).invoke(home,folder)
            traverse()
            val menuTexts=descendants(home).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(menuTexts.contains("تعديل المجلد"))
            assertFalse(menuTexts.contains("تعديل التطبيقات"))

            // Open name+color editor, rename, choose teal swatch, and save.
            val teal=0xff4fd1c5.toInt()
            method("showFolderNameEditor",HomeItem::class.java).invoke(home,folder)
            traverse()
            val input=descendants(home).filterIsInstance<EditText>().single { it.tag=="folderNameInput" }
            input.setText("العمل")
            val swatch=descendants(home).first { it.tag=="colorSwatch:$teal" }
            swatch.performClick()
            val saveBtn=descendants(home).filterIsInstance<TextView>().first { it.text.toString()=="حفظ" }
            saveBtn.performClick()
            traverse()

            val updated=controller.layout.items.single { it.id=="f1" }
            assertEquals("العمل",updated.customTitle)
            assertEquals(teal,updated.titleColor)
            assertEquals("editing folder name/color must never remove or truncate apps",keys,updated.target)
        }
    }
    @Test fun elasticFolderPagerKeepsRestingTranslationZeroAndExpandsActiveDot() {
        fixtureWithApps((1..12).map { "P$it" }) { home,controller,apps,traverse ->
            val folder=HomeItem("f1","folder",apps.joinToString("\n") { it.key },page=0,cell=0)
            controller.layout.items.clear()
            controller.layout.items.add(folder)
            method("rebuild").invoke(home)
            traverse()
            method("showFolder",HomeItem::class.java).invoke(home,folder)
            traverse()
            val overlay=descendants(home).first { it.tag=="folder:f1" }
            val folderPager=descendants(overlay).filterIsInstance<HomeWorkspacePager>().single()
            assertEquals(2,folderPager.childCount)
            assertEquals(0f,folderPager.getChildAt(0).translationX,0.01f)
            assertEquals(0f,folderPager.getChildAt(1).translationX,0.01f)
            val dots=descendants(overlay).first { it.tag=="folderDots" } as ViewGroup
            assertEquals(2,dots.childCount)
            assertTrue("active capsule dot should be wider than inactive dot",dots.getChildAt(0).layoutParams.width>dots.getChildAt(1).layoutParams.width)
            folderPager.showPage(1,false)
            assertTrue("switching to page 1 should expand second dot",dots.getChildAt(1).layoutParams.width>dots.getChildAt(0).layoutParams.width)
        }
    }
    @Test fun cancelledDragResetsImmediatelyAndDirectFolderDropClearsPendingSlot() {
        fixtureWithApps(listOf("A","B","C")) { home,controller,apps,traverse ->
            controller.layout.items.clear()
            controller.layout.items.add(HomeItem("f1","folder","${apps[0].key}\n${apps[1].key}",page=0,cell=0))
            controller.layout.items.add(HomeItem("c","app",apps[2].key,page=0,cell=1))
            method("rebuild").invoke(home)
            traverse(); traverse()
            val pager=home.getChildAt(0) as HomeWorkspacePager
            val cw=pager.width/4f; val ch=pager.height/6f

            // Cancelled drag keeps item visible at rest with zero offset.
            field("dragId").set(home,"c")
            field("dragSession").set(home,HomeDragSession(controller.layout,"c"))
            method("finishDrag",Boolean::class.javaPrimitiveType!!).invoke(home,false)
            val page0=pager.getChildAt(0) as ViewGroup
            val cView=(0 until page0.childCount).map { page0.getChildAt(it) }.first { it.tag=="c" }
            assertEquals(1f,cView.alpha,0.001f)
            assertEquals(0f,cView.translationX,0.001f)
            assertEquals(0f,cView.translationY,0.001f)

            // Direct drop onto folder holds slot hidden until finishDrag settles it cleanly.
            field("dragId").set(home,"c")
            field("dragSession").set(home,HomeDragSession(controller.layout,"c"))
            method("previewDrag",Float::class.javaPrimitiveType!!,Float::class.javaPrimitiveType!!,Boolean::class.javaPrimitiveType!!)
                .invoke(home,pager.left+cw*0.5f,pager.top+ch*0.5f,true)
            assertEquals("f1" to apps[2].key,field("pendingAbsorbSlot").get(home))
            method("finishDrag",Boolean::class.javaPrimitiveType!!).invoke(home,true)
            assertNull("pendingAbsorbSlot must clear when finishDrag completes while inactive",field("pendingAbsorbSlot").get(home))
            val fView=(0 until page0.childCount).map { page0.getChildAt(it) }.first { it.tag=="f1" } as ViewGroup
            val miniGrid=(fView.getChildAt(0) as ViewGroup).getChildAt(0) as GridLayout
            assertEquals(3,miniGrid.childCount)
            assertEquals(1f,miniGrid.getChildAt(2).alpha,0.001f)
        }
    }
    @Test fun folderEditMorphsInsideSameAnchoredMenuPanelWithReversibleBack() {
        fixtureWithApps((1..4).map { "M$it" }) { home,controller,apps,traverse ->
            home.setActive(true)
            val keys=apps.joinToString("\n") { it.key }
            val folder=HomeItem("f1","folder",keys,page=0,cell=0)
            controller.layout.items.clear()
            controller.layout.items.add(folder)
            method("rebuild").invoke(home)
            traverse(); traverse()

            method("showItemMenu",HomeItem::class.java).invoke(home,folder)
            traverse()
            val overlay=field("glassOverlay").get(home) as FrameLayout
            assertEquals("menuSpring",overlay.tag)
            val panel=overlay.getChildAt(0) as MenuDragPanel
            panel.applyMorphProgress(1f)
            val initialRestX=panel.restTranslationX
            val initialRestY=panel.restTranslationY
            val initialPivotBelow=panel.pivotY < 1f

            // Tapping "تعديل المجلد" morphs IN PLACE inside the exact same menuSpring overlay & panel
            // staying at the exact same side/position with elastic jelly breath (never jumping across folder!).
            val editRow=descendants(overlay).first { it.contentDescription=="تعديل المجلد" }
            editRow.performClick()
            traverse()
            assertSame("overlay must stay the same anchored menuSpring popup",overlay,field("glassOverlay").get(home))
            assertSame("panel must stay the same MenuDragPanel instance",panel,overlay.getChildAt(0))
            assertEquals("panel must stay horizontally in the exact same spot",initialRestX,panel.restTranslationX,0.5f)
            assertEquals("panel must stay on the same anchored side (no flip to top)",initialPivotBelow,panel.pivotY < 1f)
            assertTrue("panel must stay right in place without jumping upward across the folder",
                kotlin.math.abs(panel.restTranslationY - initialRestY) <= 40f)
            val input=descendants(panel).filterIsInstance<EditText>().single { it.tag=="folderNameInput" }
            assertEquals("inline folder editor input text must be pure white",Color.WHITE,input.currentTextColor)
            assertEquals("inline folder editor input must be horizontally centered",
                Gravity.CENTER_HORIZONTAL,input.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
            assertNotNull(descendants(panel).firstOrNull { it.tag=="folderEditorBack" })

            // Selecting a color & typing updates the ACTUAL folder tile on the home screen LIVE
            // while keeping the editor window text pure white; pressing Back reverts cleanly!
            val folderWrapper=descendants(home).first { it.tag=="f1" } as ViewGroup
            val folderTileLabel=folderWrapper.getChildAt(1) as TextView
            val originalTileColor=folderTileLabel.currentTextColor
            val coral=0xffff6b6b.toInt()
            descendants(panel).first { it.tag=="colorSwatch:$coral" }.performClick()
            assertEquals("folder tile on home screen must update color immediately during preview",coral,folderTileLabel.currentTextColor)
            assertEquals("editor input text must stay pure white, not tinted",Color.WHITE,input.currentTextColor)
            input.setText("تجربة")
            assertEquals("تجربة",folderTileLabel.text.toString())

            // Back tile morphs cleanly back to the action list AND reverts unsaved live folder preview.
            descendants(panel).first { it.tag=="folderEditorBack" }.performClick()
            traverse()
            assertSame(panel,overlay.getChildAt(0))
            assertTrue(descendants(panel).any { it.contentDescription=="فتح المجلد" })
            assertEquals("unsaved color preview must revert on back",originalTileColor,folderTileLabel.currentTextColor)
            assertNotEquals("تجربة",folderTileLabel.text.toString())

            // Re-enter inline editor, change name & color, and save.
            descendants(panel).first { it.contentDescription=="تعديل المجلد" }.performClick()
            traverse()
            val input2=descendants(panel).filterIsInstance<EditText>().single { it.tag=="folderNameInput" }
            input2.setText("أدواتي")
            val gold=0xffffd166.toInt()
            descendants(panel).first { it.tag=="colorSwatch:$gold" }.performClick()
            assertEquals("live folder tile must reflect gold before saving",gold,folderTileLabel.currentTextColor)
            assertEquals("editor input stays white for dark/bright swatches alike",Color.WHITE,input2.currentTextColor)
            descendants(panel).filterIsInstance<TextView>().first { it.text.toString()=="حفظ" }.performClick()
            traverse()
            val saved=controller.layout.items.single { it.id=="f1" }
            assertEquals("أدواتي",saved.customTitle)
            assertEquals(gold,saved.titleColor)
            assertEquals(keys,saved.target)
            assertEquals(gold,folderTileLabel.currentTextColor)
        }
    }
    @Test fun folderPullOpenAndMoveDragAreMutuallyExclusive() {
        fixtureWithApps(listOf("A","B","C")) { home,controller,apps,traverse ->
            home.setActive(true)
            val folder=HomeItem("f1","folder","${apps[0].key}\n${apps[1].key}",page=0,cell=0)
            controller.layout.items.clear()
            controller.layout.items.add(folder)
            method("rebuild").invoke(home)
            traverse(); traverse()
            val pager=home.getChildAt(0) as HomeWorkspacePager
            val page0=pager.getChildAt(0) as ViewGroup
            val wrapper=(0 until page0.childCount).map { page0.getChildAt(it) }.first { it.tag=="f1" } as HomeEditItemView
            val callbacks=method("folderDragCallbacks",HomeItem::class.java).invoke(home,folder) as FolderDragCallbacks

            // 1. Slow vertical jitter past pull window must NOT start pull-to-open (belongs to long-press/move).
            var started=false
            val probe=HomeEditItemView(home.context,{ false },false,{},{ _,_ -> },{},{},object:FolderDragCallbacks {
                override fun onStart(): Boolean { started=true; return true }
                override fun onProgress(dy: Float) {}
                override fun onEnd(commit: Boolean, velocityY: Float) {}
            })
            probe.addView(View(home.context),FrameLayout.LayoutParams(60,60))
            val down=android.view.MotionEvent.obtain(0L,0L,android.view.MotionEvent.ACTION_DOWN,30f,30f,0)
            val slowMove=android.view.MotionEvent.obtain(0L,350L,android.view.MotionEvent.ACTION_MOVE,30f,90f,0)
            probe.onTouchEvent(down); probe.onTouchEvent(slowMove)
            assertFalse("holding >300ms then nudging must not hijack long-press into pull-open",started)
            down.recycle(); slowMove.recycle()

            // 2. While a folder pull-open is active, long-press move MUST be rejected.
            assertTrue(callbacks.onStart())
            assertFalse("long-press must not hijack an active folder pull-open",wrapper.performLongClick())
            assertNull("dragId must remain null while pulling folder open",field("dragId").get(home))
            method("closeGlassSheet",Boolean::class.javaPrimitiveType!!).invoke(home,false)

            // 3. While dragging/editing a folder, pull-to-open and showFolder MUST be rejected.
            field("dragId").set(home,"f1")
            field("dragSession").set(home,HomeDragSession(controller.layout,"f1"))
            assertFalse("pull-open must be blocked during active move drag",callbacks.onStart())
            method("showFolder",HomeItem::class.java).invoke(home,folder)
            assertNull("showFolder must not open overlay during active move drag",field("glassOverlay").get(home))
            method("finishDrag",Boolean::class.javaPrimitiveType!!).invoke(home,false)
        }
    }
    @Test fun committedDropSettlesSynchronouslyFromGhostAlphaWithClampedNudge() {
        fixtureWithApps(listOf("A","B")) { home,controller,_,traverse ->
            home.setActive(true)
            traverse(); traverse()
            val pager=home.getChildAt(0) as HomeWorkspacePager
            val page0=pager.getChildAt(0) as ViewGroup
            val aView=(0 until page0.childCount).map { page0.getChildAt(it) }.first { it.tag=="a" } as HomeEditItemView
            val session=HomeDragSession(controller.layout,"a")
            val movedLayout=session.preview(0,5)!!
            method("applyEditLayout",List::class.java).invoke(home,movedLayout)
            traverse()
            aView.alpha=0.34f
            field("dragId").set(home,"a")
            field("dragSession").set(home,session)
            field("dragMovedFromOrigin").set(home,true)
            // Simulate release far from target cell; drop settle must NEVER rewind-teleport across the screen.
            field("lastDragPoint").set(home,380f to 800f)
            method("finishDrag",Boolean::class.javaPrimitiveType!!).invoke(home,true)
            assertTrue("drop settle keeps seamless frame-0 alpha without flashing to 1.0",aView.alpha<0.6f)
            assertEquals("wrapper itself stays anchored at its target cell",0f,aView.translationX,0.01f)
            assertEquals("wrapper itself stays anchored at its target cell",0f,aView.translationY,0.01f)
            val body=aView.getChildAt(0)
            assertTrue("body nudge X must stay tightly clamped (<=12dp)",kotlin.math.abs(body.translationX)<=12f)
            assertTrue("body nudge Y must stay tightly clamped (<=12dp)",kotlin.math.abs(body.translationY)<=12f)
            assertTrue("body begins softly tucked below 1.0 before springing open",body.scaleX<1f && body.scaleY<1f)
        }
    }
    private fun descendants(v:View):List<View> = listOf(v)+(if(v is ViewGroup) (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else emptyList())
    @Test fun homeSettingsSheetMatchesLockScreenFloatingGlassIdentity() {
        fixture { home,_,_,traverse ->
            method("showHomeMenu").invoke(home)
            traverse()
            val overlay=field("glassOverlay").get(home) as FrameLayout
            assertEquals("settingsSheet",overlay.tag)
            val sheet=overlay.getChildAt(0) as SettingsGlassSheetCard
            val lp=sheet.layoutParams as FrameLayout.LayoutParams
            assertEquals(Gravity.BOTTOM,lp.gravity and Gravity.VERTICAL_GRAVITY_MASK)
            val all=descendants(overlay)
            assertTrue("expected grouped section cards matching EditorSheetView",all.count { it is SettingsGlassSectionCard } >= 6)
            assertTrue("expected tinted vector icon badges instead of unicode prefixes",all.count { it is SettingsIconBadge } >= 8)
            val texts=all.filterIsInstance<TextView>().map { it.text.toString() }
            listOf("إعدادات الشاشة الرئيسية","تم","الشاشة والمظهر","إضافة وتنظيم","النظام والأمان",
                "مظهر الأيقونات","إضافة ويدجت","إنشاء مجلد زجاجي","ترتيب الأيقونات",
                "تطبيقات الجهاز والبحث","تعيين كشاشة رئيسية","تخصيص الخلفية والقفل","قفل واجهة OClock").forEach { expected ->
                assertTrue("settings sheet lost '$expected'",texts.contains(expected))
            }
            assertTrue("old unicode symbol prefixes must not appear in redesigned settings",
                texts.none { it.contains('◐') || it.contains('▦') || it.contains('▧') || it.contains('◈') })
            // Navigating to appearance sub-sheet surfaces a back pill returning to main home settings.
            method("showAppearanceMenu").invoke(home)
            traverse()
            val subOverlay=field("glassOverlay").get(home) as FrameLayout
            val backPill=descendants(subOverlay).filterIsInstance<SettingsGlassPill>().first { it.tv.text.toString()=="رجوع" }
            backPill.performClick()
            traverse()
            val returnedTexts=descendants(field("glassOverlay").get(home) as FrameLayout).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue("back pill must return to main home settings sheet",returnedTexts.contains("إعدادات الشاشة الرئيسية"))
        }
    }
    @Test fun stationaryLongPressOutsideEditModeOpensLiquidGlassMenu() {
        fixture { home,controller,_,traverse ->
            home.setActive(true)
            traverse()
            field("dragId").set(home,"a")
            field("dragSession").set(home,HomeDragSession(controller.layout,"a"))
            field("dragMovedFromOrigin").set(home,false)
            field("dragStartedOutsideEdit").set(home,true)
            method("setEditing",Boolean::class.javaPrimitiveType!!).invoke(home,true)
            method("finishDrag",Boolean::class.javaPrimitiveType!!).invoke(home,true)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            traverse()
            val overlay=field("glassOverlay").get(home) as? FrameLayout
            assertNotNull("stationary long-press must open the anchored Liquid Glass menu",overlay)
            assertEquals("menuSpring",overlay?.tag)
            assertTrue("anchored panel must be MenuDragPanel",overlay?.getChildAt(0) is MenuDragPanel)
            assertFalse("stationary long-press context menu should not leave icons wiggling",field("editing").getBoolean(home))
        }
    }
    @Test fun folderEditNearBottomStaysBelowFolderWithoutFlippingToTop() {
        fixtureWithApps((1..4).map { "F$it" }) { home,controller,apps,traverse ->
            home.setActive(true)
            val keys=apps.joinToString("\n") { it.key }
            // Place folder on row 2 (cell 10) where popup opens BELOW near bottom edge.
            val folder=HomeItem("fLow","folder",keys,page=0,cell=10)
            controller.layout.items.clear()
            controller.layout.items.add(folder)
            method("rebuild").invoke(home)
            traverse(); traverse()

            method("showItemMenu",HomeItem::class.java).invoke(home,folder)
            traverse()
            val overlay=field("glassOverlay").get(home) as FrameLayout
            val panel=overlay.getChildAt(0) as MenuDragPanel
            panel.applyMorphProgress(1f)
            val beforeY=panel.restTranslationY
            val beforeSideBelow=panel.pivotY < 1f

            descendants(overlay).first { it.contentDescription=="تعديل المجلد" }.performClick()
            traverse()
            assertEquals("morph to inline folder editor must keep exact initial anchored side",beforeSideBelow,panel.pivotY < 1f)
            assertTrue("morph to inline folder editor must NOT jump far away (delta=${kotlin.math.abs(panel.restTranslationY - beforeY)})",
                kotlin.math.abs(panel.restTranslationY - beforeY) <= 80f)
        }
    }
    @Test fun homeSettingsExposesIosBannerSubsheetWithToggleAndPreview() {
        var previewTriggered=false
        val activity=Robolectric.buildActivity(Activity::class.java).setup().get()
        val controller=LauncherController(activity) {}
        val shell=FrameLayout(activity)
        val home=LauncherHomeView(activity,controller,LiquidGlassShaders.BackdropState(),PerfMonitor(activity),shell,
            customize={},lock={},music={ "" to false },toggleMusic={},notify={},
            previewBanner={ previewTriggered=true })
        shell.addView(home,FrameLayout.LayoutParams(400,860))
        val traverse={
            shell.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(860,View.MeasureSpec.EXACTLY))
            shell.layout(0,0,400,860)
        }
        traverse()
        method("showHomeMenu").invoke(home)
        traverse()
        val overlay=field("glassOverlay").get(home) as FrameLayout
        assertTrue(descendants(overlay).filterIsInstance<TextView>().any { it.text.toString()=="إشعارات الآيفون العلوية" })
        method("showBannerSettingsMenu").invoke(home)
        traverse()
        val sub=field("glassOverlay").get(home) as FrameLayout
        assertTrue(descendants(sub).filterIsInstance<TextView>().any { it.text.toString()=="الظهور فوق التطبيقات الأخرى" })
        descendants(sub).first { it.tag=="previewIosBannerBtn" }.performClick()
        assertTrue("tapping preview pill must trigger iOS banner callback",previewTriggered)
    }
    @Test fun pullDownSearchExpandsFromTopAndFiltersLiveWithEmptyState() {
        fixtureWithApps(listOf("Camera","Notes","MyCam","Music")) { home,_,_,traverse ->
            home.setActive(true)
            traverse(); traverse()
            method("openSearchFromPull", Float::class.javaPrimitiveType!!).invoke(home, 0f)
            traverse()
            val overlay=field("searchOverlay").get(home) as FrameLayout
            assertEquals("searchGlass",overlay.tag)
            // Pure normal Gaussian blur Spotlight (zero Liquid Glass HomeGlassFrame inside search).
            assertTrue("Spotlight search must use normal blur without HomeGlassFrame", descendants(overlay).none { it is HomeGlassFrame })
            assertNotNull("Spotlight search must render full-screen normal blur backdrop", overlay.findViewWithTag<View>("searchBlurBackdrop"))
            val panel = overlay.findViewWithTag<View>("searchPanel")
            assertNotNull("Spotlight must include frameless scroll content panel", panel)
            assertTrue("pull search glides smoothly down from above resting position", panel.translationY < 0f && panel.alpha < 0.2f)
            assertNotNull("iOS 26/27 floating bottom search pill must exist", overlay.findViewWithTag<View>("searchBarPill"))
            assertNotNull("iOS 26/27 detached circular close button must exist", overlay.findViewWithTag<View>("searchCloseBtn"))

            val input=descendants(overlay).filterIsInstance<EditText>().single { it.tag=="searchInput" }
            val results=descendants(overlay).first { it.tag=="searchResultsContainer" } as ViewGroup
            val empty=descendants(overlay).first { it.tag=="searchEmptyState" }
            val countHeader=descendants(overlay).filterIsInstance<TextView>().single { it.tag=="searchCountHeader" }
            assertEquals(4,results.childCount)
            assertEquals(View.GONE,empty.visibility)

            // Prefix match ("Camera") ranks ahead of substring match ("MyCam").
            input.setText("cam")
            assertEquals(2,results.childCount)
            assertTrue(countHeader.text.toString().contains("2"))
            val firstRowTitle=descendants(results.getChildAt(0)).filterIsInstance<TextView>().first().text.toString()
            assertEquals("Camera",firstRowTitle)

            // Non-matching query blooms empty state smoothly.
            input.setText("zzzzzz")
            assertEquals(View.GONE,results.visibility)
            assertEquals(View.VISIBLE,empty.visibility)

            // Synchronous dismiss via goHome() cleans up immediately and restores workspace alpha.
            assertTrue(home.goHome())
            assertNull(field("searchOverlay").get(home))
            assertEquals(1f,home.getChildAt(0).alpha,0.01f)
        }
    }
    @Test fun twoStageEmptySpaceLongPressAndLiquidGlassDoneExitBothStages() {
        fixture { home, _, _, traverse ->
            val tools = field("tools").get(home) as ViewGroup
            // Idle Home hides top-right "تعديل" and "OClock Home ⌄" buttons completely.
            assertEquals(View.GONE, tools.visibility)
            val allIdleLabels = descendants(home).filterIsInstance<TextView>().map { it.text.toString() }
            assertFalse(allIdleLabels.any { it.contains("OClock Home") })
            assertFalse(allIdleLabels.any { it.trim() == "تعديل" })

            // Stage 1: first long-press on empty space enters edit mode with Liquid Glass "تم".
            home.handleEmptySpaceLongPress(); traverse()
            assertTrue(field("editing").getBoolean(home))
            assertEquals(View.VISIBLE, tools.visibility)
            val stage1Done = tools.findViewWithTag<View>("homeEditDoneBtn")
            assertNotNull(stage1Done)
            assertTrue(stage1Done is SettingsGlassPill)
            assertNull(field("glassOverlay").get(home))

            // Stage 2: second long-press while editing opens the Home settings/edit panel.
            home.handleEmptySpaceLongPress(); traverse()
            val overlay = field("glassOverlay").get(home) as? View
            assertNotNull(overlay)
            assertTrue(field("editing").getBoolean(home))
            val stage2Done = overlay!!.findViewWithTag<View>("sheetDoneBtn")
            assertNotNull(stage2Done)
            assertTrue(stage2Done is SettingsGlassPill)

            // Tapping Liquid Glass "تم" inside Stage-2 panel closes panel AND exits Stage-1 edit mode.
            stage2Done.performClick(); traverse()
            assertNull(field("glassOverlay").get(home))
            assertFalse(field("editing").getBoolean(home))
            assertEquals(View.GONE, tools.visibility)

            // Re-entering Stage 1 and tapping top-right Liquid Glass "تم" exits edit mode cleanly.
            home.handleEmptySpaceLongPress(); traverse()
            assertTrue(field("editing").getBoolean(home))
            stage1Done.performClick(); traverse()
            assertFalse(field("editing").getBoolean(home))
            assertEquals(View.GONE, tools.visibility)
        }
    }
    @Test fun freeFormIconColorStudioUpdatesGlobalAndPerAppColorsLive() {
        fixture { home, controller, apps, traverse ->
            method("showAppearanceMenu").invoke(home); traverse()
            val overlay = field("glassOverlay").get(home) as View
            assertNotNull(overlay.findViewWithTag<View>("iconFreeColorStudio"))
            assertNotNull(overlay.findViewWithTag<View>("iconFreeColorPad"))
            assertNotNull(overlay.findViewWithTag<View>("iconFreeHueBar"))
            val glyphBtn = overlay.findViewWithTag<View>("iconGlyphColorBtn")
            val tileBtn = overlay.findViewWithTag<View>("iconTileColorBtn")
            val hexInput = overlay.findViewWithTag<EditText>("iconColorHexInput")
            val resetBtn = overlay.findViewWithTag<View>("iconColorResetBtn")
            assertNotNull(glyphBtn); assertNotNull(tileBtn); assertNotNull(hexInput); assertNotNull(resetBtn)

            hexInput.setText("#38BDF8")
            assertEquals(Color.parseColor("#38BDF8"), controller.iconGlyphColor)
            tileBtn.performClick()
            hexInput.setText("#0F172A")
            assertEquals(Color.parseColor("#0F172A"), controller.iconTileColor)
            assertTrue(controller.hasCustomIconColors())

            resetBtn.performClick()
            assertEquals(0, controller.iconGlyphColor)
            assertEquals(0, controller.iconTileColor)
            assertFalse(controller.hasCustomIconColors())

            // Per-app free color editor writes isolated override for one icon.
            val single = method("showSingleIconColorMenu", String::class.java, String::class.java)
            single.invoke(home, apps[0].key, apps[0].label); traverse()
            val singleOverlay = field("glassOverlay").get(home) as View
            singleOverlay.findViewWithTag<EditText>("iconColorHexInput").setText("#F43F5E")
            assertEquals(Color.parseColor("#F43F5E"), controller.appIconOverride(apps[0].key).glyphColor)
            assertEquals(0, controller.appIconOverride(apps[1].key).glyphColor)
        }
    }
    @Test fun folderLongPressDragOutAndExtractionWorkForTwoAndThreeAppFolders() {
        fixtureWithApps(listOf("A", "B", "C")) { home, controller, apps, traverse ->
            home.setActive(true)
            // 3-app folder: extracting A leaves B & C inside the folder cleanly.
            controller.layout.items.clear()
            val folder3 = HomeItem("f3", "folder", listOf(apps[0].key, apps[1].key, apps[2].key).joinToString("\n"), page = 0, cell = 0)
            controller.layout.items.add(folder3)
            controller.persist(); traverse()
            assertTrue(home.extractFolderAppToWorkspace("f3", apps[0].key, 0))
            val remaining3 = controller.layout.items.first { it.id == "f3" }.target.split('\n').filter { it.isNotBlank() }
            assertEquals(listOf(apps[1].key, apps[2].key), remaining3)
            assertTrue(controller.layout.items.any { it.kind == "app" && it.target == apps[0].key })

            // 2-app folder: continuous long-press drag outside panel extracts & dissolves 1-app leftover.
            method("showFolderContents", HomeItem::class.java).invoke(home, controller.layout.items.first { it.id == "f3" })
            traverse()
            val overlay = field("glassOverlay").get(home) as ViewGroup
            val cellB = descendants(overlay).first { it.tag == apps[1].key }
            assertTrue(cellB.performLongClick())
            assertNotNull(field("activeFolderItemDrag").get(home))
            // Floating drag ghost MUST be measured & laid out with non-zero dimensions (never 0x0 invisible!).
            val dragGhost = home.findViewWithTag<View>("folderDragGhost:${apps[1].key}")
            assertNotNull(dragGhost)
            assertTrue("folder drag ghost width must be > 0", dragGhost.width > 0)
            assertTrue("folder drag ghost height must be > 0", dragGhost.height > 0)
            val now = android.os.SystemClock.uptimeMillis()
            val moveOut = android.view.MotionEvent.obtain(now, now + 50, android.view.MotionEvent.ACTION_MOVE, 390f, 820f, 0)
            val dropOut = android.view.MotionEvent.obtain(now, now + 90, android.view.MotionEvent.ACTION_UP, 390f, 820f, 0)
            try {
                home.dispatchTouchEvent(moveOut)
                assertTrue(field("editing").getBoolean(home))
                // Re-layout while dragging must keep floating ghost visible & target cell ghost non-zero alpha.
                traverse()
                assertTrue("folder drag ghost must keep size after onLayout", dragGhost.width > 0 && dragGhost.height > 0)
                val targetGhost = descendants(home).firstOrNull { it.tag == apps[1].key && it !== cellB }
                assertNotNull("extracted app target slot should exist on workspace during drag", targetGhost)
                assertTrue("extracted target slot preview should be visible (>0 alpha)", (targetGhost?.alpha ?: 0f) > 0.1f)
                home.dispatchTouchEvent(dropOut)
            } finally {
                moveOut.recycle(); dropOut.recycle()
            }
            assertNull(field("activeFolderItemDrag").get(home))
            // Both B and C now exist on workspace as apps; single-item folder f3 dissolved cleanly.
            assertTrue(controller.layout.items.none { it.id == "f3" })
            assertTrue(controller.layout.items.any { it.kind == "app" && it.target == apps[1].key })
            assertTrue(controller.layout.items.any { it.kind == "app" && it.target == apps[2].key })
            // Drain scheduled reveal timeout so landed view is guaranteed visible (alpha == 1f).
            org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            traverse()
            val landedB = descendants(home).firstOrNull { it.tag == apps[1].key }
            assertNotNull("dropped app B view must be present on workspace", landedB)
            assertEquals("dropped app B must be fully opaque", 1f, landedB!!.alpha, 0.01f)
        }
    }
    @Test fun widgetRemovalSpawnsDissolveGhostAndCommitsImmediately() {
        fixture { home, controller, _, traverse ->
            home.setActive(true)
            val created = controller.addBuiltin("ayah", 0)!!
            traverse()
            home.animateRemoveItem(created)
            assertTrue(controller.layout.items.none { it.id == created.id })
            val ghost = home.findViewWithTag<View>("removeGhost:${created.id}")
            assertNotNull("remove dissolve ghost should animate above workspace", ghost)
            assertTrue("remove ghost must be measured & laid out (>0px)", ghost.width > 0 && ghost.height > 0)
        }
    }
    @Test fun photoWidgetUsesDirectGalleryPickerAndNeverDocumentsUiFirst() {
        fixture { _, controller, _, _ ->
            val intent = controller.buildGalleryPhotoIntent()
            assertNotEquals(
                "widget photo picker must not open DocumentsUI file manager",
                android.content.Intent.ACTION_OPEN_DOCUMENT,
                intent.action
            )
            assertTrue(
                "expected direct gallery ACTION_PICK or ACTION_PICK_IMAGES, got ${intent.action}",
                intent.action == android.content.Intent.ACTION_PICK ||
                    intent.action == android.provider.MediaStore.ACTION_PICK_IMAGES
            )
            assertEquals("image/*", intent.type)
        }
    }
    @Test fun externalWidgetFrameHasTransparentBackgroundAndSnapsInnerGlowToPillChild() {
        val ac = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val act = ac.get()
            val d = act.resources.displayMetrics.density
            val frame = ExternalWidgetGlassFrame(act)
            assertTrue("external widget wrapper must not paint opaque dark matte box", frame.willNotDraw())
            val fakeHost = FrameLayout(act)
            val pill = View(act).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xEEFFFFFF.toInt())
                    cornerRadius = 24f * d
                }
            }
            fakeHost.addView(pill, FrameLayout.LayoutParams((320f * d).toInt(), (48f * d).toInt(), Gravity.CENTER))
            frame.addView(fakeHost, FrameLayout.LayoutParams(-1, -1))
            frame.measure(
                View.MeasureSpec.makeMeasureSpec((360f * d).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec((76f * d).toInt(), View.MeasureSpec.EXACTLY)
            )
            frame.layout(0, 0, (360f * d).toInt(), (76f * d).toInt())
            val bounds = android.graphics.RectF()
            val radius = frame.resolveVisualBounds(bounds)
            assertEquals(48f * d, bounds.height(), 2f * d)
            assertEquals(24f * d, radius, 2f * d)
            val bmp = android.graphics.Bitmap.createBitmap(frame.width, frame.height, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                frame.draw(android.graphics.Canvas(bmp))
            } finally {
                bmp.recycle()
            }
            // Google Search bar natural span (280dp x 48dp) should default to 4x1 without preset buttons.
            assertEquals(4 to 1, LauncherController.computeNaturalWidgetSpan((280f * d).toInt(), (48f * d).toInt(), d))
            assertEquals(2 to 2, LauncherController.computeNaturalWidgetSpan((140f * d).toInt(), (130f * d).toInt(), d))
        } finally {
            ac.pause().stop().destroy()
        }
    }
    @Test fun newBuiltInWidgetsShowInGalleryRenderAcrossSizesAndPersistPhotoAndState() {
        fixture { home, controller, _, traverse ->
            method("showWidgetGallery").invoke(home); traverse()
            val overlay = field("glassOverlay").get(home) as View
            listOf("photo", "weekday", "ayah", "hadith", "dhikr", "hijri", "quote", "calendar", "clock", "battery", "year", "music").forEach { kind ->
                assertNotNull("gallery missing built-in widget $kind", overlay.findViewWithTag<View>("builtinGalleryCard:$kind"))
            }

            val ctx = home.context
            // Render each new widget cleanly across wide & compact sizes.
            val sampleBmp = android.graphics.Bitmap.createBitmap(400, 200, android.graphics.Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(60, 120, 200))
            }
            try {
                val photoItem = controller.addBuiltin("photo", 0)!!
                assertTrue(WidgetPhotoStore.saveBitmap(ctx, photoItem.id, sampleBmp))
                assertTrue(WidgetPhotoStore.hasPhoto(ctx, photoItem.id))
                val mat = android.graphics.Matrix()
                HomeWidgetsContent.computeCenterCropMatrix(400, 200, 160f, 320f, mat)
                val vals = FloatArray(9); mat.getValues(vals)
                assertEquals(vals[android.graphics.Matrix.MSCALE_X], vals[android.graphics.Matrix.MSCALE_Y], 0.001f)

                listOf("photo", "weekday", "ayah", "hadith", "dhikr", "hijri", "quote").forEach { kind ->
                    val v = HomeBuiltinView(ctx, kind, { "Song" to false }, if (kind == "photo") photoItem.id else "test_$kind")
                    listOf(160 to 160, 360 to 90, 360 to 180).forEach { (w, h) ->
                        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                        v.layout(0, 0, w, h)
                        val canvasBmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                        try { v.draw(android.graphics.Canvas(canvasBmp)) } finally { canvasBmp.recycle() }
                    }
                }

                // Interactive rotation & tasbih counter persistence
                val a0 = HomeWidgetsContent.currentAyah(ctx, "w_a", 0L)
                HomeWidgetsContent.advanceAyah(ctx, "w_a")
                assertNotEquals(a0, HomeWidgetsContent.currentAyah(ctx, "w_a", 0L))

                val h0 = HomeWidgetsContent.currentHadith(ctx, "w_h", 0L)
                HomeWidgetsContent.advanceHadith(ctx, "w_h")
                assertNotEquals(h0, HomeWidgetsContent.currentHadith(ctx, "w_h", 0L))

                assertEquals(1, HomeWidgetsContent.cycleWeekdayStyle(ctx, "w_d"))
                assertFalse(HomeWidgetsContent.tapDhikr(ctx, "w_z"))
                assertEquals(1, HomeWidgetsContent.currentDhikrState(ctx, "w_z").second)

                // Deleting photo widget cleans up private stored photo file.
                controller.remove(photoItem)
                assertFalse(WidgetPhotoStore.hasPhoto(ctx, photoItem.id))
                HomeWidgetsContent.clearWidgetState(ctx, "w_a")
                HomeWidgetsContent.clearWidgetState(ctx, "w_h")
                HomeWidgetsContent.clearWidgetState(ctx, "w_d")
                HomeWidgetsContent.clearWidgetState(ctx, "w_z")
            } finally {
                sampleBmp.recycle()
            }
        }
    }
    @Test fun editModeJigglesAppsWithPhaseDiversityAndResetsOnExit() {
        fixtureWithApps(listOf("One", "Two", "Three")) { home, controller, apps, traverse ->
            home.setActive(true)
            val app1 = HomeItem("j_app1", "app", apps[0].key, page = 0, cell = 0)
            val app2 = HomeItem("j_app2", "app", apps[1].key, page = 0, cell = 1)
            val wideWidget = HomeItem("j_wide", "ayah", "", page = 0, cell = 4, spanX = 4, spanY = 2)
            val dockApp = HomeItem("j_dock", "app", apps[2].key, page = -1, cell = 0)
            controller.layout.items.clear()
            controller.layout.items.addAll(listOf(app1, app2, wideWidget, dockApp))
            method("rebuild").invoke(home)
            traverse(); traverse()

            assertFalse("jiggle must stay idle outside edit mode", field("jiggleRunning").getBoolean(home))
            method("setEditing", Boolean::class.javaPrimitiveType!!).invoke(home, true)
            traverse()
            assertTrue("entering edit mode while active must start jiggle loop", field("jiggleRunning").getBoolean(home))

            home.applyJiggleFrame(0.35f)
            val items = descendants(home).associateBy { it.tag }
            val v1 = items["j_app1"]!!
            val v2 = items["j_app2"]!!
            val vWide = items["j_wide"]!!
            val vDock = items["j_dock"]!!
            assertTrue("1x1 app icons must rotate during jiggle", kotlin.math.abs(v1.rotation) > 0.05f || kotlin.math.abs(v2.rotation) > 0.05f)
            assertNotEquals("distinct icons should have distinct jiggle phases", v1.rotation, v2.rotation, 0.001f)
            assertTrue("dock icon should participate in edit jiggle", kotlin.math.abs(vDock.rotation) <= 2.3f)

            // Peak amplitude of wide 4x2 widget must be well below 1x1 app icon amplitude.
            var peakApp = 0f
            var peakWide = 0f
            for (step in 1..60) {
                val t = 0.2f + step * 0.01f
                peakApp = maxOf(peakApp, kotlin.math.abs(home.jiggleAngleFor(app1, t)))
                peakWide = maxOf(peakWide, kotlin.math.abs(home.jiggleAngleFor(wideWidget, t)))
            }
            assertTrue("1x1 icon peak should be ~2.25° (got $peakApp)", peakApp in 1.9f..2.35f)
            assertTrue("4x2 widget peak ($peakWide) must stay subtle below icon peak ($peakApp)", peakWide in 0.35f..0.75f && peakWide < peakApp * 0.4f)

            // Dragged item must stabilize at 0° while others keep wiggling.
            field("dragId").set(home, "j_app1")
            home.applyJiggleFrame(0.42f)
            assertEquals("dragged item must stop jiggling", 0f, v1.rotation, 0.0001f)
            field("dragId").set(home, null)

            // Opening settings sheet pauses jiggle; closing resumes if still editing.
            method("showHomeMenu").invoke(home)
            traverse()
            assertFalse("jiggle should pause while an overlay sheet is open", field("jiggleRunning").getBoolean(home))
            method("closeGlassSheet", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            traverse()
            assertTrue("jiggle should resume after closing overlay in edit mode", field("jiggleRunning").getBoolean(home))

            // Exiting edit mode stops loop and resets rotations to 0°.
            method("setEditing", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            traverse()
            assertFalse("exiting edit mode must stop jiggle loop", field("jiggleRunning").getBoolean(home))
            assertEquals(0f, v1.rotation, 0.0001f)
            assertEquals(0f, v2.rotation, 0.0001f)
            assertEquals(0f, vWide.rotation, 0.0001f)
            assertEquals(0f, vDock.rotation, 0.0001f)
        }
    }
    @Test fun longPressMenuExpandsAnchorTileAndSettlesBackInLockstep() {
        // Pure anchor scale + 3-phase sticky goo/metaball physics checks.
        assertEquals(1f, MenuDragPanel.computeAnchorScale(0f, closing = false, isWidget = false), 0.001f)
        assertEquals(1f, MenuDragPanel.computeAnchorScale(1f, closing = false, isWidget = false), 0.001f)
        val gEarly = MenuDragPanel.computeGooState(0.20f, closing = false, isWidget = false)
        val gMid = MenuDragPanel.computeGooState(0.46f, closing = false, isWidget = false)
        val gSnap = MenuDragPanel.computeGooState(MenuDragPanel.GOO_SNAP_PROGRESS + 0.01f, closing = false, isWidget = false)
        val gRecoil = MenuDragPanel.computeGooState(0.73f, closing = false, isWidget = false)
        val gRest = MenuDragPanel.computeGooState(1f, closing = false, isWidget = false)
        val gClose = MenuDragPanel.computeGooState(0.26f, closing = true, isWidget = false)
        val gWidget = MenuDragPanel.computeGooState(0.46f, closing = false, isWidget = true)

        assertTrue("adhered phase must build strong circular bottom bulge (got ${gMid.bulge})", gMid.bulge >= 0.90f)
        assertTrue("adhered phase must keep sticky liquid neck attached", gEarly.neck > 0.5f && gMid.neck > 0.2f)
        assertTrue("liquid waist must thin under tension as menu moves away (${gEarly.waist} -> ${gMid.waist})", gMid.waist < gEarly.waist)
        assertEquals("sticky neck must snap free past GOO_SNAP_PROGRESS", 0f, gSnap.neck, 0.001f)
        assertTrue("retracting droplet buds must appear right after snap (got ${gSnap.retract})", gSnap.retract > 0.7f)
        assertTrue("bulge must overshoot inward like rubber during elastic snap-back (got ${gRecoil.bulge})", gRecoil.bulge < -0.05f)
        assertEquals(0f, gRest.bulge, 0.001f)
        assertEquals(0f, gRest.neck, 0.001f)
        assertEquals(0f, gRest.retract, 0.001f)
        assertEquals(1f, gRest.anchorScale, 0.001f)
        assertTrue("closing must re-adhere icon bottom to catch returning menu", gClose.bulge > 0.25f && gClose.neck > 0.25f)
        assertTrue("widget distortion (${gWidget.bulge}) must be gentler than icon (${gMid.bulge})", gWidget.bulge < gMid.bulge * 0.5f)

        fixture { home, controller, _, traverse ->
            home.setActive(true)
            traverse()
            val item = controller.layout.items.first { it.id == "a" }
            val anchor = descendants(home).first { it.tag == "a" }
            method("showItemMenu", HomeItem::class.java).invoke(home, item)
            traverse()
            val overlay = field("glassOverlay").get(home) as FrameLayout
            val panel = overlay.getChildAt(0) as MenuDragPanel
            val bridge = overlay.findViewWithTag<MenuGooBridgeView>("menuGooBridge")
            assertNotNull("menu overlay must attach transient MenuGooBridgeView behind contract index 0", bridge)
            assertNotNull("menu panel must wire live onMorphProgress to anchor", panel.onMorphProgress)

            panel.applyMorphProgress(0.46f)
            assertTrue("anchor must stretch anisotropically toward menu (sy=${anchor.scaleY}, sx=${anchor.scaleX})", anchor.scaleY > anchor.scaleX && anchor.scaleY >= 1.22f)
            assertEquals("liquid bridge must be visible while adhered", View.VISIBLE, bridge.visibility)

            panel.applyMorphProgress(0.73f)
            assertTrue("rubber recoil must dip scaleY back below scaleX (sy=${anchor.scaleY}, sx=${anchor.scaleX})", anchor.scaleY < anchor.scaleX)

            panel.applyMorphProgress(1f)
            assertEquals("anchor scaleX must settle to 1.0x", 1f, anchor.scaleX, 0.002f)
            assertEquals("anchor scaleY must settle to 1.0x", 1f, anchor.scaleY, 0.002f)
            assertEquals(0f, anchor.translationY, 0.01f)
            assertEquals("liquid bridge must hide (GONE) at rest", View.GONE, bridge.visibility)

            // Hard dismiss mid-morph immediately resets anchor scale/translation.
            panel.applyMorphProgress(0.40f)
            assertTrue(anchor.scaleY > 1.15f)
            method("closeGlassSheet", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            assertEquals(1f, anchor.scaleX, 0.0001f)
            assertEquals(1f, anchor.scaleY, 0.0001f)
            assertEquals(0f, anchor.translationY, 0.0001f)
        }
    }
    @Test fun topBannerLiveRefractionRefreshesOnPageScrollAndReusesBuffer() {
        fixtureWithApps(listOf("A", "B", "C")) { home, controller, apps, traverse ->
            home.setActive(true)
            controller.layout.items.add(HomeItem("p1", "app", apps[2].key, page = 1, cell = 0))
            method("rebuild").invoke(home)
            traverse(); traverse()

            val snap1 = home.captureBannerLiveBackdrop()
            val snap2 = home.captureBannerLiveBackdrop()
            val snap3 = home.captureBannerLiveBackdrop()
            val snap4 = home.captureBannerLiveBackdrop()
            assertNotNull("live top-strip banner backdrop must render when laid out", snap1)
            assertNotNull("live double-buffer slot 1 must render when laid out", snap2)
            assertNotSame("double-buffer must alternate two Bitmaps to avoid RenderThread races", snap1, snap2)
            assertSame("live capture must reuse double-buffer slot 0 with zero allocation", snap1, snap3)
            assertSame("live capture must reuse double-buffer slot 1 with zero allocation", snap2, snap4)

            val banner = IosNotificationBannerView(
                context = home.context,
                backdrop = null,
                shell = home,
                snapshotProvider = { home.captureBannerBlurBackdrop() },
                liveSnapshotProvider = { home.captureBannerLiveBackdrop() }
            )
            var dirtyEvents = 0
            var settledEvents = 0
            home.onBannerBackdropDirty = { settled ->
                dirtyEvents++
                if (settled) settledEvents++
                banner.notifyBackdropChanged(forceImmediate = settled)
            }
            val item = LockNotification(
                id = "n1",
                packageName = "pkg.A",
                appName = "AppA",
                title = "مرحبا",
                text = "تجربة انكسار حي",
                timestampMs = System.currentTimeMillis()
            )
            banner.show(item, null)
            assertTrue(banner.isBannerVisible)
            val before = banner.liveBackdropRefreshCount

            // Force settled refresh (as triggered when flipping Home pages / opening sheets).
            home.onBannerBackdropDirty?.invoke(true)
            assertTrue("live backdrop refresh must run on page flip/settle", banner.liveBackdropRefreshCount > before)
            assertFalse("reused shared live bitmap slot 0 must NOT be recycled by banner card", snap1!!.isRecycled)
            assertFalse("reused shared live bitmap slot 1 must NOT be recycled by banner card", snap2!!.isRecycled)

            // Scrolling the workspace pager emits dirty events.
            val pager = field("pager").get(home) as HomeWorkspacePager
            pager.onScrolled()
            assertTrue("pager scroll must notify live banner refraction", dirtyEvents >= 2 && settledEvents >= 1)

            banner.dismiss(animated = false)
            home.releaseBannerBlurBuffers()
            assertTrue("releasing banner buffers when hidden must free slot 0 RAM", snap1.isRecycled)
            assertTrue("releasing banner buffers when hidden must free slot 1 RAM", snap2.isRecycled)
        }
    }
    @Test fun jiggleRotationDoesNotTriggerFalseHomeGlassFrameInvalidates() {
        fixtureWithApps(listOf("A", "B")) { home, controller, apps, traverse ->
            home.setActive(true)
            controller.layout.items.add(
                HomeItem("f1", "folder", apps.take(2).joinToString("\n") { it.key }, page = 0, cell = 3)
            )
            method("rebuild").invoke(home)
            traverse(); traverse()

            val folderWrapper = descendants(home).first { it.tag == "f1" }
            val glassFrame = descendants(folderWrapper).first { it is HomeGlassFrame } as HomeGlassFrame
            val perf = field("perf").get(home) as PerfMonitor
            val gxField = HomeGlassFrame::class.java.getDeclaredField("gx").apply { isAccessible = true }
            val gyField = HomeGlassFrame::class.java.getDeclaredField("gy").apply { isAccessible = true }
            val pendingField = HomeGlassFrame::class.java.getDeclaredField("pendingGlassRedraw").apply { isAccessible = true }
            val readTransformMethod = HomeGlassFrame::class.java.getDeclaredMethod("readTransform").apply { isAccessible = true }
            // Prime un-rotated transform BEFORE starting recording, then clear pending flag so every check evaluates transformChanged().
            readTransformMethod.invoke(glassFrame)
            pendingField.setBoolean(glassFrame, false)
            val gx0 = gxField.getFloat(glassFrame)
            val gy0 = gyField.getFloat(glassFrame)
            perf.startRecordingSession(source = "home", resetStats = true)

            // Simulate continuous ±2.25° edit-mode jiggle rotation — un-rotated shell bounds must stay identical.
            for (angle in floatArrayOf(2.25f, -2.25f, 1.8f, -1.5f, 0f)) {
                folderWrapper.rotation = angle
                glassFrame.invalidateIfMoved()
                assertEquals("rotation must not perturb HomeGlassFrame gx", gx0, gxField.getFloat(glassFrame), 0.01f)
                assertEquals("rotation must not perturb HomeGlassFrame gy", gy0, gyField.getFloat(glassFrame), 0.01f)
            }
            val json = org.json.JSONObject(perf.buildReportJson())
            val invalidates = json.getJSONObject("summary").getLong("totalGlassInvalidates")
            assertEquals("pure edit-mode rotation wobble must cause ZERO false glass invalidates", 0L, invalidates)
            perf.stopRecordingSession()
        }
    }
    @Test fun homePerfAnalyzerRecordsInteractionsDropsScenariosAndExportsJson() {
        fixture { home, _, _, traverse ->
            home.setActive(true)
            traverse()
            val perf = field("perf").get(home) as PerfMonitor
            val recChip = home.findViewWithTag<View>("homePerfRecChip")
            assertNotNull("recording status chip must exist inside LauncherHomeView", recChip)
            assertEquals("recording chip must stay GONE when idle", View.GONE, recChip.visibility)

            perf.start()
            perf.updateRefreshRate(120f)
            perf.startRecordingSession(source = "home", resetStats = true)
            // Closing lock-screen editor sampling must NOT interrupt an active Home recording session.
            perf.setEditorSampling(true)
            perf.setEditorSampling(false)
            assertTrue("active Home recording session must stay active after editor closes", perf.isSamplingActive && perf.isRecordingSession)

            home.updatePerfUi(perf.snapshot())
            assertEquals("recording chip must become VISIBLE while recording", View.VISIBLE, recChip.visibility)

            perf.setHomeContext(scene = "home_edit", page = 1, pageCount = 3, editing = true, jiggling = true, paging = true)
            perf.recordInteraction("pager_swipe_start", "from=0,edit=true", 540f, 900f)
            // Feed deterministic frame timestamps: smooth 8.3ms frame, then severe 42.0ms drop with glass invalidates.
            val t0 = 1_000_000_000L
            perf.doFrame(t0)
            perf.doFrame(t0 + 8_300_000L)
            perf.noteGlassInvalidate()
            perf.noteGlassInvalidate()
            perf.recordWork("home.jiggleFrame", 3.4)
            perf.doFrame(t0 + 8_300_000L + 42_000_000L)

            val root = org.json.JSONObject(perf.buildReportJson())
            assertEquals("oclock.liquidglass.perf.v1", root.getString("schema"))
            assertEquals(2, root.getInt("schemaVersion"))
            assertEquals(120.0, root.getDouble("refreshRateHz"), 0.1)
            assertTrue(root.has("frameHistogram"))
            val drops = root.getJSONArray("frameDrops")
            assertEquals("expected 1 recorded 42ms frame drop", 1, drops.length())
            val d0 = drops.getJSONObject(0)
            assertEquals("home_edit_jiggle_scroll", d0.getString("scenario"))
            assertEquals(42.0, d0.getDouble("dtMs"), 0.2)
            assertEquals(2, d0.getInt("glassInvalidates"))
            assertTrue(d0.getString("lastAction").contains("pager_swipe_start"))
            assertEquals(3.4, d0.getJSONObject("frameWorkMs").getDouble("home.jiggleFrame"), 0.1)

            val scens = root.getJSONArray("scenarioBreakdown")
            assertTrue("scenarioBreakdown must report home_edit_jiggle_scroll", (0 until scens.length()).any {
                scens.getJSONObject(it).getString("scenario") == "home_edit_jiggle_scroll"
            })
            assertTrue("interactions must contain session_start and pager_swipe_start", root.getJSONArray("interactions").length() >= 2)

            // Open the in-launcher analyzer sheet and verify all control pills exist.
            home.showPerfAnalyzerMenu()
            traverse()
            val overlay = field("glassOverlay").get(home) as FrameLayout
            assertNotNull(overlay.findViewWithTag<View>("homePerfToggleBtn"))
            assertNotNull(overlay.findViewWithTag<View>("homePerfSaveBtn"))
            assertNotNull(overlay.findViewWithTag<View>("homePerfShareBtn"))
            assertNotNull(overlay.findViewWithTag<View>("homePerfResetBtn"))

            perf.stopRecordingSession()
            home.updatePerfUi(perf.snapshot())
            assertFalse("sampling must return to zero-overhead idle once recording stops", perf.isSamplingActive)
            assertEquals("recording chip must hide when recording stops", View.GONE, recChip.visibility)
        }
    }
    @Test fun perfMonitorStaysIdleUntilSamplingActivated() {
        val ac = Robolectric.buildActivity(Activity::class.java).setup()
        val perf = PerfMonitor(ac.get())
        try {
            perf.start()
            assertFalse("PerfMonitor must stay idle by default for zero background CPU drain", perf.isSamplingActive)
            perf.setSamplingActive(true)
            assertTrue("PerfMonitor activates sampling when diagnostics/editor opens", perf.isSamplingActive)
            perf.recordWork("testWork", 1.5)
            perf.setSamplingActive(false)
            assertFalse("PerfMonitor stops sampling again when editor closes", perf.isSamplingActive)
        } finally {
            perf.shutdown()
            ac.pause().stop().destroy()
        }
    }
    @Test fun homeSettingsSheetReusesGlassCardAcrossForwardAndBackNavigation() {
        fixture { home, _, _, traverse ->
            home.setActive(true)
            traverse()
            method("showHomeMenu").invoke(home)
            traverse()
            val rootOverlay = field("glassOverlay").get(home) as FrameLayout
            val rootSheet = rootOverlay.getChildAt(0) as SettingsGlassSheetCard

            // Navigate forward to Appearance -> same overlay & SettingsGlassSheetCard instance reused!
            method("showAppearanceMenu").invoke(home)
            traverse()
            assertSame("forward navigation must reuse the active sheet overlay", rootOverlay, field("glassOverlay").get(home))
            assertSame("forward navigation must reuse the same SettingsGlassSheetCard", rootSheet, rootOverlay.getChildAt(0))
            val backPill = descendants(rootOverlay).filterIsInstance<SettingsGlassPill>().first { it.tv.text.toString() == "رجوع" }
            assertEquals("back pill must become visible on sub-page", View.VISIBLE, (backPill.parent as View).visibility)

            // Navigate forward again to OClock widget gallery -> still reused.
            method("showWidgetGallery").invoke(home)
            traverse()
            assertSame(rootOverlay, field("glassOverlay").get(home))
            assertSame(rootSheet, rootOverlay.getChildAt(0))

            // Navigate to external AppWidget gallery -> press Back -> returns to widget gallery in-place.
            method("showProviderGallery").invoke(home)
            traverse()
            assertSame(rootSheet, rootOverlay.getChildAt(0))
            backPill.performClick()
            traverse()
            assertSame(rootSheet, rootOverlay.getChildAt(0))
            assertTrue(descendants(rootOverlay).filterIsInstance<TextView>().any { it.text.toString() == "ويدجت OClock" })

            // Press Back again -> returns to root home settings and hides back pill.
            backPill.performClick()
            traverse()
            assertSame(rootSheet, rootOverlay.getChildAt(0))
            assertEquals("back pill must hide on root home settings sheet", View.GONE, (backPill.parent as View).visibility)
            assertTrue(descendants(rootOverlay).filterIsInstance<TextView>().any { it.text.toString() == "إعدادات الشاشة الرئيسية" })

            // Closing clears activeSettingsSheet cleanly.
            method("closeGlassSheet", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            assertNull(field("activeSettingsSheet").get(home))
        }
    }

    @Test
    fun v181_settingsGlassRefractionTracksScrollAndTranslationWithoutStaleCache() {
        fixture { home, _, _, traverse ->
            method("showHomeMenu").invoke(home)
            traverse()
            val overlay = field("glassOverlay").get(home) as FrameLayout
            val sheet = overlay.getChildAt(0) as SettingsGlassSheetCard
            sheet.animate().cancel()
            sheet.scaleX = 1f; sheet.scaleY = 1f; sheet.alpha = 1f; sheet.translationY = 0f
            assertEquals("settings sheet must stay unfrozen for live refraction", View.LAYER_TYPE_NONE, sheet.layerType)

            val cards = descendants(overlay).filterIsInstance<SettingsGlassSectionCard>()
            assertTrue("expected settings section cards", cards.size >= 2)
            val card = cards.first()
            val committed = FloatArray(2)
            card.originTracker.readAndCommitForDraw(committed)
            val yBefore = committed[1]
            assertFalse("settled card should not request redundant redraw", card.syncLiveRefraction())

            // Dragging the sheet vertically moves the card's live sub-pixel origin and triggers immediate invalidation.
            sheet.translationY = 48.5f
            assertTrue("sheet translation must invalidate live glass refraction", card.syncLiveRefraction())
            val afterDrag = FloatArray(2)
            card.originTracker.readAndCommitForDraw(afterDrag)
            assertEquals(yBefore + 48.5f, afterDrag[1], 0.5f)
            assertFalse("re-checking after commit should stay idle", card.syncLiveRefraction())

            // Scrolling inside a ScrollView updates relative origin on the scrolled frame.
            val scroll = descendants(overlay).filterIsInstance<android.widget.ScrollView>().firstOrNull()
            if (scroll != null && scroll.childCount > 0) {
                val maxScroll = (scroll.getChildAt(0).height - scroll.height).coerceAtLeast(0)
                val step = minOf(24, maxScroll)
                if (step > 0) {
                    scroll.scrollTo(0, step)
                    val actualSy = scroll.scrollY
                    assertTrue("scroll offset change must invalidate visible section card", card.syncLiveRefraction())
                    val afterScroll = FloatArray(2)
                    card.originTracker.readAndCommitForDraw(afterScroll)
                    assertEquals(yBefore + 48.5f - actualSy.toFloat(), afterScroll[1], 0.5f)
                }
            }
        }
    }

    @Test
    fun v181_workspacePagesDisableOverlappingRenderingAndShareDeleteBadge() {
        fixture { home, _, _, traverse ->
            traverse()
            val pager = field("pager").get(home) as HomeWorkspacePager
            assertTrue(pager.childCount >= 1)
            for (i in 0 until pager.childCount) {
                assertFalse(
                    "page $i must disable overlapping rendering to avoid full-screen saveLayerAlpha during alpha fade",
                    pager.getChildAt(i).hasOverlappingRendering()
                )
            }
            val b1 = HomeEditItemView.sharedDeleteBadge(2f)
            val b2 = HomeEditItemView.sharedDeleteBadge(2f)
            assertSame("delete badge bitmap must be reused across all tiles at matching density", b1, b2)
            assertTrue(b1.width > 0 && b1.height > 0)

            // Live banner snapshot stays compact (<= 256px max side) and double-buffered.
            val s1 = home.captureBannerLiveBackdrop()
            val s2 = home.captureBannerLiveBackdrop()
            val s3 = home.captureBannerLiveBackdrop()
            assertNotNull(s1)
            assertNotNull(s2)
            assertTrue("live banner width/height should stay <= 256px", maxOf(s1!!.width, s1.height) <= 256)
            assertSame("double-buffer slot 0 reused", s1, s3)
            assertTrue("alternating live buffer slots must be distinct", s1 !== s2)

            // Interrupting a mid-flight snap with a tap without crossing slop must never strand isMoving=true.
            pager.addView(FrameLayout(home.context))
            traverse()
            pager.showPage(1, animated = true)
            assertTrue(pager.isMoving)
            val now = android.os.SystemClock.uptimeMillis()
            val down = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, 120f, 200f, 0)
            val up = android.view.MotionEvent.obtain(now, now + 40, android.view.MotionEvent.ACTION_UP, 121f, 200f, 0)
            pager.onInterceptTouchEvent(down)
            pager.onInterceptTouchEvent(up)
            down.recycle(); up.recycle()
            pager.advanceSnapForTest(2.5f)
            assertFalse("pager must settle cleanly after tap interrupts snap", pager.isMoving)
        }
    }

    @Test
    fun v182_homeBannerUsesLockScreenGlassWithoutSoftwareSnapshotCaptures() {
        fixture { home, _, _, traverse ->
            traverse()
            val backdrop = LiquidGlassShaders.BackdropState()
            var staticCaptures = 0
            var liveCaptures = 0
            val banner = IosNotificationBannerView(
                context = home.context,
                backdrop = backdrop,
                shell = home,
                snapshotProvider = { staticCaptures++; home.captureBannerBlurBackdrop() },
                liveSnapshotProvider = { liveCaptures++; home.captureBannerLiveBackdrop() }
            )
            assertTrue("in-app banner with BackdropState must default to crisp lock-screen glass", banner.useLockScreenGlass)
            val lockBg = Color.argb(34, 22, 26, 36)
            banner.applyLockScreenTheme(Color.WHITE, Color.argb(210, 255, 255, 255), lockBg)
            assertEquals(lockBg, banner.card.lockScreenGlassBg)

            val item = LockNotification(
                id = "n-lock-glass",
                packageName = "org.telegram.messenger",
                appName = "Telegram",
                title = "اختبار",
                text = "زجاج شاشة القفل النقي",
                timestampMs = System.currentTimeMillis()
            )
            banner.show(item, null)
            assertTrue(banner.isBannerVisible)
            banner.notifyBackdropChanged(forceImmediate = false)
            banner.notifyBackdropChanged(forceImmediate = true)
            banner.refreshGlass()
            assertEquals("lock-screen glass mode must never invoke software snapshotProvider", 0, staticCaptures)
            assertEquals("lock-screen glass mode must never invoke software liveSnapshotProvider", 0, liveCaptures)

            // Switching to dark theme ink updates adaptive polarity from lock-screen theme.
            banner.applyLockScreenTheme(Color.BLACK, Color.argb(180, 0, 0, 0), Color.argb(42, 255, 255, 255))
            if (IosNotificationBannerPolicy.isLightGlass(home.context)) {
                assertTrue("dark lock-screen ink should propagate to light Liquid Glass banner", banner.card.isUsingDarkInk)
            }
            banner.dismiss(animated = false)
        }
    }

    @Test
    fun v183_denseEditModeUsesFlattenedAppSpritesOffscreenCullingAndRotationSafeReflow() {
        val names = (1..48).map { "App$it" }
        fixtureWithApps(names) { home, controller, apps, traverse ->
            home.setActive(true)
            controller.layout.items.clear()
            for (p in 0..2) {
                for (c in 0 until 16) {
                    val idx = p * 16 + c
                    controller.layout.items.add(
                        HomeItem("dense_$idx", "app", apps[idx].key, page = p, cell = c)
                    )
                }
            }
            method("rebuild").invoke(home)
            traverse(); traverse()

            val pager = field("pager").get(home) as HomeWorkspacePager
            assertEquals(3, pager.childCount)
            assertEquals("active page 0 must be VISIBLE", View.VISIBLE, pager.getChildAt(0).visibility)
            assertEquals("off-screen page 1 must be INVISIBLE at rest", View.INVISIBLE, pager.getChildAt(1).visibility)
            assertEquals("off-screen page 2 must be INVISIBLE at rest", View.INVISIBLE, pager.getChildAt(2).visibility)

            // App tiles disable overlapping rendering & share a single matte plate bitmap.
            val page0 = pager.getChildAt(0) as ViewGroup
            val firstTile = page0.getChildAt(0) as HomeEditItemView
            assertFalse("1x1 app tile must disable overlapping rendering for zero saveLayerAlpha swipe FBOs", firstTile.hasOverlappingRendering())
            val plateA = HomeSurfaceFrame.sharedMattePlate(128, 128, 28f, 0)
            val plateB = HomeSurfaceFrame.sharedMattePlate(128, 128, 28f, 0)
            assertNotNull(plateA)
            assertSame("identical dark matte icon plates must be shared across all apps", plateA, plateB)

            // Flattened 1:1 app sprite caches cleanly and invalidates on style/tint updates.
            HomeEditItemView.clearAppSpriteCache()
            val s1 = firstTile.bakeAppSpriteForTest()
            val s2 = firstTile.bakeAppSpriteForTest()
            assertNotNull(s1)
            assertSame("repeat sprite lookup must hit cache", s1, s2)
            assertTrue("sprite must include shadow bleed padding around view bounds", s1!!.width > firstTile.width && s1.height > firstTile.height)
            firstTile.invalidateAppSprite()
            val s3 = firstTile.bakeAppSpriteForTest()
            assertNotNull(s3)
            assertTrue("invalidateAppSprite must drop stale bitmap", s3 !== s1)

            // Entering edit mode starts jiggle on page 0 and lazily syncs off-screen pages when scrolled into view.
            method("setEditing", Boolean::class.javaPrimitiveType!!).invoke(home, true)
            traverse()
            home.applyJiggleFrame(0.35f)
            assertNotNull("applyJiggleFrame should cache JiggleEntry directly on tile", firstTile.jiggleEntryRef)
            val renderedField = pager.getChildAt(0)::class.java.getDeclaredField("renderedEditing").apply { isAccessible = true }
            assertTrue("visible page 0 edit badge state synced immediately", renderedField.getBoolean(pager.getChildAt(0)))
            assertFalse("hidden off-screen page 1 must defer edit badge invalidation until scrolled into view", renderedField.getBoolean(pager.getChildAt(1)))

            // Scrolling onto page 1 flips page 1 VISIBLE and syncs its edit badge state lazily.
            pager.showPage(1, animated = false)
            assertEquals(View.VISIBLE, pager.getChildAt(1).visibility)
            assertEquals(View.INVISIBLE, pager.getChildAt(0).visibility)
            assertTrue("page 1 edit badge state must sync lazily on becoming visible", renderedField.getBoolean(pager.getChildAt(1)))

            // Un-rotated FLIP reflow bounds ignore ±2.25° jiggle rotation so stationary icons stay idle.
            val stationary = (pager.getChildAt(1) as ViewGroup).getChildAt(0)
            val motion = HomeReflowMotion()
            stationary.rotation = 2.25f
            motion.capture(listOf(stationary))
            stationary.rotation = -2.25f
            motion.afterLayout()
            assertFalse("pure jiggle rotation wobble must not trigger false neighbor reflow springs", motion.isRunning)
            motion.finish()

            // Exiting edit mode cleanly resets rotations.
            method("setEditing", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            traverse()
            assertEquals(0f, stationary.rotation, 0.0001f)
            HomeEditItemView.clearAppSpriteCache()
        }
    }

    @Test fun v184_fastInnerLightBorderScanBitmaskReflowAndBannerLiveSceneHooks() {
        // 1) Border-scanned HomeInnerLight.bitmap matches sampledAlpha across corners, edges & zero interior.
        val bmp = HomeInnerLight.bitmap(96, 64, 18f, 2f)!!
        for (y in 0 until 64) {
            for (x in 0 until 96) {
                val expected = HomeInnerLight.sampledAlpha(x + 0.5f, y + 0.5f, 96f, 64f, 18f, 2f)
                val actual = Color.alpha(bmp.getPixel(x, y))
                assertEquals("HomeInnerLight pixel mismatch at ($x,$y)", expected, actual)
            }
        }
        assertEquals("center must stay completely transparent", 0, Color.alpha(bmp.getPixel(48, 32)))

        // 2) 24-bit bitmask HomeEditSession.reflow preserves off-page items and rehomes same-page neighbors.
        val items = mutableListOf(
            HomeItem("w", "clock", page = 0, cell = 0, spanX = 2, spanY = 2),
            HomeItem("n1", "app", "pkg.n1/Main", page = 0, cell = 2, spanX = 1, spanY = 1),
            HomeItem("n2", "app", "pkg.n2/Main", page = 0, cell = 6, spanX = 1, spanY = 1),
            HomeItem("n3", "weather", page = 0, cell = 8, spanX = 2, spanY = 2)
        )
        for (p in 1..5) for (c in 0 until 20) {
            items.add(HomeItem("p${p}_$c", "app", "pkg.x/Main", page = p, cell = c))
        }
        val reflowed = HomeEditSession.reflow(items, "w", 0, 0, 4, 2)
        assertNotNull("bitmask reflow must fit 4x2 widget by rehoming displaced neighbors", reflowed)
        assertEquals("all off-page + on-page items must be retained", items.size, reflowed!!.size)
        val wNew = reflowed.first { it.id == "w" }
        assertEquals(4, wNew.spanX); assertEquals(2, wNew.spanY)
        val page0 = reflowed.filter { it.page == 0 }
        val occupied = HashSet<Int>()
        for (it in page0) {
            val col = it.cell % 4; val row = it.cell / 4
            assertTrue(col + it.spanX <= 4 && row + it.spanY <= 6)
            for (dy in 0 until it.spanY) for (dx in 0 until it.spanX) {
                assertTrue("no overlap on page 0", occupied.add((row + dy) * 4 + (col + dx)))
            }
        }
        assertNull("dock 2x2 reflow must remain rejected", HomeEditSession.reflow(items, "w", -1, 0, 2, 2))

        // 3) ExternalWidgetGlassFrame retains white inner glow while caching bounds across draws.
        fixture { home, _, _, _ ->
            val activity = home.context as Activity
            val root = home.parent as FrameLayout
            val extFrame = ExternalWidgetGlassFrame(activity)
            val pill = View(activity).apply {
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 30f; setColor(Color.DKGRAY) }
            }
            val host = FrameLayout(activity).apply { addView(pill, FrameLayout.LayoutParams(240, 60)) }
            extFrame.addView(host, FrameLayout.LayoutParams(260, 80))
            extFrame.measure(View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
            extFrame.layout(0, 0, 260, 80)
            val outBmp = Bitmap.createBitmap(260, 80, Bitmap.Config.ARGB_8888)
            val c = Canvas(outBmp)
            extFrame.draw(c)
            extFrame.draw(c)
            val boundsDirtyField = ExternalWidgetGlassFrame::class.java.getDeclaredField("boundsDirty").apply { isAccessible = true }
            assertFalse("ExternalWidgetGlassFrame should cache resolved bounds after first draw", boundsDirtyField.getBoolean(extFrame))
            outBmp.recycle()

            // 4) IosNotificationBannerView tracks live GPU scene node and deduplicates dirty signals with 0 software captures.
            val bd = LiquidGlassShaders.BackdropState()
            var staticCaptures = 0; var liveCaptures = 0
            val banner = IosNotificationBannerView(
                context = activity, backdrop = bd, shell = root,
                snapshotProvider = { staticCaptures++; home.captureBannerBlurBackdrop() },
                liveSnapshotProvider = { liveCaptures++; home.captureBannerLiveBackdrop() }
            )
            root.addView(banner, FrameLayout.LayoutParams(400, FrameLayout.LayoutParams.WRAP_CONTENT))
            val notif = LockNotification(
                id = "v184-1",
                packageName = "com.demo.chat",
                appName = "Chat",
                title = "مرحباً",
                text = "اختبار الانكسار الحي",
                timestampMs = 1000L
            )
            banner.show(notif, null)
            banner.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(860, View.MeasureSpec.AT_MOST))
            banner.layout(0, 0, 400, banner.measuredHeight)
            val cardChild = banner.getChildAt(0)
            cardChild.alpha = 1f
            cardChild.scaleX = 1f
            cardChild.scaleY = 1f
            assertFalse(banner.hasLiveSceneNode())
            banner.setLiveSceneNode(Any(), 400, 860)
            assertTrue(banner.hasLiveSceneNode())
            // noteLiveSceneDirty marks dirty once; drawing clears pending dirty flag with zero software captures.
            banner.noteLiveSceneDirty()
            assertTrue("noteLiveSceneDirty must schedule one banner redraw", banner.isLiveSceneRefreshPending())
            banner.noteLiveSceneDirty()
            assertTrue(banner.isLiveSceneRefreshPending())
            val drawBmp = Bitmap.createBitmap(400, cardChild.height.coerceAtLeast(16), Bitmap.Config.ARGB_8888)
            cardChild.draw(Canvas(drawBmp))
            assertFalse("draw must clear pending live scene dirty flag", banner.isLiveSceneRefreshPending())
            val band = FloatArray(2)
            assertTrue("visible banner must report vertical screen band for overlap filtering", banner.getCardScreenBandY(band))
            assertTrue("band bottom must exceed band top", band[1] > band[0])
            banner.dismiss(animated = false)
            assertFalse("dismiss must clear live scene node reference", banner.hasLiveSceneNode())
            assertEquals(0, staticCaptures)
            assertEquals(0, liveCaptures)
            drawBmp.recycle()
        }
    }
    @Test fun v185_appIconRefreshPreservesSpriteCacheAndTrimMemoryClearsIt() {
        fixture { home, controller, apps, traverse ->
            home.setActive(true)
            traverse()
            val pager = field("pager").get(home) as HomeWorkspacePager
            val page0 = pager.getChildAt(0) as ViewGroup
            val editTile = (0 until page0.childCount).map { page0.getChildAt(it) }
                .filterIsInstance<HomeEditItemView>()
                .first()
            editTile.prebakeAppSpriteIfNeeded()
            val before = editTile.cachedAppSpriteIfReady()
            assertNotNull("prebakeAppSpriteIfNeeded must populate the 1:1 sprite cache", before)
            assertFalse("second prebake call must be a no-op once cached", editTile.prebakeAppSpriteIfNeeded())

            // Re-running refreshAppIcons with unchanged drawables/labels/styles must NOT wipe the sprite cache.
            method("refreshAppIcons").invoke(home)
            val afterSame = editTile.cachedAppSpriteIfReady()
            assertSame("unchanged refreshAppIcons must preserve cached app sprite instance", before, afterSame)

            // Changing the resolved label MUST invalidate the cached sprite so visuals stay exact.
            val renamed = apps.mapIndexed { i, a ->
                if (i == 0) LaunchableApp(a.component, "RenamedA", a.colorIcon) else a
            }
            LauncherController::class.java.getDeclaredField("apps").apply { isAccessible = true }.set(controller, renamed)
            method("refreshAppIcons").invoke(home)
            assertNull("label change must invalidate cached app sprite", editTile.cachedAppSpriteIfReady())

            // Re-bake and verify aggressive trimMemoryCaches releases cached bitmaps cleanly.
            editTile.prebakeAppSpriteIfNeeded()
            assertNotNull(editTile.cachedAppSpriteIfReady())
            home.trimMemoryCaches(aggressive = true)
            assertNull("aggressive trimMemoryCaches must evict app sprite cache", editTile.cachedAppSpriteIfReady())
        }
    }
    @Test fun v185_glyphFilterCacheReusesInstanceForIdenticalStyles() {
        val tinted = ResolvedIconStyle(glyphColor = Color.CYAN, tileColor = Color.DKGRAY, useMatteTile = true, useMonochromeGlyph = false)
        val mono = ResolvedIconStyle(glyphColor = Color.WHITE, tileColor = Color.BLACK, useMatteTile = true, useMonochromeGlyph = true)
        val none = ResolvedIconStyle(glyphColor = 0, tileColor = 0, useMatteTile = false, useMonochromeGlyph = false)
        assertNull(HomeIconTint.glyphFilterFor(none))
        assertSame(HomeIconTint.glyphFilterFor(tinted), HomeIconTint.glyphFilterFor(tinted))
        assertSame(HomeIconTint.glyphFilterFor(mono), HomeIconTint.glyphFilterFor(mono))
        assertNotSame(HomeIconTint.glyphFilterFor(tinted), HomeIconTint.glyphFilterFor(mono))
    }
    @Test fun v185_menuDragPanelReleaseBackdropRecyclesBitmap() {
        val ac = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val ctx = ac.get()
            val panel = MenuDragPanel(ctx)
            val snap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            val snapField = MenuDragPanel::class.java.getDeclaredField("snapBitmap").apply { isAccessible = true }
            snapField.set(panel, snap)
            assertFalse(snap.isRecycled)
            panel.releaseBackdrop()
            assertTrue("releaseBackdrop must recycle transient menu snapshot bitmap", snap.isRecycled)
            assertNull("releaseBackdrop must clear snapBitmap reference", snapField.get(panel))
            // Idempotent second call must not throw.
            panel.releaseBackdrop()
        } finally {
            ac.pause().stop().destroy()
        }
    }
    @Test fun v185_bannerSceneGenerationAndSettingsTrackerPreDrawDedup() {
        val ac = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val ctx = ac.get()
            val root = FrameLayout(ctx)
            ac.get().setContentView(root)
            val backdrop = LiquidGlassShaders.BackdropState()
            val banner = IosNotificationBannerView(ctx, backdrop, root)
            banner.setLiveSceneNode(Any(), 400, 860)
            banner.setLiveSceneGeneration(7)
            val cardField = IosNotificationBannerView::class.java.getDeclaredField("card").apply { isAccessible = true }
            val card = cardField.get(banner) as IosNotificationBannerCard
            assertEquals(7, card.liveSceneGen)
            banner.clearLiveSceneNode()
            assertEquals(0, card.liveSceneGen)
            assertFalse(banner.hasLiveSceneNode())

            // Direct syncIfMoved() always runs; same-frame preDraw duplicate is coalesced.
            val pill = View(ctx)
            root.addView(pill, FrameLayout.LayoutParams(100, 40))
            root.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(860, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 400, 860)
            val tracker = SettingsGlassOriginTracker(pill, backdrop, root)
            tracker.readAndCommitForDraw(FloatArray(2))
            assertFalse("unmoved preDraw check must return false", tracker.syncIfMoved(fromPreDraw = true))
            pill.translationY = 12f
            assertFalse("duplicate same-frame preDraw check must be skipped", tracker.syncIfMoved(fromPreDraw = true))
            assertTrue("explicit syncIfMoved must immediately detect movement", tracker.syncIfMoved(fromPreDraw = false))
        } finally {
            ac.pause().stop().destroy()
        }
    }
    @Test fun v185_pagerSettleFiresCallbacksWithoutDuplicateInvocation() {
        val ac = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val ctx = ac.get()
            val pager = HomeWorkspacePager(ctx) {}
            repeat(2) { pager.addView(FrameLayout(ctx)) }
            pager.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            pager.layout(0, 0, 400, 800)
            var scrolls = 0
            var settles = 0
            pager.onScrolled = { scrolls++ }
            pager.onSettled = { settles++ }
            pager.scrollTo(399, 0)
            var movingDuringScroll = true
            pager.onScrolled = { scrolls++; movingDuringScroll = pager.isMoving }
            pager.onSettled = { settles++ }
            pager.showPage(1, animated = true)
            val springF = HomeWorkspacePager::class.java.getDeclaredField("activeSpring").apply { isAccessible = true }
            val spring = springF.get(pager)!!
            spring.javaClass.getDeclaredMethod("adopt", Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(spring, 399.6f, 0f)
            spring.javaClass.getDeclaredMethod("retarget", Float::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(spring, 400f)
            val integrateM = HomeWorkspacePager::class.java.getDeclaredMethod("integrateSnap", Float::class.javaPrimitiveType)
                .apply { isAccessible = true }
            scrolls = 0; settles = 0
            assertEquals(true, integrateM.invoke(pager, 0.001f))
            assertEquals("pager settle must land on exact target page x", 400, pager.scrollX)
            assertEquals("pager settle must fire onScrolled only once when scrollX changes", 1, scrolls)
            assertEquals("pager settle must fire onSettled exactly once", 1, settles)
            assertFalse("isMoving must already be false during settle onScrolled", movingDuringScroll)
            assertFalse("isMoving must already be false after settle", pager.isMoving)
        } finally {
            ac.pause().stop().destroy()
        }
    }
    @Test
    fun v186_unlockRevealHandoffPreventsSnapAndDockDoubleScale() {
        fixture { home, controller, apps, traverse ->
            controller.layout.items.add(HomeItem("p1", "app", apps[0].key, page = 1, cell = 0))
            controller.layout.items.add(HomeItem("d0", "app", apps[1].key, page = -1, cell = 0))
            field("lastLayout").set(home, null)
            method("rebuild").invoke(home)
            traverse()

            val pager = field("pager").get(home) as HomeWorkspacePager
            val dock = field("dock").get(home) as ViewGroup
            val page0 = pager.getChildAt(0) as ViewGroup
            val page1 = pager.getChildAt(1) as ViewGroup
            val p0Tile = page0.getChildAt(0)
            val p1Tile = page1.getChildAt(0)
            val dockChild = dock.getChildAt(0)

            home.setActive(true)
            home.revealFromUnlock()
            home.setUnlockReveal(0.6f, 0.6f, 200f, 760f)
            assertTrue("visible page tile should scale during reveal", p0Tile.scaleX < 0.99f)
            assertEquals("visible tile pivotX must be centered", p0Tile.width * 0.5f, p0Tile.pivotX, 0.5f)
            assertEquals("visible tile pivotY must be centered", p0Tile.height * 0.5f, p0Tile.pivotY, 0.5f)
            assertTrue("dock container should scale during reveal", dock.scaleX < 0.99f)
            assertEquals("dock child must NOT double-scale inside scaled dock", 1f, dockChild.scaleX, 0.001f)
            assertEquals("dock child alpha must stay at 1.0 inside faded dock", 1f, dockChild.alpha, 0.001f)
            assertEquals("off-screen page tile must remain untouched at rest", 1f, p1Tile.scaleX, 0.001f)

            // UnlockTransitionDriver emits progress=1f before onSettled(true) calls playEntrance():
            // items must hold the smooth preview endpoint (~0.97) instead of snapping to 1.00.
            home.setUnlockReveal(1f, 1f, 200f, 760f)
            assertTrue("setUnlockReveal(1f,1f) must defer rest snap until playEntrance()", p0Tile.scaleX < 0.99f)
            assertTrue("dock must hold preview scale before playEntrance()", dock.scaleX < 0.99f)

            home.playEntrance(200f, 760f)
            assertTrue("playEntrance must smoothly drive from preview scale to 1.0", field("entranceRunning").getBoolean(home))
            home.cancelEntrance()
            assertEquals("cancelEntrance restores rest scale", 1f, p0Tile.scaleX, 0.001f)
            assertEquals("cancelEntrance restores rest dock scale", 1f, dock.scaleX, 0.001f)
            assertEquals("bake limit restored at rest", HomeEditItemView.MAX_SPRITE_BAKES_PER_FRAME, HomeEditItemView.interactiveBakeLimit)
        }
    }

    @Test
    fun v186_hasOverlappingRenderingSkipsSaveLayerOnlyDuringUnlockFade() {
        fixture { home, _, _, _ ->
            home.alpha = 1f
            assertTrue("opaque home keeps default overlapping rendering", home.hasOverlappingRendering())
            home.alpha = 0.5f
            assertFalse("fading home skips full-screen saveLayer FBO during unlock", home.hasOverlappingRendering())
            home.alpha = 1f
        }
    }

    @Test
    fun v186_settingsSheetUsesBottomCenterSpringAndZeroRelayoutTopInsetMorph() {
        fixture { home, _, _, traverse ->
            home.setActive(true)
            method("showHomeMenu").invoke(home)
            traverse()
            val overlay = field("glassOverlay").get(home) as FrameLayout
            val sheet = overlay.getChildAt(0) as SettingsGlassSheetCard
            val initialLpH = sheet.layoutParams.height
            val initialInset = sheet.topInsetPx

            assertEquals("overlay stays alpha=1 with independent scrim alpha", 1f, overlay.alpha, 0.001f)
            assertEquals("open spring starts at 0.96 scale like EditorSheetView", 0.96f, sheet.scaleX, 0.005f)
            assertTrue("open spring starts lifted below rest like EditorSheetView", sheet.translationY > 80f)
            assertEquals("pivotY pinned to bottom edge like EditorSheetView", sheet.height.toFloat(), sheet.pivotY, 1f)
            assertTrue("shorter root sheet uses positive topInsetPx inside fixed maxSheetH", initialInset > 0f)

            // Touch above topInsetPx must pass through to the overlay scrim to dismiss.
            val aboveEv = android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, sheet.width * 0.5f, 1f, 0)
            try {
                assertFalse("touch above topInsetPx must pass through to scrim", sheet.dispatchTouchEvent(aboveEv))
            } finally {
                aboveEv.recycle()
            }

            // Switching to a taller sub-page keeps layoutParams.height constant (zero relayout morph).
            method("showProviderGallery").invoke(home)
            traverse()
            assertEquals("sub-page morph must NOT mutate layoutParams.height", initialLpH, sheet.layoutParams.height)
            method("closeGlassSheet", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            assertNull(field("activeSettingsSheet").get(home))
        }
    }

    @Test
    fun v186_lockScreenWallpaperAndBlurRamCachesPreserveInstantFrameZero() {
        val ac = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val ctx = ac.get()
            val store = StateStore(ctx)
            val wall = android.graphics.Bitmap.createBitmap(16, 32, android.graphics.Bitmap.Config.ARGB_8888)
            val subj = android.graphics.Bitmap.createBitmap(16, 32, android.graphics.Bitmap.Config.ARGB_8888)
            store.saveCustomWall(wall)
            store.saveCustomSubject(subj)
            assertSame("custom wall must persist in process RAM cache", wall, store.peekCachedCustomWall())
            assertSame("custom subject must persist in process RAM cache", subj, store.peekCachedCustomSubject())

            val placeholder = WallpaperEngine.makeInstantBackdropPlaceholder("angel")
            assertEquals(64, placeholder.width)
            assertEquals(128, placeholder.height)
            assertSame("placeholder bitmap must be cached", placeholder, WallpaperEngine.makeInstantBackdropPlaceholder("angel"))

            val blurred = LiquidGlassShaders.createSoftBlurredBackdrop(wall, subj, true, 400, 860)
            assertSame(
                "soft blurred backdrop must hit synchronous RAM cache on reopen",
                blurred,
                LiquidGlassShaders.peekSoftBlurredBackdrop(wall, subj, true, 400, 860)
            )
            store.clearCustomWall()
            store.clearCustomSubject()
            assertNull(store.peekCachedCustomWall())
            assertNull(store.peekCachedCustomSubject())
        } finally {
            ac.pause().stop().destroy()
        }
    }

    @Test
    fun v187_dockIconsNeverCollapseToTopLeftWhenChildRequestsLayout() {
        fixture { home, controller, apps, traverse ->
            controller.layout.items.add(HomeItem("d0", "app", apps[0].key, page = -1, cell = 0))
            controller.layout.items.add(HomeItem("d1", "app", apps[1].key, page = -1, cell = 1))
            controller.layout.items.add(HomeItem("d2", "app", apps[0].key, page = -1, cell = 2))
            controller.layout.items.add(HomeItem("d3", "app", apps[1].key, page = -1, cell = 3))
            field("lastLayout").set(home, null)
            method("rebuild").invoke(home)
            traverse()

            val dock = field("dock").get(home) as ViewGroup
            assertEquals(4, dock.childCount)
            val initialBounds = (0 until dock.childCount).map {
                val c = dock.getChildAt(it)
                intArrayOf(c.left, c.top, c.width, c.height)
            }
            for (b in initialBounds) {
                assertTrue("dock icon width must be full slot size, not 1px", b[2] >= 48)
                assertTrue("dock icon height must be full slot size, not 1px", b[3] >= 48)
                assertTrue("dock icon must be vertically centered inside dock", b[1] > 0)
            }

            // Simulate an icon/drawable update calling requestLayout() while dockLayoutDirty is false
            // and dock outer bounds are unchanged (exact trigger of the top-left collapse bug).
            field("dockLayoutDirty").setBoolean(home, false)
            dock.getChildAt(2).requestLayout()
            assertTrue(dock.isLayoutRequested)
            traverse()

            for (i in 0 until dock.childCount) {
                val c = dock.getChildAt(i)
                val exp = initialBounds[i]
                assertEquals("dock child $i left must stay at its slot", exp[0], c.left)
                assertEquals("dock child $i top must stay vertically centered", exp[1], c.top)
                assertEquals("dock child $i width must not collapse to 1px", exp[2], c.width)
                assertEquals("dock child $i height must not collapse to 1px", exp[3], c.height)
            }
        }
    }

    @Test
    fun v187_appCacheManagerClearsRegenerableCachesAndAutoPurgesOnUpgradeWithoutTouchingUserData() {
        val ac = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val ctx = ac.get()
            val cachePrefs = ctx.getSharedPreferences("oclock_cache_meta", android.content.Context.MODE_PRIVATE)
            cachePrefs.edit().clear().commit()
            val layoutPrefs = ctx.getSharedPreferences("glass_home_v1", android.content.Context.MODE_PRIVATE)
            layoutPrefs.edit().putString("layout", "[{\"id\":\"keep\"}]").commit()

            val userWall = java.io.File(ctx.filesDir, "custom_wall.jpg").apply { writeBytes(ByteArray(256) { 7 }) }
            val bootCache = java.io.File(ctx.cacheDir, "clock_boot_v2.bin").apply { writeBytes(ByteArray(2048) { 1 }) }
            val glyphDir = java.io.File(ctx.cacheDir, "home_glyphs_v7").apply { mkdirs() }
            val glyphFile = java.io.File(glyphDir, "abc.png").apply { writeBytes(ByteArray(1536) { 2 }) }
            val legacyGlyphDir = java.io.File(ctx.cacheDir, "home_glyphs_v5").apply { mkdirs() }
            val legacyFile = java.io.File(legacyGlyphDir, "old.png").apply { writeBytes(ByteArray(512) { 3 }) }
            val perfDir = java.io.File(ctx.cacheDir, "perf").apply { mkdirs() }
            val perfFile = java.io.File(perfDir, "trace.json").apply { writeText("{}") }

            val measured = AppCacheManager.measureCacheBytes(ctx)
            assertTrue("measured cache must include boot + glyph caches", measured >= 4096L)
            assertTrue("formatted cache size must show KB", AppCacheManager.formatBytesArabic(measured).endsWith("KB"))

            val freed = AppCacheManager.clearAll(ctx, includeUpdateApk = true, includePerfReports = false)
            assertTrue("clearAll must report freed bytes", freed >= 4096L)
            assertFalse("clock boot cache removed", bootCache.exists())
            assertFalse("extracted glyph cache removed", glyphFile.exists())
            assertFalse("legacy glyph dir removed", legacyFile.exists())
            assertTrue("home_glyphs_v7 folder recreated cleanly", glyphDir.exists())
            assertTrue("saved perf trace preserved", perfFile.exists())
            assertTrue("user custom wallpaper in filesDir preserved", userWall.exists())
            assertEquals("user Home layout preserved", "[{\"id\":\"keep\"}]", layoutPrefs.getString("layout", null))

            // Simulate versionCode upgrade: old version recorded -> auto-purge runs once, then skips.
            bootCache.writeBytes(ByteArray(1024) { 9 })
            cachePrefs.edit().putLong("last_cache_version_code", 1420L).commit()
            assertTrue("upgrade must trigger one-time purge", AppCacheManager.purgeOnVersionUpgrade(ctx))
            assertFalse("stale boot cache purged automatically on upgrade", bootCache.exists())
            userWall.delete()
            perfFile.delete()
        } finally {
            ac.pause().stop().destroy()
        }
    }

    @Test
    fun v187_homeSettingsSheetExposesClearCacheAndUpdateCheckRows() {
        fixture { home, _, _, traverse ->
            var clearInvoked = false
            var updateInvoked = false
            home.onClearAppCache = { clearInvoked = true }
            home.onCheckForAppUpdate = { updateInvoked = true }
            method("showHomeMenu").invoke(home)
            traverse()
            val overlay = field("glassOverlay").get(home) as FrameLayout
            val texts = descendants(overlay).filterIsInstance<TextView>()
            val clearTv = texts.firstOrNull { it.text.toString() == "مسح الكاش وإعادة التحميل" }
            val updateTv = texts.firstOrNull { it.text.toString() == "التحقق من تحديث التطبيق" }
            assertNotNull("Home settings must expose clear cache row", clearTv)
            assertNotNull("Home settings must expose update check row", updateTv)
            fun clickRow(tv: TextView) {
                var cur: View? = tv
                while (cur != null && !cur.isClickable) cur = cur.parent as? View
                cur?.performClick()
            }
            clickRow(clearTv!!)
            assertTrue("tapping clear cache row triggers callback", clearInvoked)

            method("showHomeMenu").invoke(home)
            traverse()
            val overlay2 = field("glassOverlay").get(home) as FrameLayout
            val updateTv2 = descendants(overlay2).filterIsInstance<TextView>()
                .first { it.text.toString() == "التحقق من تحديث التطبيق" }
            clickRow(updateTv2)
            assertTrue("tapping update row triggers callback", updateInvoked)
        }
    }

    @Test
    fun v188_exitingEditModeViaSettingsDoneRestoresStaleDragGhostOpacity() {
        fixture { home, _, _, traverse ->
            home.setActive(true)
            method("setEditing", Boolean::class.javaPrimitiveType!!).invoke(home, true)
            traverse()
            val pager = field("pager").get(home) as ViewGroup
            val page0 = pager.getChildAt(0) as ViewGroup
            val movedView = (0 until page0.childCount).map { page0.getChildAt(it) }.first { it.tag == "a" } as HomeEditItemView
            // Simulate a dragged icon stuck at low ghost alpha and dimmed inner body.
            field("lastDraggedItemId").set(home, "a")
            movedView.alpha = 0.34f
            movedView.getChildAt(0).alpha = 0.55f
            movedView.getChildAt(1).alpha = 0.25f

            method("showHomeMenu").invoke(home)
            traverse()
            assertEquals("opening settings sheet clears stale icon alpha", 1f, movedView.alpha, 0.001f)
            assertEquals("opening settings sheet clears stale tile alpha", 1f, movedView.getChildAt(0).alpha, 0.001f)
            assertEquals("opening settings sheet clears stale label alpha", 1f, movedView.getChildAt(1).alpha, 0.001f)

            // Even if dimmed again while settings sheet is open, tapping "تم" restores full opacity on exit.
            movedView.alpha = 0.34f
            val overlay = field("glassOverlay").get(home) as FrameLayout
            val doneBtn = overlay.findViewWithTag<View>("sheetDoneBtn")
            assertNotNull(doneBtn)
            doneBtn.performClick()
            traverse()
            assertEquals("exiting edit mode via settings Done restores full alpha", 1f, movedView.alpha, 0.001f)
            assertEquals(false, field("editing").get(home))
        }
    }

    @Test
    fun v188_settingsSheetMorphInvalidatesGlassCardInSyncWithHeaderPills() {
        fixture { home, _, _, traverse ->
            method("showHomeMenu").invoke(home)
            traverse()
            val overlay = field("glassOverlay").get(home) as FrameLayout
            val sheet = overlay.getChildAt(0) as SettingsGlassSheetCard
            val initialInset = sheet.topInsetPx
            assertTrue("initial topInsetPx should reflect 0.72f target inside 0.88f host", initialInset > 0f)
            val bmp = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
            sheet.draw(android.graphics.Canvas(bmp))
            sheet.originTracker.readAndCommitForDraw(FloatArray(2))
            assertFalse("unchanged topInsetPx stays clean after draw", sheet.syncLiveRefraction())
            sheet.topInsetPx = (initialInset - 40f).coerceAtLeast(0f)
            assertTrue("height morph topInsetPx change must mark glass sheet dirty so header pills never float ahead", sheet.syncLiveRefraction())
            bmp.recycle()
        }
    }

    @Test
    fun v188_switchingToOriginalColorsUpdatesAllExistingIconsImmediately() {
        fixture { home, controller, _, traverse ->
            val monoA = ColorDrawable(Color.WHITE)
            val colorA = ColorDrawable(Color.RED)
            val monoB = ColorDrawable(Color.WHITE)
            val colorB = ColorDrawable(Color.GREEN)
            val apps = listOf(
                LaunchableApp(ComponentName("pkg.A", "Main"), "A", monoA, colorA),
                LaunchableApp(ComponentName("pkg.B", "Main"), "B", monoB, colorB)
            )
            LauncherController::class.java.getDeclaredField("apps").apply { isAccessible = true }.set(controller, apps)
            controller.layout.items.clear()
            controller.layout.items.addAll(listOf(
                HomeItem("a", "app", apps[0].key, page = 0, cell = 0),
                HomeItem("b", "app", apps[1].key, page = -1, cell = 0)
            ))
            field("lastLayout").set(home, null)
            method("rebuild").invoke(home)
            method("refreshAppIcons").invoke(home)
            traverse()

            fun findIconPair(id: String): Pair<HomeSurfaceFrame, android.widget.ImageView> {
                val all = descendants(home).first { it.tag == id } as ViewGroup
                val tile = all.getChildAt(0) as HomeSurfaceFrame
                val img = tile.getChildAt(0) as android.widget.ImageView
                return tile to img
            }
            val (tileA, imgA) = findIconPair("a")
            val (tileB, imgB) = findIconPair("b")
            assertSame("starts with monochrome glyph in DARK mode", monoA, imgA.tag)
            assertSame("dock starts with monochrome glyph in DARK mode", monoB, imgB.tag)
            assertTrue("DARK mode applies matte padding", imgA.paddingLeft > 0)
            assertFalse("DARK mode draws matte tile background", tileA.willNotDraw())

            // Switch to ORIGINAL mode — existing page & dock icons must repaint in place immediately.
            controller.setIconMode(HomeIconMode.ORIGINAL)
            traverse()
            assertSame("page icon updates immediately to full-color artwork", colorA, imgA.tag)
            assertSame("dock icon updates immediately to full-color artwork", colorB, imgB.tag)
            assertEquals("ORIGINAL mode removes matte tile padding on page icon", 0, imgA.paddingLeft)
            assertEquals("ORIGINAL mode removes matte tile padding on dock icon", 0, imgB.paddingLeft)
            assertTrue("ORIGINAL mode hides matte tile backing plate", tileA.willNotDraw())
            assertTrue("ORIGINAL mode hides matte tile backing plate in dock", tileB.willNotDraw())
        }
    }

    @Test
    fun v188_cancellingPreviewFolderMidDragAnimatesRestoredTargetAppSmoothly() {
        fixture { home, controller, _, traverse ->
            home.setActive(true)
            traverse()
            val session = HomeDragSession(controller.layout, "a")
            field("dragId").set(home, "a")
            field("dragSession").set(home, session)
            val grouped = session.previewFolder("b", "folder_preview_test")
            assertNotNull(grouped)
            method("applyEditLayout", List::class.java).invoke(home, grouped)
            traverse()
            assertNotNull(descendants(home).firstOrNull { it.tag == "folder_preview_test" })

            // Dragging back off cancels the preview folder and launches dissolve + restore bloom.
            method("clearFolderHover", Boolean::class.javaPrimitiveType!!).invoke(home, true)
            val restoredB = descendants(home).firstOrNull { it.tag == "b" } as? HomeEditItemView
            assertNotNull("target app b must be restored when cancelling preview folder", restoredB)
            val ghosts = field("activeFolderDissolveGhosts").get(home) as List<*>
            assertTrue("dissolving folder capsule ghost should animate out on cancel", ghosts.isNotEmpty())
            val bodyTile = restoredB!!.getChildAt(0)
            if (bodyTile.width > 0) {
                assertTrue("restored target icon starts bloomed up from mini-icon scale", bodyTile.scaleX < 0.9f)
            }
            // Cleanup leaves no leaked ghosts and full visibility on resetBodyMotion.
            restoredB.resetBodyMotion()
            assertEquals(1f, bodyTile.alpha, 0.001f)
            assertEquals(1f, bodyTile.scaleX, 0.001f)
            field("dragId").set(home, null)
            field("dragSession").set(home, null)
        }
    }

    @Test
    fun v188_homeSettingsUsesLightweightNormalBlurWithoutNestedLiquidGlassCards() {
        fixture { home, _, _, traverse ->
            method("showAppearanceMenu").invoke(home)
            traverse()
            val overlay = field("glassOverlay").get(home) as FrameLayout
            assertTrue(
                "appearance sheet must not nest heavy HomeGlassFrame refraction around icon previews",
                descendants(overlay).none { it is HomeGlassFrame }
            )
            val sectionHasGlassHelper = SettingsGlassSectionCard::class.java.declaredFields
                .any { it.type == LiquidGlassCardHelper::class.java }
            assertFalse(
                "SettingsGlassSectionCard must render lightweight normal blur without LiquidGlassCardHelper",
                sectionHasGlassHelper
            )
        }
    }

    @Test fun v189_homeSearchButtonIsCrystalLiquidGlassPillAndAdaptsInk() {
        fixture { home, _, _, traverse ->
            home.setActive(true)
            traverse()
            val pill = field("searchButton").get(home) as? SettingsGlassPill
            assertNotNull("Home screen search button must be a Liquid Glass SettingsGlassPill", pill)
            assertEquals("homeSearchPill", pill!!.tag)
            assertEquals("بحث", pill.tv.text.toString())
            val icon = field("searchButtonIcon").get(home) as? MenuIconTile
            assertNotNull("Search pill must carry a vector MenuGlyph.SEARCH icon", icon)

            home.applyInk(Color.BLACK)
            assertEquals(Color.BLACK, pill.tv.currentTextColor)
            home.applyInk(Color.WHITE)
            assertEquals(Color.WHITE, pill.tv.currentTextColor)
            // Tapping the Liquid Glass search pill opens the frameless iOS 26/27 normal-blur Spotlight overlay.
            pill.performClick()
            val overlay = field("searchOverlay").get(home) as? FrameLayout
            assertNotNull("Tapping Liquid Glass search pill must open Spotlight search", overlay)
            assertEquals("searchGlass", overlay!!.tag)
            assertTrue("Spotlight overlay must use pure normal blur (zero HomeGlassFrame)", descendants(overlay).none { it is HomeGlassFrame })
            assertTrue("Spotlight overlay must not nest SettingsGlassSectionCard shaders", descendants(overlay).none { it is SettingsGlassSectionCard })
            assertNotNull("Spotlight must mount full-screen normal blur backdrop", overlay.findViewWithTag<View>("searchBlurBackdrop"))
            assertNotNull("Spotlight must mount bottom floating search pill", overlay.findViewWithTag<View>("searchBarPill"))
            assertNotNull("Spotlight must mount detached circular close button", overlay.findViewWithTag<View>("searchCloseBtn"))
            home.goHome()
            assertNull(field("searchOverlay").get(home))
        }
    }

    @Test fun v189_pullDownGestureHandlesSubSlopAndOpensSpotlight() {
        fixtureWithApps(listOf("Camera", "Notes", "Music")) { home, _, _, traverse ->
            home.setActive(true)
            traverse()
            val t0 = 1000L
            fun ev(action: Int, dt: Long, x: Float, y: Float) =
                android.view.MotionEvent.obtain(t0, t0 + dt, action, x, y, 0)

            // Start on empty Home area below top status lane (y = 320 of 860, well above dock).
            val down = ev(android.view.MotionEvent.ACTION_DOWN, 0, 200f, 320f)
            home.dispatchTouchEvent(down); down.recycle()
            val gesture = field("pullGesture").get(home) as HomePullSearchGesture
            assertEquals(HomePullSearchGesture.State.TRACKING, gesture.state)

            // Sub-slop micro move (2px) MUST NOT cancel tracking (regression guard).
            val micro = ev(android.view.MotionEvent.ACTION_MOVE, 16, 200f, 322f)
            home.dispatchTouchEvent(micro); micro.recycle()
            assertEquals("Sub-slop move must stay in TRACKING", HomePullSearchGesture.State.TRACKING, gesture.state)

            // Enter PULLING state past touchSlop and verify subsequent moves keep advancing progress.
            val m1 = ev(android.view.MotionEvent.ACTION_MOVE, 40, 200f, 360f)
            home.dispatchTouchEvent(m1); m1.recycle()
            assertEquals(HomePullSearchGesture.State.PULLING, gesture.state)
            val p1 = gesture.progress
            assertTrue("Expected positive pull progress after entering PULLING, got $p1", p1 > 0f)

            val m2 = ev(android.view.MotionEvent.ACTION_MOVE, 90, 200f, 520f)
            home.dispatchTouchEvent(m2); m2.recycle()
            assertTrue("Continued downward drag must advance pull progress (${gesture.progress} > $p1)", gesture.progress > p1)

            // Release opens Spotlight cleanly from pull.
            val up = ev(android.view.MotionEvent.ACTION_UP, 120, 200f, 520f)
            home.dispatchTouchEvent(up); up.recycle()
            val overlay = field("searchOverlay").get(home) as? FrameLayout
            assertNotNull("Releasing a full downward pull must open Spotlight search", overlay)
            assertEquals("searchGlass", overlay!!.tag)
            home.goHome()
        }
    }

    @Test fun v189_pullDownDoesNotStealHorizontalSwipeOrFolderTile() {
        fixtureWithApps(listOf("One", "Two", "Three")) { home, controller, apps, traverse ->
            home.setActive(true)
            controller.layout.items.add(
                HomeItem("fld1", "folder", "${apps[0].key}\n${apps[1].key}", page = 0, cell = 4)
            )
            method("rebuild").invoke(home)
            traverse()

            val t0 = 2000L
            fun ev(action: Int, dt: Long, x: Float, y: Float) =
                android.view.MotionEvent.obtain(t0, t0 + dt, action, x, y, 0)

            // 1) Horizontal swipe on empty area cancels pull tracking instead of opening search.
            val d1 = ev(android.view.MotionEvent.ACTION_DOWN, 0, 200f, 480f)
            home.dispatchTouchEvent(d1); d1.recycle()
            val h1 = ev(android.view.MotionEvent.ACTION_MOVE, 24, 140f, 482f)
            home.dispatchTouchEvent(h1); h1.recycle()
            val gesture = field("pullGesture").get(home) as HomePullSearchGesture
            assertEquals(HomePullSearchGesture.State.IDLE, gesture.state)
            val u1 = ev(android.view.MotionEvent.ACTION_UP, 40, 140f, 482f)
            home.dispatchTouchEvent(u1); u1.recycle()
            assertNull(field("searchOverlay").get(home))

            // 2) Downward touch starting directly on a folder tile leaves pullGesture IDLE for folder pull-to-open.
            val pager = field("pager").get(home) as ViewGroup
            val page0 = pager.getChildAt(0) as ViewGroup
            val folderView = (0 until page0.childCount).map { page0.getChildAt(it) }.first { it.tag == "fld1" }
            val fx = pager.left + page0.left + (folderView.left + folderView.right) * 0.5f
            val fy = pager.top + page0.top + (folderView.top + folderView.bottom) * 0.5f
            val d2 = ev(android.view.MotionEvent.ACTION_DOWN, 100, fx, fy)
            home.dispatchTouchEvent(d2); d2.recycle()
            assertEquals("Touch starting on a folder tile must not hijack folder pull-to-open", HomePullSearchGesture.State.IDLE, gesture.state)
            val u2 = ev(android.view.MotionEvent.ACTION_UP, 120, fx, fy)
            home.dispatchTouchEvent(u2); u2.recycle()
        }
    }

    @Test fun v189_widgetLongPressOpensTeardropMenuAndInlineColorEditorPersistsAndReverts() {
        fixture { home, controller, _, traverse ->
            home.setActive(true)
            val widget = HomeItem("w_ayah_1", "ayah", "ayah", page = 0, cell = 4, spanX = 2, spanY = 2)
            controller.layout.items.add(widget)
            method("rebuild").invoke(home)
            traverse()

            // Stationary long-press outside edit mode opens the SAME MenuDragPanel teardrop popup for widgets.
            field("dragId").set(home, widget.id)
            field("dragSession").set(home, HomeDragSession(controller.layout, widget.id))
            field("dragMovedFromOrigin").set(home, false)
            field("dragStartedOutsideEdit").set(home, true)
            method("setEditing", Boolean::class.javaPrimitiveType!!).invoke(home, true)
            method("finishDrag", Boolean::class.javaPrimitiveType!!).invoke(home, true)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            traverse()

            val overlay = field("glassOverlay").get(home) as? FrameLayout
            assertNotNull("Stationary long-press on widget must open anchored Liquid Glass menu", overlay)
            assertEquals("menuSpring", overlay!!.tag)
            assertTrue("Widget popup must reuse MenuDragPanel", overlay.getChildAt(0) is MenuDragPanel)

            fun findText(root: View, target: String): View? {
                if (root is TextView && root.text?.toString() == target) return root
                if (root is ViewGroup) {
                    for (i in 0 until root.childCount) findText(root.getChildAt(i), target)?.let { return it }
                }
                return null
            }
            fun findTag(root: View, tag: String): View? {
                if (root.tag == tag) return root
                if (root is ViewGroup) {
                    for (i in 0 until root.childCount) findTag(root.getChildAt(i), tag)?.let { return it }
                }
                return null
            }

            // Tap "لون الويدجت" row -> morphs IN PLACE inside the exact same MenuDragPanel.
            val colorLabel = findText(overlay, "لون الويدجت")
            assertNotNull("Widget popup must expose 'لون الويدجت'", colorLabel)
            var clickTarget: View = colorLabel!!
            while (!clickTarget.isClickable && clickTarget.parent is View) clickTarget = clickTarget.parent as View
            clickTarget.performClick()
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            traverse()

            val sameOverlay = field("glassOverlay").get(home) as? FrameLayout
            assertSame("Color editor must morph in place inside the same overlay", overlay, sameOverlay)
            val studio = findTag(overlay, "widgetFreeColorStudio")
            assertNotNull("Inline widget free color studio must appear after morph", studio)

            // Edit content + background via HEX, verify live preview, then dismiss outside to confirm revert.
            val hexInput = findTag(studio!!, "widgetColorHexInput") as EditText
            hexInput.setText("#FF5500")
            assertEquals(0xFFFF5500.toInt(), controller.widgetColorOverride(widget.id).contentColor)
            val bgBtn = findTag(studio, "widgetBgColorBtn")!!
            bgBtn.performClick()
            hexInput.setText("#123456")
            assertEquals(0xFF123456.toInt(), controller.widgetColorOverride(widget.id).backgroundColor)

            // Cancel via outside dismissal -> reverts unsaved live preview back to default (0, 0).
            method("closeGlassSheet", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            assertTrue("Dismissing without saving must revert widget colors", controller.widgetColorOverride(widget.id).isEmpty)

            // Re-open, apply colors, and tap "حفظ" -> persisted in SharedPreferences!
            method("showItemMenu", HomeItem::class.java).invoke(home, widget)
            val overlay2 = field("glassOverlay").get(home) as FrameLayout
            var colorRow2: View = findText(overlay2, "لون الويدجت")!!
            while (!colorRow2.isClickable && colorRow2.parent is View) colorRow2 = colorRow2.parent as View
            colorRow2.performClick()
            val studio2 = findTag(overlay2, "widgetFreeColorStudio")!!
            val hex2 = findTag(studio2, "widgetColorHexInput") as EditText
            hex2.setText("#EED08B")
            findTag(studio2, "widgetBgColorBtn")!!.performClick()
            hex2.setText("#0F172A")
            findTag(studio2, "widgetColorSaveBtn")!!.performClick()
            val saved = controller.widgetColorOverride(widget.id)
            assertEquals(0xFFEED08B.toInt(), saved.contentColor)
            assertEquals(0xFF0F172A.toInt(), saved.backgroundColor)

            // Verify reload from SharedPreferences preserves widget colors.
            val reloaded = LauncherController(home.context as Activity) {}
            try {
                assertEquals(saved, reloaded.widgetColorOverride(widget.id))
            } finally {
                reloaded.close()
            }

            // Removing the widget clears orphan color override cleanly.
            home.animateRemoveItem(widget)
            assertTrue("Removing widget must clean up its saved color override", controller.widgetColorOverride(widget.id).isEmpty)
        }
    }

    private fun field(name:String)=LauncherHomeView::class.java.getDeclaredField(name).apply { isAccessible=true }
    @Test fun v190_folderLiquidGlassStateTracksFastSnapshotOffscreenAndLateBackdrop() {
        fixtureWithApps(listOf("One", "Two", "Three", "Four")) { home, controller, apps, traverse ->
            home.setActive(true)
            controller.layout.items.add(HomeItem("fld_p0", "folder", "${apps[0].key}\n${apps[1].key}", page = 0, cell = 3))
            controller.layout.items.add(HomeItem("fld_p1", "folder", "${apps[2].key}\n${apps[3].key}", page = 1, cell = 0))
            method("rebuild").invoke(home)
            traverse(); traverse()

            val f0 = descendants(descendants(home).first { it.tag == "fld_p0" }).filterIsInstance<HomeGlassFrame>().single()
            val f1 = descendants(descendants(home).first { it.tag == "fld_p1" }).filterIsInstance<HomeGlassFrame>().single()

            // 1) Closed folder tiles engage opticalPower > 1.01f so curved Liquid Glass rim stays consistent over all wallpapers.
            val powerField = HomeGlassFrame::class.java.getDeclaredField("opticalPower").apply { isAccessible = true }
            assertTrue("folder opticalPower must exceed 1.01f for consistent Liquid Glass", powerField.getFloat(f0) > 1.2f)
            assertTrue("second page folder opticalPower must match", powerField.getFloat(f1) > 1.2f)

            // 2) Software fastBlurSnapshotMode draw must NEVER wipe a queued pendingGlassRedraw flag.
            val pendingField = HomeGlassFrame::class.java.getDeclaredField("pendingGlassRedraw").apply { isAccessible = true }
            val needsField = HomeGlassFrame::class.java.getDeclaredField("needsGlassRefresh").apply { isAccessible = true }
            pendingField.setBoolean(f0, true)
            needsField.setBoolean(f0, true)
            val snapBmp = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
            HomeGlassFrame.fastBlurSnapshotMode = true
            try {
                f0.draw(android.graphics.Canvas(snapBmp))
            } finally {
                HomeGlassFrame.fastBlurSnapshotMode = false
                snapBmp.recycle()
            }
            assertTrue("software snapshot must preserve pendingGlassRedraw", pendingField.getBoolean(f0))
            assertTrue("software snapshot must preserve needsGlassRefresh", needsField.getBoolean(f0))

            // 3) refreshGlass() marks off-screen page folders dirty so they self-refresh on viewport entry.
            needsField.setBoolean(f1, false)
            home.refreshGlass()
            assertTrue("off-screen folder must be marked needsGlassRefresh after refreshGlass()", needsField.getBoolean(f1))

            // 4) Late backdrop arrival after a fallback draw triggers transformChanged() == true.
            val tc = HomeGlassFrame::class.java.getDeclaredMethod("transformChanged").apply { isAccessible = true }
            val wall = android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888)
            val canvasBmp = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                f0.draw(android.graphics.Canvas(canvasBmp))
                val bd = field("backdrop").get(home) as LiquidGlassShaders.BackdropState
                bd.wallBitmap = wall
                assertTrue("late wallBitmap arrival after blank draw must trigger Liquid Glass redraw", tc.invoke(f0) as Boolean)
                bd.wallBitmap = null
            } finally {
                wall.recycle()
                canvasBmp.recycle()
            }
        }
    }

    @Test fun v190_spotlightUsesFramelessNormalBlurBottomPillTopHitAndLivePullVeil() {
        fixtureWithApps(listOf("Camera", "Notes", "MyCam", "Music", "Clock", "Photos")) { home, _, _, traverse ->
            home.setActive(true)
            traverse()

            // Pull-down preview view must NOT contain HomeGlassFrame Liquid Glass.
            val pullView = field("pullSearch").get(home) as HomeSearchPullView
            assertTrue("pull-down indicator must use normal blur without HomeGlassFrame", descendants(pullView).none { it is HomeGlassFrame })

            // Live 1:1 scrubbed normal blur veil activates while dragging downward.
            val pullScrim = field("pullBlurScrim").get(home) as View
            assertEquals(View.GONE, pullScrim.visibility)
            val t0 = 5000L
            fun ev(a: Int, dt: Long, x: Float, y: Float) = android.view.MotionEvent.obtain(t0, t0 + dt, a, x, y, 0)
            ev(android.view.MotionEvent.ACTION_DOWN, 0, 200f, 300f).also { home.dispatchTouchEvent(it); it.recycle() }
            ev(android.view.MotionEvent.ACTION_MOVE, 30, 200f, 380f).also { home.dispatchTouchEvent(it); it.recycle() }
            assertEquals(View.VISIBLE, pullScrim.visibility)
            assertTrue("pull blur veil must scrub smoothly > 0 during pull", pullScrim.alpha > 0.05f)
            val handoffAlpha = pullScrim.alpha

            // Releasing full pull hands off smoothly into frameless Spotlight with zero blur reset flash.
            ev(android.view.MotionEvent.ACTION_MOVE, 60, 200f, 520f).also { home.dispatchTouchEvent(it); it.recycle() }
            ev(android.view.MotionEvent.ACTION_UP, 90, 200f, 520f).also { home.dispatchTouchEvent(it); it.recycle() }
            assertEquals("pull veil hides immediately once Spotlight owns backdrop", View.GONE, pullScrim.visibility)

            val overlay = field("searchOverlay").get(home) as FrameLayout
            assertTrue("Spotlight must contain zero HomeGlassFrame instances", descendants(overlay).none { it is HomeGlassFrame })
            val blurView = overlay.findViewWithTag<View>("searchBlurBackdrop")
            assertNotNull(blurView)
            assertTrue("Spotlight blur must start from scrubbed pull alpha", blurView.alpha >= handoffAlpha * 0.9f)

            // Bottom floating search bar + detached circular close button + suggestions card.
            val pill = overlay.findViewWithTag<View>("searchBarPill")
            val closeCircle = overlay.findViewWithTag<View>("searchCloseBtn")
            val suggestions = overlay.findViewWithTag<ViewGroup>("searchSuggestionsCard")
            assertNotNull(pill); assertNotNull(closeCircle); assertNotNull(suggestions)
            assertEquals("6 apps should populate 2 balanced 4-column suggestion rows", 2, suggestions.childCount)

            // Typing "cam" promotes Camera into authentic Top Hit card without duplicating rows.
            val input = overlay.findViewWithTag<EditText>("searchInput")
            val results = overlay.findViewWithTag<ViewGroup>("searchResultsContainer")
            input.setText("cam")
            assertEquals("exact filtered count with zero duplicated Top Hit row", 2, results.childCount)
            assertNotNull("first match must render as Top Hit pill card", results.getChildAt(0).findViewWithTag<View>("searchTopHitCard"))
            assertEquals("Camera", descendants(results.getChildAt(0)).filterIsInstance<TextView>().first().text.toString())

            // Frameless empty state has transparent background (no outer rectangle box).
            input.setText("nomatchxyz")
            val empty = overlay.findViewWithTag<View>("searchEmptyState")
            assertEquals(View.VISIBLE, empty.visibility)
            assertNull("empty state must be frameless directly over blur", empty.background)

            // Tapping circular close button or goHome restores workspace cleanly.
            assertTrue(home.goHome())
            assertNull(field("searchOverlay").get(home))
            assertEquals(1f, home.getChildAt(0).alpha, 0.01f)
            assertEquals(1f, home.getChildAt(0).scaleX, 0.01f)
            assertEquals(0f, home.getChildAt(0).translationY, 0.01f)
        }
    }

    @Test fun v191_spotlightBatchesLargeAppListsWithLightweightRowsAndFadingInnerShadowCapsules() {
        val fiftyApps = (1..50).map { i -> "App %02d".format(i) }
        fixtureWithApps(fiftyApps) { home, _, _, traverse ->
            method("openSearchSheet", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            traverse()

            val overlay = home.findViewWithTag<ViewGroup>("searchGlass")
            assertNotNull("Spotlight overlay must be mounted", overlay)
            val results = overlay.findViewWithTag<ViewGroup>("searchResultsContainer")
            assertNotNull("results container must exist", results)

            // Frame-0 must mount only the initial visible virtualized window + overscan, never all 50+ rows.
            assertTrue(
                "Large app catalog must mount only visible virtualized rows (got ${results.childCount})",
                results.childCount in 6..22
            )
            // Scrollable Spotlight rows must avoid heavy per-row HomeSurfaceFrame wrappers.
            val rowSurfaceFrames = (0 until results.childCount).sumOf { i ->
                val row = results.getChildAt(i)
                var count = 0
                fun walk(v: View) {
                    if (v is HomeSurfaceFrame) count++
                    if (v is ViewGroup) for (c in 0 until v.childCount) walk(v.getChildAt(c))
                }
                walk(row)
                count
            }
            assertEquals("Scrollable search rows must use lightweight ImageView icons instead of HomeSurfaceFrame", 0, rowSurfaceFrames)

            // Search bar pill & close button must render cleanly with fading directional inner shadow (no crash on draw).
            val pill = overlay.findViewWithTag<View>("searchBarPill")
            val closeCircle = overlay.findViewWithTag<View>("searchCloseBtn")
            assertNotNull(pill)
            assertNotNull(closeCircle)
            val bmp = Bitmap.createBitmap(400, 860, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            pill.draw(canvas)
            closeCircle.draw(canvas)
            bmp.recycle()

            // Live search across the full 50-app list must still match items past index 14 (e.g. App 47).
            val input = overlay.findViewWithTag<EditText>("searchInput")
            input.setText("App 47")
            traverse()
            assertEquals("Filtered query must immediately surface matches beyond the initial batch", 1, results.childCount)
        }
    }

    @Test fun v191_clockGlassViewMeasuresFromConfigGeometryNotHardcoded260x210AndGuardsRecycledArtifacts() {
        val ac = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = ac.get()
        val perf = PerfMonitor(activity)
        val renderer = ClockGlyphRenderer(activity)
        val backdrop = LiquidGlassShaders.BackdropState()
        val clock = ClockGlassView(activity, renderer, backdrop, perf)
        try {
            val smallCfg = LockConfig().apply {
                size = 96f; sx = 0.9f; sy = 0.9f; clockLayout = "horizontal"
            }
            val tallCfg = LockConfig().apply {
                size = 200f; sx = 1.15f; sy = 1.65f; clockLayout = "stacked"
            }
            clock.config = smallCfg
            clock.forceLayout()
            clock.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val smallH = clock.measuredHeight

            clock.config = tallCfg
            clock.forceLayout()
            clock.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val tallH = clock.measuredHeight

            assertTrue(
                "Cold-start onMeasure must reflect configured clock size/stretch instead of fixed 260x210dp (smallH=$smallH, tallH=$tallH)",
                tallH > smallH + 60
            )
            assertFalse("Null artifact must report unhealthy so resume recovery schedules render", clock.isArtifactHealthy(tallCfg))

            // Verify recycled artifact is detected as unhealthy and triggers cold-start fallback without throwing.
            val recAlpha = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { recycle() }
            val recField = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { recycle() }
            val liveAlpha = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            val liveField = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            val dummyShader = android.graphics.BitmapShader(liveAlpha, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
            val recycledArt = ClockArtifact(
                alphaBmp = recAlpha,
                fieldBmp = recField,
                alphaShader = dummyShader,
                fieldShader = dummyShader,
                maxAbsCss = 12f,
                wDp = 300f,
                hDp = 320f,
                wPx = 4,
                hPx = 4,
                ss = 1f,
                sizeDp = 200f,
                textWDp = 260f,
                textHDp = 280f,
                lineHDp = 140f,
                padDp = 20f,
                inkLeftDp = 20f,
                inkTopDp = 12f,
                inkRightDp = 280f,
                inkBottomDp = 308f,
                sx = 1.15f,
                sy = 1.65f,
                minuteKey = clock.currentTimeLines(tallCfg).joinToString("|"),
                maskKey = "test",
                isDraft = false
            )
            ClockGlassView::class.java.getDeclaredField("activeArtifact")
                .apply { isAccessible = true }
                .set(clock, recycledArt)
            assertFalse("Recycled artifact bitmaps must report unhealthy", clock.isArtifactHealthy(tallCfg))

            var recoveryFired = false
            clock.setOnArtifactRecoveryNeeded { recoveryFired = true }
            clock.layout(0, 0, clock.measuredWidth.coerceAtLeast(32), clock.measuredHeight.coerceAtLeast(32))
            val out = Bitmap.createBitmap(clock.width, clock.height, Bitmap.Config.ARGB_8888)
            clock.draw(Canvas(out))
            assertNull("Drawing a recycled artifact must clear activeArtifact cleanly", clock.activeArtifact)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            assertTrue("Missing/recycled artifact on draw must request clock recovery", recoveryFired)
            out.recycle()
            liveAlpha.recycle()
            liveField.recycle()

            // Verify process-global monotonic version exists on companion (prevents cross-Activity cancellation).
            val verField = ClockGlassView::class.java.getDeclaredField("globalApplyVersion")
            assertTrue(java.lang.reflect.Modifier.isStatic(verField.modifiers))
        } finally {
            clock.shutdown()
            perf.shutdown()
            ac.pause().stop().destroy()
        }
    }

    @Test fun v192_spotlightVirtualizesScrollReusesOverlayAndRemovesAddPlusButtons() {
        val manyApps = (1..120).map { i -> "App %03d".format(i) }
        fixtureWithApps(manyApps) { home, _, _, traverse ->
            fun collectTexts(root: View): List<String> {
                val out = ArrayList<String>()
                fun walk(v: View) {
                    if (v is TextView) out.add(v.text?.toString().orEmpty())
                    if (v is ViewGroup) for (c in 0 until v.childCount) walk(v.getChildAt(c))
                }
                walk(root)
                return out
            }
            fun countSurfaceFrames(root: View): Int {
                var n = 0
                fun walk(v: View) {
                    if (v is HomeSurfaceFrame) n++
                    if (v is ViewGroup) for (c in 0 until v.childCount) walk(v.getChildAt(c))
                }
                walk(root)
                return n
            }

            // 1) Open Spotlight over 120 apps: only visible window + overscan mounted, zero "+" buttons, zero HomeSurfaceFrame.
            method("openSearchSheet", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            traverse()

            val overlay1 = home.findViewWithTag<ViewGroup>("searchGlass")
            assertNotNull("Spotlight overlay must mount on first open", overlay1)
            val scroll = overlay1.findViewWithTag<android.widget.ScrollView>("searchPanel")
            val results = overlay1.findViewWithTag<ViewGroup>("searchResultsContainer")
            assertNotNull(scroll)
            assertNotNull(results)
            val initialMounted = results.childCount
            assertTrue("120-app catalog must virtualize initial rows (got $initialMounted)", initialMounted in 6..22)
            assertEquals("Spotlight suggestions and rows must avoid heavy HomeSurfaceFrame allocations", 0, countSurfaceFrames(overlay1))
            assertFalse("Browse-mode Spotlight must not show ＋ add buttons", collectTexts(overlay1).any { it == "＋" || it == "+" })

            // 2) Scroll deep into the 120-app list: childCount stays O(1) bounded and deep apps mount in ascending order.
            scroll.scrollTo(0, 2600)
            val midMounted = results.childCount
            assertTrue("Deep scroll must keep mounted row count O(1) bounded (got $midMounted)", midMounted in 6..24)
            val midLabels = (0 until results.childCount).mapNotNull { i ->
                collectTexts(results.getChildAt(i)).firstOrNull { it.startsWith("App ") }
            }
            assertTrue("Scrolling down must bind apps past index 30 (got $midLabels)", midLabels.any { it.removePrefix("App ").toInt() >= 35 })
            assertEquals("Mounted virtualized rows must preserve strictly ascending order", midLabels.sorted(), midLabels)

            // Draw virtualized canvas (dividers + rows) to ensure zero runtime draw issues.
            val bmp = Bitmap.createBitmap(400, 860, Bitmap.Config.ARGB_8888)
            results.draw(Canvas(bmp))
            bmp.recycle()

            // 3) Live query shows Top Hit + more rows with ZERO "+" add buttons, then exact deep match.
            val input = overlay1.findViewWithTag<EditText>("searchInput")
            input.setText("App 01")
            traverse()
            assertEquals("App 010..019 should match 10 apps", 10, results.childCount)
            assertNotNull("First query child must hold searchTopHitCard", results.getChildAt(0).findViewWithTag<View>("searchTopHitCard"))
            assertFalse("Query-mode Spotlight (Top Hit + rows) must not show ＋ add buttons", collectTexts(overlay1).any { it == "＋" || it == "+" })

            input.setText("App 108")
            assertEquals("Deep exact match must mount synchronously without traverse()", 1, results.childCount)
            assertEquals("App 108", collectTexts(results.getChildAt(0)).first())

            // 4) Close clears searchOverlay field & restores workspace visibility; reopen warm-reuses exact overlay.
            val hideWs = method("hideWorkspaceBehindSearch")
            hideWs.invoke(home)
            val pager = field("pager").get(home) as View
            assertEquals("Background pager should hide once full-screen blur is opaque", View.INVISIBLE, pager.visibility)

            method("closeSearch", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            assertNull("searchOverlay must be null when closed", field("searchOverlay").get(home))
            assertEquals("Closing Spotlight must immediately restore pager visibility", View.VISIBLE, pager.visibility)

            method("openSearchSheet", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            traverse()
            val overlay2 = home.findViewWithTag<ViewGroup>("searchGlass")
            assertTrue("Reopening Spotlight must warm-reuse cached overlay without re-inflating", overlay2 === overlay1)
            assertEquals("Reopened Spotlight must clear previous query text", "", input.text.toString())
            assertEquals("Reopened Spotlight must reset scroll to top", 0, scroll.scrollY)

            // 5) Aggressive memory trim while closed releases cachedSpotlight cleanly.
            method("closeSearch", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            assertNotNull("cachedSpotlight should remain warm right after close", field("cachedSpotlight").get(home))
            home.trimMemoryCaches(aggressive = true)
            assertNull("Aggressive memory trim while closed must release cachedSpotlight", field("cachedSpotlight").get(home))
        }
    }

    @Test fun v193_spotlightUsesSoftSpringsSharedPillMorphAndSmoothPullHandoff() {
        fixtureWithApps((1..40).map { "App %02d".format(it) }) { home, _, _, traverse ->
            val pull = field("pullSearch").get(home) as HomeSearchPullView
            pull.setPull(0.1f, false)
            val earlyAlpha = pull.alpha
            pull.setPull(0.4f, false)
            val middleAlpha = pull.alpha
            pull.setPull(0.8f, true)
            assertTrue("pull preview must fade in progressively", earlyAlpha < middleAlpha && middleAlpha < pull.alpha)
            pull.hide(false)

            method("openSearchSheet", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            traverse()
            val overlay = field("searchOverlay").get(home) as ViewGroup
            val pill = overlay.findViewWithTag<View>("searchBarPill")
            val dock = overlay.findViewWithTag<View>("searchBottomDock")
            assertNotNull(field("pendingSearchIme").get(home))
            val morph = method("computeSearchPillMorphDelta", View::class.java, View::class.java, Boolean::class.javaPrimitiveType!!)
            val resting = morph.invoke(home, pill, dock, true) as FloatArray
            dock.translationY = -100f
            val lifted = morph.invoke(home, pill, dock, true) as FloatArray
            assertEquals("IME-lifted capsule must target the same home button", resting[1] + 100f, lifted[1], 0.01f)
            dock.translationY = 0f

            method("closeSearch", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            assertNull("closing must cancel deferred keyboard", field("pendingSearchIme").get(home))
            assertNull(field("pendingSearchCloseBtnAnim").get(home))
            val homeButton = field("searchButton").get(home) as View
            assertEquals(0f, homeButton.translationY, 0.01f)
            assertEquals(1f, homeButton.alpha, 0.01f)

            method("openSearchSheet", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            traverse()
            assertSame("rapid reopen must reuse the warmed overlay", overlay, field("searchOverlay").get(home))
            method("closeSearch", Boolean::class.javaPrimitiveType!!).invoke(home, false)
        }
    }

    @Test fun v194_appDrawerFiltersByLongPressAndRestoresAllApps() {
        fixtureWithApps(listOf("Apple", "Amazon", "Browser", "ألعاب", "إعدادات")) { home, _, _, traverse ->
            home.setActive(true)
            val pull = field("pullSearch").get(home) as HomeSearchPullView
            pull.setPull(.8f, true)
            pull.setPull(.4f, false)
            assertEquals("اترك للإلغاء", pull.contentDescription.toString())
            pull.hide(false)
            val drawer = method("openAppDrawer").invoke(home) as HomeAppDrawerView
            traverse()
            val grid = drawer.findViewWithTag<android.widget.GridView>("appDrawerGrid")
            assertEquals(5, grid.adapter.count)
            val letter = drawer.findViewWithTag<View>("appDrawerLetter:A")
            assertNotNull(letter)
            assertTrue(letter.performLongClick())
            assertEquals("holding a letter keeps all apps visible", 5, grid.adapter.count)
            val preview = HomeAppDrawerView::class.java.getDeclaredField("previewLetter").apply { isAccessible = true }
            assertEquals("A", preview.get(drawer))
            assertEquals(View.VISIBLE, drawer.findViewWithTag<View>("appDrawerLetterBubble").visibility)
            HomeAppDrawerView::class.java.getDeclaredMethod("finishLetterPreview").apply { isAccessible = true }.invoke(drawer)
            assertNull(preview.get(drawer))
            drawer.findViewWithTag<View>("appDrawerLetter:الكل").performClick()
            assertEquals(5, grid.adapter.count)
            assertEquals("ا", HomeAppDrawerView.letter("إعدادات"))
            assertTrue(home.goHome())
            assertNull(field("appDrawer").get(home))
        }
    }

    @Test fun v194_swipingUpFromLowerHomeOpensDrawerAndBackClosesIt() {
        fixtureWithApps(listOf("Apple", "Browser")) { home, _, _, traverse ->
            home.setActive(true); traverse()
            val t = 12000L
            fun send(action: Int, dt: Long, y: Float) {
                val event = android.view.MotionEvent.obtain(t, t + dt, action, 200f, y, 0)
                home.dispatchTouchEvent(event); event.recycle()
            }
            send(android.view.MotionEvent.ACTION_DOWN, 0, 780f)
            send(android.view.MotionEvent.ACTION_MOVE, 40, 700f)
            send(android.view.MotionEvent.ACTION_UP, 80, 680f)
            assertNotNull("upward Home gesture opens the app library", field("appDrawer").get(home))
            assertTrue(home.goHome())
            assertNull(field("appDrawer").get(home))
        }
    }

    @Test fun v195_appDrawerUsesBlurVerticalRecyclingAndHomeIconStyling() {
        fixtureWithApps((1..90).map { "App %02d".format(it) }) { home, controller, _, traverse ->
            home.setActive(true)
            val drawer = method("openAppDrawer").invoke(home) as HomeAppDrawerView
            traverse()
            val blur = drawer.findViewWithTag<View>("appDrawerBlur")
            val content = drawer.findViewWithTag<View>("appDrawerContent")
            val list = drawer.findViewWithTag<android.widget.GridView>("appDrawerGrid")
            assertNotNull(blur); assertNotNull(content); assertNotNull(list)
            assertTrue("library must reuse Spotlight's preblurred wallpaper renderer", blur.javaClass.name.contains("SearchBlurBackdropView"))
            assertTrue("content moves while the blur remains stationary", content.translationY > 0f && blur.translationY == 0f)
            assertEquals(90, list.adapter.count)
            assertTrue("large library must recycle a bounded number of tiles", list.childCount < 45)
            assertEquals("library uses a four-column grid", 4, list.numColumns)
            val first = list.adapter.getView(0, null, list)
            val tile = descendants(first).filterIsInstance<HomeSurfaceFrame>().first()
            val matte = HomeSurfaceFrame::class.java.getDeclaredField("matte").apply { isAccessible = true }
            assertEquals("drawer icon uses the same dark matte tile as Home", controller.iconMode == HomeIconMode.DARK, matte.getBoolean(tile))
            val img = descendants(tile).filterIsInstance<android.widget.ImageView>().first()
            assertTrue("dark Home icons use inset glyphs", img.paddingLeft > 0)
            val recycled = list.adapter.getView(1, first, list)
            assertSame("scroll rebinds the existing row", first, recycled)
            drawer.settleOpen(0f)
            method("closeAppDrawer", Boolean::class.javaPrimitiveType!!).invoke(home, false)
        }
    }

    @Test fun v196_drawerShowsGridAndRealCategoryFilters() {
        fixtureWithApps(listOf("Apple", "Arcade", "Browser")) { home, _, apps, traverse ->
            home.setActive(true)
            val drawer = method("openAppDrawer").invoke(home) as HomeAppDrawerView
            traverse()
            val grid = drawer.findViewWithTag<android.widget.GridView>("appDrawerGrid")
            assertEquals(4, grid.numColumns)
            assertNotNull(drawer.findViewWithTag<View>("appDrawerAlphabet"))
            assertNotNull(drawer.findViewWithTag<View>("appDrawerCategories"))
            assertEquals("ألعاب", HomeAppDrawerView.categoryLabel(android.content.pm.ApplicationInfo.CATEGORY_GAME))
            assertNull(HomeAppDrawerView.categoryLabel(android.content.pm.ApplicationInfo.CATEGORY_UNDEFINED))
            val categories = HomeAppDrawerView::class.java.getDeclaredField("categoryByPackage").apply { isAccessible = true }
            categories.set(drawer, mapOf(apps[1].component.packageName to "ألعاب"))
            HomeAppDrawerView::class.java.getDeclaredMethod("renderCategories").apply { isAccessible = true }.invoke(drawer)
            drawer.findViewWithTag<View>("appDrawerCategory:ألعاب").performClick()
            assertEquals(1, grid.adapter.count)
            assertEquals("Arcade", (grid.adapter.getItem(0) as LaunchableApp).label)
            drawer.findViewWithTag<View>("appDrawerCategory:الكل").performClick()
            assertEquals(3, grid.adapter.count)
            method("closeAppDrawer", Boolean::class.javaPrimitiveType!!).invoke(home, false)
        }
    }

    @Test fun v196_dragShadowAndFolderMovesPreserveLiveGlassState() {
        fixtureWithApps(listOf("One", "Two")) { home, controller, apps, traverse ->
            home.setActive(true)
            val folder = HomeItem("glassFolder", "folder", "${apps[0].key}\n${apps[1].key}", page = 0, cell = 3)
            controller.layout.items.add(folder)
            method("rebuild").invoke(home); traverse(); traverse()
            val wrapper = descendants(home).first { it.tag == folder.id } as HomeEditItemView
            val glass = descendants(wrapper).filterIsInstance<HomeGlassFrame>().single()
            val needs = HomeGlassFrame::class.java.getDeclaredField("needsGlassRefresh").apply { isAccessible = true }
            val pending = HomeGlassFrame::class.java.getDeclaredField("pendingGlassRedraw").apply { isAccessible = true }
            val lastX = HomeGlassFrame::class.java.getDeclaredField("lastDrawnGx").apply { isAccessible = true }
            val hasDrawn = HomeGlassFrame::class.java.getDeclaredField("hasDrawnOnce").apply { isAccessible = true }
            needs.setBoolean(glass, true); pending.setBoolean(glass, true)
            lastX.setFloat(glass, 123f); hasDrawn.setBoolean(glass, true)
            val shadow = Class.forName("com.oclock.liquidglass.SafeDragShadowBuilder")
                .getDeclaredConstructor(View::class.java, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
                .apply { isAccessible = true }
            shadow.newInstance(wrapper, 20f, 20f)
            assertTrue("software drag snapshot must not consume a hardware redraw", needs.getBoolean(glass) && pending.getBoolean(glass))
            assertEquals("software snapshot must not replace hardware transform", 123f, lastX.getFloat(glass), .01f)
            assertFalse("snapshot flag must be restored", HomeGlassFrame.dragShadowSnapshotMode)

            val session = HomeDragSession(controller.layout, folder.id)
            field("dragId").set(home, folder.id); field("dragSession").set(home, session)
            val moved = session.preview(0, 6)!!
            needs.setBoolean(glass, false); pending.setBoolean(glass, false)
            method("applyEditLayout", List::class.java).invoke(home, moved)
            assertTrue("moving a folder must mark its refraction dirty", needs.getBoolean(glass))
            needs.setBoolean(glass, false); pending.setBoolean(glass, false)
            method("finishDrag", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            assertTrue("cancel or return to its old slot must refresh the live glass", needs.getBoolean(glass))
        }
    }

    @Test fun v197_letterPreviewDrawerSwipeAndSearchHandoff() {
        fixtureWithApps(listOf("Alpha", "Another", "Browser", "Camera")) { home, _, _, traverse ->
            home.setActive(true)
            val drawer = method("openAppDrawer").invoke(home) as HomeAppDrawerView
            traverse()
            drawer.setDragProgress(1f)
            traverse()
            assertTrue("search bar uses the real Liquid Glass renderer", drawer.findViewWithTag<View>("appDrawerSearch") is HomeGlassFrame)
            val grid = drawer.findViewWithTag<android.widget.GridView>("appDrawerGrid")
            drawer.findViewWithTag<View>("appDrawerLetter:A").performLongClick()
            assertEquals("letter preview must not filter or remove other apps", 4, grid.adapter.count)
            val bubble = drawer.findViewWithTag<ViewGroup>("appDrawerLetterBubble")
            assertEquals("A", descendants(bubble).filterIsInstance<TextView>().first().text.toString())
            HomeAppDrawerView::class.java.getDeclaredMethod("finishLetterPreview").apply { isAccessible = true }.invoke(drawer)
            val t = 21000L
            fun event(action: Int, dt: Long, y: Float) {
                val e = android.view.MotionEvent.obtain(t, t + dt, action, 200f, y, 0)
                drawer.dispatchTouchEvent(e); e.recycle()
            }
            event(android.view.MotionEvent.ACTION_DOWN, 0, 80f)
            event(android.view.MotionEvent.ACTION_MOVE, 50, 150f)
            event(android.view.MotionEvent.ACTION_UP, 100, 210f)
            assertNull("downward swipe from the top dismisses the app drawer", field("appDrawer").get(home))

            val reopened = method("openAppDrawer").invoke(home) as HomeAppDrawerView
            traverse()
            reopened.findViewWithTag<View>("appDrawerSearch").performClick()
            assertNotNull("search handoff should be deferred while the drawer softens away", field("pendingDrawerSearch").get(home))
            assertTrue("Home/back cancels a pending search handoff", home.goHome())
            assertNull(field("pendingDrawerSearch").get(home))
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun v197_softwarePhotoWidgetSnapshotIsRoundedAtAllCorners() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val frame = HomeSurfaceFrame(activity, 25f, matte = false)
        frame.addView(View(activity).apply { setBackgroundColor(Color.RED) }, FrameLayout.LayoutParams(-1, -1))
        frame.measure(View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, 100, 100)
        val image = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            frame.draw(Canvas(image))
            assertEquals("photo content stays inside the top-left rounded edge", 0, Color.alpha(image.getPixel(0, 0)))
            assertEquals("photo content stays inside the bottom-right rounded edge", 0, Color.alpha(image.getPixel(99, 99)))
            assertEquals("photo remains visible in the middle", Color.RED, image.getPixel(50, 50))
        } finally { image.recycle(); activity.finish() }
    }

    @Test fun v198_railTracksGridAndLabelsStayBounded() {
        val names = (0 until 20).map { "Alpha %02d".format(it) } +
            (0 until 20).map { "Browser %02d".format(it) } +
            (0 until 20).map { "Camera %02d".format(it) }
        fixtureWithApps(names) { home, _, _, traverse ->
            home.setActive(true)
            val drawer = method("openAppDrawer").invoke(home) as HomeAppDrawerView
            drawer.setDragProgress(1f)
            fun layoutDrawer() {
                drawer.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(860, View.MeasureSpec.EXACTLY))
                drawer.layout(0, 0, 400, 860)
            }
            layoutDrawer()
            val grid = drawer.findViewWithTag<android.widget.GridView>("appDrawerGrid")
            assertTrue("grid must be measured and have visible children", grid.width > 0 && grid.childCount > 0)
            val marker = drawer.findViewWithTag<View>("appDrawerAlphabetMarker")
            val markerKey = HomeAppDrawerView::class.java.getDeclaredField("markerKey").apply { isAccessible = true }
            assertEquals("الكل", markerKey.get(drawer))
            // Robolectric does not reliably synthesize GridView scroll callbacks;
            // exercise the same section handler that the framework listener invokes.
            val updateSection = HomeAppDrawerView::class.java.getDeclaredMethod("updateRailForVisibleSection", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }
            updateSection.invoke(drawer, 20, 20, 60)
            assertEquals("scrolling to the B section moves the same marker", "B", markerKey.get(drawer))
            assertSame(marker, drawer.findViewWithTag<View>("appDrawerAlphabetMarker"))
            updateSection.invoke(drawer, 0, 20, 60)
            assertEquals("returning to the top restores all", "الكل", markerKey.get(drawer))
            drawer.findViewWithTag<View>("appDrawerLetter:C").performClick()
            assertEquals("a letter tap also selects the marker", "C", markerKey.get(drawer))

            val labels = listOf("خرائط", "متجر Play", "ملاحظات Keep", "تمام لوحة المفاتيح العربية")
            val mixed = labels.mapIndexed { i, label -> LaunchableApp(ComponentName("mixed.$i", "Main"), label, ColorDrawable(Color.WHITE)) }
            drawer.updateApps(mixed); layoutDrawer()
            assertEquals("category or data reset returns marker to all", "الكل", markerKey.get(drawer))
            for (i in 0 until grid.childCount) {
                val cell = grid.getChildAt(i) as ViewGroup
                val label = descendants(cell).filterIsInstance<TextView>().first()
                assertEquals("cell geometry is stable regardless of locale", View.LAYOUT_DIRECTION_LTR, cell.layoutDirection)
                assertEquals(View.TEXT_DIRECTION_FIRST_STRONG, label.textDirection)
                assertTrue("the entire label is constrained inside its own cell", label.left >= 0 && label.right <= cell.width && label.width > 0)
                assertTrue("long labels use at most two lines", label.lineCount <= 2)
                assertEquals((grid.adapter.getItem(grid.firstVisiblePosition + i) as LaunchableApp).label, label.text.toString())
            }
            val cell = grid.adapter.getView(0, null, grid)
            val recycled = grid.adapter.getView(1, cell, grid)
            assertSame(cell, recycled)
            assertEquals((grid.adapter.getItem(1) as LaunchableApp).label, descendants(recycled).filterIsInstance<TextView>().first().text.toString())
            val content = drawer.findViewWithTag<View>("appDrawerContent")
            drawer.setDragProgress(.5f)
            assertEquals("opening does not blend the entire grid as a full-screen layer", 1f, content.alpha, .001f)
        }
    }

    @Test fun v199_editSwipeDoesNotStartDragButHoldDoes() {
        val ac = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = ac.get()
        val pager = HomeWorkspacePager(activity) { _ -> }
        val page = FrameLayout(activity)
        var starts = 0
        val tile = HomeEditItemView(activity, { true }, false, {}, { _, _ -> }, {}, {})
        tile.setOnLongClickListener { starts++; true }
        page.addView(tile, FrameLayout.LayoutParams(140, 140))
        pager.addView(page, FrameLayout.LayoutParams(-1, -1))
        pager.addView(FrameLayout(activity), FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(pager)
        pager.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        pager.layout(0, 0, 400, 800)
        fun dispatch(action: Int, down: Long, time: Long, x: Float) {
            val e = android.view.MotionEvent.obtain(down, time, action, x, 80f, 0)
            pager.dispatchTouchEvent(e); e.recycle()
        }
        try {
            dispatch(android.view.MotionEvent.ACTION_DOWN, 1000, 1000, 100f)
            dispatch(android.view.MotionEvent.ACTION_MOVE, 1000, 1050, 25f)
            dispatch(android.view.MotionEvent.ACTION_UP, 1000, 1080, 25f)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(700))
            assertEquals("a quick horizontal swipe must not move a tile", 0, starts)
            pager.showPage(0, false)
            dispatch(android.view.MotionEvent.ACTION_DOWN, 2000, 2000, 100f)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(700))
            assertEquals("holding an item deliberately starts rearrangement", 1, starts)
            dispatch(android.view.MotionEvent.ACTION_UP, 2000, 2750, 100f)
        } finally { pager.stop(); ac.pause().stop().destroy() }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun v199_folderLensPaintDoesNotLeakSnapshotAlpha() {
        val ac = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = ac.get()
        val shell = FrameLayout(activity)
        val state = LiquidGlassShaders.BackdropState()
        val perf = PerfMonitor(activity)
        val glass = HomeGlassFrame(activity, state, perf, shell, 18f, 1.32f)
        shell.addView(glass, FrameLayout.LayoutParams(80, 80)); activity.setContentView(shell)
        shell.measure(View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
        shell.layout(0, 0, 80, 80)
        val image = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        val wall = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        try {
            val paintField = HomeGlassFrame::class.java.getDeclaredField("paint").apply { isAccessible = true }
            val paint = paintField.get(glass) as android.graphics.Paint
            HomeGlassFrame.fastBlurSnapshotMode = true
            glass.draw(Canvas(image))
            assertEquals("fast snapshots restore the live paint alpha", 255, paint.alpha)
            HomeGlassFrame.fastBlurSnapshotMode = false
            state.wallBitmap = wall
            image.eraseColor(Color.TRANSPARENT); glass.draw(Canvas(image))
            val first = image.getPixel(40, 40)
            image.eraseColor(Color.TRANSPARENT); glass.draw(Canvas(image))
            val second = image.getPixel(40, 40)
            assertEquals("repeated lens draws cannot inherit the previous sheen alpha", first, second)
            assertTrue("wallpaper remains visibly sampled", Color.red(second) > 180 && Color.alpha(second) > 240)
        } finally {
            HomeGlassFrame.fastBlurSnapshotMode = false
            image.recycle(); wall.recycle(); perf.shutdown(); ac.pause().stop().destroy()
        }
    }

    @Test fun v199_newWidgetFocusesItsActualPageAndDrawerWarms() {
        fixture { home, controller, _, traverse ->
            home.setActive(true)
            controller.layout.items.clear()
            repeat(LauncherLayout.COLUMNS * LauncherLayout.ROWS) { index ->
                controller.layout.items.add(HomeItem("fill$index", "app", "missing$index", page = 0, cell = index))
            }
            controller.persist(); traverse()
            val widget = controller.addBuiltin("clock", 0)
            assertNotNull(widget)
            assertEquals("a full current page places the widget on the next page", 1, widget!!.page)
            val pager = field("pager").get(home) as HomeWorkspacePager
            assertEquals("Home follows the page on which the widget was placed", widget.page, pager.currentPage)
            pager.showPage(widget.page, false)
            (field("warmDrawerTask").get(home) as Runnable).run()
            val cached = field("warmAppDrawer").get(home) as HomeAppDrawerView
            val drawer = method("openAppDrawer").invoke(home) as HomeAppDrawerView
            assertSame("first swipe reuses the prepared drawer", cached, drawer)
            val content = drawer.findViewWithTag<View>("appDrawerContent")
            assertTrue("at zero progress the drawer starts below the viewport", content.translationY >= home.height - 1f)
        }
    }

    @Test fun v1910_fastFlickPagesAndSlowEditMovementDrags() {
        val ac = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = ac.get()
        val pager = HomeWorkspacePager(activity) { _ -> }
        val page = FrameLayout(activity)
        var starts = 0
        val tile = HomeEditItemView(activity, { true }, false, {}, { _, _ -> }, {}, {})
        tile.setOnLongClickListener { starts++; true }
        page.addView(tile, FrameLayout.LayoutParams(180, 180))
        pager.addView(page, FrameLayout.LayoutParams(-1, -1))
        pager.addView(FrameLayout(activity), FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(pager)
        pager.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        pager.layout(0, 0, 400, 800)
        fun event(action: Int, down: Long, time: Long, x: Float, y: Float = 80f) {
            val e = android.view.MotionEvent.obtain(down, time, action, x, y, 0)
            pager.dispatchTouchEvent(e); e.recycle()
        }
        try {
            assertTrue(pager.isFastEditPageSwipe(-35f, 2f, -900f))
            assertFalse(pager.isFastEditPageSwipe(-35f, 2f, -180f))
            assertFalse("vertical movements must never become page flicks", pager.isFastEditPageSwipe(-35f, 80f, -1200f))
            event(android.view.MotionEvent.ACTION_DOWN, 1000, 1000, 140f)
            event(android.view.MotionEvent.ACTION_MOVE, 1000, 1030, 95f)
            event(android.view.MotionEvent.ACTION_MOVE, 1000, 1060, 40f)
            event(android.view.MotionEvent.ACTION_UP, 1000, 1080, 20f)
            assertEquals("fast swipe over an app pages instead of dragging", 0, starts)
            assertEquals("fast flick advances the page", 1, pager.currentPage)
            pager.showPage(0, false)
            event(android.view.MotionEvent.ACTION_DOWN, 2000, 2000, 140f)
            val candidateField = HomeWorkspacePager::class.java.getDeclaredField("editTouchCandidate").apply { isAccessible = true }
            assertSame("tile registers its touch with the pager", tile, candidateField.get(pager))
            event(android.view.MotionEvent.ACTION_MOVE, 2000, 2080, 132f)
            assertSame("a small slow movement remains owned by the tile", tile, candidateField.get(pager))
            event(android.view.MotionEvent.ACTION_MOVE, 2000, 2150, 120f)
            event(android.view.MotionEvent.ACTION_MOVE, 2000, 2180, 105f)
            assertEquals("slow motion over an app starts moving immediately", 1, starts)
            event(android.view.MotionEvent.ACTION_UP, 2000, 2190, 105f)
            assertEquals("moving an item must not change the page", 0, pager.currentPage)
            event(android.view.MotionEvent.ACTION_DOWN, 3000, 3000, 140f)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(230))
            assertEquals("a short hold also starts moving without the old long delay", 2, starts)
            event(android.view.MotionEvent.ACTION_CANCEL, 3000, 3240, 140f)
        } finally { pager.stop(); ac.pause().stop().destroy() }
    }

    @Test fun v1914_recycledDrawerLabelsKeepTheirColumnGeometry() {
        val names = (0 until 37).map { "Alpha %02d".format(it) } +
            listOf("RAR", "RP Grand", "SHAREit", "خرائط Google", "ملاحظات طويلة جدا للاختبار") +
            (0 until 30).map { "Zulu %02d".format(it) }
        fixtureWithApps(names) { home, _, _, traverse ->
            home.setActive(true)
            val drawer = method("openAppDrawer").invoke(home) as HomeAppDrawerView
            drawer.setDragProgress(1f); traverse()
            val grid = drawer.findViewWithTag<android.widget.GridView>("appDrawerGrid")
            fun layoutDrawer() {
                drawer.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(860, View.MeasureSpec.EXACTLY))
                drawer.layout(0, 0, 400, 860)
            }
            for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                drawer.layoutDirection = direction; layoutDrawer()
                drawer.findViewWithTag<View>("appDrawerLetter:R").performLongClick(); layoutDrawer()
                for (i in 0 until grid.childCount) {
                    val cell = grid.getChildAt(i) as ViewGroup
                    val tile = cell.getChildAt(0); val label = cell.getChildAt(1) as TextView
                    assertEquals("label always fills its own column", cell.width, label.width)
                    assertEquals("label never shifts left after a jump", 0, label.left)
                    assertEquals("icon and label share the same centre", cell.width / 2f, (tile.left + tile.right) / 2f, 1f)
                    assertEquals("label text stays bound to the recycled item", (grid.adapter.getItem(grid.firstVisiblePosition + i) as LaunchableApp).label, label.text.toString())
                }
                val rar = (0 until grid.adapter.count).first { (grid.adapter.getItem(it) as LaunchableApp).label == "RAR" }
                var reused: View? = null
                for (index in listOf(rar, 0, rar + 1, rar)) {
                    reused = grid.adapter.getView(index, reused, grid)
                    val cell = reused as ViewGroup
                    cell.measure(View.MeasureSpec.makeMeasureSpec(82, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(106, View.MeasureSpec.EXACTLY))
                    cell.layout(0, 0, 82, 106)
                    val tile = cell.getChildAt(0); val label = cell.getChildAt(1) as TextView
                    assertEquals(82, label.width); assertEquals(0, label.left)
                    assertEquals(41f, (tile.left + tile.right) / 2f, .5f)
                    assertTrue("short names must not wrap into fragments", index != rar || label.lineCount == 1)
                }
                HomeAppDrawerView::class.java.getDeclaredMethod("finishLetterPreview").apply { isAccessible = true }.invoke(drawer)
            }
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun v1914_softwareLensStaysRoundedAndSmooth() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val perf = PerfMonitor(activity.get())
        val wall = android.graphics.Bitmap.createBitmap(160, 160, android.graphics.Bitmap.Config.ARGB_8888)
        val output = android.graphics.Bitmap.createBitmap(80, 80, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            wall.eraseColor(Color.rgb(90, 90, 90))
            val backdrop = LiquidGlassShaders.BackdropState()
            backdrop.updateWallAndSubject(wall, null, false, 160, 160, 1f)
            val root = FrameLayout(activity.get())
            root.layout(0, 0, 160, 160)
            val glass = HomeGlassFrame(activity.get(), backdrop, perf, root, 18f, 1.32f)
            root.addView(glass, FrameLayout.LayoutParams(80, 80))
            glass.measure(View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
            glass.layout(0, 0, 80, 80)
            glass.draw(android.graphics.Canvas(output))
            assertEquals("software lens keeps transparent rounded corners", 0, Color.alpha(output.getPixel(0, 0)))
            assertEquals("software lens has no hard inner square on a uniform background", output.getPixel(36, 36), output.getPixel(44, 44))
            assertTrue("glass body is still visible", Color.alpha(output.getPixel(40, 40)) > 0)
        } finally { output.recycle(); wall.recycle(); perf.shutdown(); activity.pause().stop().destroy() }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun v1913_menuBridgeNeverDrawsRemoteStreaks() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val bridge = MenuGooBridgeView(activity)
        bridge.layout(0, 0, 400, 860)
        bridge.setEdgeColors(Color.WHITE)
        fun update(x: Float, y: Float) = bridge.updateGeometry(200f, 400f, 60f, x, y, 70f, true, .8f, .8f, .45f, 0f)
        update(210f, 430f)
        assertEquals(View.VISIBLE, bridge.visibility)
        val bitmap = android.graphics.Bitmap.createBitmap(400, 860, android.graphics.Bitmap.Config.ARGB_8888)
        bridge.draw(android.graphics.Canvas(bitmap))
        var localPixels = 0; var farPixels = 0
        for (y in 300 until 500) for (x in 0 until 400) {
            if (Color.alpha(bitmap.getPixel(x, y)) > 0) {
                if (x in 140..270) localPixels++ else farPixels++
            }
        }
        assertTrue("the local liquid tether remains visible", localPixels > 0)
        assertEquals("the tether must not paint streaks far from its icon", 0, farPixels)
        update(10f, 430f)
        assertEquals("a detached horizontal endpoint must never draw", View.GONE, bridge.visibility)
        update(210f, 800f)
        assertEquals("a detached vertical endpoint must never draw", View.GONE, bridge.visibility)
        update(Float.NaN, 430f)
        assertEquals("invalid geometry must never draw", View.GONE, bridge.visibility)
        bitmap.recycle()
        activity.finish()
    }

    @Test fun v1913_reopeningMenuCleansInterruptedClose() {
        fixture { home, controller, _, traverse ->
            home.setActive(true); traverse()
            val first = controller.layout.items.first { it.id == "a" }
            val second = controller.layout.items.first { it.id == "b" }
            method("showItemMenu", HomeItem::class.java).invoke(home, first); traverse()
            val old = field("glassOverlay").get(home) as FrameLayout
            val oldPanel = old.getChildAt(0) as MenuDragPanel
            oldPanel.applyMorphProgress(.45f)
            method("closeGlassSheet", Boolean::class.javaPrimitiveType!!).invoke(home, true)
            method("showItemMenu", HomeItem::class.java).invoke(home, second); traverse()
            assertNull("interrupted closing menu is removed", old.parent)
            assertNull("old animation cannot control the new anchor", oldPanel.onMorphProgress)
            val current = field("glassOverlay").get(home) as FrameLayout
            assertNotSame(old, current)
            val panel = current.getChildAt(0) as MenuDragPanel
            panel.applyMorphProgress(.45f)
            assertTrue("new animation retains its own anchor", descendants(home).first { it.tag == "b" }.scaleY > 1f)
            assertEquals("panel uses a physical left origin even in RTL", 0, panel.left)
            method("closeGlassSheet", Boolean::class.javaPrimitiveType!!).invoke(home, false)
            assertNull(current.parent)
            assertNull(field("closingMenuOverlay").get(home))
        }
    }

    @Test fun v1912_softLensOnlyOnDockAndDrawerSearch() {
        fixture { home, controller, apps, traverse ->
            home.setActive(true)
            val dock = field("dock").get(home) as HomeGlassFrame
            assertTrue("dock uses the soft optical profile", dock.softRefraction)
            val folder = HomeItem("soft-test-folder", "folder", "${apps[0].key}\n${apps[1].key}", cell = 4)
            controller.layout.items.add(folder)
            method("rebuild").invoke(home); traverse()
            val wrapper = descendants(home).first { it.tag == folder.id } as HomeEditItemView
            assertFalse("folder glass retains its own optics", descendants(wrapper).filterIsInstance<HomeGlassFrame>().single().softRefraction)
            val drawer = method("openAppDrawer").invoke(home) as HomeAppDrawerView
            traverse(); drawer.setDragProgress(1f); traverse()
            val search = drawer.findViewWithTag<HomeGlassFrame>("appDrawerSearch")
            val bubble = drawer.findViewWithTag<HomeGlassFrame>("appDrawerLetterBubble")
            assertTrue("drawer search uses the soft optical profile", search.softRefraction)
            assertFalse("letter bubble retains the default glass", bubble.softRefraction)
            search.performClick()
            assertNotNull("search remains tappable with the new optical profile", field("pendingDrawerSearch").get(home))
        }
    }

    @Test fun v1911_pageOutsideGridAndLiquidDots() {
        fixture { home, controller, apps, traverse ->
            home.setActive(true)
            controller.layout.items.add(HomeItem("other-page", "app", apps[0].key, page = 1, cell = 0))
            controller.persist(); traverse()
            home.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(860, View.MeasureSpec.EXACTLY))
            home.layout(0, 0, 400, 860)
            val pager = field("pager").get(home) as HomeWorkspacePager
            val dots = field("dots").get(home) as HomePageDotsView
            val dock = field("dock").get(home) as HomeGlassFrame
            assertTrue("test requires two actual pages", pager.childCount >= 2)
            assertTrue("dots are placed below the app grid", dots.top >= pager.bottom)
            assertEquals("dock lens is measured to the actual dock width", dock.width.toFloat(),
                (HomeGlassFrame::class.java.getDeclaredField("rect").apply { isAccessible = true }.get(dock) as android.graphics.RectF).width(), .01f)
            assertTrue(dots.contentDescription.toString().contains("1"))
            fun swipe(y: Float, down: Long, start: Float, end: Float) {
                fun send(action: Int, dt: Long, x: Float) {
                    val e = android.view.MotionEvent.obtain(down, down + dt, action, x, y, 0)
                    home.dispatchTouchEvent(e); e.recycle()
                }
                send(android.view.MotionEvent.ACTION_DOWN, 0, start)
                send(android.view.MotionEvent.ACTION_MOVE, 35, (start + end) / 2)
                send(android.view.MotionEvent.ACTION_MOVE, 65, end)
                send(android.view.MotionEvent.ACTION_UP, 80, end)
            }
            swipe((dots.top + dots.bottom) / 2f, 5000, 310f, 100f)
            assertEquals("horizontal swipe alongside dots changes page", 1, pager.currentPage)
            assertTrue(dots.contentDescription.toString().contains("2"))
            pager.showPage(0, false)
            swipe((pager.top / 2).toFloat(), 6000, 310f, 100f)
            assertEquals("horizontal swipe above the grid changes page", 1, pager.currentPage)
            pager.showPage(0, false)
            swipe((dock.top + dock.bottom) / 2f, 7000, 310f, 100f)
            assertEquals("horizontal swipe in the lower dock also changes page", 1, pager.currentPage)
            dots.setPages(2, 1, 0f)
            dots.setScrollPosition(.55f)
            val position = HomePageDotsView::class.java.getDeclaredField("position").apply { isAccessible = true }.getFloat(dots)
            assertEquals("indicator follows fractional finger progress", .55f, position, .001f)
            assertNotNull("the trailing liquid shape has its own spring", HomePageDotsView::class.java.getDeclaredField("spring").apply { isAccessible = true }.get(dots))
        }
    }

    private fun method(name:String,vararg args:Class<*>)=LauncherHomeView::class.java.getDeclaredMethod(name,*args).apply { isAccessible=true }
    private fun fixture(test:(LauncherHomeView,LauncherController,List<LaunchableApp>,()->Unit)->Unit) = fixtureWithApps(listOf("A","B"),test)
    private fun fixtureWithApps(appNames:List<String>, test:(LauncherHomeView,LauncherController,List<LaunchableApp>,()->Unit)->Unit) {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        val prefs=activity.getSharedPreferences("glass_home_v1",0)
        prefs.edit().clear().putBoolean("seeded",true).putBoolean("apps_seeded",true).commit()
        val controller=LauncherController(activity) {}; val perf=PerfMonitor(activity)
        val apps=appNames.mapIndexed { i,name -> LaunchableApp(ComponentName("pkg.$name","Main"),name,ColorDrawable(if(i%2==0) Color.WHITE else Color.BLUE)) }
        LauncherController::class.java.getDeclaredField("apps").apply { isAccessible=true }.set(controller,apps)
        controller.layout.items.clear(); controller.layout.items.addAll(listOf(HomeItem("a","app",apps[0].key),HomeItem("b","app",apps[1].key,cell=1)))
        val root=FrameLayout(activity); activity.setContentView(root)
        val home=LauncherHomeView(activity,controller,LiquidGlassShaders.BackdropState(),perf,root,{},{},{ "" to false },{},{})
        root.addView(home,FrameLayout.LayoutParams(-1,-1)); home.visibility=View.VISIBLE
        fun traverse() {
            root.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(860,View.MeasureSpec.EXACTLY))
            root.layout(0,0,400,860)
        }
        try { traverse(); traverse(); test(home,controller,apps,::traverse) }
        finally { home.close(); controller.close(); perf.shutdown(); prefs.edit().clear().commit(); ac.pause().stop().destroy() }
    }
}
