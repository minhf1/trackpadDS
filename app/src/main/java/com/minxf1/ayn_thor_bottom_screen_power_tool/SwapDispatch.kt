package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.os.SystemClock
import kotlinx.coroutines.delay

/** The privileged helper calls a swap may make. Nothing here runs before a valid opted-in tap. */
interface SwapBridgeCalls {
    fun isAvailable(): Boolean
    /** Starts the helper asynchronously. Availability is observed through [isAvailable]. */
    fun warmUp()
    fun resolveHome(): String
    /**
     * [focus] is the focus option passed to the helper. Always "-1" (leave focus alone): the helper
     * only moves apps and focus is applied afterwards through the Accessibility host.
     */
    fun run(home: String, focus: String): String?
}

/**
 * Pure dispatch for one SWAP tap. Exactly one mode runs, chosen by [rootOptIn], which the caller
 * captures at tap time. There is no fallback between modes. Consent is re-read through [consentNow]
 * before warm-up, before every availability probe and just before the privileged run, so a
 * revocation at any point stops the bridge calls and yields UNAVAILABLE.
 */
class SwapDispatch(
    private val primaryDisplayId: Int,
    private val consentNow: () -> Boolean,
    private val isDisplayValid: (Int) -> Boolean,
    private val accessibilitySwap: (Int) -> SwapResult,
    private val bridge: SwapBridgeCalls,
    /** Thor focus lock: true locked, false unlocked, null unknown. Read-only. */
    private val focusLocked: () -> Boolean?,
    /** Cancellable with the caller's coroutine scope. Tests inject a no-op. */
    private val pause: suspend (Long) -> Unit = { delay(it) },
    /**
     * One read-only focus observation (upper display id, lower display id), taken before the
     * privileged run. Null when it cannot be read. Only called inside a consented root swap.
     */
    private val preFocus: (Int, Int) -> InputFocusState? = { _, _ -> null },
    /** Per PointerService memory shared with the Accessibility swap. */
    private val tracker: SwapFocusTracker = SwapFocusTracker(),
    /** The connected Accessibility host used for post-move focus, or null when unavailable. */
    private val focusHost: () -> SwapHost? = { null },
    /** Blocking sleep for post-move focus polling. Tests inject virtual time. */
    private val focusSleep: (Long) -> Unit = { Thread.sleep(it) },
    /** Clock for post-move focus polling, same source as the Accessibility swap. */
    private val focusNow: () -> Long = { SystemClock.uptimeMillis() }
) {
    suspend fun dispatch(target: Int, rootOptIn: Boolean): SwapResult {
        if (target == primaryDisplayId || !isDisplayValid(target)) return SwapResult.UNAVAILABLE
        if (!rootOptIn) return accessibilitySwap(target)
        return rootSwap(target)
    }

    private suspend fun rootSwap(target: Int): SwapResult {
        if (!probe()) {
            if (!consentNow()) return SwapResult.UNAVAILABLE
            bridge.warmUp()
            var waited = 0L
            var ready = false
            while (waited < WARM_WAIT_MS) {
                pause(POLL_MS)
                waited += POLL_MS
                if (probe()) {
                    ready = true
                    break
                }
                if (!consentNow()) return SwapResult.UNAVAILABLE
            }
            if (!ready) return SwapResult.UNAVAILABLE
        }
        val home = bridge.resolveHome()
        // Read-only. Only a known lock leaves focus alone. Unknown (null) is treated as unlocked.
        val locked = focusLocked() == true
        // Read before the run changes anything. A lock wins, so it needs no snapshot.
        val pre = if (locked) null else preFocus(primaryDisplayId, target)
        val plan = planFrom(pre)
        val follow = if (plan == null) null else tracker.choose(plan, primaryDisplayId, target, pre)
        // Consent is rechecked immediately before execution, after the snapshot.
        if (!consentNow()) return SwapResult.UNAVAILABLE
        // The helper only moves apps. Focus is applied afterwards by the shared PostSwapFocus.
        val out = bridge.run(home, FOCUS_LEAVE)
        val parsed = if (out == null) SwapResult.FAILED else parse(out)
        val outcome = when (parsed) {
            SwapResult.MOVED, SwapResult.FOCUS_FAILED -> focusAfterMove(locked, plan, follow, target)
            else -> parsed
        }
        if ((outcome == SwapResult.MOVED || outcome == SwapResult.FOCUS_UNVERIFIED) &&
            plan != null && follow != null
        ) {
            tracker.completed(
                plan, primaryDisplayId, target, follow,
                unverified = outcome == SwapResult.FOCUS_UNVERIFIED
            )
        } else {
            tracker.reset()
        }
        return outcome
    }

    /** Controller focus after a successful root movement. Never runs after a failed movement. */
    private fun focusAfterMove(locked: Boolean, plan: SwapPlan?, follow: String?, target: Int): SwapResult {
        if (locked) return SwapResult.FOCUS_LOCKED
        if (plan == null || follow == null || !consentNow()) return SwapResult.FOCUS_UNVERIFIED
        if (focusLocked() == true) return SwapResult.FOCUS_LOCKED
        return try {
            val host = focusHost()?.takeIf { it.isConnected() } ?: return SwapResult.FOCUS_UNVERIFIED
            val focusTarget = if (follow == plan.upperPkg) {
                PostSwapFocus.Target(plan.upperPkg, target)
            } else {
                PostSwapFocus.Target(plan.lowerPkg, primaryDisplayId)
            }
            PostSwapFocus(
                host, primaryDisplayId, target,
                sleep = focusSleep,
                now = focusNow,
                rootMode = true
            ).verify(plan, focusTarget)
        } catch (e: Exception) {
            SwapResult.FOCUS_UNVERIFIED
        }
    }

    /** The two top apps seen before the swap, or null when they are unknown or not distinct. */
    private fun planFrom(pre: InputFocusState?): SwapPlan? {
        if (pre == null) return null
        val u = pre.upper?.packageName?.takeIf { it.isNotBlank() } ?: return null
        val l = pre.lower?.packageName?.takeIf { it.isNotBlank() } ?: return null
        return if (u == l) null else SwapPlan(u, l)
    }

    /** One availability probe, only while consent is still granted. */
    private fun probe(): Boolean = consentNow() && bridge.isAvailable()

    companion object {
        const val WARM_WAIT_MS = 2000L
        const val POLL_MS = 100L
        /** Focus option: leave focus alone. */
        const val FOCUS_LEAVE = "-1"

        /**
         * Strict token parse. The first token is the status: "OK" (optionally followed by exact
         * FOCUS_LOCKED / FOCUS_FAIL tokens) or "ERR RECOVERED" as the exact first two tokens.
         * Substrings such as OKAY, UNRECOVERED or a later RECOVERED never match.
         */
        fun parse(out: String): SwapResult {
            val tokens = out.trim().split(Regex("\\s+"))
            return when (tokens.firstOrNull()) {
                "OK" -> {
                    val rest = tokens.drop(1)
                    when {
                        "FOCUS_LOCKED" in rest -> SwapResult.FOCUS_LOCKED
                        "FOCUS_FAIL" in rest -> SwapResult.FOCUS_FAILED
                        else -> SwapResult.MOVED
                    }
                }
                "ERR" ->
                    if (tokens.getOrNull(1) == "RECOVERED") SwapResult.RECOVERED else SwapResult.FAILED
                else -> SwapResult.FAILED
            }
        }
    }
}
