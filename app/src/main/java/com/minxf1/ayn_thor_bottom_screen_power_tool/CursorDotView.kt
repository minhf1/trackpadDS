package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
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
    private var customBitmap: Bitmap? = null
    private var customHotX = 0.5f
    private var customHotY = 0.5f
    private var customTint = false
    private var customGhost = false
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val drawRect = RectF()

    private companion object {
        const val OPAQUE = 0xFF000000.toInt()
    }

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
        if (customBitmap != null && customTint) updateImageFilter()
        invalidate()
    }

    fun setEdge(widthPx: Float, color: Int, alphaPct: Int) {
        val alpha = ((alphaPct.coerceIn(0, 100) / 100f) * 255f).toInt().coerceIn(0, 255)
        if (edgeWidthPx == widthPx && edgePaint.color == color && edgePaint.alpha == alpha) return
        edgeWidthPx = widthPx
        edgePaint.color = color
        edgePaint.strokeWidth = widthPx
        edgePaint.alpha = alpha
        rebuildGeometry(boxWidth(), boxHeight())
        invalidate()
    }

    fun setShape(shape: CursorShape) {
        if (cursorShape == shape) return
        cursorShape = shape
        invalidate()
    }

    /**
     * Shows [bitmap] aspect-fitted in the view, or the built-in shape when null or unusable.
     * [hotX]/[hotY] are normalized to the image rectangle. The bitmap is never copied or decoded here.
     * [tint] recolors with the cursor color (gray for the ghost). A non-tinted ghost is desaturated.
     */
    fun setCustomImage(bitmap: Bitmap?, hotX: Float, hotY: Float, tint: Boolean, ghost: Boolean = false) {
        val usable = bitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
        val hx = if (hotX.isFinite()) hotX.coerceIn(0f, 1f) else 0.5f
        val hy = if (hotY.isFinite()) hotY.coerceIn(0f, 1f) else 0.5f
        if (customBitmap === usable && customHotX == hx && customHotY == hy &&
            customTint == tint && customGhost == ghost
        ) return
        customBitmap = usable
        customHotX = hx
        customHotY = hy
        customTint = tint
        customGhost = ghost
        updateImageFilter()
        invalidate()
    }

    private fun updateImageFilter() {
        imagePaint.colorFilter = when {
            customBitmap == null -> null
            customTint -> PorterDuffColorFilter(dotPaint.color or OPAQUE, PorterDuff.Mode.SRC_IN)
            customGhost -> ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
            else -> null
        }
    }

    // Size used for geometry. The window layout size is known before the first layout pass and is
    // already updated while a resize is pending, so prefer it over the measured size.
    private fun boxWidth(): Int = layoutParams?.width?.takeIf { it > 0 } ?: width
    private fun boxHeight(): Int = layoutParams?.height?.takeIf { it > 0 } ?: height

    // One-entry caches of the fitted image rectangle, keyed on box size and bitmap geometry. The
    // layout slot serves hotspot queries (window size); the draw slot serves onDraw (actual size).
    // They differ only while a resize is pending. Hits allocate nothing.
    private class FitCache {
        var boxW = -1
        var boxH = -1
        var bmpW = -1
        var bmpH = -1
        var left = 0f
        var top = 0f
        var w = 0f
        var h = 0f

        fun valid() = w > 0f && h > 0f

        fun update(bw: Int, bh: Int, iw: Int, ih: Int) {
            if (bw == boxW && bh == boxH && iw == bmpW && ih == bmpH) return
            boxW = bw; boxH = bh; bmpW = iw; bmpH = ih
            val r = CursorGeometry.fit(bw, bh, iw, ih)
            left = r.left; top = r.top; w = r.width; h = r.height
        }
    }

    private val layoutFit = FitCache()
    private val drawFit = FitCache()

    private fun layoutImageFit(): FitCache? {
        val bmp = customBitmap ?: return null
        layoutFit.update(boxWidth(), boxHeight(), bmp.width, bmp.height)
        return layoutFit.takeIf { it.valid() }
    }

    fun getHotspotX(): Float {
        layoutImageFit()?.let { return it.left + customHotX * it.w }
        return if (cursorShape == CursorShape.POINTER) pointerInset(boxWidth(), boxHeight()) else boxWidth() / 2f
    }

    fun getHotspotY(): Float {
        layoutImageFit()?.let { return it.top + customHotY * it.h }
        return if (cursorShape == CursorShape.POINTER) pointerInset(boxWidth(), boxHeight()) else boxHeight() / 2f
    }

    // Capped so a thick outline on a small cursor cannot squash the arrow body.
    private fun pointerInset(w: Int, h: Int): Float {
        val size = min(w, h).coerceAtLeast(0).toFloat()
        return ((size * 0.08f) + (edgeWidthPx / 2f)).coerceAtMost(size * 0.3f)
    }

    fun getShape(): CursorShape = cursorShape

    fun getEdgeWidthPx(): Float = edgeWidthPx

    fun copyAppearanceFrom(other: CursorDotView) {
        setColors(other.dotPaint.color, other.indicatorPaint.color)
        setEdge(other.edgeWidthPx, other.edgePaint.color, ((other.edgePaint.alpha / 255f) * 100f).toInt())
        setShape(other.getShape())
        setCustomImage(other.customBitmap, other.customHotX, other.customHotY, other.customTint, other.customGhost)
        invalidate()
    }

    // Draws the center dot and directional indicators.
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f

        val bmp = customBitmap
        val fit = drawFit
        if (bmp != null) fit.update(width, height, bmp.width, bmp.height)
        if (bmp != null && fit.valid()) {
            val dst = drawRect
            dst.set(fit.left, fit.top, fit.left + fit.w, fit.top + fit.h)
            canvas.drawBitmap(bmp, null, dst, imagePaint)
            return
        }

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

        val inset = pointerInset(w, h)
        val body = (size - inset * 2f).coerceAtLeast(1f)
        val tx = inset
        val ty = inset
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
