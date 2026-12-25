package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.9.96 — first step of the iOS-style landscape home screen. */
class HomeLandscapePolicyTest {

    @Test fun portraitKeepsTodaysMetrics() {
        assertTrue(!HomeLandscapePolicy.isLandscape(1080, 2400))
        assertEquals(HomeLandscapePolicy.PORTRAIT_COLUMNS, HomeLandscapePolicy.columns(1080, 2400))
        assertEquals(HomeLandscapePolicy.PORTRAIT_ICON_DP, HomeLandscapePolicy.iconSizeDp(1080, 2400), 0.0001f)
    }

    @Test fun landscapeGetsAnExtraColumnAndSmallerIcons() {
        assertTrue(HomeLandscapePolicy.isLandscape(2400, 1080))
        assertEquals(HomeLandscapePolicy.LANDSCAPE_COLUMNS, HomeLandscapePolicy.columns(2400, 1080))
        assertTrue(HomeLandscapePolicy.iconSizeDp(2400, 1080) < HomeLandscapePolicy.iconSizeDp(1080, 2400))
    }

    @Test fun rowsFollowTheAvailableLandscapeHeight() {
        // 1080 px at 3x = 360 dp; ~120 dp reserved → 2 rows of 54+34 dp.
        val rows = HomeLandscapePolicy.rows(2400, 1080, 3f, 90f, 40f)
        assertTrue("rows=$rows", rows in 2..HomeLandscapePolicy.LANDSCAPE_MAX_ROWS)
    }

    @Test fun everyWidgetSharesOneCellSize() {
        val cells = HomeLandscapePolicy.uniformCells(2400, 1080, 3f, count = 5)
        assertEquals(5, cells.size)
        assertTrue(cells.all { it == cells[0] })
    }

    @Test fun landscapeNeverInflatesWidgets() {
        val portrait = HomeLandscapePolicy.widgetCellPx(1080, 2400, 3f)
        val landscape = HomeLandscapePolicy.widgetCellPx(2400, 1080, 3f)
        assertTrue("landscape $landscape must not exceed portrait $portrait", landscape <= portrait)
        // …and it stays inside the iOS-like band.
        val minPx = (HomeLandscapePolicy.WIDGET_CELL_MIN_DP * 3f).toInt()
        val maxPx = (HomeLandscapePolicy.WIDGET_CELL_MAX_DP * 3f).toInt()
        assertTrue(landscape in minPx..maxPx)
    }

    @Test fun userScaleIsClampedAndStillUniform() {
        val small = HomeLandscapePolicy.uniformCells(1080, 2400, 3f, 3, userScale = 0.1f)
        val big = HomeLandscapePolicy.uniformCells(1080, 2400, 3f, 3, userScale = 5f)
        assertTrue(small[0] < big[0])
        assertTrue(small.all { it == small[0] } && big.all { it == big[0] })
        assertEquals(
            HomeLandscapePolicy.widgetCellPx(1080, 2400, 3f, 1.8f),
            big[0]
        )
    }

    @Test fun dockClearsTheGestureBar() {
        assertEquals(120, HomeLandscapePolicy.dockBottomInsetPx(3f, 90))
        assertTrue(HomeLandscapePolicy.dockBottomInsetPx(3f, 90) > 90)
        assertEquals(90, HomeLandscapePolicy.dockBottomInsetPx(0f, 90))
    }

    @Test fun degenerateMetricsNeverDivideByZero() {
        assertEquals(HomeLandscapePolicy.LANDSCAPE_MAX_ROWS, HomeLandscapePolicy.rows(0, 0, 0f, 0f, 0f))
        assertTrue(HomeLandscapePolicy.widgetCellPx(0, 0, 0f) > 0)
        assertEquals(0, HomeLandscapePolicy.uniformCells(1080, 2400, 3f, -4).size)
    }
}
