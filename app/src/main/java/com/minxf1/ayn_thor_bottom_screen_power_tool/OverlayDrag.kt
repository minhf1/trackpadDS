package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.roundToInt

data class Box(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun resize(corner: Corner, dx: Int, dy: Int, minimum: Int, screenW: Int, screenH: Int): Box {
        val right = x + width
        val bottom = y + height
        val w = (width + if (corner.left) -dx else dx)
            .coerceIn(minimum, maxOf(minimum, if (corner.left) right else screenW - x))
        val h = (height + if (corner.top) -dy else dy)
            .coerceIn(minimum, maxOf(minimum, if (corner.top) bottom else screenH - y))
        return Box(if (corner.left) right - w else x, if (corner.top) bottom - h else y, w, h)
    }
}

enum class Corner(val left: Boolean, val top: Boolean) {
    TOP_LEFT(true, true), TOP_RIGHT(false, true), BOTTOM_LEFT(true, false), BOTTOM_RIGHT(false, false);

    fun hit(x: Float, y: Float, w: Int, h: Int, radius: Int) =
        (if (left) x else w - x) <= radius && (if (top) y else h - y) <= radius
}

enum class Pad(val positionKey: String, private val sizeKey: String, val setting: Flag, val corners: List<Corner>) {
    RIGHT("pad_a", "trackpad_right", Flag.SHOW_TRACKPAD_RIGHT, listOf(Corner.TOP_LEFT, Corner.BOTTOM_RIGHT)),
    LEFT("pad_b", "trackpad_left", Flag.SHOW_TRACKPAD_LEFT, listOf(Corner.TOP_RIGHT, Corner.BOTTOM_LEFT));

    val widthKey = "${sizeKey}_width"
    val heightKey = "${sizeKey}_height"
}

/** A single drag uses the geometry at DOWN. Small moves accumulate, and CANCEL rolls back. */
class OverlayDrag(
    private val enabled: () -> Boolean,
    private val tapWhileEditing: Boolean,
    private val current: () -> Box,
    private val preview: (Box) -> Unit,
    private val commit: (Box) -> Unit,
    private val transform: (Box, Int, Int) -> Box
) : View.OnTouchListener {
    private var origin: Box? = null
    private var downX = 0f
    private var downY = 0f
    private var moving = false
    private var slop = 0

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            origin = if (enabled()) current() else null
            downX = event.rawX
            downY = event.rawY
            moving = false
            slop = ViewConfiguration.get(view.context).scaledTouchSlop
            return origin != null
        }
        val start = origin ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (abs(dx) >= slop || abs(dy) >= slop) moving = true
                if (moving) preview(transform(start, dx.roundToInt(), dy.roundToInt()))
            }
            MotionEvent.ACTION_UP -> {
                origin = null
                if (moving) commit(current()) else if (tapWhileEditing) view.performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                origin = null
                if (moving) preview(start)
            }
        }
        return true
    }
}
