package com.minxf1.ayn_thor_bottom_screen_power_tool

import kotlin.math.min

/** Rectangle in pixels, relative to the containing view. */
internal data class CursorRect(val left: Float, val top: Float, val width: Float, val height: Float)

/** Pure geometry for custom cursor images. No Android types, so host tests can cover it. */
internal object CursorGeometry {
    private val EMPTY = CursorRect(0f, 0f, 0f, 0f)

    /** Aspect-fits an image inside a [width] x [height] box, centered. Invalid sizes give an empty rect. */
    fun fit(width: Int, height: Int, imageWidth: Int, imageHeight: Int): CursorRect {
        if (width <= 0 || height <= 0 || imageWidth <= 0 || imageHeight <= 0) return EMPTY
        val scale = min(width.toFloat() / imageWidth, height.toFloat() / imageHeight)
        val w = imageWidth * scale
        val h = imageHeight * scale
        return CursorRect((width - w) / 2f, (height - h) / 2f, w, h)
    }

    /** X of a normalized (0..1, relative to the image rectangle) hotspot inside the box. */
    fun hotspotX(rect: CursorRect, hotX: Float): Float = rect.left + hotX.coerceIn(0f, 1f) * rect.width

    /** Y of a normalized (0..1, relative to the image rectangle) hotspot inside the box. */
    fun hotspotY(rect: CursorRect, hotY: Float): Float = rect.top + hotY.coerceIn(0f, 1f) * rect.height
}
