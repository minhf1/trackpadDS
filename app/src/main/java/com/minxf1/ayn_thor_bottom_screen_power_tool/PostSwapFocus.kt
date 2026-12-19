package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.os.SystemClock

/**
 * Shared post-movement controller focus step for both swap modes. It runs right after a movement
 * succeeded, observes real window packages, and makes at most one bounded foreground request when
 * focus is on the wrong display. The request goes through [SwapHost.requestForeground], which uses
 * the app's launcher intent, so it can start that app's launcher activity. It never uses
 * launchOnDisplay and never touches apps that are not the swapped pair. Blocking: call from a
 * worker thread.
 *
 * [plan] holds the apps before the move, so afterwards [SwapPlan.lowerPkg] is expected on the upper
 * display and [SwapPlan.upperPkg] on the lower display. [rootMode] additionally treats the original
 * window pair as stale (the snapshot has not caught up yet) and waits for it, within a bounded time.
 */
class PostSwapFocus(
    private val host: SwapHost,
    private val upperId: Int,
    private val lowerId: Int,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val now: () -> Long = { SystemClock.uptimeMillis() },
    private val rootMode: Boolean = false
) {
    /** The app that should hold input focus, and the display it now sits on. */
    data class Target(val pkg: String, val displayId: Int)

    /** LOCKED is only returned when the lock is explicitly on. Unknown lock counts as unlocked. */
    private enum class Outcome { LOCKED, TARGET, WRONG, UNKNOWN, CHANGED }

    private val windowMs = if (rootMode) ROOT_FOCUS_WINDOW_MS else FOCUS_WINDOW_MS

    /**
     * With [afterCorrection], a wrong side while both windows report isFocused is UNKNOWN, since the
     * active hint alone cannot prove focus wrong. Uses the same snapshot as the rest of the check.
     */
    private fun classify(plan: SwapPlan, target: Target, afterCorrection: Boolean = false): Outcome {
        val s = host.observeInputFocus(upperId, lowerId)
        val upperPkg = s.upper?.packageName
        val lowerPkg = s.lower?.packageName
        if (rootMode) {
            // Windows that still show the original pair are not yet updated, not a third party.
            val upperOld = upperPkg == plan.upperPkg
            val lowerOld = lowerPkg == plan.lowerPkg
            val upperFine = upperPkg == null || upperPkg == plan.lowerPkg
            val lowerFine = lowerPkg == null || lowerPkg == plan.upperPkg
            if ((upperOld || lowerOld) && (upperOld || upperFine) && (lowerOld || lowerFine)) {
                return if (s.focusLocked == true) Outcome.LOCKED else Outcome.UNKNOWN
            }
        }
        // A concrete mismatch means a third party appeared. It wins over the lock.
        if ((upperPkg != null && upperPkg != plan.lowerPkg) ||
            (lowerPkg != null && lowerPkg != plan.upperPkg)
        ) return Outcome.CHANGED
        // Temporarily missing windows or packages are unknown, not changed.
        if (upperPkg == null || lowerPkg == null) return Outcome.UNKNOWN
        // Only an explicit lock blocks focus. An unknown lock (null) is treated as unlocked.
        if (s.focusLocked == true) return Outcome.LOCKED
        val targetSide = if (target.displayId == upperId) InputFocusSide.UPPER else InputFocusSide.LOWER
        return when (s.side) {
            targetSide -> Outcome.TARGET
            InputFocusSide.UNKNOWN -> Outcome.UNKNOWN
            else ->
                if (afterCorrection && s.upper?.focused == true && s.lower?.focused == true) Outcome.UNKNOWN
                else Outcome.WRONG
        }
    }

    /**
     * Polls to let focus settle. Stops early on a final answer. With [stopOnWrong] a WRONG reading
     * also returns at once, so the caller can recheck and correct without waiting.
     */
    private fun settleFocus(
        plan: SwapPlan,
        target: Target,
        stopOnWrong: Boolean = false,
        afterCorrection: Boolean = false
    ): Outcome {
        val deadline = now() + windowMs
        while (true) {
            val outcome = classify(plan, target, afterCorrection)
            if (outcome == Outcome.LOCKED || outcome == Outcome.TARGET || outcome == Outcome.CHANGED) return outcome
            if (stopOnWrong && outcome == Outcome.WRONG) return outcome
            if (now() >= deadline) return outcome
            sleep(POLL_MS)
        }
    }

    fun verify(plan: SwapPlan, target: Target): SwapResult {
        // Root: windows are already known to be updated when WRONG shows, so go straight to the
        // fresh recheck and correction. Stale or unknown readings still poll within the window.
        var outcome = settleFocus(plan, target, stopOnWrong = rootMode)
        if (outcome == Outcome.WRONG) {
            // Wrong focus with an explicit unlock: recheck, and use that result unless a
            // single foreground request is still warranted.
            val recheck = classify(plan, target)
            outcome = if (recheck == Outcome.WRONG && host.isConnected()) {
                if (!host.requestForeground(target.pkg, target.displayId)) {
                    // Final check so a lock that appeared meanwhile is reported as a lock.
                    return when (classify(plan, target)) {
                        Outcome.LOCKED -> SwapResult.FOCUS_LOCKED
                        Outcome.CHANGED -> SwapResult.FAILED
                        Outcome.TARGET -> SwapResult.MOVED
                        else -> SwapResult.FOCUS_FAILED
                    }
                }
                // After an accepted request, both windows focused with a stale active hint is
                // UNKNOWN, decided inside classify on a single snapshot.
                settleFocus(plan, target, afterCorrection = true)
            } else {
                recheck
            }
        }
        return when (outcome) {
            Outcome.TARGET -> SwapResult.MOVED
            Outcome.LOCKED -> SwapResult.FOCUS_LOCKED
            Outcome.WRONG -> SwapResult.FOCUS_FAILED
            Outcome.UNKNOWN -> SwapResult.FOCUS_UNVERIFIED
            // Apps changed after a verified move: do not relaunch, which could displace a third party.
            Outcome.CHANGED -> SwapResult.FAILED
        }
    }

    companion object {
        const val FOCUS_WINDOW_MS = 1_000L
        const val ROOT_FOCUS_WINDOW_MS = 3_000L
        const val POLL_MS = 150L
    }
}
