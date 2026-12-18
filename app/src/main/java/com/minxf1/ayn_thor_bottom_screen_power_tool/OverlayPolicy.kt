package com.minxf1.ayn_thor_bottom_screen_power_tool

// Visibility, window touchability and trackpad editing are independent on Thor.
// In particular, a black lower panel can still be used as a blind trackpad.
data class OverlayPolicy(
    val navigation: Boolean = true,
    val editing: Boolean = false,
    val hidden: Boolean = false,
    val passThrough: Boolean = false,
    val disableWhenHidden: Boolean = false,
    val blackout: Boolean = false,
    val keepControls: Boolean = false,
    val hideLowerBulb: Boolean = false,
    val upperBulb: Boolean = false
) {
    private val blind = blackout && keepControls
    val showUpperBulb = blackout && hideLowerBulb && upperBulb
    val showPads = !hidden && !blind
    val showHeaders = showPads && !navigation
    val showHandles = showPads && editing
    val allowGestures = !editing || blackout

    // Auto-disable applies on an eye tap. A later hold can override it even while hidden.
    fun toggleVisibility(): OverlayPolicy {
        val nextHidden = !hidden
        return copy(hidden = nextHidden, passThrough = if (disableWhenHidden) nextHidden else passThrough)
    }

    fun toggleInteraction() = copy(passThrough = !passThrough)

    fun refresh(read: (Flag) -> Boolean): OverlayPolicy {
        val hasHide = read(Flag.SHOW_HIDE_BTN)
        return copy(
            navigation = !read(Flag.SHOW_NAV_BUTTONS) || read(Flag.NAV_BUTTONS_ENABLED),
            editing = read(Flag.SHOW_DRAG_BTN) && read(Flag.DRAG_MODE_ENABLED),
            hidden = hasHide && hidden,
            passThrough = hasHide && passThrough,
            disableWhenHidden = read(Flag.HIDE_FLOATING_DISABLE_COMPONENT),
            blackout = read(Flag.LIGHT_OVERLAY_ENABLED),
            keepControls = read(Flag.LIGHT_OFF_KEEP_CONTROLS),
            hideLowerBulb = read(Flag.LIGHT_OFF_HIDE_BOTTOM_BUTTON),
            upperBulb = read(Flag.LIGHT_OFF_PRIMARY_BUTTON)
        )
    }

    fun includes(control: Control, enabled: Boolean) =
        enabled && (!control.navigationGroup || navigation)

    fun buttonVisible(control: Control) = when {
        blind -> control == Control.LIGHT && !hideLowerBulb
        hidden -> control == Control.HIDE
        else -> true
    }

    fun buttonTouchable(control: Control): Boolean {
        if (!buttonVisible(control) && control in guarded) return false
        return control == Control.HIDE || !passThrough
    }

    fun padTouchable(enabled: Boolean) = enabled && !passThrough

    private companion object {
        val guarded = setOf(Control.DRAG, Control.NAVIGATION, Control.STOP)
    }
}
