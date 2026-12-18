package com.minxf1.ayn_thor_bottom_screen_power_tool

import com.example.ayn_thor_bottom_screen_power_tool.R

interface ButtonArt {
    val label: String
    val icon: Int
}

private object CropButton : ButtonArt {
    override val label = "Crop mirror"
    override val icon = android.R.drawable.ic_menu_crop
}

// Declaration order is also the settings menu order.
enum class Control(
    val setting: Flag,
    val positionKey: String,
    override val label: String,
    override val icon: Int,
    private val slot: Int,
    val navigationGroup: Boolean = false,
    // False hides the control from settings; the service agent also skips it when creating buttons.
    val available: Boolean = true
) : ButtonArt {
    NAVIGATION(Flag.SHOW_NAV_BUTTONS, "nav_toggle", "Floating navigation toggle button", android.R.drawable.ic_menu_manage, 6),
    BACK(Flag.SHOW_BACK_BTN, "nav_back", "Back button", R.drawable.ic_back, 0, navigationGroup = true),
    HOME(Flag.SHOW_HOME_BTN, "nav_home", "Home button", R.drawable.ic_home, 1, navigationGroup = true),
    RECENTS(Flag.SHOW_RECENTS_BTN, "nav_recents", "Recents button", R.drawable.ic_menu, 2, navigationGroup = true),
    TASK_VIEW(Flag.SHOW_TASK_VIEW_BTN, "nav_task_view", "Task view button", R.drawable.task_view_icon, 3, navigationGroup = true),
    DRAG(Flag.SHOW_DRAG_BTN, "nav_drag", "Drag toggle button", R.drawable.ic_drag, 5),
    STOP(Flag.SHOW_STOP_BTN, "nav_close", "Stop overlay button", android.R.drawable.ic_menu_close_clear_cancel, 4, navigationGroup = true),
    HIDE(Flag.SHOW_HIDE_BTN, "nav_hide", "Show/Hide toggle button", R.drawable.ic_eye_open, 7),
    SWAP(Flag.SHOW_SWAP_BTN, "nav_swap", "Screen swap button - Experimental use at your own risk to be fixed in future", R.drawable.ic_swap, 8, available = false),
    ZOOM_IN(Flag.SHOW_ZOOM_IN_BTN, "nav_zoom_in", "Zoom-in button", R.drawable.ic_zoom_in, 9),
    ZOOM_OUT(Flag.SHOW_ZOOM_OUT_BTN, "nav_zoom_out", "Zoom-out button", R.drawable.ic_zoom_out, 10),
    LIGHT(Flag.SHOW_LIGHT_BTN, "nav_light", "Light overlay toggle button", R.drawable.ic_light_bulb, 11),
    MIRROR(Flag.SHOW_MIRROR_BTN, "nav_mirror", "Mirror mode toggle button", R.drawable.ic_mirror, 12),
    CLICK(Flag.SHOW_CLICK_BTN, "nav_click", "Click button", R.drawable.ic_trackpad_click, 13),
    RIGHT_CLICK(Flag.SHOW_RIGHT_CLICK_BTN, "nav_right_click", "Right-click button", R.drawable.ic_trackpad_right_click, 14),
    AUTO_CLICK(Flag.SHOW_AUTO_CLICK_BTN, "nav_auto_click", "Auto-click toggle button", R.drawable.macro_icon_btn, 15),
    ALWAYS_SWIPE(Flag.SHOW_ALWAYS_SWIPE_BTN, "nav_always_swipe", "Toggle always swipe button", R.drawable.ic_scroll_sensitivity, 16);

    fun fallbackPosition(width: Int, height: Int, size: Int, margin: Int, gap: Int): Pair<Int, Int> {
        val step = size + gap
        val columns = ((width - margin + gap) / step).coerceAtLeast(1)
        val x = margin + (slot % columns) * step
        val y = margin + (slot / columns) * step
        return x.coerceAtMost((width - size).coerceAtLeast(0)) to
            y.coerceAtMost((height - size).coerceAtLeast(0))
    }
}

enum class MirrorControl(val setting: Flag, val positionKey: String, val control: ButtonArt, val slot: Int) {
    EXIT(Flag.MIRROR_SHOW_TOGGLE, "mirror_toggle", Control.MIRROR, 0),
    RECENTS(Flag.MIRROR_SHOW_RECENTS, "mirror_recents", Control.RECENTS, 3),
    BACK(Flag.MIRROR_SHOW_BACK, "mirror_back", Control.BACK, 1),
    HOME(Flag.MIRROR_SHOW_HOME, "mirror_home", Control.HOME, 2),
    DRAG(Flag.MIRROR_SHOW_DRAG, "mirror_drag", Control.DRAG, 4),
    CROP(Flag.MIRROR_SHOW_CROP, "mirror_crop", CropButton, 5)
}
