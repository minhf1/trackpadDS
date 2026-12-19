package com.minxf1.ayn_thor_bottom_screen_power_tool

/** Final outcome of one complete screen swap operation, including any checks and recovery. */
enum class SwapResult(val message: String) {
    /** The swap was verified. */
    MOVED("Screens swapped"),

    /** The swap was refused before anything changed. */
    BLOCKED("Swap blocked, nothing changed"),

    /** The swap failed and the original arrangement was restored. */
    RECOVERED("Swap failed, original restored"),

    /** The result is uncertain or only partly applied. */
    FAILED("Swap failed, screens may be in an unexpected state"),

    /** The move was verified but focus could not be set on the target. */
    FOCUS_FAILED("Screens swapped, focus change failed"),

    /** The move was verified but input focus could not be confirmed either way. */
    FOCUS_UNVERIFIED("Screens swapped, focus not verified"),

    /** The move was verified but controller focus is locked to another display by a system setting. */
    FOCUS_LOCKED("Screens swapped, focus is locked"),

    /** The selected swap mode cannot run now, for example the service is off or no second display exists. */
    UNAVAILABLE("Screen swap is not available"),
}
