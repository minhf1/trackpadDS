package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager.LayoutParams
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.allViews
import org.junit.Assert.*

internal class OverlayStateChecks(private val lowerViews: List<View>, private val upperViews: List<View>) {
    private val navigationControls = setOf(Control.BACK, Control.HOME, Control.RECENTS, Control.TASK_VIEW, Control.STOP)
    private val guardedControls = setOf(Control.DRAG, Control.NAVIGATION, Control.STOP)

    private fun View.windowFlags() = (rootView.layoutParams as LayoutParams).flags

    private fun ImageView.iconDrawn() = drawn() && imageAlpha > 0 && drawable != null

    private fun View.unblocked() = windowFlags() and LayoutParams.FLAG_NOT_TOUCHABLE == 0

    private fun View.ancestors() = generateSequence(this) { it.parent as? View }

    private fun View.drawn() = isAttachedToWindow && isShown && ancestors().all { it.alpha > 0f }

    // Zero alpha still permits Android input. GONE ancestors and window flags prevent routing.
    private fun View.canReceiveTouch() = isAttachedToWindow && isShown && isEnabled && unblocked()

    fun check(
        stage: String,
        padVisible: Boolean = true,
        interactive: Boolean = true,
        visibleControls: Set<Control> = Control.entries.toSet(),
        navigation: Boolean = true,
        editing: Boolean = false,
        blackout: Boolean = false,
        upperRecovery: Boolean = false,
        disabledPads: Set<String> = emptySet(),
        removed: Set<Control> = emptySet(),
    ) {
        val expectedControls = Control.entries.toSet() - Control.SWAP - removed -
            (if (navigation) emptySet() else navigationControls)
        val actualControls = lowerViews.filterIsInstance<ImageButton>().filter { it === it.rootView }
        assertEquals("$stage lower floating controls", expectedControls.map { it.label }.sorted(),
            actualControls.map { it.contentDescription.toString() }.sorted())
        for (control in expectedControls) {
            val button = actualControls.single { it.contentDescription == control.label }
            val visible = control in visibleControls
            val touchable = control == Control.HIDE || (interactive && (visible || control !in guardedControls))
            assertEquals("$stage ${control.name} visible", visible, button.iconDrawn())
            assertEquals("$stage ${control.name} window flags", touchable, button.unblocked())
            assertEquals("$stage ${control.name} input", touchable, button.canReceiveTouch())
            assertTrue("$stage ${control.name} enabled click handler", button.isEnabled && button.hasOnClickListeners())
            if (control in setOf(Control.HIDE, Control.CLICK)) {
                assertTrue("$stage ${control.name} hold handler", button.isLongClickable)
            }
        }

        val pads = lowerViews.filterIsInstance<TrackpadView>()
        assertEquals("$stage attached pads", 2, pads.size)
        val actualLabels = mutableSetOf<String>()
        for (pad in pads) {
            val card = pad.rootView
            val children = card.allViews.toList()
            val label = children.filterIsInstance<TextView>().single()
            val side = label.text.toString()
            actualLabels += side
            val enabled = side !in disabledPads
            val shown = enabled && padVisible
            val gestures = !editing || blackout
            val prefix = "$stage pad $side"
            assertEquals("$prefix card visibility", shown, card.drawn())
            assertEquals("$prefix card window flags", enabled && interactive, card.unblocked())
            assertEquals("$prefix card input", enabled && interactive, card.canReceiveTouch())
            assertEquals("$prefix surface visibility", shown && gestures, pad.drawn())
            assertEquals("$prefix surface input", enabled && interactive && gestures, pad.canReceiveTouch())
            assertEquals("$prefix surface handler", gestures, pad.acceptsDownAndCancel())
            val headers = children.filterIsInstance<ImageButton>()
            assertEquals("$prefix header count", 4, headers.size)
            for ((index, header) in headers.withIndex()) {
                assertEquals("$prefix header $index visibility", shown && !navigation, header.iconDrawn())
                assertEquals("$prefix header $index input", shown && !navigation && interactive, header.canReceiveTouch())
                assertTrue("$prefix header $index click handler", header.hasOnClickListeners())
            }
            val handles = children.filterIsInstance<ImageView>().filterNot { it is ImageButton }
            assertEquals("$prefix resize handle count", 2, handles.size)
            for ((index, handle) in handles.withIndex()) {
                assertEquals("$prefix resize handle $index visibility", shown && editing, handle.iconDrawn())
                assertFalse("$prefix resize handle $index delegates input to card", handle.isClickable)
            }
            assertEquals("$prefix label visibility", shown && editing, label.drawn())
            assertFalse("$prefix label click handler", label.hasOnClickListeners())
            if (shown && editing && interactive && !blackout) {
                assertTrue("$prefix edit touch reaches card handler", acceptsDownAndCancel(
                    card.width / 2f, card.height - 10f, card::dispatchTouchEvent
                ))
            }
        }
        assertEquals("$stage labeled pads", setOf("L", "R"), actualLabels)

        val curtain = lowerViews.single {
            it === it.rootView && (it.background as? ColorDrawable)?.color == Color.BLACK
        }
        assertEquals("$stage blackout visibility", blackout, curtain.drawn())
        assertEquals("$stage blackout input", blackout, curtain.canReceiveTouch())
        val bulbs = upperViews.filterIsInstance<ImageButton>().filter { it === it.rootView }
        assertEquals("$stage upper recovery count", if (upperRecovery) 1 else 0, bulbs.size)
        bulbs.forEach { assertTrue("$stage upper recovery input", it.iconDrawn() && it.canReceiveTouch() && it.hasOnClickListeners()) }
        assertTrue("$stage cursor should never intercept", upperViews.filterIsInstance<CursorDotView>()
            .also { assertTrue("$stage attached cursor", it.isNotEmpty()) }.none { it.unblocked() })
    }

    private fun TrackpadView.acceptsDownAndCancel() = acceptsDownAndCancel(10f, 10f, this::onTouchEvent)

    private fun acceptsDownAndCancel(x: Float, y: Float, send: (MotionEvent) -> Boolean): Boolean {
        // Tests keep always-swipe disabled. DOWN/CANCEL never submit an accessibility tap.
        val time = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0)
        val cancel = MotionEvent.obtain(time, time, MotionEvent.ACTION_CANCEL, x, y, 0)
        return try {
            send(down)
        } finally {
            send(cancel)
            down.recycle()
            cancel.recycle()
        }
    }
}
