package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.os.SystemClock
import android.view.Display

/** What the Accessibility swap needs from the service. Faked in host tests. */
interface SwapHost {
    fun homePackages(): Set<String>
    fun topAppPackage(displayId: Int): String?
    fun canLaunchOnDisplay(pkg: String, displayId: Int): Boolean
    fun launchOnDisplay(pkg: String, displayId: Int): Boolean
    /** One observation from a single window snapshot, including the screen_focus_lock flag. */
    fun observeInputFocus(upperDisplayId: Int, lowerDisplayId: Int): InputFocusState
    fun isConnected(): Boolean
    /** One bounded public API foreground request for [pkg] on [displayId]. */
    fun requestForeground(pkg: String, displayId: Int): Boolean
}

/**
 * Default swap. Relaunches each display's top app on the other display with public APIs only,
 * then checks that input focus follows the former top app on the lower display.
 * Blocking: call from a worker thread. [lowerId] is the secondary display.
 */
class AccessibilitySwap(
    private val service: SwapHost,
    private val self: String,
    private val lowerId: Int,
    private val upperId: Int = Display.DEFAULT_DISPLAY,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val now: () -> Long = { SystemClock.uptimeMillis() },
    /** Per PointerService memory of the last followed app. A fresh swap object may share it. */
    private val tracker: SwapFocusTracker = SwapFocusTracker()
) {
    /** One launch of [pkg] on [displayId]. */
    private data class Step(val pkg: String, val displayId: Int)

    fun run(): SwapResult {
        val home = service.homePackages()
        val plan = SwapPlanner.plan(service.topAppPackage(upperId), service.topAppPackage(lowerId), home, self)
            ?: return SwapResult.BLOCKED
        // Read before any launch. Launching changes input focus, so this is the user's real focus.
        val pre = service.observeInputFocus(upperId, lowerId)
        val follow = tracker.choose(plan, upperId, lowerId, pre)
        val followUpper = follow == plan.upperPkg

        // The app that should receive the controller is launched last, which also brings it to
        // the front. Following the former upper app: lower app goes up first, then it goes down.
        // Following the former lower app: the mirror image.
        val first = if (followUpper) Step(plan.lowerPkg, upperId) else Step(plan.upperPkg, lowerId)
        val second = if (followUpper) Step(plan.upperPkg, lowerId) else Step(plan.lowerPkg, upperId)
        if (!service.canLaunchOnDisplay(first.pkg, first.displayId) ||
            !service.canLaunchOnDisplay(second.pkg, second.displayId)
        ) return SwapResult.BLOCKED

        val result = if (service.launchOnDisplay(first.pkg, first.displayId) &&
            await(first.displayId, first.pkg) &&
            service.launchOnDisplay(second.pkg, second.displayId) &&
            await(second.displayId, second.pkg) &&
            await(first.displayId, first.pkg)
        ) PostSwapFocus(service, upperId, lowerId, sleep, now).verify(plan, PostSwapFocus.Target(second.pkg, second.displayId))
        else recover(plan, home)

        when (result) {
            SwapResult.MOVED -> tracker.completed(plan, upperId, lowerId, follow)
            SwapResult.FOCUS_UNVERIFIED -> tracker.completed(plan, upperId, lowerId, follow, unverified = true)
            else -> tracker.reset() // Lock, failure or recovery: no stale guesses.
        }
        return result
    }

    private fun recover(plan: SwapPlan, home: Set<String>): SwapResult {
        val (upper, lower) = SwapPlanner.restore(
            plan, service.topAppPackage(upperId), service.topAppPackage(lowerId), home
        )
        if (upper == null && lower == null && settled(plan)) return SwapResult.RECOVERED
        upper?.let { service.launchOnDisplay(it, upperId) }
        lower?.let { service.launchOnDisplay(it, lowerId) }
        return if (await(upperId, plan.upperPkg) && await(lowerId, plan.lowerPkg)) {
            SwapResult.RECOVERED
        } else {
            SwapResult.FAILED
        }
    }

    private fun settled(plan: SwapPlan) =
        service.topAppPackage(upperId) == plan.upperPkg && service.topAppPackage(lowerId) == plan.lowerPkg

    /** Polls for a bounded time until [pkg] is the top app on [displayId]. */
    private fun await(displayId: Int, pkg: String): Boolean {
        val deadline = now() + VERIFY_TIMEOUT_MS
        while (true) {
            if (service.topAppPackage(displayId) == pkg) return true
            if (now() >= deadline) return false
            sleep(POLL_MS)
        }
    }

    private companion object {
        const val VERIFY_TIMEOUT_MS = 3_000L
        const val POLL_MS = 150L
    }
}
