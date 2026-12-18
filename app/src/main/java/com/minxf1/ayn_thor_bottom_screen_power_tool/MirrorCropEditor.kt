package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.ayn_thor_bottom_screen_power_tool.R
import kotlin.math.abs
import kotlin.math.roundToInt

/** Covers the entire lower display so that editing never sends gestures to the captured app. */
@android.annotation.SuppressLint("ViewConstructor") // Created only by the live capture activity.
internal class MirrorCropEditor(
    context: Context,
    current: MirrorCrop,
    private val sourceWidth: Int,
    private val sourceHeight: Int,
    private val finish: (MirrorCrop?) -> Unit
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (n * density).roundToInt()
    val toolbarHeight = dp(60)
    private val selection = Selection(context, current)
    private val fit = CheckBox(context).apply {
        setText(R.string.crop_fit)
        setTextColor(Color.WHITE)
        textSize = 14f
        setOnCheckedChangeListener { _, _ -> updateAspect() }
    }

    init {
        isClickable = true
        isMotionEventSplittingEnabled = false
        addView(selection, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            bottomMargin = toolbarHeight
        })
        val actions = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(23, 25, 30))
            addView(fit)
        }
        fun action(label: Int, onPress: () -> Unit) {
            actions.addView(Button(context).apply {
                setText(label)
                isAllCaps = false
                textSize = 14f
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(4), 0, dp(4), 0)
                setOnClickListener { onPress() }
            }, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        action(R.string.crop_reset) {
            fit.isChecked = false
            selection.reset()
        }
        action(R.string.crop_cancel) { finish(null) }
        action(R.string.crop_place) { finish(selection.region) }
        addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, toolbarHeight, Gravity.BOTTOM))
        addView(TextView(context).apply {
            setText(R.string.crop_help)
            setTextColor(Color.WHITE)
            setBackgroundColor(0xAA101218.toInt())
            textSize = 13f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            postDelayed({ visibility = GONE }, 3500)
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
    }

    fun cancel() = finish(null)

    private fun updateAspect() {
        selection.aspect = if (fit.isChecked && width > 0 && height > 0)
            MirrorCrop.fitRatio(width, height, sourceWidth, sourceHeight) else null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateAspect()
    }

    fun setImageBounds(left: Int, top: Int, width: Int, height: Int) {
        selection.image.set(left.toFloat(), top.toFloat(), (left + width).toFloat(), (top + height).toFloat())
        selection.invalidate()
    }

    private class Selection(context: Context, initial: MirrorCrop) : View(context) {
        val image = RectF()
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = RectF()
        private var start = initial
        private var anchorX = 0f
        private var anchorY = 0f
        private var moving = false
        private var pointer = -1
        var region = initial
            private set
        var aspect: Float? = null
            set(value) {
                field = value
                if (value != null) region = region.constrained(value)
                invalidate()
            }

        fun reset() {
            region = MirrorCrop.FULL
            invalidate()
        }

        private fun bounds() {
            box.set(image.left + region.left * image.width(), image.top + region.top * image.height(),
                image.left + region.right * image.width(), image.top + region.bottom * image.height())
        }

        override fun onDraw(canvas: Canvas) {
            if (image.isEmpty) return
            bounds()
            paint.style = Paint.Style.FILL
            paint.color = 0xA0000000.toInt()
            canvas.drawRect(image.left, image.top, image.right, box.top, paint)
            canvas.drawRect(image.left, box.bottom, image.right, image.bottom, paint)
            canvas.drawRect(image.left, box.top, box.left, box.bottom, paint)
            canvas.drawRect(box.right, box.top, image.right, box.bottom, paint)
            paint.color = Color.WHITE
            paint.strokeWidth = 2f * density
            paint.style = Paint.Style.STROKE
            canvas.drawRect(box, paint)
            paint.style = Paint.Style.FILL
            for (x in listOf(box.left, box.right)) for (y in listOf(box.top, box.bottom)) {
                paint.color = Color.BLACK
                canvas.drawCircle(x, y, 7f * density, paint)
                paint.color = Color.WHITE
                canvas.drawCircle(x, y, 6f * density, paint)
            }
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (image.isEmpty) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    bounds()
                    val x = event.x
                    val y = event.y
                    val radius = 22f * density
                    val left = abs(x-box.left) < abs(x-box.right)
                    val top = abs(y-box.top) < abs(y-box.bottom)
                    val corner = abs(x - (if (left) box.left else box.right)) <= radius &&
                        abs(y - (if (top) box.top else box.bottom)) <= radius
                    if (!corner && !image.contains(x, y)) return true
                    pointer = event.getPointerId(0)
                    start = region
                    moving = !corner && region != MirrorCrop.FULL && box.contains(x, y)
                    anchorX = if (corner) (if (left) region.right else region.left) else (x-image.left)/image.width()
                    anchorY = if (corner) (if (top) region.bottom else region.top) else (y-image.top)/image.height()
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    val index = event.findPointerIndex(pointer)
                    if (index < 0 || (event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.actionIndex != index)) return true
                    val x = ((event.getX(index)-image.left)/image.width()).coerceIn(0f,1f)
                    val y = ((event.getY(index)-image.top)/image.height()).coerceIn(0f,1f)
                    region = if (moving) start.move(x-anchorX, y-anchorY)
                        else MirrorCrop.fromDrag(anchorX, anchorY, x, y, aspect) ?: region
                    invalidate()
                    if (event.actionMasked != MotionEvent.ACTION_MOVE) {
                        pointer = -1
                        performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (pointer != -1) region = start
                    pointer = -1
                    invalidate()
                }
            }
            return true
        }
    }
}
