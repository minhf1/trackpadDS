package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import kotlin.math.min

internal class CursorDotView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(ctx, attrs, defStyleAttr) {
    enum class CursorShape {
        CIRCLE,
        POINTER
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiConstants.Colors.CURSOR_DOT
        style = Paint.Style.FILL
    }
    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiConstants.Colors.CURSOR_INDICATOR
        style = Paint.Style.FILL
    }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiConstants.Colors.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 0f
    }
    private var dirX = 0
    private var dirY = 0
    private var dotRadius = 0f
    private var edgeWidthPx = 0f
    private var cursorShape = CursorShape.POINTER
    private val leftPath = Path()
    private val rightPath = Path()
    private val upPath = Path()
    private val downPath = Path()
    private val pointerPath = Path()
    private var pointerTipX = 0f
    private var pointerTipY = 0f

    // Constructor for programmatic sizing.
    constructor(ctx: Context, sizePx: Int) : this(ctx) {
        layoutParams = ViewGroup.LayoutParams(sizePx, sizePx)
    }

    // Updates scroll direction indicator and triggers redraw if changed.
    fun setScrollIndicator(dirX: Int, dirY: Int) {
        if (this.dirX == dirX && this.dirY == dirY) return
        this.dirX = dirX
        this.dirY = dirY
        invalidate()
    }

    fun setColors(dotColor: Int, indicatorColor: Int) {
        if (dotPaint.color == dotColor && indicatorPaint.color == indicatorColor) return
        dotPaint.color = dotColor
        indicatorPaint.color = indicatorColor
        invalidate()
    }

    fun setEdge(widthPx: Float, color: Int, alphaPct: Int) {
        val alpha = ((alphaPct.coerceIn(0, 100) / 100f) * 255f).toInt().coerceIn(0, 255)
        if (edgeWidthPx == widthPx && edgePaint.color == color && edgePaint.alpha == alpha) return
        edgeWidthPx = widthPx
        edgePaint.color = color
        edgePaint.strokeWidth = widthPx
        edgePaint.alpha = alpha
        rebuildGeometry(width, height)
        invalidate()
    }

    fun setShape(shape: CursorShape) {
        if (cursorShape == shape) return
        cursorShape = shape
        invalidate()
    }

    fun getHotspotX(): Float {
        return if (cursorShape == CursorShape.POINTER) pointerTipX else width / 2f
    }

    fun getHotspotY(): Float {
        return if (cursorShape == CursorShape.POINTER) pointerTipY else height / 2f
    }

    fun getShape(): CursorShape = cursorShape

    fun getEdgeWidthPx(): Float = edgeWidthPx

    fun copyAppearanceFrom(other: CursorDotView) {
        setColors(other.dotPaint.color, other.indicatorPaint.color)
        setEdge(other.edgeWidthPx, other.edgePaint.color, ((other.edgePaint.alpha / 255f) * 100f).toInt())
        setShape(other.getShape())
        invalidate()
    }

    // Draws the center dot and directional indicators.
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f

        if (cursorShape == CursorShape.POINTER) {
            canvas.drawPath(pointerPath, dotPaint)
            if (edgeWidthPx > 0f) {
                canvas.drawPath(pointerPath, edgePaint)
            }
        } else {
            canvas.drawCircle(cx, cy, dotRadius, dotPaint)
            if (edgeWidthPx > 0f) {
                val r = (dotRadius - edgeWidthPx / 2f).coerceAtLeast(0f)
                canvas.drawCircle(cx, cy, r, edgePaint)
            }
            if (dirX < 0) {
                canvas.drawPath(leftPath, indicatorPaint)
            } else if (dirX > 0) {
                canvas.drawPath(rightPath, indicatorPaint)
            }
            if (dirY < 0) {
                canvas.drawPath(upPath, indicatorPaint)
            } else if (dirY > 0) {
                canvas.drawPath(downPath, indicatorPaint)
            }
        }
    }

    // Recomputes geometry for dot and indicator triangles when the view size changes.
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGeometry(w, h)
    }

    private fun rebuildGeometry(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val size = min(w, h).toFloat()
        val cx = w / 2f
        val cy = h / 2f
        dotRadius = size * UiConstants.Cursor.DOT_RADIUS_RATIO
        val triSize = size * UiConstants.Cursor.TRI_SIZE_RATIO
        val half = size / 2f
        val offset = (half - triSize / 2f).coerceAtLeast(0f)

        leftPath.reset()
        leftPath.moveTo(cx - offset, cy)
        leftPath.lineTo(cx - offset + triSize, cy - triSize / 2f)
        leftPath.lineTo(cx - offset + triSize, cy + triSize / 2f)
        leftPath.close()

        rightPath.reset()
        rightPath.moveTo(cx + offset, cy)
        rightPath.lineTo(cx + offset - triSize, cy - triSize / 2f)
        rightPath.lineTo(cx + offset - triSize, cy + triSize / 2f)
        rightPath.close()

        upPath.reset()
        upPath.moveTo(cx, cy - offset)
        upPath.lineTo(cx - triSize / 2f, cy - offset + triSize)
        upPath.lineTo(cx + triSize / 2f, cy - offset + triSize)
        upPath.close()

        downPath.reset()
        downPath.moveTo(cx, cy + offset)
        downPath.lineTo(cx - triSize / 2f, cy + offset - triSize)
        downPath.lineTo(cx + triSize / 2f, cy + offset - triSize)
        downPath.close()

        val inset = (size * 0.08f) + (edgeWidthPx / 2f)
        val body = (size - inset * 2f).coerceAtLeast(1f)
        val tx = inset
        val ty = inset
        pointerTipX = tx
        pointerTipY = ty
        pointerPath.reset()
        pointerPath.moveTo(tx, ty)
        pointerPath.lineTo(tx + body * 0.66f, ty + body * 0.48f)
        pointerPath.lineTo(tx + body * 0.50f, ty + body * 0.56f)
        pointerPath.lineTo(tx + body * 0.82f, ty + body * 0.96f)
        pointerPath.lineTo(tx + body * 0.66f, ty + body)
        pointerPath.lineTo(tx + body * 0.40f, ty + body * 0.66f)
        pointerPath.lineTo(tx + body * 0.20f, ty + body * 0.88f)
        pointerPath.close()
    }
}
