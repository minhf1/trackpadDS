package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.SharedPreferences

/**
 * Consent for the AYN root helper. It lives in its own private preferences file, outside the
 * settings backup, import and export, and the file is excluded from system backup so a restore
 * can never switch the helper on. Absent means off.
 */
object SwapMode {
    const val STORE = "swap_helper_consent"
    const val KEY_ROOT_HELPER = "use_ayn_root_helper"

    fun rootHelperEnabled(prefs: SharedPreferences) = prefs.getBoolean(KEY_ROOT_HELPER, false)
}

data class SwapPlan(val upperPkg: String, val lowerPkg: String)

/** Pure decisions for the Accessibility swap. [upper] and [lower] are the top app packages. */
object SwapPlanner {
    private val unsafe = setOf("android", "com.android.systemui")

    fun plan(upper: String?, lower: String?, home: Set<String>, self: String): SwapPlan? {
        val u = upper?.takeIf { it.isNotBlank() } ?: return null
        val l = lower?.takeIf { it.isNotBlank() } ?: return null
        if (u == l) return null
        if (listOf(u, l).any { it == self || it in home || it in unsafe }) return null
        return SwapPlan(u, l)
    }

    /**
     * Which package to relaunch on the upper and lower display to restore the original layout.
     * A display is only touched when it shows null, a swapped app or a launcher, so an unrelated
     * app that the user or system put there is never replaced.
     */
    fun restore(plan: SwapPlan, upperNow: String?, lowerNow: String?, home: Set<String>): Pair<String?, String?> {
        fun replaceable(now: String?) =
            now == null || now == plan.upperPkg || now == plan.lowerPkg || now in home
        val upper = plan.upperPkg.takeIf { upperNow != it && replaceable(upperNow) }
        val lower = plan.lowerPkg.takeIf { lowerNow != it && replaceable(lowerNow) }
        return upper to lower
    }
}
