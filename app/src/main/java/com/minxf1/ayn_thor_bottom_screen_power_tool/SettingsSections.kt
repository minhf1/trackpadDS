package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.content.Intent
import android.widget.Button
import android.widget.LinearLayout
import com.example.ayn_thor_bottom_screen_power_tool.R

/** Builds each collapsible settings section. Hidden settings keep their keys and defaults but have no UI. */
class SettingsSections(private val ui: SettingsUi) {
    private val activity = ui.activity

    private fun section(title: Int, subtitle: Int, fill: (LinearLayout) -> Unit): LinearLayout {
        val header = ui.sectionHeader(title, subtitle)
        val options = ui.optionsContainer()
        fill(options)
        ui.collapseOnClick(header, options)
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(options)
        }
    }

    private fun gap() = ui.space(UiConstants.Spacing.SMALL_GAP)

    fun buttons() = section(R.string.section_buttons, R.string.section_buttons_subtitle) { options ->
        val (header, items) = ui.subgroup(
            R.string.group_trackpad_mode, R.string.group_trackpad_mode_overlays, R.drawable.trackpad_right, flip = true
        )
        for (control in Control.entries.filter { it.available }) {
            items.addView(ui.toggleRow(control.label, control.setting, control.icon))
            if (control == Control.SWAP) {
                items.addView(ui.storeSwitchRow(
                    R.string.swap_use_root_helper, R.string.swap_use_root_helper_explanation, R.drawable.ic_swap,
                    activity.getSharedPreferences(SwapMode.STORE, Context.MODE_PRIVATE), SwapMode.KEY_ROOT_HELPER
                ))
            }
        }
        items.addView(ui.toggleRow(R.string.left_trackpad, Flag.SHOW_TRACKPAD_LEFT, R.drawable.trackpad_right, flip = true))
        items.addView(ui.toggleRow(R.string.right_trackpad, Flag.SHOW_TRACKPAD_RIGHT, R.drawable.trackpad_right))
        options.addView(header)
        options.addView(items)

        options.addView(gap())
        val (mirrorHeader, mirrorItems) = ui.subgroup(
            R.string.group_mirror_mode, R.string.group_mirror_mode_buttons, R.drawable.ic_mirror
        )
        // Exit is always shown by the mirror screen, so it has no setting row.
        for (item in MirrorControl.entries.filter { it != MirrorControl.EXIT }) {
            mirrorItems.addView(ui.toggleRow(item.control.label, item.setting, item.control.icon))
        }
        options.addView(mirrorHeader)
        options.addView(mirrorItems)
    }

    fun opacity() = section(R.string.section_opacity, R.string.section_opacity_subtitle) { options ->
        options.addView(ui.intSlider(R.string.button_opacity, IntSetting.BUTTON_OPACITY, suffix = "%"))
        options.addView(ui.intSlider(R.string.trackpad_opacity, IntSetting.TRACKPAD_OPACITY, suffix = "%"))
    }

    fun size() = section(R.string.section_size, R.string.section_size_subtitle) { options ->
        val bounds = ui.trackpadSizeBounds()
        val buttons = ui.buttonSizeRange()
        for (pad in listOf(Pad.LEFT, Pad.RIGHT)) {
            val left = pad == Pad.LEFT
            options.addView(ui.groupHeader(if (left) R.string.left_trackpad else R.string.right_trackpad, R.drawable.trackpad_right, left))
            options.addView(ui.numberInput(R.string.width, pad.widthKey, bounds.min, bounds.maxWidth))
            options.addView(ui.numberInput(R.string.height, pad.heightKey, bounds.min, bounds.maxHeight))
            options.addView(gap())
        }
        options.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padding = ui.px(Dp(UiConstants.Spacing.ROW_PADDING)).value
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(UiConstants.Colors.SURFACE)
            addView(Button(activity).apply {
                setText(R.string.copy_left_to_right)
                setOnClickListener { ui.copyPadSize(Pad.LEFT, Pad.RIGHT) }
            })
            addView(ui.space(UiConstants.Spacing.TINY_GAP))
            addView(Button(activity).apply {
                setText(R.string.copy_right_to_left)
                setOnClickListener { ui.copyPadSize(Pad.RIGHT, Pad.LEFT) }
            })
        })
        options.addView(gap())
        options.addView(ui.groupHeader(R.string.buttons, R.drawable.ic_menu))
        options.addView(ui.numberInput(R.string.button_size, BUTTON_SIZE_KEY, Px(buttons.first), Px(buttons.last)))
    }

    fun behavior() = section(R.string.section_behavior, R.string.section_behavior_subtitle) { options ->
        val groups = listOf(cursor(), trackpadMode(), clickSensitivity(), lightOff(), zoom(), haptics(), mirrorFeedback())
        groups.forEachIndexed { index, (header, items) ->
            if (index > 0) options.addView(gap())
            options.addView(header)
            options.addView(items)
        }
    }

    private fun cursor(): Pair<android.view.View, LinearLayout> {
        val edit = android.R.drawable.ic_menu_edit
        val (header, items) = ui.subgroup(R.string.group_trackpad, R.string.group_trackpad_subtitle, R.drawable.trackpad_right, flip = true)
        items.addView(ui.floatSlider(R.string.cursor_sensitivity, FloatSetting.CURSOR_SENSITIVITY, android.R.drawable.ic_menu_mylocation))
        items.addView(ui.intSlider(R.string.cursor_fade_delay, IntSetting.CURSOR_FADE_TIMEOUT_MS, R.drawable.ic_cursor_fade_timeout))
        items.addView(ui.intSlider(R.string.cursor_opacity, IntSetting.CURSOR_OPACITY, R.drawable.ic_cursor_fade_timeout))
        items.addView(Button(activity).apply {
            setText(R.string.cursor_style)
            contentDescription = ui.string(R.string.cursor_style)
            setOnClickListener {
                activity.startActivity(Intent(activity, CursorEditorActivity::class.java))
            }
        })
        items.addView(ui.intSlider(R.string.cursor_color_red, IntSetting.CURSOR_COLOR_R, edit))
        items.addView(ui.intSlider(R.string.cursor_color_green, IntSetting.CURSOR_COLOR_G, edit))
        items.addView(ui.intSlider(R.string.cursor_color_blue, IntSetting.CURSOR_COLOR_B, edit))
        items.addView(ui.intSlider(R.string.cursor_edge_thickness, IntSetting.CURSOR_EDGE_DP, android.R.drawable.ic_menu_crop))
        items.addView(ui.intSlider(R.string.cursor_edge_opacity, IntSetting.CURSOR_EDGE_OPACITY, android.R.drawable.ic_menu_view))
        items.addView(ui.intSlider(R.string.cursor_edge_color_red, IntSetting.CURSOR_EDGE_COLOR_R, edit))
        items.addView(ui.intSlider(R.string.cursor_edge_color_green, IntSetting.CURSOR_EDGE_COLOR_G, edit))
        items.addView(ui.intSlider(R.string.cursor_edge_color_blue, IntSetting.CURSOR_EDGE_COLOR_B, edit))
        return header to items
    }

    private fun trackpadMode(): Pair<android.view.View, LinearLayout> {
        val (header, items) = ui.subgroup(R.string.group_trackpad_mode, R.string.group_trackpad_mode_behavior, R.drawable.ic_trackpad_click)
        items.addView(ui.toggleRow(R.string.hide_floating_disable_component, Flag.HIDE_FLOATING_DISABLE_COMPONENT, android.R.drawable.ic_menu_close_clear_cancel))
        items.addView(ui.toggleRow(R.string.click_hold_right_click, Flag.CLICK_HOLD_RIGHT_CLICK, R.drawable.ic_trackpad_right_click))
        items.addView(ui.toggleRow(R.string.always_swipe, Flag.ALWAYS_SWIPE_ENABLED, R.drawable.ic_scroll_sensitivity))
        items.addView(ui.toggleRow(R.string.no_return_cursor, Flag.NO_RETURN_CURSOR_AFTER_DRAG, R.drawable.ic_drag))
        return header to items
    }

    private fun clickSensitivity(): Pair<android.view.View, LinearLayout> {
        val (header, items) = ui.subgroup(R.string.group_click_sensitivity, R.string.group_click_sensitivity_subtitle, R.drawable.ic_trackpad_click)
        items.addView(ui.intSlider(R.string.tap_timeout, IntSetting.TRACKPAD_CLICK_TIMEOUT_MS, R.drawable.ic_trackpad_click))
        items.addView(ui.intSlider(R.string.tap_distance, IntSetting.TRACKPAD_CLICK_DISTANCE_PX, R.drawable.macro_icon_btn))
        items.addView(ui.intSlider(R.string.auto_click_interval, IntSetting.AUTO_CLICK_INTERVAL_MS, R.drawable.ic_trackpad_click))
        return header to items
    }

    private fun lightOff(): Pair<android.view.View, LinearLayout> {
        val (header, items) = ui.subgroup(R.string.group_light_off, R.string.group_light_off_subtitle, R.drawable.ic_light_bulb)
        items.addView(ui.toggleRow(R.string.light_off_keep_controls, Flag.LIGHT_OFF_KEEP_CONTROLS, R.drawable.ic_light_bulb))
        // The primary-screen bulb only makes sense while the bottom bulb is hidden.
        lateinit var syncPrimary: () -> Unit
        val hideBottom = ui.toggleRowWithSwitch(
            ui.string(R.string.light_off_hide_bottom), Flag.LIGHT_OFF_HIDE_BOTTOM_BUTTON, R.drawable.ic_light_bulb
        ) { syncPrimary() }
        val showPrimary = ui.toggleRowWithSwitch(
            ui.string(R.string.light_off_show_primary), Flag.LIGHT_OFF_PRIMARY_BUTTON, R.drawable.ic_light_bulb
        )
        items.addView(hideBottom.row)
        items.addView(showPrimary.row)
        syncPrimary = {
            val hidden = hideBottom.toggle.isChecked
            showPrimary.toggle.isEnabled = hidden
            if (!hidden && showPrimary.toggle.isChecked) showPrimary.toggle.isChecked = false
        }
        syncPrimary()
        return header to items
    }

    private fun zoom(): Pair<android.view.View, LinearLayout> {
        val (header, items) = ui.subgroup(R.string.group_zoom, R.string.group_zoom_subtitle, R.drawable.ic_zoom_in)
        items.addView(ui.intSlider(R.string.zoom_strength, IntSetting.ZOOM_GESTURE_STRENGTH_PCT, R.drawable.ic_zoom_in))
        items.addView(ui.intSlider(R.string.zoom_duration, IntSetting.ZOOM_GESTURE_DURATION_MS, R.drawable.ic_zoom_out))
        return header to items
    }

    private fun haptics(): Pair<android.view.View, LinearLayout> {
        val (header, items) = ui.subgroup(R.string.group_haptics, R.string.group_haptics_subtitle, R.drawable.ic_haptic_feedback)
        items.addView(ui.toggleRow(R.string.haptic_button, Flag.HAPTIC_BUTTON_PRESS, R.drawable.ic_haptic_feedback))
        items.addView(ui.toggleRow(R.string.haptic_trackpad_press, Flag.HAPTIC_TRACKPAD_PRESS, R.drawable.ic_haptic_feedback))
        items.addView(ui.toggleRow(R.string.haptic_trackpad_nav, Flag.HAPTIC_TRACKPAD_NAV_PRESS, R.drawable.ic_haptic_feedback))
        return header to items
    }

    private fun mirrorFeedback(): Pair<android.view.View, LinearLayout> {
        val (header, items) = ui.subgroup(R.string.group_mirror_feedback, R.string.group_mirror_feedback_subtitle, R.drawable.ic_mirror)
        items.addView(ui.toggleRow(R.string.haptic_button, Flag.HAPTIC_MIRROR_BUTTONS, R.drawable.ic_haptic_feedback))
        items.addView(ui.toggleRow(R.string.mirror_render_click, Flag.MIRROR_RENDER_CLICK, R.drawable.ic_mirror))
        return header to items
    }

    fun backup(onBackup: () -> Unit, onImport: () -> Unit) =
        section(R.string.section_backup, R.string.section_backup_subtitle) { options ->
            options.addView(Button(activity).apply {
                setText(R.string.backup_settings)
                setOnClickListener { onBackup() }
            })
            options.addView(ui.space(UiConstants.Spacing.TINY_GAP))
            options.addView(Button(activity).apply {
                setText(R.string.import_settings)
                setOnClickListener { onImport() }
            })
        }
}
