package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.view.MotionEvent
import android.view.View
import com.example.ayn_thor_bottom_screen_power_tool.BuildConfig

/** Main-thread callbacks. The observer must never retain the event or view. */
internal interface OverlayInputObserver {
    fun touch(view: View, event: MotionEvent)
    fun click(control: Control)
    fun cursorMoved(view: TrackpadView)

    companion object {
        var current: OverlayInputObserver? = null
    }
}

// Compile out the call sites for ordinary debug and release builds.
internal inline fun observeOverlayInput(block: OverlayInputObserver.() -> Unit) {
    if (BuildConfig.TRACE_OVERLAY_INPUT) OverlayInputObserver.current?.block()
}
