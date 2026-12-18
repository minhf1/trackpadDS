package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import java.util.Locale

internal const val MIRROR_DISPLAY_NAME = "mirror_primary"

internal data class DisplayCandidate(val id: Int, val name: String, val valid: Boolean, val private: Boolean)

// Declaration order is the preference order.
internal enum class DisplayKind { BUILT_IN, OTHER, EXTERNAL, VIRTUAL }

internal fun DisplayCandidate.kind(): DisplayKind {
    val lower = name.lowercase(Locale.ROOT)
    return when {
        private || "virtual" in lower || lower.startsWith("overlay") -> DisplayKind.VIRTUAL
        "built-in" in lower || "builtin" in lower || "internal" in lower -> DisplayKind.BUILT_IN
        listOf("hdmi", "external", "displayport", "usb", "wifi", "miracast").any { it in lower } -> DisplayKind.EXTERNAL
        else -> DisplayKind.OTHER
    }
}

/** Prefers a built-in physical display, then unknown, external and virtual ones. Ties go to the lowest id. */
internal fun pickSecondaryDisplay(
    candidates: List<DisplayCandidate>,
    defaultId: Int = Display.DEFAULT_DISPLAY
): DisplayCandidate? = candidates
    .filter { it.id != defaultId && it.valid && it.name != MIRROR_DISPLAY_NAME }
    .minWithOrNull(compareBy<DisplayCandidate>({ it.kind().ordinal }, { it.id }))

fun Context.secondaryDisplay(): Display? {
    val displays = getSystemService(DisplayManager::class.java).displays
    val candidates = displays.map {
        DisplayCandidate(it.displayId, it.name.orEmpty(), it.isValid, it.flags and Display.FLAG_PRIVATE != 0)
    }
    val id = pickSecondaryDisplay(candidates)?.id ?: return null
    return displays.firstOrNull { it.displayId == id }
}
