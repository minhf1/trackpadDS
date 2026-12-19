package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.provider.Settings

/** Which physical screen holds input focus. UNKNOWN means it could not be confirmed. */
enum class InputFocusSide { UPPER, LOWER, UNKNOWN }

/**
 * Front TYPE_APPLICATION window on one display. [focused] is AccessibilityWindowInfo.isFocused
 * (input focus). [active] is AccessibilityWindowInfo.isActive; it is only a tie-breaker when both
 * windows are focused and is never trusted without focus.
 */
data class InputFocusDisplay(val packageName: String?, val focused: Boolean, val active: Boolean = false)

/** One observation, read from a single windowsOnAllDisplays snapshot. */
data class InputFocusState(
    val side: InputFocusSide,
    val upper: InputFocusDisplay?,
    val lower: InputFocusDisplay?,
    /** True/false from screen_focus_lock, or null when unreadable. */
    val focusLocked: Boolean?
)

object InputFocusResolver {
    /**
     * Classifies a side only when both windows are present and exactly one is focused.
     * When both are focused, exactly one active window breaks the tie. If both are focused and
     * both active, [activeRootPackage] (rootInActiveWindow's package name, nothing else) breaks the
     * tie only when it equals exactly one of the two front packages. A missing window, zero
     * focused, or any other both-focused case is UNKNOWN.
     */
    fun resolve(
        upper: InputFocusDisplay?,
        lower: InputFocusDisplay?,
        focusLocked: Boolean? = null,
        activeRootPackage: String? = null
    ): InputFocusState {
        val side = if (upper == null || lower == null) {
            InputFocusSide.UNKNOWN
        } else {
            when {
                upper.focused && !lower.focused -> InputFocusSide.UPPER
                lower.focused && !upper.focused -> InputFocusSide.LOWER
                upper.focused && lower.focused && upper.active && !lower.active -> InputFocusSide.UPPER
                upper.focused && lower.focused && lower.active && !upper.active -> InputFocusSide.LOWER
                upper.focused && lower.focused && upper.active && lower.active ->
                    rootTieBreak(upper.packageName, lower.packageName, activeRootPackage)
                else -> InputFocusSide.UNKNOWN
            }
        }
        return InputFocusState(side, upper, lower, focusLocked)
    }

    private fun rootTieBreak(upper: String?, lower: String?, root: String?): InputFocusSide {
        if (root.isNullOrBlank()) return InputFocusSide.UNKNOWN
        val upperMatch = upper == root
        val lowerMatch = lower == root
        return when {
            upperMatch && !lowerMatch -> InputFocusSide.UPPER
            lowerMatch && !upperMatch -> InputFocusSide.LOWER
            else -> InputFocusSide.UNKNOWN
        }
    }
}

/** Read-only view of AYN's screen_focus_lock system setting (0 = unlocked, 1 = locked on top). */
object ScreenFocusLock {
    const val KEY = "screen_focus_lock"

    /** Pure: 0 -> false (unlocked), 1 -> true (locked), anything else including null -> null (unknown). */
    fun parse(value: Int?): Boolean? = when (value) {
        0 -> false
        1 -> true
        else -> null
    }

    /** Never writes; returns null if the setting cannot be read. */
    fun read(context: Context): Boolean? = try {
        parse(Settings.System.getInt(context.contentResolver, KEY))
    } catch (_: Settings.SettingNotFoundException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}
