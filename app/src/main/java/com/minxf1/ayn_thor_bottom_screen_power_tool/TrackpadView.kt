package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.View

class TrackpadView(ctx: Context) : View(ctx) {
    private val uiPrefs = ctx.getSharedPreferences(Stores.UI, Context.MODE_PRIVATE)
    private var primaryLastX = 0f
    private var primaryLastY = 0f
    private var secondaryLastX = 0f
    private var secondaryLastY = 0f
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var activePointerCount = 0
    private var primaryPointerId: Int? = null
    private var secondaryPointerId: Int? = null
    private var isSecondaryHoldActive = false
    private var scrollReturnX = 0f
    private var scrollReturnY = 0f
    private var hasScrollReturn = false
    private var isPrimaryHoldActive = false
    private var touchInputEnabled = true
    // True once a second finger joined this touch; the final lift must never count as a tap.
    private var multiTouchSeen = false

    private fun getPrimaryDisplayRotation(): Int {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val rotation = dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation
        return when (rotation) {
            Surface.ROTATION_0,
            Surface.ROTATION_90,
            Surface.ROTATION_180,
            Surface.ROTATION_270 -> rotation
            else -> Surface.ROTATION_0
        }
    }

    fun setTouchInputEnabled(enabled: Boolean) {
        if (touchInputEnabled == enabled) return
        touchInputEnabled = enabled
        if (!enabled) {
            resetState()
        }
    }

    private fun endSecondaryGesture(commitUp: Boolean) {
        if (isSecondaryHoldActive) {
            val s = PointerBus.get()
            if (commitUp) {
                PointerAccessibilityService.instance?.touchHoldUp(s.x, s.y)
                val keepDraggedCursorPosition = uiPrefs[Flag.NO_RETURN_CURSOR_AFTER_DRAG]
                if (hasScrollReturn && !keepDraggedCursorPosition) {
                    PointerBus.set(scrollReturnX, scrollReturnY)
                }
            } else {
                PointerAccessibilityService.instance?.touchHoldCancel()
            }
        }
        PointerBus.clearGhostCursor()
        secondaryPointerId = null
        isSecondaryHoldActive = false
        hasScrollReturn = false
    }

    private fun isTapClick(
        upTime: Long,
        upX: Float,
        upY: Float,
        startTime: Long,
        startX: Float,
        startY: Float
    ): Boolean {
        val tapTimeoutMs = uiPrefs[IntSetting.TRACKPAD_CLICK_TIMEOUT_MS]
        val tapDistancePx = uiPrefs[IntSetting.TRACKPAD_CLICK_DISTANCE_PX]
        return GestureGeometry.isTap(
            upTime - startTime,
            upX - startX,
            upY - startY,
            tapTimeoutMs,
            tapDistancePx,
            multiTouchSeen
        )
    }

    private fun resetState() {
        // If a two-finger hold is still active, cancel it before clearing local state.
        endSecondaryGesture(commitUp = false)
        if (isPrimaryHoldActive) {
            PointerAccessibilityService.instance?.touchHoldCancel()
            isPrimaryHoldActive = false
        }
        primaryLastX = 0f
        primaryLastY = 0f
        secondaryLastX = 0f
        secondaryLastY = 0f
        downTime = 0L
        downX = 0f
        downY = 0f
        primaryPointerId = null
        scrollReturnX = 0f
        scrollReturnY = 0f
        multiTouchSeen = false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        observeOverlayInput { touch(this@TrackpadView, e) }
        if (!touchInputEnabled) return false
        val alwaysSwipeEnabled = uiPrefs[Flag.ALWAYS_SWIPE_ENABLED]
        activePointerCount = when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_UP -> (e.pointerCount - 1).coerceAtLeast(0)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> 0
            else -> e.pointerCount
        }

        if (activePointerCount !in 0..2) {
            // We only support 1-2 fingers; reset to avoid stuck pointer ids.
            resetState()
            multiTouchSeen = true
            return true
        }

        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouchSeen = false
                primaryLastX = e.x
                primaryLastY = e.y
                downTime = e.eventTime
                downX = e.x
                downY = e.y
                primaryPointerId = e.getPointerId(0)
                secondaryPointerId = null
                if (alwaysSwipeEnabled) {
                    val s = PointerBus.get()
                    PointerAccessibilityService.instance?.touchHoldDown(s.x, s.y)
                    isPrimaryHoldActive = true
                }
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouchSeen = true
                if (activePointerCount == 2 && secondaryPointerId == null) {
                    val pointerId = e.getPointerId(e.actionIndex)
                    secondaryPointerId = pointerId
                    secondaryLastX = e.getX(e.actionIndex)
                    secondaryLastY = e.getY(e.actionIndex)
                    if (!alwaysSwipeEnabled) {
                        val s = PointerBus.get()
                        scrollReturnX = s.x
                        scrollReturnY = s.y
                        hasScrollReturn = true
                        PointerBus.setGhostCursor(scrollReturnX, scrollReturnY)
                        PointerAccessibilityService.instance?.touchHoldDown(s.x, s.y)
                        isSecondaryHoldActive = true
                    }
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (primaryPointerId == null && e.pointerCount > 0) {
                    // Recover if state was reset while a finger stayed down.
                    primaryPointerId = e.getPointerId(0)
                    primaryLastX = e.getX(0)
                    primaryLastY = e.getY(0)
                }
                val cursorSensitivity = uiPrefs[FloatSetting.CURSOR_SENSITIVITY]
                var dxRawTotal = 0f
                var dyRawTotal = 0f

                val primaryId = primaryPointerId
                if (primaryId != null) {
                    val idx = e.findPointerIndex(primaryId)
                    if (idx >= 0) {
                        val x = e.getX(idx)
                        val y = e.getY(idx)
                        dxRawTotal += (x - primaryLastX) * cursorSensitivity
                        dyRawTotal += (y - primaryLastY) * cursorSensitivity
                        primaryLastX = x
                        primaryLastY = y
                    } else {
                        // Attempt to recover by re-binding to any available pointer.
                        if (e.pointerCount > 0) {
                            primaryPointerId = e.getPointerId(0)
                            primaryLastX = e.getX(0)
                            primaryLastY = e.getY(0)
                        } else {
                            resetState()
                            return true
                        }
                    }
                }

                val secondaryId = secondaryPointerId
                if (secondaryId != null) {
                    val idx = e.findPointerIndex(secondaryId)
                    if (idx >= 0) {
                        val x = e.getX(idx)
                        val y = e.getY(idx)
                        dxRawTotal += (x - secondaryLastX) * cursorSensitivity
                        dyRawTotal += (y - secondaryLastY) * cursorSensitivity
                        secondaryLastX = x
                        secondaryLastY = y
                    } else {
                        // Secondary pointer disappeared without a clean POINTER_UP.
                        endSecondaryGesture(commitUp = false)
                    }
                }

                if (dxRawTotal == 0f && dyRawTotal == 0f) {
                    return true
                }

                val primaryRotation = getPrimaryDisplayRotation()
                val (dx, dy) = RotationUtil.mapDeltaForRotation(
                    primaryRotation,
                    dxRawTotal,
                    dyRawTotal
                )
                PointerBus.moveBy(dx, dy)
                observeOverlayInput { cursorMoved(this@TrackpadView) }
                if (isPrimaryHoldActive) {
                    val s = PointerBus.get()
                    PointerAccessibilityService.instance?.touchHoldMove(s.x, s.y)
                } else if (secondaryId != null) {
                    val s = PointerBus.get()
                    PointerAccessibilityService.instance?.touchHoldMove(s.x, s.y)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val primaryHoldWasActive = isPrimaryHoldActive
                if (isSecondaryHoldActive) {
                    endSecondaryGesture(commitUp = true)
                }
                if (primaryHoldWasActive) {
                    val s = PointerBus.get()
                    PointerAccessibilityService.instance?.touchHoldUp(s.x, s.y)
                    isPrimaryHoldActive = false
                } else if (isTapClick(e.eventTime, e.x, e.y, downTime, downX, downY)) {
                    val s = PointerBus.get()
                    if (uiPrefs[Flag.HAPTIC_TRACKPAD_PRESS]) {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                    PointerAccessibilityService.instance?.clickAt(s.x, s.y)
                }
                resetState()
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val pointerId = e.getPointerId(e.actionIndex)
                if (pointerId == secondaryPointerId) {
                    endSecondaryGesture(commitUp = true)
                } else if (pointerId == primaryPointerId) {
                    val fallbackPointerId = secondaryPointerId
                    if (fallbackPointerId != null) {
                        endSecondaryGesture(commitUp = true)
                    }
                    primaryPointerId = fallbackPointerId
                    if (primaryPointerId != null) {
                        // Keep delta baseline stable when promoting secondary -> primary.
                        primaryLastX = secondaryLastX
                        primaryLastY = secondaryLastY
                        val nextIndex = e.findPointerIndex(primaryPointerId!!)
                        if (nextIndex >= 0) {
                            primaryLastX = e.getX(nextIndex)
                            primaryLastY = e.getY(nextIndex)
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                resetState()
                return true
            }
        }

        return super.onTouchEvent(e)
    }
}
