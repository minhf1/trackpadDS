package com.minxf1.ayn_thor_bottom_screen_power_tool

/** Cast rectangle in screen coordinates (the lower display's raw space). */
data class MirrorCastRect(val left: Float, val top: Float, val width: Float, val height: Float)

/** Mapped primary-display point. Outside flags report touches beyond the cast rectangle. */
data class MirrorPoint(val x: Float, val y: Float, val outsideX: Boolean, val outsideY: Boolean)

/** Pure conversion from lower-display touches to primary-display pixels. */
object MirrorTouchMapper {
    internal fun map(
        rawX: Float,
        rawY: Float,
        cast: MirrorCastRect,
        primaryW: Int,
        primaryH: Int,
        crop: MirrorCrop = MirrorCrop.FULL
    ): MirrorPoint {
        val w = cast.width.coerceAtLeast(1f)
        val h = cast.height.coerceAtLeast(1f)
        val localX = rawX - cast.left
        val localY = rawY - cast.top
        val maxX = (primaryW - 1).coerceAtLeast(0).toFloat()
        val maxY = (primaryH - 1).coerceAtLeast(0).toFloat()
        return MirrorPoint(
            x = ((crop.left + (localX / w).coerceIn(0f, 1f) * crop.width) * primaryW).coerceIn(0f, maxX),
            y = ((crop.top + (localY / h).coerceIn(0f, 1f) * crop.height) * primaryH).coerceIn(0f, maxY),
            outsideX = localX < 0f || localX > w,
            outsideY = localY < 0f || localY > h
        )
    }
}
