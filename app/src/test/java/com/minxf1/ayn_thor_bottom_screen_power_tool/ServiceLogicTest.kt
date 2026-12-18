package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.*
import org.junit.Test

class ServiceLogicTest {
    private class FakeScheduler : TickScheduler {
        val tasks = mutableListOf<Pair<Runnable, Long>>()
        override fun postDelayed(task: Runnable, delayMs: Long) { tasks += task to delayMs }
        override fun cancel(task: Runnable) { tasks.removeAll { it.first === task } }
        fun runNext() { val (task, _) = tasks.removeAt(0); task.run() }
    }

    private class Rig(var allowed: Boolean = true, var interval: Long = 120L) {
        val scheduler = FakeScheduler()
        var clicks = 0
        var changes = 0
        val controller = AutoClickController(scheduler, { interval }, { allowed }, { clicks++ }, { changes++ })
    }

    @Test fun autoClickRepeatsAtConfiguredInterval() {
        val rig = Rig()
        assertTrue(rig.controller.start())
        rig.scheduler.runNext()
        assertEquals(1, rig.clicks)
        assertEquals(120L, rig.scheduler.tasks.single().second)
        rig.interval = 300L
        rig.scheduler.runNext()
        assertEquals(300L, rig.scheduler.tasks.single().second)
    }

    @Test fun autoClickWillNotStartWhenDisallowed() {
        val rig = Rig(allowed = false)
        assertFalse(rig.controller.start())
        assertFalse(rig.controller.enabled)
        assertTrue(rig.scheduler.tasks.isEmpty())
    }

    @Test fun reconcileCancelsImmediatelyWithoutWaitingForTheNextTick() {
        val rig = Rig()
        rig.controller.start()
        rig.scheduler.runNext()
        rig.allowed = false // pass-through, hidden, editing, lock, detach, capture or control disabled
        rig.controller.reconcile()
        assertFalse(rig.controller.enabled)
        assertTrue(rig.scheduler.tasks.isEmpty())
        assertEquals(1, rig.clicks)
        assertEquals(2, rig.changes) // started, stopped
    }

    @Test fun pendingTickRechecksPermissionBeforeClicking() {
        val rig = Rig()
        rig.controller.start()
        rig.allowed = false
        rig.scheduler.runNext()
        assertEquals(0, rig.clicks)
        assertFalse(rig.controller.enabled)
    }

    @Test fun stopIsIdempotentAndRestartable() {
        val rig = Rig()
        rig.controller.stop()
        assertEquals(0, rig.changes)
        rig.controller.toggle()
        rig.controller.toggle()
        assertFalse(rig.controller.enabled)
        assertTrue(rig.scheduler.tasks.isEmpty())
        assertTrue(rig.controller.start())
        assertEquals(1, rig.scheduler.tasks.size)
    }

    @Test fun lifecycleReportsRunningUntilStoppedAndKeepsErrorVisible() {
        val lifecycle = OverlayLifecycle()
        assertEquals(OverlayState.STOPPED, lifecycle.state.value)
        assertFalse(lifecycle.running.value)
        for (state in listOf(OverlayState.STARTING, OverlayState.RUNNING, OverlayState.MIRRORING)) {
            lifecycle.set(state)
            assertTrue(state.name, lifecycle.running.value)
        }
        lifecycle.stopped()
        assertEquals(OverlayState.STOPPED, lifecycle.state.value)
        lifecycle.set(OverlayState.ERROR)
        assertFalse(lifecycle.running.value)
        lifecycle.stopped() // onDestroy after a failed start
        assertEquals(OverlayState.ERROR, lifecycle.state.value)
        lifecycle.set(OverlayState.STARTING) // retry
        assertTrue(lifecycle.running.value)
    }

    @Test fun requiredWindowFailureRollsBackAndAllowsRetry() {
        val live = mutableSetOf<String>()
        var failOn: String? = "pad"
        val windows = OverlayWindowManager<String>(
            addWindow = { if (it == failOn) throw IllegalStateException("denied") else live += it },
            removeWindow = { live -= it }
        )
        assertTrue(windows.add("light"))
        assertFalse(windows.add("pad"))
        assertFalse("pad" in windows)
        windows.clear()
        assertTrue(live.isEmpty())
        failOn = null
        assertTrue(windows.add("light"))
        assertTrue(windows.add("pad"))
        assertEquals(setOf("light", "pad"), live)
    }

    @Test fun removalFailureStillForgetsTheWindow() {
        val windows = OverlayWindowManager<String>(addWindow = {}, removeWindow = { throw IllegalStateException() })
        windows.add("a")
        windows.clear()
        assertEquals(0, windows.size)
    }

    private class FakeSurface : CursorSurface {
        var moved = false
        var fadeIns = 0
        var fadeOuts = 0
        var scroll = 0 to 0
        override fun align() = moved.also { moved = false }
        override fun fadeIn() { fadeIns++ }
        override fun fadeOut() { fadeOuts++ }
        override fun setScrollIndicator(dirX: Int, dirY: Int) { scroll = dirX to dirY }
    }

    private class CursorRig {
        val scheduler = FakeScheduler()
        val surface = FakeSurface()
        var time = 10_000L
        var attached = true
        var scrollAt = 0L
        val controller = CursorController(
            scheduler, { time }, { 1000L }, { ScrollIndicator(1, -1, scrollAt) },
            { attached }, { surface }
        )
    }

    @Test fun cursorRequestsCoalesceAndIgnoreDetachedCursor() {
        val rig = CursorRig()
        rig.controller.request()
        rig.controller.request()
        assertEquals(1, rig.scheduler.tasks.size)
        rig.controller.cancel()
        assertTrue(rig.scheduler.tasks.isEmpty())
        rig.attached = false
        rig.controller.request()
        assertTrue(rig.scheduler.tasks.isEmpty())
    }

    @Test fun cursorFadesAfterIdleAndWakesOnMovement() {
        val rig = CursorRig()
        rig.controller.reset()
        rig.controller.frame()
        assertEquals(1000L, rig.scheduler.tasks.single().second) // wake at the fade deadline
        rig.time += 1000L
        rig.scheduler.runNext()
        assertEquals(1, rig.surface.fadeOuts)
        assertTrue(rig.controller.fadedOut)
        assertTrue(rig.scheduler.tasks.isEmpty())
        rig.surface.moved = true
        rig.controller.request()
        rig.scheduler.runNext()
        assertEquals(1, rig.surface.fadeIns)
        assertFalse(rig.controller.fadedOut)
    }

    @Test fun scrollIndicatorShowsThenClears() {
        val rig = CursorRig()
        rig.controller.reset()
        rig.scrollAt = rig.time
        rig.controller.frame()
        assertEquals(1 to -1, rig.surface.scroll)
        rig.time += PointerConstants.Timing.SCROLL_INDICATOR_WINDOW_MS + 1
        rig.controller.frame()
        assertEquals(0 to 0, rig.surface.scroll)
    }

    @Test fun preferenceRefreshIsNarrow() {
        assertEquals(PrefRefresh.FULL, PrefRefresh.classify(null))
        assertEquals(PrefRefresh.CURSOR, PrefRefresh.classify(IntSetting.CURSOR_OPACITY.key))
        assertEquals(PrefRefresh.CURSOR, PrefRefresh.classify(Flag.CURSOR_USE_POINTER_SHAPE.key))
        assertEquals(PrefRefresh.NONE, PrefRefresh.classify(IntSetting.CURSOR_FADE_TIMEOUT_MS.key))
        assertEquals(PrefRefresh.NONE, PrefRefresh.classify(FloatSetting.CURSOR_SENSITIVITY.key))
        assertEquals(PrefRefresh.NONE, PrefRefresh.classify(IntSetting.AUTO_CLICK_INTERVAL_MS.key))
        assertEquals(PrefRefresh.NONE, PrefRefresh.classify(Flag.HAPTIC_BUTTON_PRESS.key))
        assertEquals(PrefRefresh.FULL, PrefRefresh.classify(Flag.LIGHT_OVERLAY_ENABLED.key))
        assertEquals(PrefRefresh.FULL, PrefRefresh.classify(Flag.DRAG_MODE_ENABLED.key))
        assertEquals(PrefRefresh.FULL, PrefRefresh.classify(Flag.SHOW_AUTO_CLICK_BTN.key))
        assertEquals(PrefRefresh.FULL, PrefRefresh.classify("button_size"))
        assertEquals(PrefRefresh.FULL, PrefRefresh.classify(IntSetting.BUTTON_OPACITY.key))
    }

    @Test fun pointerBusNotifiesOnlyOnRealChanges() {
        val original = PointerBus.get()
        var calls = 0
        val listener = PointerBus.Listener { calls++ }
        PointerBus.addListener(listener)
        try {
            PointerBus.setDisplaySize(1000, 1000)
            PointerBus.set(10f, 10f)
            val base = calls
            PointerBus.set(10f, 10f)
            PointerBus.moveBy(0f, 0f)
            assertEquals(base, calls)
            PointerBus.moveBy(5f, 0f)
            assertEquals(base + 1, calls)
            PointerBus.moveBy(-5000f, 0f)
            PointerBus.moveBy(-5000f, 0f) // already clamped
            assertEquals(base + 2, calls)
            PointerBus.setGhostCursor(1f, 2f)
            PointerBus.setGhostCursor(1f, 2f)
            PointerBus.clearGhostCursor()
            PointerBus.clearGhostCursor()
            assertEquals(base + 4, calls)
            PointerBus.removeListener(listener)
            PointerBus.set(50f, 50f)
            assertEquals(base + 4, calls)
        } finally {
            PointerBus.removeListener(listener)
            PointerBus.clearGhostCursor()
            PointerBus.setDisplaySize(original.displayW, original.displayH)
            PointerBus.set(original.x, original.y)
        }
    }
}
