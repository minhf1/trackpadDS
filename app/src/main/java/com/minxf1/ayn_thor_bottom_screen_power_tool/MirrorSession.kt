package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface

/** A consent token owns exactly one virtual display, even if the SurfaceView is recreated. */
class MirrorSession(
    private val projection: MediaProjection,
    private val metrics: DisplayMetrics,
    private val onEnded: (MirrorSession) -> Unit
) : MediaProjection.Callback() {
    private var display: VirtualDisplay? = null
    private var surface: Surface? = null
    private var closed = false
    var onClosed: (() -> Unit)? = null
    val ready: Boolean get() = !closed && surface?.isValid == true && display != null

    /** Sticky: true once a valid surface has attached, even if the surface is later lost. */
    @Volatile
    var hasAttachedSurface = false
        private set

    init {
        projection.registerCallback(this, Handler(Looper.getMainLooper()))
    }

    fun attach(target: Surface) {
        if (closed || !target.isValid) return
        try {
            val current = display
            if (current == null) {
                display = checkNotNull(projection.createVirtualDisplay(
                    MIRROR_DISPLAY_NAME, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
                    0, target, null, null
                ))
            } else {
                current.surface = target
            }
            surface = target
            hasAttachedSurface = true
        } catch (error: RuntimeException) {
            Log.e("MirrorSession", "Cannot attach mirror surface", error)
            close()
        }
    }

    fun detach(target: Surface) {
        if (target !== surface) return
        surface = null
        display?.surface = null
    }

    override fun onStop() = close(stopProjection = false)

    fun close(stopProjection: Boolean = true) {
        if (closed) return
        closed = true
        projection.unregisterCallback(this)
        display?.release()
        display = null
        surface = null
        if (stopProjection) projection.stop()
        onClosed?.invoke()
        onClosed = null
        onEnded(this)
    }
}
