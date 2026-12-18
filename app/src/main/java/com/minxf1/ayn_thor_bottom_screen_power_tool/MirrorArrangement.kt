package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.ayn_thor_bottom_screen_power_tool.R
import kotlin.math.abs
import kotlin.math.roundToInt

/** Changes stay in the draft until Lock. The last item is both selected and frontmost. */
@SuppressLint("ViewConstructor")
internal class MirrorArrangement(
    context: Context,
    val draft: MutableList<MirrorTile>,
    private val changed: () -> Unit,
    select: (Boolean) -> Unit,
    finish: (List<MirrorTile>?) -> Unit
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (n * density).roundToInt()
    val toolbarHeight = dp(58)
    private val canvasView = Placement(context)
    private val next: Button
    private val remove: Button

    init {
        isClickable = true
        isMotionEventSplittingEnabled = false
        addView(canvasView)
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(23, 25, 30))
        }
        fun action(label: Int, press: () -> Unit) = Button(context).apply {
            setText(label)
            isAllCaps = false
            textSize = 13f
            minimumWidth = 0
            minWidth = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener { press() }
            bar.addView(this, LinearLayout.LayoutParams(0, dp(50), 1f))
        }
        action(R.string.crop_add) { select(false) }
        action(R.string.crop_edit) { select(true) }
        next = action(R.string.crop_next) {
            draft.add(draft.removeAt(0))
            refresh()
        }
        next.isEnabled = draft.size > 1
        remove = action(if (draft.size > 1) R.string.crop_remove else R.string.crop_reset) {
            draft.removeAt(draft.lastIndex)
            if (draft.isEmpty()) draft.addAll(MirrorTile.DEFAULT)
            refresh()
        }
        action(R.string.crop_cancel) { finish(null) }
        action(R.string.crop_lock) { finish(draft.toList()) }.setTextColor(Color.CYAN)
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, toolbarHeight, Gravity.BOTTOM))
        addView(TextView(context).apply {
            setText(R.string.crop_arrange)
            setTextColor(Color.WHITE)
            setBackgroundColor(0xBB101218.toInt())
            textSize = 12f
            setPadding(dp(6), dp(4), dp(6), dp(4))
            postDelayed({ visibility = GONE }, 3500)
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
    }

    fun position(board: MirrorBoard, x: Int, y: Int) {
        canvasView.board = board
        canvasView.layoutParams = LayoutParams(board.w, board.h, Gravity.TOP or Gravity.START).apply {
            marginStart = x
            topMargin = y
        }
        canvasView.invalidate()
    }

    private fun refresh() {
        next.isEnabled = draft.size > 1
        remove.setText(if (draft.size > 1) R.string.crop_remove else R.string.crop_reset)
        canvasView.invalidate()
        changed()
    }

    private inner class Placement(context: Context) : View(context) {
        var board: MirrorBoard? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var original: List<MirrorTile>? = null
        private lateinit var selected: MirrorTile
        private var downX = 0f
        private var downY = 0f
        private var cornerX = 0f
        private var cornerY = 0f

        override fun onDraw(canvas: Canvas) {
            val space = board ?: return
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density
            paint.color = 0xFF647181.toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            val box = space.place(draft.last()).frame
            val r = box.left + box.width
            val b = box.top + box.height
            paint.strokeWidth = 2f * density
            paint.color = Color.CYAN
            canvas.drawRect(box.left, box.top, r, b, paint)
            paint.style = Paint.Style.FILL
            for (x in listOf(box.left, r)) for (y in listOf(box.top, b)) {
                canvas.drawCircle(x, y, 8f * density, paint)
            }
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val space = board ?: return true
            val x = event.x
            val y = event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val box = space.place(draft.last()).frame
                    val dx = x - box.left - box.width / 2
                    val dy = y - box.top - box.height / 2
                    val radius = minOf(21f * density, box.width * .3f, box.height * .3f)
                    val resize = abs(abs(dx) - box.width / 2) <= radius && abs(abs(dy) - box.height / 2) <= radius
                    val index = if (resize) draft.lastIndex else draft.indexOfLast { space.place(it).contains(x, y) }
                    if (index < 0) return true
                    original = draft.toList()
                    draft.add(draft.removeAt(index))
                    selected = draft.last()
                    downX = x
                    downY = y
                    cornerX = if (!resize) 0f else if (dx < 0) -1f else 1f
                    cornerY = if (!resize) 0f else if (dy < 0) -1f else 1f
                    refresh()
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                    val snapshot = original ?: return true
                    draft.clear()
                    draft.addAll(snapshot)
                    original = null
                    refresh()
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    if (original == null) return true
                    draft[draft.lastIndex] = space.adjust(selected, x-downX, y-downY, cornerX, cornerY)
                    refresh()
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        original = null
                        performClick()
                    }
                }
            }
            return true
        }
    }
}
