package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Intent
import android.graphics.Path
import android.content.SharedPreferences
import android.view.accessibility.AccessibilityWindowInfo
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent

class PointerAccessibilityService : AccessibilityService(), SwapHost {

    companion object {
        @Volatile var instance: PointerAccessibilityService? = null
            private set
    }

    private var holdStroke: GestureDescription.StrokeDescription? = null
    private val uiPrefs: SharedPreferences by lazy {
        getSharedPreferences(Stores.UI, MODE_PRIVATE)
    }
    private var holdLastX = 0f
    private var holdLastY = 0f
    private var holdLastEventMs = 0L
    private var holdStartMs = 0L
    private val holdDurationMs = 60_000L
    private val holdMinSegmentMs = 8L
    private val holdMaxSegmentMs = 20L
    private val holdDispatchIntervalMs = 20L
    private val holdStartDelayMs = 50L
    private var holdPendingX = 0f
    private var holdPendingY = 0f
    private var holdHasPending = false

    private var gestureSeq = 0
    // Identifies the current hold so a late callback from an older hold cannot cancel a newer one.
    private var holdGeneration = 0

    private fun dispatchGestureLogged(tag: String, gesture: GestureDescription) {
        val seq = ++gestureSeq
        val generation = holdGeneration
        val ok = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    Log.w("PointerAS", "gesture cancelled tag=$tag seq=$seq")
                    if (tag.startsWith("hold")) {
                        onHoldGestureCancelled(generation)
                    }
                }
            },
            null
        )
        if (!ok) {
            Log.w("PointerAS", "gesture dispatch failed tag=$tag seq=$seq")
            if (tag.startsWith("hold")) {
                onHoldGestureCancelled(generation)
            }
        }
    }

    private fun onHoldGestureCancelled(generation: Int) {
        if (generation != holdGeneration) return
        // Clear hold state to stop spamming holdMove/Up after a rejection.
        touchHoldCancel()
    }

    private fun clampToDisplay(x: Float, y: Float): Pair<Float, Float> {
        val s = PointerBus.get()
        val maxX = (s.displayW - 1).coerceAtLeast(0).toFloat()
        val maxY = (s.displayH - 1).coerceAtLeast(0).toFloat()
        return Pair(x.coerceIn(0f, maxX), y.coerceIn(0f, maxY))
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    /**
     * Package of the front application window on [displayId], or null when it is missing or its
     * root is unavailable. Only the root package name is read, and only when a swap asks for it.
     */
    override fun topAppPackage(displayId: Int): String? {
        val front = windowsOnAllDisplays.get(displayId)
            ?.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: return null
        return front.root?.packageName?.toString()?.takeIf { it.isNotBlank() }
    }

    private fun frontFocusDisplay(
        all: android.util.SparseArray<List<AccessibilityWindowInfo>>?,
        displayId: Int
    ): InputFocusDisplay? {
        return try {
            val front = all?.get(displayId)
                ?.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: return null
            val pkg = front.root?.packageName?.toString()?.takeIf { it.isNotBlank() }
            InputFocusDisplay(pkg, front.isFocused, front.isActive)
        } catch (_: RuntimeException) {
            null
        }
    }

    /**
     * One observation: front app windows and input focus from a single windowsOnAllDisplays
     * snapshot, plus the read-only screen_focus_lock flag.
     */
    override fun observeInputFocus(upperDisplayId: Int, lowerDisplayId: Int): InputFocusState {
        val all = try { windowsOnAllDisplays } catch (_: RuntimeException) { null }
        // Package name only, used solely to break a both-focused, both-active tie. Never throws.
        val activeRoot = try {
            rootInActiveWindow?.packageName?.toString()?.takeIf { it.isNotBlank() }
        } catch (_: RuntimeException) {
            null
        }
        return InputFocusResolver.resolve(
            frontFocusDisplay(all, upperDisplayId),
            frontFocusDisplay(all, lowerDisplayId),
            ScreenFocusLock.read(this),
            activeRoot
        )
    }

    override fun isConnected(): Boolean = instance === this

    /**
     * One public-API foreground request: the standard launcher intent flags NEW_TASK and
     * RESET_TASK_IF_NEEDED (0x10200000) on [displayId]. REORDER_TO_FRONT and SINGLE_TOP were not
     * sufficient to bring the app forward. No clicks, no accessibility actions, no root.
     * The accessibility cache is cleared afterwards so later window reads are not stale.
     */
    override fun requestForeground(pkg: String, displayId: Int): Boolean {
        val intent = packageManager.getLaunchIntentForPackage(pkg)?.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        ) ?: return false
        return try {
            startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle())
            clearCache()
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun homePackages(): Set<String> =
        packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
        ).map { it.activityInfo.packageName }.toSet()

    private fun launcherIntent(pkg: String) =
        packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    override fun canLaunchOnDisplay(pkg: String, displayId: Int): Boolean {
        val intent = launcherIntent(pkg) ?: return false
        return getSystemService(ActivityManager::class.java)?.isActivityStartAllowedOnDisplay(this, displayId, intent) == true
    }

    override fun launchOnDisplay(pkg: String, displayId: Int): Boolean {
        val intent = launcherIntent(pkg) ?: return false
        return try {
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
            startActivity(intent, options.toBundle())
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    fun clickAt(x: Float, y: Float) {
        if (holdStroke != null) return
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 0.1f, y + 0.1f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 1)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGestureLogged("click", gesture)
    }

    fun rightClickAt(x: Float, y: Float) {
        if (holdStroke != null) return
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 0.1f, y + 0.1f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 450)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGestureLogged("rightClick", gesture)
    }

    fun touchHoldDown(x: Float, y: Float) {
        val (cx, cy) = clampToDisplay(x, y)
        val now = SystemClock.uptimeMillis()
        val path = Path().apply {
            moveTo(cx, cy)
            lineTo(cx + 0.1f, cy + 0.1f)
        }
        // Fix this function - bounding box not correct
        val stroke = GestureDescription.StrokeDescription(
            path,
            0,
            holdDurationMs,
            true
        )
        holdGeneration++
        holdStroke = stroke
        holdLastX = cx
        holdLastY = cy
        holdLastEventMs = now
        holdStartMs = now
        holdHasPending = false
        dispatchGestureLogged("holdDown", GestureDescription.Builder().addStroke(stroke).build())
    }

    fun touchHoldMove(x: Float, y: Float) {
        val (cx, cy) = clampToDisplay(x, y)
        val current = holdStroke ?: run {
            touchHoldDown(cx, cy)
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - holdStartMs < holdStartDelayMs) {
            holdPendingX = cx
            holdPendingY = cy
            holdHasPending = true
            return
        }
        if (now - holdLastEventMs < holdDispatchIntervalMs) {
            holdPendingX = cx
            holdPendingY = cy
            holdHasPending = true
            return
        }
        val endX = if (holdHasPending) holdPendingX else cx
        val endY = if (holdHasPending) holdPendingY else cy
        holdHasPending = false
        val duration = (now - holdLastEventMs)
            .coerceAtLeast(holdMinSegmentMs)
            .coerceAtMost(holdMaxSegmentMs)
        val path = Path().apply {
            moveTo(holdLastX, holdLastY)
            lineTo(endX, endY)
        }
        val next = current.continueStroke(path, 0, duration, true)
        holdStroke = next
        holdLastX = endX
        holdLastY = endY
        holdLastEventMs = now
        dispatchGestureLogged("holdMove", GestureDescription.Builder().addStroke(next).build())
    }

    fun touchHoldUp(x: Float, y: Float) {
        val (cx, cy) = clampToDisplay(x, y)
        val current = holdStroke ?: return
        val now = SystemClock.uptimeMillis()
        val endX = if (holdHasPending) holdPendingX else cx
        val endY = if (holdHasPending) holdPendingY else cy
        holdHasPending = false
        val duration = (now - holdLastEventMs)
            .coerceAtLeast(holdMinSegmentMs)
            .coerceAtMost(holdMaxSegmentMs)
        val path = Path().apply {
            moveTo(holdLastX, holdLastY)
            lineTo(endX, endY)
        }
        val next = current.continueStroke(path, 0, duration, false)
        holdStroke = null
        holdLastEventMs = 0L
        holdStartMs = 0L
        holdHasPending = false
        dispatchGestureLogged("holdUp", GestureDescription.Builder().addStroke(next).build())
    }

    fun touchHoldCancel() {
        holdStroke = null
        holdLastEventMs = 0L
        holdStartMs = 0L
        holdHasPending = false
    }

    fun zoomInAt(x: Float, y: Float, displayW: Int, displayH: Int) {
        dispatchPinchGesture(x, y, displayW, displayH, zoomIn = true)
    }

    fun zoomOutAt(x: Float, y: Float, displayW: Int, displayH: Int) {
        dispatchPinchGesture(x, y, displayW, displayH, zoomIn = false)
    }

    fun performTaskViewThreeFingerSwipeUp() {
        if (holdStroke != null) return
        val s = PointerBus.get()
        if (s.displayW <= 0 || s.displayH <= 0) return

        val maxX = (s.displayW - 1).toFloat()
        val maxY = (s.displayH - 1).toFloat()
        val centerX = (s.displayW / 2f).coerceIn(0f, maxX)
        val spacing = (s.displayW * 0.08f).coerceIn(32f, 120f)
        val startY = (s.displayH * 0.78f).coerceIn(0f, maxY)
        val endY = (s.displayH * 0.22f).coerceIn(0f, maxY)
        if (startY <= endY) return

        val x1 = (centerX - spacing).coerceIn(0f, maxX)
        val x2 = centerX.coerceIn(0f, maxX)
        val x3 = (centerX + spacing).coerceIn(0f, maxX)

        val path1 = Path().apply {
            moveTo(x1, startY)
            lineTo(x1, endY)
        }
        val path2 = Path().apply {
            moveTo(x2, startY)
            lineTo(x2, endY)
        }
        val path3 = Path().apply {
            moveTo(x3, startY)
            lineTo(x3, endY)
        }

        val durationMs = 180L
        val stroke1 = GestureDescription.StrokeDescription(path1, 0, durationMs)
        val stroke2 = GestureDescription.StrokeDescription(path2, 0, durationMs)
        val stroke3 = GestureDescription.StrokeDescription(path3, 0, durationMs)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke1)
            .addStroke(stroke2)
            .addStroke(stroke3)
            .build()
        dispatchGestureLogged("taskViewThreeFingerSwipeUp", gesture)
    }

    private fun dispatchPinchGesture(
        x: Float,
        y: Float,
        displayW: Int,
        displayH: Int,
        zoomIn: Boolean
    ) {
        if (holdStroke != null) return
        val plan = GestureGeometry.pinchPlan(
            x,
            y,
            displayW,
            displayH,
            zoomIn,
            uiPrefs[IntSetting.ZOOM_GESTURE_STRENGTH_PCT]
        ) ?: return
        val durationMs = uiPrefs[IntSetting.ZOOM_GESTURE_DURATION_MS].toLong()

        val leftPath = Path().apply {
            moveTo(plan.leftStartX, plan.y)
            lineTo(plan.leftEndX, plan.y)
        }
        val rightPath = Path().apply {
            moveTo(plan.rightStartX, plan.y)
            lineTo(plan.rightEndX, plan.y)
        }

        val leftStroke = GestureDescription.StrokeDescription(leftPath, 0, durationMs)
        val rightStroke = GestureDescription.StrokeDescription(rightPath, 0, durationMs)
        val gesture = GestureDescription.Builder()
            .addStroke(leftStroke)
            .addStroke(rightStroke)
            .build()
        dispatchGestureLogged(if (zoomIn) "zoomIn" else "zoomOut", gesture)
    }
}

