package com.minxf1.ayn_thor_bottom_screen_power_tool

/**
 * Tracks windows that were actually added so a failed required window can roll back everything
 * added so far. [H] is any window handle; the callbacks own the real WindowManager calls.
 */
class OverlayWindowManager<H : Any>(
    private val addWindow: (H) -> Unit,
    private val removeWindow: (H) -> Unit,
    private val onError: (String, RuntimeException) -> Unit = { _, _ -> }
) {
    private val added = LinkedHashSet<H>()
    val size get() = added.size
    operator fun contains(handle: H) = handle in added

    /** Returns false when the window could not be added. Optional failures are logged only. */
    fun add(handle: H): Boolean {
        if (handle in added) return true
        return try {
            addWindow(handle)
            added += handle
            true
        } catch (error: RuntimeException) {
            onError("Cannot add overlay window", error)
            false
        }
    }

    fun remove(handle: H) {
        if (!added.remove(handle)) return
        try {
            removeWindow(handle)
        } catch (error: RuntimeException) {
            onError("Cannot remove overlay window", error)
        }
    }

    /** Forget a window the system already destroyed (for example when its display disappeared). */
    fun forget(handle: H) {
        added.remove(handle)
    }

    fun clear() {
        for (handle in added.toList()) remove(handle)
    }

    fun forgetAll() = added.clear()
}

/** Decides how much of the service must refresh for a SharedPreferences key change. */
enum class PrefRefresh {
    NONE, CURSOR, FULL;

    companion object {
        private val cursorKeys: Set<String> =
            (IntSetting.entries.filter {
                it.key.startsWith("cursor_") && it != IntSetting.CURSOR_FADE_TIMEOUT_MS
            }.map { it.key } +
                listOf(Flag.CURSOR_USE_POINTER_SHAPE.key, CURSOR_ASSET_KEY, CURSOR_REVISION_KEY)).toSet()

        // Read live at the point of use, so changing them never needs a window refresh.
        private val liveKeys: Set<String> =
            (FloatSetting.entries.map { it.key } +
                listOf(
                    IntSetting.TRACKPAD_CLICK_TIMEOUT_MS, IntSetting.TRACKPAD_CLICK_DISTANCE_PX,
                    IntSetting.AUTO_CLICK_INTERVAL_MS, IntSetting.ZOOM_GESTURE_STRENGTH_PCT,
                    IntSetting.ZOOM_GESTURE_DURATION_MS
                ).map { it.key } +
                Flag.entries.filter {
                    it.key.startsWith("haptic_") || it.key.startsWith("mirror_")
                }.map { it.key } +
                listOf(
                    Flag.AUTO_FOCUS_PRIMARY_ON_TOUCH, Flag.CLICK_HOLD_RIGHT_CLICK,
                    Flag.NO_RETURN_CURSOR_AFTER_DRAG, Flag.TRACKPAD_CLICK_MULTITOUCH
                ).map { it.key }).toSet()

        fun classify(key: String?): PrefRefresh = when {
            key == null -> FULL
            key == IntSetting.CURSOR_FADE_TIMEOUT_MS.key -> NONE
            key in cursorKeys -> CURSOR
            key in liveKeys -> NONE
            else -> FULL
        }
    }
}
