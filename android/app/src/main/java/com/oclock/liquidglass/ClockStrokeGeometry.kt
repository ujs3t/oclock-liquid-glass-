package com.oclock.liquidglass

import kotlin.math.max
import kotlin.math.sqrt

/** A glyph's centre lines and ORIGINAL local stroke radii, in isotropic source pixels.
 * Stretch centres, not outlines: radius must never be multiplied by sx or sy.
 * This work runs on the clock worker, never on the UI thread. */
object ClockStrokeGeometry {
    data class Node(val x: Int, val y: Int, val radius: Float, val centerX: Float = x.toFloat(), val centerY: Float = y.toFloat())
    data class Trace(val nodes: List<Node>, val index: IntArray, val width: Int, val links: Array<IntArray>)

    fun trace(alpha: ByteArray, width: Int, height: Int): Trace {
        require(width >= 3 && height >= 3 && alpha.size == width * height)
        val ink = BooleanArray(alpha.size) { (alpha[it].toInt() and 255) >= 128 }
        // Enforce a background border for a finite distance field and safe neighbours.
        for (x in 0 until width) { ink[x] = false; ink[(height - 1) * width + x] = false }
        for (y in 0 until height) { ink[y * width] = false; ink[y * width + width - 1] = false }
        val distance = squaredDistance(ink, width, height)
        val skeleton = ink.copyOf()
        val remove = IntArray(ink.size)
        val offsets = intArrayOf(-width, -width + 1, 1, width + 1, width, width - 1, -1, -width - 1)
        var changed: Boolean
        do {
            changed = false
            for (phase in 0..1) {
                var count = 0
                for (y in 1 until height - 1) for (x in 1 until width - 1) {
                    val i = y * width + x
                    if (!skeleton[i]) continue
                    var bits = 0
                    for (k in 0..7) if (skeleton[i + offsets[k]]) bits = bits or (1 shl k)
                    val neighbours = Integer.bitCount(bits)
                    if (neighbours !in 2..6) continue
                    val rotated = ((bits shl 1) or (bits ushr 7)) and 255
                    if (Integer.bitCount(bits and rotated.inv()) != 1) continue
                    val removable = if (phase == 0)
                        (bits and 21) != 21 && (bits and 84) != 84
                    else (bits and 69) != 69 && (bits and 81) != 81
                    if (removable) remove[count++] = i
                }
                if (count > 0) changed = true
                for (j in 0 until count) skeleton[remove[j]] = false
            }
        } while (changed)
        val nodes = ArrayList<Node>()
        val index = IntArray(ink.size) { -1 }
        for (i in skeleton.indices) if (skeleton[i]) {
            index[i] = nodes.size
            // Pixel centres are half a pixel inside the binary contour.
            nodes.add(Node(i % width, i / width, max(0.5f, sqrt(distance[i]) - 0.5f)))
        }
        val links = Array(nodes.size) { i ->
            val n = nodes[i]
            val connected = ArrayList<Int>(4)
            for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val nx = n.x + dx; val ny = n.y + dy
                if (nx !in 0 until width || ny !in 0 until height) continue
                val other = index[ny * width + nx]
                if (other < 0) continue
                // Do not add a diagonal shortcut across an existing right-angle chain.
                if (dx != 0 && dy != 0 &&
                    (index[n.y * width + nx] >= 0 || index[ny * width + n.x] >= 0)) continue
                connected.add(other)
            }
            connected.toIntArray()
        }
        // Subpixel fairing removes raster stair-steps before a long stretch magnifies
        // them. Endpoints/junctions stay put; radii are never stretched with geometry.
        var smooth: List<Node> = nodes
        repeat(3) {
            smooth = smooth.mapIndexed { i, n ->
                if (links[i].size != 2) n else {
                    val a = smooth[links[i][0]]; val b = smooth[links[i][1]]
                    n.copy(centerX = n.centerX * 0.5f + (a.centerX + b.centerX) * 0.25f,
                        centerY = n.centerY * 0.5f + (a.centerY + b.centerY) * 0.25f,
                        radius = n.radius * 0.5f + (a.radius + b.radius) * 0.25f)
                }
            }
        }
        return Trace(smooth, index, width, links)
    }

    // Exact separable Euclidean distance transform, O(width*height).
    private fun squaredDistance(ink: BooleanArray, width: Int, height: Int): FloatArray {
        val result = FloatArray(ink.size)
        val count = max(width, height)
        val f = FloatArray(count)
        val d = FloatArray(count)
        val v = IntArray(count)
        val z = FloatArray(count + 1)
        fun transform(n: Int) {
            var k = 0
            v[0] = 0; z[0] = Float.NEGATIVE_INFINITY; z[1] = Float.POSITIVE_INFINITY
            for (q in 1 until n) {
                var s: Float
                while (true) {
                    val p = v[k]
                    s = ((f[q] + q.toFloat() * q) - (f[p] + p.toFloat() * p)) / (2f * (q - p))
                    if (s > z[k] || k == 0) break
                    k--
                }
                k++; v[k] = q; z[k] = s; z[k + 1] = Float.POSITIVE_INFINITY
            }
            k = 0
            for (q in 0 until n) {
                while (z[k + 1] < q) k++
                val delta = (q - v[k]).toFloat()
                d[q] = delta * delta + f[v[k]]
            }
        }
        for (x in 0 until width) {
            for (y in 0 until height) f[y] = if (ink[y * width + x]) 1e10f else 0f
            transform(height)
            for (y in 0 until height) result[y * width + x] = d[y]
        }
        for (y in 0 until height) {
            for (x in 0 until width) f[x] = result[y * width + x]
            transform(width)
            for (x in 0 until width) result[y * width + x] = d[x]
        }
        return result
    }
}
