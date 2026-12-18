package com.minxf1.ayn_thor_bottom_screen_power_tool

import java.util.concurrent.atomic.AtomicBoolean

/** View operations the cursor frame needs. The service implements them against real windows. */
interface CursorSurface {
    /** Moves the cursor and ghost to PointerBus state. Returns true when the cursor moved. */
    fun align(): Boolean
    fun fadeIn()
    fun fadeOut()
    fun setScrollIndicator(dirX: Int, dirY: Int)
}

/**
 * Coalesces cursor frames. Any thread may call [request]; the frame runs on the scheduler's thread
 * and reschedules itself only for the scroll indicator or the idle fade timeout.
 */
class CursorController(
    private val scheduler: TickScheduler,
    private val now: () -> Long,
    private val fadeTimeoutMs: () -> Long,
    private val indicator: () -> ScrollIndicator,
    private val attached: () -> Boolean,
    private val surface: () -> CursorSurface?
) {
    private val pending = AtomicBoolean(false)
    private val task = object : Runnable {
        override fun run() = frame()
    }
    private var lastMoveMs = 0L

    /** True while the idle fade has hidden the cursor. */
    var fadedOut = false
        private set

    /** A new cursor window was attached: start visible and restart the idle timer. */
    fun reset() {
        fadedOut = false
        lastMoveMs = now()
    }

    fun request() {
        if (!attached()) return
        if (pending.compareAndSet(false, true)) {
            scheduler.cancel(task) // Supersedes a delayed wake; the frame reschedules it.
            scheduler.postDelayed(task, 0L)
        }
    }

    fun cancel() {
        scheduler.cancel(task)
        pending.set(false)
    }

    fun frame() {
        pending.set(false)
        scheduler.cancel(task)
        if (!attached()) return
        val target = surface() ?: return
        val time = now()
        val scroll = indicator()
        val window = PointerConstants.Timing.SCROLL_INDICATOR_WINDOW_MS
        val scrolling = time - scroll.atMs <= window
        var wakeAt = Long.MAX_VALUE
        if (target.align() || scrolling) {
            lastMoveMs = time
            if (fadedOut) {
                target.fadeIn()
                fadedOut = false
            }
        }
        if (!fadedOut) {
            val fadeAt = lastMoveMs + fadeTimeoutMs()
            if (time >= fadeAt) {
                target.fadeOut()
                fadedOut = true
            } else {
                wakeAt = fadeAt
            }
        }
        target.setScrollIndicator(if (scrolling) scroll.dirX else 0, if (scrolling) scroll.dirY else 0)
        if (scrolling) wakeAt = minOf(wakeAt, scroll.atMs + window + 1)
        if (wakeAt != Long.MAX_VALUE) scheduler.postDelayed(task, (wakeAt - time).coerceAtLeast(1L))
    }
}
