package com.minxf1.ayn_thor_bottom_screen_power_tool

/**
 * Corrects overlapping seed positions shipped in layout version 2. A control is moved only when both
 * coordinates still equal the original seed pair, so positions the user chose are never touched.
 * Destinations are not stored here: callers pass the corrected positions from the bundled seed.
 */
internal object LayoutMigration {
    /** First asset version that carries the corrected positions. */
    const val SINCE_VERSION = 3

    data class Move(val positionKey: String, val from: Pair<Int, Int>)

    /** Version 2 seed pairs that overlapped other controls. */
    val moves = listOf(
        Move(Control.ZOOM_OUT.positionKey, 1139 to 516), // overlapped the navigation toggle
        Move(Control.ZOOM_IN.positionKey, 0 to 516),     // overlapped the back button
        Move(Control.SWAP.positionKey, 780 to 978)       // overlapped the right-click button
    )

    /** True when data stamped with [layoutVersion] (null or absent = legacy) may hold the old pairs. */
    fun needsMigration(layoutVersion: Int?) = (layoutVersion ?: 0) < SINCE_VERSION

    /**
     * Returns the entries to rewrite. [stored] holds the supplied `<key>_x`/`<key>_y` values and [target]
     * the corrected positions from the bundled seed. Both coordinates of a pair must be present and match.
     */
    fun fixes(stored: Map<String, *>, target: Map<String, *>): Map<String, Int> {
        val result = mutableMapOf<String, Int>()
        for (move in moves) {
            val key = move.positionKey
            val x = stored["${key}_x"] as? Int ?: continue
            val y = stored["${key}_y"] as? Int ?: continue
            if (x != move.from.first || y != move.from.second) continue
            val newX = target["${key}_x"] as? Int ?: continue
            val newY = target["${key}_y"] as? Int ?: continue
            result["${key}_x"] = newX
            result["${key}_y"] = newY
        }
        return result
    }
}
