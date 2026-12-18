package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.SharedPreferences
import android.util.DisplayMetrics

object Stores {
    const val UI = "ui_config"
    const val POSITIONS = "floating_positions"
    const val MIRROR = "mirror_positions"
    const val LEGACY_SIZES = "floating_sizes"
}

// Keys are part of the public backup format. Keep them stable across Kotlin renames.
enum class Flag(val key: String, val default: Boolean) {
    ALWAYS_SWIPE_ENABLED("always_swipe_enabled", false),
    AUTO_FOCUS_PRIMARY_ON_TOUCH("auto_focus_primary_on_touch", false),
    CLICK_HOLD_RIGHT_CLICK("click_hold_right_click", true),
    CURSOR_USE_POINTER_SHAPE("cursor_use_pointer_shape", true),
    DRAG_MODE_ENABLED("drag_mode_enabled", false),
    HAPTIC_BUTTON_PRESS("haptic_button_press", true),
    HAPTIC_MIRROR_BUTTONS("haptic_mirror_buttons", true),
    HAPTIC_TRACKPAD_NAV_PRESS("haptic_trackpad_nav_press", true),
    HAPTIC_TRACKPAD_PRESS("haptic_trackpad_press", true),
    HIDE_FLOATING_DISABLE_COMPONENT("hide_floating_disable_component", false),
    LIGHT_OFF_HIDE_BOTTOM_BUTTON("light_off_hide_bottom_button", true),
    LIGHT_OFF_KEEP_CONTROLS("light_off_keep_controls", true),
    LIGHT_OFF_PRIMARY_BUTTON("light_off_primary_button", true),
    LIGHT_OVERLAY_ENABLED("light_overlay_enabled", false),
    MIRROR_RENDER_CLICK("mirror_render_click", true),
    MIRROR_SHOW_CROP("mirror_show_crop", true),
    MIRROR_SHOW_BACK("mirror_show_back", false),
    MIRROR_SHOW_DRAG("mirror_show_drag", true),
    MIRROR_SHOW_HOME("mirror_show_home", false),
    MIRROR_SHOW_RECENTS("mirror_show_recents", true),
    MIRROR_SHOW_TOGGLE("mirror_show_toggle", true),
    NAV_BUTTONS_ENABLED("nav_buttons_enabled", true),
    NO_RETURN_CURSOR_AFTER_DRAG("no_return_cursor_after_drag", false),
    SHOW_ALWAYS_SWIPE_BTN("show_always_swipe_btn", true),
    SHOW_AUTO_CLICK_BTN("show_auto_click_btn", true),
    SHOW_BACK_BTN("show_back_btn", true),
    SHOW_CLICK_BTN("show_click_btn", true),
    SHOW_DRAG_BTN("show_drag_btn", true),
    SHOW_HIDE_BTN("show_hide_btn", true),
    SHOW_HOME_BTN("show_home_btn", true),
    SHOW_LIGHT_BTN("show_light_btn", true),
    SHOW_MIRROR_BTN("show_mirror_btn", true),
    SHOW_NAV_BUTTONS("show_nav_buttons", false),
    SHOW_RECENTS_BTN("show_recents_btn", true),
    SHOW_RIGHT_CLICK_BTN("show_right_click_btn", true),
    SHOW_STOP_BTN("show_stop_btn", true),
    SHOW_SWAP_BTN("show_swap_btn", false),
    SHOW_TASK_VIEW_BTN("show_task_view_btn", false),
    SHOW_TRACKPAD_LEFT("show_trackpad_left", true),
    SHOW_TRACKPAD_RIGHT("show_trackpad_right", true),
    SHOW_ZOOM_IN_BTN("show_zoom_in_btn", true),
    SHOW_ZOOM_OUT_BTN("show_zoom_out_btn", true),
    TRACKPAD_CLICK_MULTITOUCH("trackpad_click_multitouch", true)
}

enum class IntSetting(val key: String, val default: Int, val range: IntRange) {
    BUTTON_OPACITY("button_opacity", 100, 0..100),
    TRACKPAD_OPACITY("trackpad_opacity", 100, 0..100),
    CURSOR_FADE_TIMEOUT_MS("cursor_fade_timeout_ms", 1000, 250..5000),
    TRACKPAD_CLICK_TIMEOUT_MS("trackpad_click_timeout_ms", 100, 50..500),
    TRACKPAD_CLICK_DISTANCE_PX("trackpad_click_distance_px", 10, 5..80),
    AUTO_CLICK_INTERVAL_MS("auto_click_interval_ms", 120, 50..1000),
    CURSOR_OPACITY("cursor_opacity", 100, 0..100),
    CURSOR_EDGE_DP("cursor_edge_dp", 1, 0..6),
    CURSOR_EDGE_OPACITY("cursor_edge_opacity", 100, 0..100),
    CURSOR_SIZE_DP("cursor_size_dp", 36, 12..96),
    ZOOM_GESTURE_STRENGTH_PCT("zoom_gesture_strength_pct", 200, 50..200),
    ZOOM_GESTURE_DURATION_MS("zoom_gesture_duration_ms", 200, 80..600),
    CURSOR_COLOR_R("cursor_color_r", 0, 0..255),
    CURSOR_COLOR_G("cursor_color_g", 200, 0..255),
    CURSOR_COLOR_B("cursor_color_b", 83, 0..255),
    CURSOR_EDGE_COLOR_R("cursor_edge_color_r", 0, 0..255),
    CURSOR_EDGE_COLOR_G("cursor_edge_color_g", 123, 0..255),
    CURSOR_EDGE_COLOR_B("cursor_edge_color_b", 0, 0..255);

    fun clamp(value: Int) = value.coerceIn(range)
}

enum class FloatSetting(val key: String, val default: Float, val min: Float, val max: Float) {
    CURSOR_SENSITIVITY("cursor_sensitivity", 4.5f, 0.5f, 6f),
    SCROLL_SENSITIVITY("scroll_sensitivity", 2f, 1f, 4f);

    // Older backups may encode whole numbers as Int or numeric strings.
    fun parse(raw: Any?): Float {
        val value = when (raw) {
            is Number -> raw.toFloat()
            is String -> raw.toFloatOrNull()
            else -> null
        }
        return value?.takeIf { it.isFinite() }?.coerceIn(min, max) ?: default
    }
}

operator fun SharedPreferences.get(flag: Flag) = getBoolean(flag.key, flag.default)

operator fun SharedPreferences.get(setting: IntSetting) =
    setting.clamp(getInt(setting.key, setting.default))

operator fun SharedPreferences.get(setting: FloatSetting): Float = try {
    setting.parse(getFloat(setting.key, setting.default))
} catch (_: ClassCastException) {
    setting.parse(all[setting.key])
}

fun SharedPreferences.toggle(flag: Flag) {
    edit().putBoolean(flag.key, !this[flag]).apply()
}

const val BUTTON_SIZE_KEY = "button_size"

/** UI prefs string. Empty or absent selects the built-in pointer or dot. */
const val CURSOR_ASSET_KEY = "cursor_asset_id"

/** UI prefs Int. The library bumps it on update, delete and restore to invalidate caches. */
const val CURSOR_REVISION_KEY = "cursor_library_revision"

fun DisplayMetrics.buttonRange(): IntRange =
    dpToPx(UiConstants.Sizes.BUTTON_MIN)..dpToPx(UiConstants.Sizes.BUTTON_MAX)

fun SharedPreferences.buttonSize(metrics: DisplayMetrics): Int =
    getInt(BUTTON_SIZE_KEY, metrics.dpToPx(UiConstants.Sizes.BUTTON_DEFAULT))
        .coerceIn(metrics.buttonRange())
