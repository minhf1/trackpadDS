package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.withClip
import kotlin.math.roundToInt

/** Pure helpers for the cursor editor, kept free of Android types so they run on the host JVM. */
internal object CursorEditorMath {
    /** Position of [coordinate] inside an extent starting at [start], normalized and clamped to 0..1. */
    fun normalize(coordinate: Float, start: Float, extent: Float): Float =
        if (extent <= 0f) 0f else ((coordinate - start) / extent).coerceIn(0f, 1f)

    /** Moves a normalized hotspot by [steps] source pixels of an image [imagePx] pixels wide or tall. */
    fun nudge(value: Float, steps: Int, imagePx: Int): Float =
        if (imagePx <= 0) value else (value + steps / imagePx.toFloat()).coerceIn(0f, 1f)

    fun percent(value: Float): Int = (value.coerceIn(0f, 1f) * 100f).roundToInt()

    /** Library name from a document display name: no extension, never blank. */
    fun cleanName(displayName: String?, fallback: String): String {
        val trimmed = displayName?.trim().orEmpty()
        val dot = trimmed.lastIndexOf('.')
        val base = if (dot > 0) trimmed.substring(0, dot).trim() else trimmed
        return base.ifEmpty { fallback }
    }
}

/** Magnified bitmap on a checkerboard with a draggable crosshair for the normalized hotspot. */
internal class HotspotEditorView(ctx: Context) : View(ctx) {
    var onHotspotChanged: ((Float, Float) -> Unit)? = null

    private var bitmap: Bitmap? = null
    private var hotX = 0.5f
    private var hotY = 0.5f
    private var tintColor: Int? = null
    private val density = ctx.resources.displayMetrics.density
    private val rect = RectF()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val lightPaint = Paint().apply { color = 0xFF3A3A3A.toInt() }
    private val darkPaint = Paint().apply { color = 0xFF2A2A2A.toInt() }
    private val borderPaint = Paint().apply {
        color = 0xFF555555.toInt(); style = Paint.Style.STROKE; strokeWidth = density
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 3f * density
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF4081.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.5f * density
    }

    fun setImage(image: Bitmap?, hotX: Float, hotY: Float, tint: Int?) {
        bitmap = image
        this.hotX = hotX.coerceIn(0f, 1f)
        this.hotY = hotY.coerceIn(0f, 1f)
        tintColor = tint
        bitmapPaint.colorFilter = tint?.let { PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN) }
        invalidate()
    }

    private fun imageRect(): RectF? {
        val image = bitmap ?: return null
        val fit = CursorGeometry.fit(width, height, image.width, image.height)
        rect.set(fit.left, fit.top, fit.left + fit.width, fit.top + fit.height)
        return rect
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(UiConstants.Colors.SURFACE_ALT)
        val image = bitmap ?: return
        val r = imageRect() ?: return
        val cell = (12f * this.density).coerceAtLeast(1f)
        canvas.withClip(r) {
            var row = 0
            var y = r.top
            while (y < r.bottom) {
                var col = 0
                var x = r.left
                while (x < r.right) {
                    drawRect(x, y, x + cell, y + cell, if ((row + col) % 2 == 0) lightPaint else darkPaint)
                    x += cell; col++
                }
                y += cell; row++
            }
            drawBitmap(image, null, r, bitmapPaint)
        }
        canvas.drawRect(r, borderPaint)
        val cx = r.left + hotX * r.width()
        val cy = r.top + hotY * r.height()
        for (paint in arrayOf(haloPaint, linePaint)) {
            canvas.drawLine(r.left, cy, r.right, cy, paint)
            canvas.drawLine(cx, r.top, cx, r.bottom, paint)
            canvas.drawCircle(cx, cy, 6f * density, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val r = imageRect() ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_MOVE -> Unit
            MotionEvent.ACTION_UP -> { performClick(); return true }
            else -> return true
        }
        hotX = CursorEditorMath.normalize(event.x, r.left, r.width())
        hotY = CursorEditorMath.normalize(event.y, r.top, r.height())
        invalidate()
        onHotspotChanged?.invoke(hotX, hotY)
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}

/** Actual-size [CursorDotView] drawn over a sample target, with its hotspot on the target center. */
internal class SampleTargetView(ctx: Context) : ViewGroup(ctx) {
    private val density = ctx.resources.displayMetrics.density
    private val dot = CursorDotView(ctx)
    private var sizePx = 0
    private var image: Bitmap? = null
    private var hotX = 0.5f
    private var hotY = 0.5f
    private val gridPaint = Paint().apply { color = 0xFF262626.toInt(); strokeWidth = density }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE0E0E0.toInt(); style = Paint.Style.STROKE; strokeWidth = 2f * density
    }

    init {
        setWillNotDraw(false)
        addView(dot)
    }

    fun show(
        sizeDp: Int,
        image: Bitmap?,
        hotX: Float,
        hotY: Float,
        tint: Boolean,
        pointerShape: Boolean,
        dotColor: Int,
        opacityPct: Int,
        edgePx: Float,
        edgeColor: Int,
        edgeOpacityPct: Int
    ) {
        sizePx = (sizeDp * density).roundToInt().coerceAtLeast(1)
        this.image = image
        this.hotX = hotX
        this.hotY = hotY
        dot.setColors(dotColor, dotColor)
        dot.setShape(if (pointerShape) CursorDotView.CursorShape.POINTER else CursorDotView.CursorShape.CIRCLE)
        if (image == null) dot.setEdge(edgePx, edgeColor, edgeOpacityPct) else dot.setEdge(0f, edgeColor, 0)
        dot.setCustomImage(image, hotX, hotY, tint)
        dot.alpha = opacityPct.coerceIn(0, 100) / 100f
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        dot.measure(
            MeasureSpec.makeMeasureSpec(sizePx, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(sizePx, MeasureSpec.EXACTLY)
        )
        setMeasuredDimension(
            resolveSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize((140f * density).roundToInt(), heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // Lay out once at the origin so the pointer geometry exists, then shift the hotspot onto the target.
        dot.layout(0, 0, sizePx, sizePx)
        val bitmap = image
        val (hx, hy) = if (bitmap != null) {
            val fit = CursorGeometry.fit(sizePx, sizePx, bitmap.width, bitmap.height)
            (fit.left + hotX * fit.width) to (fit.top + hotY * fit.height)
        } else {
            dot.getHotspotX() to dot.getHotspotY()
        }
        val left = (width / 2f - hx).roundToInt()
        val top = (height / 2f - hy).roundToInt()
        dot.layout(left, top, left + sizePx, top + sizePx)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(UiConstants.Colors.SURFACE_ALT)
        val step = (24f * density).coerceAtLeast(1f)
        var x = step
        while (x < width) { canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint); x += step }
        var y = step
        while (y < height) { canvas.drawLine(0f, y, width.toFloat(), y, gridPaint); y += step }
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawCircle(cx, cy, 14f * density, targetPaint)
        canvas.drawCircle(cx, cy, 6f * density, targetPaint)
    }
}
