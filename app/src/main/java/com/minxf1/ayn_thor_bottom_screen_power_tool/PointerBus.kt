package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicReference

data class CursorState(val x: Float, val y: Float, val displayW: Int, val displayH: Int)
data class ScrollIndicator(val dirX: Int, val dirY: Int, val atMs: Long)
data class GhostCursorState(val x: Float, val y: Float, val active: Boolean)

object PointerBus {
    /** Called on the mutating thread after any visible state changes. Keep implementations cheap. */
    fun interface Listener {
        fun onChanged()
    }

    private val stateRef = AtomicReference(CursorState(200f, 200f, 1080, 1920))
    private val scrollRef = AtomicReference(ScrollIndicator(0, 0, 0L))
    private val ghostRef = AtomicReference(GhostCursorState(0f, 0f, false))
    private val listeners = CopyOnWriteArraySet<Listener>()

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    private fun changed() {
        for (listener in listeners) listener.onChanged()
    }

    fun get(): CursorState = stateRef.get()

    fun setDisplaySize(w: Int, h: Int) {
        val s = stateRef.get()
        val next = s.copy(
            displayW = w, displayH = h,
            x = s.x.coerceIn(0f, (w - 1).toFloat()), y = s.y.coerceIn(0f, (h - 1).toFloat())
        )
        if (next == s) return
        stateRef.set(next)
        changed()
    }

    fun computeMoveBy(dx: Float, dy: Float): Pair<Float, Float> {
        val s = stateRef.get()
        val nx = (s.x + dx).coerceIn(0f, (s.displayW - 1).toFloat())
        val ny = (s.y + dy).coerceIn(0f, (s.displayH - 1).toFloat())
        return Pair(nx, ny)
    }

    fun moveBy(dx: Float, dy: Float) {
        val s = stateRef.get()
        val (nx, ny) = computeMoveBy(dx, dy)
        if (nx == s.x && ny == s.y) return
        stateRef.set(s.copy(x = nx, y = ny))
        changed()
    }

    fun set(x: Float, y: Float) {
        val s = stateRef.get()
        val nx = x.coerceIn(0f, (s.displayW - 1).toFloat())
        val ny = y.coerceIn(0f, (s.displayH - 1).toFloat())
        if (nx == s.x && ny == s.y) return
        stateRef.set(s.copy(x = nx, y = ny))
        changed()
    }

    fun setScrollIndicator(dirX: Int, dirY: Int) {
        scrollRef.set(ScrollIndicator(dirX, dirY, SystemClock.uptimeMillis()))
        changed()
    }

    fun getScrollIndicator(): ScrollIndicator = scrollRef.get()

    fun setGhostCursor(x: Float, y: Float) {
        val next = GhostCursorState(x, y, true)
        if (ghostRef.getAndSet(next) != next) changed()
    }

    fun clearGhostCursor() {
        val next = GhostCursorState(0f, 0f, false)
        if (ghostRef.getAndSet(next) != next) changed()
    }

    fun getGhostCursor(): GhostCursorState = ghostRef.get()
}
