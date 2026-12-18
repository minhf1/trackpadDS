package com.minxf1.ayn_thor_bottom_screen_power_tool

import kotlin.math.pow

internal object OverlayOpacity {
    fun limits(windows: List<Box>, maximum: Float): List<Float> {
        val threshold = maximum.coerceIn(0f, 1f)
        if (threshold == 0f || threshold == 1f) {
            return List(windows.size) { threshold }
        }

        val visible = windows.indices.filter { windows[it].width > 0 && windows[it].height > 0 }
        val maxDepth = IntArray(windows.size) { 1 }
        val leftEdges = visible.map { windows[it].x }.distinct()
        val topEdges = visible.map { windows[it].y }.distinct()

        // Every nonempty intersection contains a point at the left and top edges of its members.
        for (x in leftEdges) {
            val acrossX = visible.filter {
                val box = windows[it]
                x >= box.x && x.toLong() < box.x.toLong() + box.width
            }
            for (y in topEdges) {
                val covering = acrossX.filter {
                    val box = windows[it]
                    y >= box.y && y.toLong() < box.y.toLong() + box.height
                }
                for (index in covering) {
                    maxDepth[index] = maxOf(maxDepth[index], covering.size)
                }
            }
        }

        return maxDepth.map { depth ->
            if (depth == 1) {
                threshold
            } else {
                // Leave room for Float rounding when Android combines the stacked windows.
                val safeThreshold = (threshold.toDouble() - 2.0 * depth * Math.ulp(1f))
                    .coerceAtLeast(0.0)
                (1.0 - (1.0 - safeThreshold).pow(1.0 / depth)).toFloat()
            }
        }
    }
}
