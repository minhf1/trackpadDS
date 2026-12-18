package com.minxf1.ayn_thor_bottom_screen_power_tool

/** Minimal scheduling seam so the controller runs on a Handler in the app and a fake clock in tests. */
interface TickScheduler {
    fun postDelayed(task: Runnable, delayMs: Long)
    fun cancel(task: Runnable)
}

/**
 * Repeats [click] while [allowed] holds. Every tick re-checks [allowed], and [reconcile] lets the
 * owner cancel immediately when pass-through, hiding, editing, locking, detaching, capture or the
 * control's own setting changes, without waiting for the next tick.
 */
class AutoClickController(
    private val scheduler: TickScheduler,
    private val intervalMs: () -> Long,
    private val allowed: () -> Boolean,
    private val click: () -> Unit,
    private val onChanged: () -> Unit = {}
) {
    var enabled = false
        private set
    private val tick = Runnable { run() }

    fun start(): Boolean {
        if (enabled) return true
        if (!allowed()) return false
        enabled = true
        scheduler.cancel(tick)
        scheduler.postDelayed(tick, 0L)
        onChanged()
        return true
    }

    fun stop() {
        scheduler.cancel(tick)
        if (!enabled) return
        enabled = false
        onChanged()
    }

    fun toggle() {
        if (enabled) stop() else start()
    }

    fun reconcile() {
        if (enabled && !allowed()) stop()
    }

    private fun run() {
        if (!enabled) return
        if (!allowed()) {
            stop()
            return
        }
        click()
        if (enabled) scheduler.postDelayed(tick, intervalMs().coerceAtLeast(1L))
    }
}
