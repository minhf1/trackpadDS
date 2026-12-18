package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.util.DisplayMetrics
import android.view.Display
import kotlin.math.roundToInt

/** Converts dp to pixels with rounding. Also used for the button size range. */
fun DisplayMetrics.dpToPx(dp: Int): Int = (dp * density).roundToInt()

/** Real (unadjusted) pixel size of [this] display, or of [fallback] metrics when the display is unknown. */
fun Display?.realSizePx(fallback: DisplayMetrics): Pair<Int, Int> {
    val metrics = DisplayMetrics()
    if (this == null) {
        metrics.setTo(fallback)
    } else {
        @Suppress("DEPRECATION")
        getRealMetrics(metrics)
    }
    return metrics.widthPixels to metrics.heightPixels
}
