package com.minxf1.ayn_thor_bottom_screen_power_tool

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Coordinates within the complete upper display, independent of either display's density. */
internal data class MirrorCrop(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top

    fun move(dx: Float, dy: Float): MirrorCrop {
        val x = dx.coerceIn(-left, 1f - right)
        val y = dy.coerceIn(-top, 1f - bottom)
        return MirrorCrop(left + x, top + y, right + x, bottom + y)
    }

    fun constrained(ratio: Float): MirrorCrop {
        val w = min(width, height * ratio)
        val h = w / ratio
        if (min(w, h) < MIN_SIDE) {
            return FULL.centered(min(1f, ratio), min(1f, 1f / ratio))
        }
        return centered(w, h)
    }

    private fun centered(w: Float, h: Float): MirrorCrop {
        val x = (left + right - w) / 2
        val y = (top + bottom - h) / 2
        return MirrorCrop(x, y, x + w, y + h)
    }

    fun fittedSize(w: Int, h: Int, sourceW: Int, sourceH: Int): Pair<Int, Int> {
        val aspect = (width * sourceW) / (height * sourceH)
        return min(w.toFloat(), h * aspect).roundToInt().coerceAtLeast(1) to
            min(h.toFloat(), w / aspect).roundToInt().coerceAtLeast(1)
    }

    /** Position of the full, uncropped surface inside the clipped viewport. */
    fun imageIn(w: Int, h: Int): MirrorCastRect {
        val fullW = w / width
        val fullH = h / height
        return MirrorCastRect(-left * fullW, -top * fullH, fullW, fullH)
    }

    fun encode() = listOf(left, top, right, bottom).joinToString(",")

    companion object {
        val FULL = MirrorCrop(0f, 0f, 1f, 1f)
        private const val MIN_SIDE = .05f

        fun restore(value: String?) = parse(value) ?: FULL

        fun parse(value: String?): MirrorCrop? {
            val parts = value?.split(',') ?: return null
            if (parts.size != 4) return null
            val (l, t, r, b) = parts.map { it.toFloatOrNull()?.takeIf { n -> n in 0f..1f } ?: return null }
            return if (min(r-l, b-t) >= MIN_SIDE) MirrorCrop(l,t,r,b) else null
        }

        fun fitRatio(w: Int, h: Int, sourceW: Int, sourceH: Int) =
            (w.toFloat() / h) / (sourceW.toFloat() / sourceH)

        fun fromDrag(ax: Float, ay: Float, x: Float, y: Float, ratio: Float?): MirrorCrop? {
            var w = abs(x - ax)
            var h = abs(y - ay)
            if (ratio != null) {
                w = min(w, h * ratio)
                h = w / ratio
            }
            if (min(w,h) < MIN_SIDE) return null
            val l = if (x < ax) ax - w else ax
            val t = if (y < ay) ay - h else ay
            return MirrorCrop(l, t, (l+w).coerceAtMost(1f), (t+h).coerceAtMost(1f))
        }
    }
}
