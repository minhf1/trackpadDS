package com.minxf1.ayn_thor_bottom_screen_power_tool

/**
 * Remembers which app a completed swap handed the controller to, so the next swap can hand it to
 * the same app when the pre-swap input focus is ambiguous (for example when both displays
 * report as focused). One instance lives per PointerService and is never persisted. It is shared by the
 * Accessibility and root paths, which use the same pre-swap snapshot.
 */
class SwapFocusTracker {
    /** Positions expected after the swap completed, and the package that received focus. */
    private data class Memo(
        val upperPkg: String,
        val lowerPkg: String,
        val upperId: Int,
        val lowerId: Int,
        val followed: String,
        /** The swap ended FOCUS_UNVERIFIED with both windows focused and a stale active hint. */
        val unverified: Boolean
    )

    private var memo: Memo? = null

    /**
     * Picks the package that should receive the controller. [plan] holds the current top apps.
     * 1. A valid pre-swap snapshot (both packages match [plan], exactly one side focused) wins.
     * 2. Otherwise the last followed package, only for the same pair in the positions a completed
     *    swap left them, on the same displays.
     * 3. Otherwise the former upper app.
     */
    @Synchronized
    fun choose(plan: SwapPlan, upperId: Int, lowerId: Int, pre: InputFocusState?): String {
        val m = memo
        val memoMatches = m != null && m.upperId == upperId && m.lowerId == lowerId &&
            m.upperPkg == plan.upperPkg && m.lowerPkg == plan.lowerPkg &&
            (m.followed == plan.upperPkg || m.followed == plan.lowerPkg)
        if (pre != null &&
            pre.upper?.packageName == plan.upperPkg &&
            pre.lower?.packageName == plan.lowerPkg
        ) {
            // Both focused after an unverified swap: the active hint is stale, so trust the memo.
            if (memoMatches && m!!.unverified && pre.upper?.focused == true && pre.lower?.focused == true) {
                return m.followed
            }
            when (pre.side) {
                InputFocusSide.UPPER -> return plan.upperPkg
                InputFocusSide.LOWER -> return plan.lowerPkg
                InputFocusSide.UNKNOWN -> Unit
            }
        }
        if (memoMatches) return m!!.followed
        return plan.upperPkg
    }

    /**
     * A swap of [plan] completed (verified or focus unverified) and [followed] got the controller.
     * [unverified] marks a FOCUS_UNVERIFIED end, which lets the memo beat a stale active hint next time.
     */
    @Synchronized
    fun completed(plan: SwapPlan, upperId: Int, lowerId: Int, followed: String, unverified: Boolean = false) {
        memo = Memo(plan.lowerPkg, plan.upperPkg, upperId, lowerId, followed, unverified)
    }

    /** Forget everything: after a lock, a failure, or a swap whose outcome cannot be described. */
    @Synchronized
    fun reset() {
        memo = null
    }
}
