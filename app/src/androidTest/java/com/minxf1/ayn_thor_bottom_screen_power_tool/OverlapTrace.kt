package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.SharedPreferences
import android.graphics.Point
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager.LayoutParams
import android.widget.ImageButton

/** Main-thread only. Keep recent gestures in memory and write the trace after the test. */
internal class OverlapTrace(private val prefs: SharedPreferences) :
    OverlayInputObserver, SharedPreferences.OnSharedPreferenceChangeListener {
    private val lines = ArrayDeque<String>()
    private val moves = mutableSetOf<Int>()
    private var recordedCursorMove = false
    private val start = SystemClock.uptimeMillis()

    fun start() {
        check(OverlayInputObserver.current == null)
        prefs.registerOnSharedPreferenceChangeListener(this)
        OverlayInputObserver.current = this
    }

    fun stop() {
        if (OverlayInputObserver.current === this) OverlayInputObserver.current = null
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        lines.forEach { Log.i("OverlapTrace", it) }
    }

    private fun record(message: String) {
        if (lines.size == 256) lines.removeFirst()
        lines.addLast("+${SystemClock.uptimeMillis() - start}ms $message")
    }

    fun snapshot(label: String, point: Point?, views: List<View>) {
        moves.clear()
        recordedCursorMove = false
        record("$label alwaysSwipe=${prefs[Flag.ALWAYS_SWIPE_ENABLED]} cursor=${cursor()}")
        views.filter { it is TrackpadView || it is ImageButton && it.contentDescription == Control.ALWAYS_SWIPE.label }
            .forEach { record("  ${describe(it, point)}") }
    }

    fun resetPreference() = record("test resets alwaysSwipe=false")

    fun report() = lines.takeLast(32).joinToString("\n", "Recent overlap events (app-side window flags):\n")

    override fun touch(view: View, event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_MOVE && !moves.add(System.identityHashCode(view))) return
        record("${MotionEvent.actionToString(event.action)} event=+${event.eventTime - start}ms " +
            "raw=(${event.rawX},${event.rawY}) ${describe(view, null)}")
    }

    override fun click(control: Control) {
        record("click $control before=${prefs[Flag.ALWAYS_SWIPE_ENABLED]}")
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
        if (key == Flag.ALWAYS_SWIPE_ENABLED.key) record("preference $key=${prefs[Flag.ALWAYS_SWIPE_ENABLED]}")
    }

    override fun cursorMoved(view: TrackpadView) {
        if (recordedCursorMove) return
        recordedCursorMove = true
        record("pad #${System.identityHashCode(view)} moved cursor=${cursor()}")
    }

    private fun cursor() = PointerBus.get().let { "(${it.x},${it.y})" }

    private fun describe(view: View, point: Point?): String {
        val lp = view.rootView.layoutParams as? LayoutParams
        val rect = view.screenBounds()
        val hit = point?.let { " hit=${rect.contains(it.x, it.y)}" }.orEmpty()
        val touchable = lp?.let { it.flags and LayoutParams.FLAG_NOT_TOUCHABLE == 0 }
        return "${view.contentDescription ?: view.javaClass.simpleName}#${System.identityHashCode(view)} " +
            "${rect.toShortString()}$hit shown=${view.isShown} alpha(view/root/window)=${view.alpha}/${view.rootView.alpha}/${lp?.alpha} " +
            "enabled=${view.isEnabled} clickable=${view.isClickable} touchable=$touchable"
    }
}
