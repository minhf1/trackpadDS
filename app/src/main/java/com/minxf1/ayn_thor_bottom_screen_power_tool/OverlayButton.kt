package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.widget.ImageButton
import android.widget.ImageView
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes

/** Circular icon button shared by the floating overlay and mirror screen. Callers set layout params. */
fun createCircularButton(
    ctx: Context,
    @DrawableRes icon: Int,
    sizePx: Int,
    @ColorInt background: Int,
    @ColorInt iconColor: Int,
    scale: ImageView.ScaleType,
    hapticEnabled: () -> Boolean,
    action: () -> Unit
): ImageButton = ImageButton(ctx).apply {
    this.background = GradientDrawable().apply {
        cornerRadius = sizePx / 2f
        setColor(background)
    }
    setImageResource(icon)
    setColorFilter(iconColor)
    scaleType = scale
    setOnClickListener {
        if (hapticEnabled()) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        action()
    }
}
