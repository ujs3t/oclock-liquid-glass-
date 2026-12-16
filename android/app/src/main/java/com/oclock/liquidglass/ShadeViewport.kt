package com.oclock.liquidglass

/** Layout-ordered rows: O(log n) lookup plus only the visible rows, independent of list length. */
internal object ShadeViewport {
    fun range(
        count: Int,
        viewportTop: Float,
        viewportBottom: Float,
        topAt: (Int) -> Int,
        bottomAt: (Int) -> Int
    ): IntRange {
        if (count == 0 || viewportBottom < viewportTop) return IntRange.EMPTY
        var low = 0
        var high = count
        while (low < high) {
            val mid = (low + high) ushr 1
            if (bottomAt(mid) < viewportTop) low = mid + 1 else high = mid
        }
        val first = low
        high = count
        while (low < high) {
            val mid = (low + high) ushr 1
            if (topAt(mid) <= viewportBottom) low = mid + 1 else high = mid
        }
        return if (first < low) first until low else IntRange.EMPTY
    }
}
