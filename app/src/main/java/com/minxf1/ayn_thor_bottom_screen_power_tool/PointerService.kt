package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.*
import android.widget.LinearLayout
import androidx.core.app.NotificationCompat
import android.app.*
import android.os.Looper
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Handler
import android.util.DisplayMetrics
import android.util.Log
import java.lang.ref.WeakReference
import androidx.core.content.edit
import android.graphics.Bitmap
import com.example.ayn_thor_bottom_screen_power_tool.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class OverlayState { STOPPED, STARTING, RUNNING, MIRRORING, ERROR }

/** Holds the service state. [running] stays true from STARTING until the service stops or fails. */
class OverlayLifecycle {
    private val current = MutableStateFlow(OverlayState.STOPPED)
    private val active = MutableStateFlow(false)
    val state = current.asStateFlow()
    val running = active.asStateFlow()

    fun set(next: OverlayState) {
        current.value = next
        active.value = next == OverlayState.STARTING || next == OverlayState.RUNNING ||
            next == OverlayState.MIRRORING
    }

    /** A failed start must stay visible as ERROR after the service has been destroyed. */
    fun stopped() {
        if (current.value != OverlayState.ERROR) set(OverlayState.STOPPED) else active.value = false
    }
}

class PointerService : Service() {
    private var screenReceiver: BroadcastReceiver? = null
    companion object {
        private val lifecycle = OverlayLifecycle()
        val state = lifecycle.state
        val running = lifecycle.running
        @Volatile private var instanceRef: WeakReference<PointerService>? = null
        val instance: PointerService?
            get() = instanceRef?.get()
    }
    private var cursorWm: WindowManager? = null
    private var cursorLp: WindowManager.LayoutParams? = null
    private var cursorView: CursorDotView? = null
    private var ghostCursorView: CursorDotView? = null
    private var ghostCursorLp: WindowManager.LayoutParams? = null
    private var cursorBaseAlpha = PointerConstants.Alpha.CURSOR
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cursorArt: CursorArt? = null
    private var cursorArtKey: Pair<String, Int>? = null
    private var cursorArtJob: Job? = null

    private var padWm: WindowManager? = null
    private data class OverlayWindow<T : View>(val view: T, val layout: WindowManager.LayoutParams)
    private val pads = mutableMapOf<Pad, OverlayWindow<View>>()
    private val buttons = mutableMapOf<Control, OverlayWindow<ImageButton>>()
    private var policy = OverlayPolicy()
    private val uiPrefs by lazy {
        getSharedPreferences(Stores.UI, MODE_PRIVATE)
    }
    private val positionPrefs by lazy {
        getSharedPreferences(Stores.POSITIONS, MODE_PRIVATE)
    }
    // Root helper consent: separate private file, never part of settings backup or import.
    private val swapPrefs by lazy { getSharedPreferences(SwapMode.STORE, MODE_PRIVATE) }
    private val uiPrefListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (PrefRefresh.classify(key)) {
                PrefRefresh.NONE -> requestCursorFrame()
                PrefRefresh.CURSOR -> updateCursorAppearance()
                PrefRefresh.FULL -> applyUiConfig()
            }
        }
    private val positionPrefListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            applyOverlayPositions(key?.substringBeforeLast('_'))
        }
    private val trackpadSurfaces = mutableListOf<TrackpadView>()
    private val trackpadResizeHandles = mutableListOf<View>()
    private val trackpadLabels = mutableListOf<View>()
    private val trackpadHeaderRows = mutableListOf<View>()
    private val trackpadHeaderButtons = mutableListOf<ImageButton>()
    var mirrorSession: MirrorSession? = null
        private set
    private val mirrorActive get() = mirrorSession != null
    private var mirrorTouchView: View? = null
    private var mirrorTouchLp: WindowManager.LayoutParams? = null
    private var mirrorTouchWm: WindowManager? = null
    private val mirrorTouchHandler = Handler(Looper.getMainLooper())
    private val mirrorTouchHide = Runnable { hideMirrorTouch() }
    private var mirrorClickView: View? = null
    private var mirrorClickLp: WindowManager.LayoutParams? = null
    private var lightOverlayView: View? = null
    private var lightOverlayLp: WindowManager.LayoutParams? = null
    private var lightPrimaryView: ImageButton? = null
    private var lightPrimaryLp: WindowManager.LayoutParams? = null
    private var lightPrimaryWm: WindowManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoClick = AutoClickController(
        scheduler = object : TickScheduler {
            override fun postDelayed(task: Runnable, delayMs: Long) {
                mainHandler.postDelayed(task, delayMs)
            }
            override fun cancel(task: Runnable) = mainHandler.removeCallbacks(task)
        },
        intervalMs = { uiPrefs[IntSetting.AUTO_CLICK_INTERVAL_MS].toLong() },
        allowed = ::autoClickAllowed,
        click = {
            val s = PointerBus.get()
            PointerAccessibilityService.instance?.clickAt(s.x, s.y)
        },
        onChanged = { renderControls() }
    )
    private var screenOff = false
    private var failed = false
    private var padDisplayId = -1
    private var handlingMirrorEnd = false
    private val cursorSurface = object : CursorSurface {
        override fun align() = alignCursorToPointerBus()
        override fun fadeIn() {
            cursorView?.animate()?.alpha(cursorBaseAlpha)
                ?.setDuration(PointerConstants.Timing.CURSOR_FADE_IN_MS)?.start()
        }
        override fun fadeOut() {
            cursorView?.animate()?.alpha(0f)
                ?.setDuration(PointerConstants.Timing.CURSOR_FADE_OUT_MS)?.start()
        }
        override fun setScrollIndicator(dirX: Int, dirY: Int) {
            cursorView?.setScrollIndicator(dirX, dirY)
        }
    }
    private val cursorController = CursorController(
        scheduler = object : TickScheduler {
            override fun postDelayed(task: Runnable, delayMs: Long) {
                mainHandler.postDelayed(task, delayMs)
            }
            override fun cancel(task: Runnable) = mainHandler.removeCallbacks(task)
        },
        now = { SystemClock.uptimeMillis() },
        fadeTimeoutMs = { uiPrefs[IntSetting.CURSOR_FADE_TIMEOUT_MS].toLong() },
        indicator = { PointerBus.getScrollIndicator() },
        attached = { cursorView != null },
        surface = { cursorSurface }
    )
    private val cursorBusListener = PointerBus.Listener { requestCursorFrame() }
    private val lockRecheck = Runnable { updateOverlaysForLockState() }
    private var refreshingBounds = false
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) updateOverlaysForLockState()
        }
        override fun onDisplayRemoved(displayId: Int) {
            if (displayId == padDisplayId) detachTrackpad(displayGone = true)
            if (displayId != Display.DEFAULT_DISPLAY) updateOverlaysForLockState()
            syncState()
        }
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) refreshPrimaryBounds()
        }
    }

    // Rotation or resize of the primary display changes the cursor bounds. PointerBus notifies the
    // bus listener, which only posts a frame, so this cannot re-enter itself. The flag guards anyway.
    private fun refreshPrimaryBounds() {
        if (refreshingBounds || instance !== this || failed || cursorView == null) return
        refreshingBounds = true
        try {
            val primary = getSystemService(DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY) ?: return
            val (w, h) = displaySize(primary)
            val current = PointerBus.get()
            if (w > 0 && h > 0 && (current.displayW != w || current.displayH != h)) {
                PointerBus.setDisplaySize(w, h)
            }
            requestCursorFrame()
        } finally {
            refreshingBounds = false
        }
    }

    // RUNNING means the pads are attached. Without a secondary display the service waits in
    // STARTING and the display listener reconnects when one appears.
    private fun syncState() {
        if (instance !== this || failed) return
        lifecycle.set(
            when {
                mirrorActive -> OverlayState.MIRRORING
                pads.isNotEmpty() -> OverlayState.RUNNING
                else -> OverlayState.STARTING
            }
        )
    }

    override fun onCreate() {
        super.onCreate()
        instanceRef = WeakReference(this)
        failed = false
        lifecycle.set(OverlayState.STARTING)
        try {
            foreground(capturing = false)
        } catch (error: RuntimeException) {
            Log.e("PointerService", "Cannot enter foreground", error)
            fail()
            return
        }
        if (!attachCursorOverlayToPrimary()) {
            fail()
            return
        }
        PointerBus.addListener(cursorBusListener)
        uiPrefs.registerOnSharedPreferenceChangeListener(uiPrefListener)
        positionPrefs.registerOnSharedPreferenceChangeListener(positionPrefListener)
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, mainHandler)
        registerScreenReceiver()
        syncState()
    }

    // A required window could not be created. Release everything so a new start can retry cleanly.
    private fun fail() {
        if (failed) return
        failed = true
        lifecycle.set(OverlayState.ERROR)
        teardown()
        stopSelf()
    }

    private fun teardown() {
        autoClick.stop()
        mainHandler.removeCallbacks(lockRecheck)
        cursorController.cancel()
        serviceScope.cancel()
        cursorArtJob = null
        PointerBus.removeListener(cursorBusListener)
        uiPrefs.unregisterOnSharedPreferenceChangeListener(uiPrefListener)
        positionPrefs.unregisterOnSharedPreferenceChangeListener(positionPrefListener)
        try {
            getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        } catch (error: RuntimeException) {
            Log.w("PointerService", "Display listener cleanup failed", error)
        }
        unregisterScreenReceiver()
        mirrorSession?.close()
        detachMirrorTouchOverlay()
        detachTrackpad()
        detachCursor()
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (error: RuntimeException) {
            Log.w("PointerService", "Foreground cleanup failed", error)
        }
    }

    override fun onDestroy() {
        instanceRef = null // Before teardown so projection callbacks cannot recreate windows.
        teardown()
        lifecycle.stopped()
        super.onDestroy()
    }

    private fun foreground(capturing: Boolean) {
        // specialUse needs API 34. API 33 keeps the dataSync type that the manifest also declares.
        val type = when {
            capturing -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        startForeground(PointerConstants.Notification.ID, buildNotification(), type)
    }

    private fun autoClickAllowed(): Boolean =
        instance === this && padWm != null && !mirrorActive && !isLocked() &&
            Control.AUTO_CLICK.available && Control.AUTO_CLICK in buttons &&
            policy.padTouchable(true) && !policy.hidden && !policy.editing

    // Coalesced: any thread may call. The frame itself always runs on the main thread.
    private fun requestCursorFrame() = cursorController.request()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    private fun attachCursorOverlayToPrimary(): Boolean {
        if (cursorView != null) return true
        // Ensure we target primary display for overlay
        val displayCtx = getPrimaryDisplayContext()

        cursorWm = displayCtx.getSystemService(WINDOW_SERVICE) as WindowManager
        ensureLightPrimaryButton(displayCtx)

        val bounds = displayCtx.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        PointerBus.setDisplaySize(bounds.width(), bounds.height())

        val metrics = displayCtx.resources.displayMetrics
        val sizePx = cursorSizePx(metrics)
        fun cursorLayout() = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        ghostCursorView = CursorDotView(displayCtx, sizePx)
        ghostCursorLp = cursorLayout()
        cursorView = CursorDotView(displayCtx, sizePx)
        cursorLp = cursorLayout()
        cursorController.reset()
        updateCursorAppearance()
        if (!safeAddView(cursorWm, cursorView, cursorLp)) {
            // The cursor is required. Do not leave the helper button or half-built state behind.
            detachCursor()
            return false
        }
        requestCursorFrame()
        return true
    }

    private fun detachCursor() {
        cursorController.cancel()
        safeRemoveViewImmediate(cursorWm, cursorView)
        safeRemoveViewImmediate(cursorWm, ghostCursorView)
        cursorView = null
        ghostCursorView = null
        cursorWm = null
        cursorLp = null
        ghostCursorLp = null
        cursorBaseAlpha = PointerConstants.Alpha.CURSOR
        detachLightPrimaryButton()
    }

    private fun attachTrackpadOverlayToSecondary() {
        if (mirrorActive) return
        if (pads.isNotEmpty()) return
        if (lifecycle.state.value == OverlayState.ERROR || failed) return
        val secondary = secondaryDisplay() ?: return

        val displayCtx = createDisplayContext(secondary)
        val wm = displayCtx.getSystemService(WindowManager::class.java)
        padWm = wm
        padDisplayId = secondary.displayId

        val metrics = displayCtx.resources.displayMetrics
        val windows = OverlayWindowManager<OverlayWindow<View>>(
            addWindow = { wm.addView(it.view, it.layout) },
            removeWindow = { safeRemoveView(wm, it.view) },
            onError = { message, error -> Log.w("PointerService", message, error) }
        )
        ensureLightOverlay(displayCtx)
        var ok = windows.add(OverlayWindow(lightOverlayView!!, lightOverlayLp!!))

        val margin = dp(metrics, 16)
        val (width, height) = displaySize(secondary)
        for (pad in Pad.entries) {
            if (!ok) break
            val (w, h) = padSize(pad, metrics, width, height)
            val x = if (pad == Pad.LEFT) margin else width - w - margin
            val lp = overlayLayout(pad.positionKey, w, h, x, height - h - margin)
            lp.fit(width, height)
            val view = buildFloatingTrackpadView(displayCtx, pad)
            val window = OverlayWindow(view, lp)
            pads[pad] = window
            bindDrag(view, wm, lp, pad.positionKey, pad)
            ok = windows.add(window)
        }
        if (!ok) {
            Log.e("PointerService", "Required pad window failed; cleaning up")
            windows.clear()
            fail() // Tears down the remaining windows, then stops so the next start can retry.
            return
        }
        applyUiConfig()
    }

    private fun openMirrorPermission() {
        val intent = Intent(this, MirrorPermissionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    // Called synchronously from the permission activity, before it opens the lower activity.
    fun startMirrorMode(resultCode: Int, data: Intent): Boolean {
        if (mirrorActive || failed || lifecycle.state.value != OverlayState.RUNNING) return false
        val metrics = getPrimaryDisplayContext().resources.displayMetrics
        val manager = getSystemService(MediaProjectionManager::class.java)
        var projection: android.media.projection.MediaProjection? = null
        try {
            // The projection type is only legal after consent, which is why it is not declared earlier.
            foreground(capturing = true)
            projection = checkNotNull(manager.getMediaProjection(resultCode, data))
            mirrorSession = MirrorSession(projection, metrics, ::onMirrorEnded)
        } catch (error: RuntimeException) {
            Log.e("PointerService", "Screen capture unavailable", error)
            try {
                projection?.stop()
                foreground(capturing = false)
            } catch (cleanup: RuntimeException) {
                Log.w("PointerService", "Capture cleanup failed", cleanup)
            }
            return false
        }
        autoClick.stop()
        detachTrackpad()
        detachCursor()
        lifecycle.set(OverlayState.MIRRORING)
        return true
    }

    private fun onMirrorEnded(session: MirrorSession) {
        // Closing can arrive from the system callback, from our own close() or from teardown.
        if (session !== mirrorSession || handlingMirrorEnd) return
        handlingMirrorEnd = true
        try {
            mirrorSession = null
            hideMirrorTouch()
            detachMirrorTouchOverlay()
            if (instance !== this || failed) return // Service teardown must never recreate windows.
            try {
                foreground(capturing = false)
            } catch (error: RuntimeException) {
                Log.e("PointerService", "Cannot leave capture foreground type", error)
                fail()
                return
            }
            if (!attachCursorOverlayToPrimary()) {
                fail()
                return
            }
            lifecycle.set(OverlayState.STARTING)
            updateOverlaysForLockState() // Syncs to RUNNING once the pads are back.
            syncState()
        } finally {
            handlingMirrorEnd = false
        }
    }

    fun updateMirrorTouch(x: Float, y: Float, active: Boolean) {
        if (!mirrorActive) return
        ensureMirrorTouchOverlay()
        val view = mirrorTouchView ?: return
        val lp = mirrorTouchLp ?: return
        val size = lp.width.coerceAtLeast(1)
        lp.x = (x - size / 2f).toInt()
        lp.y = (y - size / 2f).toInt()
        view.alpha = PointerConstants.Alpha.MIRROR_TOUCH
        mirrorTouchHandler.removeCallbacks(mirrorTouchHide)
        if (active) {
            mirrorTouchHandler.postDelayed(
                mirrorTouchHide,
                PointerConstants.Timing.MIRROR_TOUCH_HIDE_ACTIVE_MS
            )
        } else {
            mirrorTouchHandler.postDelayed(
                mirrorTouchHide,
                PointerConstants.Timing.MIRROR_TOUCH_HIDE_INACTIVE_MS
            )
        }
        safeUpdateViewLayout(mirrorTouchWm, view, lp)
    }

    private fun hideMirrorTouch() {
        mirrorTouchView?.alpha = 0f
    }

    private fun ensureMirrorTouchOverlay() {
        if (mirrorTouchView != null) return
        val displayCtx = getPrimaryDisplayContext()
        mirrorTouchWm = displayCtx.getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = displayCtx.resources.displayMetrics
        val sizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            PointerConstants.Sizes.MIRROR_TOUCH_DP,
            metrics
        ).toInt()
        mirrorTouchView = View(displayCtx).apply {
            background = GradientDrawable().apply {
                cornerRadius = sizePx / 2f
                setColor(0xFF00C853.toInt())
            }
            alpha = 0f
        }
        mirrorTouchLp = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
        safeAddView(mirrorTouchWm, mirrorTouchView, mirrorTouchLp)

        val ringSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 36f, metrics).toInt()
        mirrorClickView = View(displayCtx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x00000000)
                setStroke(
                    TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP,
                        2f,
                        metrics
                    ).toInt(),
                    0x7F00C853
                )
            }
            alpha = 0f
        }
        mirrorClickLp = WindowManager.LayoutParams(
            ringSizePx,
            ringSizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
        safeAddView(mirrorTouchWm, mirrorClickView, mirrorClickLp)
    }

    private fun detachMirrorTouchOverlay() {
        mirrorTouchHandler.removeCallbacks(mirrorTouchHide)
        safeRemoveViewImmediate(mirrorTouchWm, mirrorTouchView)
        safeRemoveViewImmediate(mirrorTouchWm, mirrorClickView)
        mirrorTouchView = null
        mirrorTouchLp = null
        mirrorClickView = null
        mirrorClickLp = null
        mirrorTouchWm = null
    }

    private fun showMirrorClickRing(x: Float, y: Float) {
        val view = mirrorClickView ?: return
        val lp = mirrorClickLp ?: return
        val size = lp.width.coerceAtLeast(1)
        lp.x = (x - size / 2f).toInt()
        lp.y = (y - size / 2f).toInt()
        view.alpha = 0.7f
        view.animate().alpha(0f).setDuration(180L).start()
        safeUpdateViewLayout(mirrorTouchWm, view, lp)
    }

    fun showMirrorClickRingAt(x: Float, y: Float) {
        if (!mirrorActive) return
        ensureMirrorTouchOverlay()
        showMirrorClickRing(x, y)
    }

    // [displayGone]: the system already destroyed these windows, so only forget them.
    private fun detachTrackpad(displayGone: Boolean = false) {
        autoClick.stop() // Before the windows go, so the stop render still sees them.
        val wm = padWm
        if (wm != null && !displayGone) {
            safeRemoveView(wm, lightOverlayView)
            pads.values.forEach { safeRemoveView(wm, it.view) }
            buttons.values.forEach { safeRemoveView(wm, it.view) }
        }
        padWm = null
        padDisplayId = -1
        buttons.clear()
        lightOverlayView = null
        lightOverlayLp = null
        pads.clear()
        trackpadSurfaces.forEach { it.setTouchInputEnabled(false) }
        trackpadSurfaces.clear()
        trackpadResizeHandles.clear()
        trackpadLabels.clear()
        trackpadHeaderRows.clear()
        trackpadHeaderButtons.clear()
    }

    private fun createFloatingButton(
        ctx: Context,
        icon: Int,
        sizePx: Int,
        action: () -> Unit
    ): ImageButton {
        return createCircularButton(
            ctx, icon, sizePx,
            Color.rgb(60, 60, 60), Color.WHITE, ImageView.ScaleType.FIT_CENTER,
            { uiPrefs[Flag.HAPTIC_BUTTON_PRESS] }, action
        )
    }

    private fun buildFloatingTrackpadView(ctx: Context, pad: Pad): View {
        val isLeft = pad == Pad.LEFT
        val metrics = ctx.resources.displayMetrics

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(metrics, 18).toFloat()
                setColor(Color.argb(200, 30, 30, 30))
            }
            elevation = dp(metrics, 12).toFloat()
            setPadding(dp(metrics, 10), dp(metrics, 10), dp(metrics, 10), dp(metrics, 10))
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isLeft) Gravity.START else Gravity.END
            setPadding(dp(metrics, 4), dp(metrics, 2), dp(metrics, 4), dp(metrics, 6))
            visibility = View.GONE
        }
        trackpadHeaderRows.add(headerRow)

        for (control in listOf(Control.BACK, Control.HOME, Control.RECENTS, Control.STOP)) {
            headerRow.addView(createHeaderButton(ctx, control.icon, dp(metrics, 28)) {
                onControlClick(control)
            })
        }

        val container = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val trackpad = TrackpadView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            background = GradientDrawable().apply {
                cornerRadius = dp(metrics, 14).toFloat()
                setColor(Color.argb(50, 30, 30, 30))
            }
        }
        trackpadSurfaces.add(trackpad)
        container.addView(trackpad)

        val handleSize = dp(metrics, 22)
        val handleMargin = dp(metrics, 8)
        for (corner in pad.corners) {
            val handle = ImageView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(handleSize, handleSize).apply {
                    val horizontal = if (corner.left) Gravity.START else Gravity.END
                    gravity = horizontal or (if (corner.top) Gravity.TOP else Gravity.BOTTOM)
                    setMargins(handleMargin, handleMargin, handleMargin, handleMargin)
                }
                setImageResource(R.drawable.ic_resize_handle)
                setColorFilter(Color.WHITE)
                scaleType = ImageView.ScaleType.FIT_CENTER
                if (!isLeft) scaleX = -1f
                visibility = View.GONE
            }
            container.addView(handle)
            trackpadResizeHandles.add(handle)
        }

        val label = TextView(ctx).apply {
            text = if (isLeft) "L" else "R"
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }
        container.addView(label)
        trackpadLabels.add(label)

        card.addView(headerRow)
        card.addView(container)
        return card
    }

    private fun createHeaderButton(
        ctx: Context,
        icon: Int,
        sizePx: Int,
        action: () -> Unit
    ): ImageButton {
        return ImageButton(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                marginEnd = dp(ctx.resources.displayMetrics, 6)
            }
            background = GradientDrawable().apply {
                cornerRadius = sizePx / 2f
                setColor(Color.argb(110, 60, 60, 60))
            }
            setImageResource(icon)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener {
                if (uiPrefs[Flag.HAPTIC_TRACKPAD_NAV_PRESS]) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                }
                action()
            }
        }.also { trackpadHeaderButtons.add(it) }
    }

    private fun applyUiConfig() {
        if (mirrorActive) return
        val wm = padWm ?: return
        val context = pads[Pad.RIGHT]?.view?.context ?: return
        val metrics = context.resources.displayMetrics
        policy = policy.refresh { uiPrefs[it] }
        syncButtons(wm, context, metrics)
        applyTrackpadSizes(wm, metrics)
        updateCursorAppearance()
        updateLightPrimaryButtonSize()
        renderControls()
    }

    private fun syncButtons(wm: WindowManager, context: Context, metrics: DisplayMetrics) {
        val size = uiPrefs.buttonSize(metrics)
        val (width, height) = displaySize(context.display)
        for (control in Control.entries) {
            val current = buttons[control]
            if (!control.available || !policy.includes(control, uiPrefs[control.setting])) {
                buttons.remove(control)?.let { safeRemoveView(wm, it.view) }
                if (control == Control.AUTO_CLICK) autoClick.stop()
                continue
            }
            if (current != null && current.view.parent != null) {
                updateButtonSizeFor(wm, current.view, current.layout, size)
                continue
            }
            val (x, y) = control.fallbackPosition(width, height, size, dp(metrics, 16), dp(metrics, 8))
            val lp = overlayLayout(control.positionKey, size, size, x, y).apply { fit(width, height) }
            val view = createFloatingButton(context, control.icon, size) { onControlClick(control) }
            view.contentDescription = control.label
            bindDrag(view, wm, lp, control.positionKey, allowTap = control == Control.DRAG)
            when (control) {
                Control.HIDE -> view.setOnLongClickListener {
                    policy = policy.toggleInteraction()
                    renderControls()
                    true
                }
                Control.CLICK -> view.setOnLongClickListener {
                    if (uiPrefs[Flag.CLICK_HOLD_RIGHT_CLICK]) onControlClick(Control.RIGHT_CLICK)
                    true
                }
                else -> Unit
            }
            buttons[control] = OverlayWindow(view, lp)
            safeAddView(wm, view, lp)
        }
    }

    private fun onControlClick(control: Control) {
        observeOverlayInput { click(control) }
        val service = PointerAccessibilityService.instance
        val cursor = PointerBus.get()
        when (control) {
            Control.BACK -> service?.performGlobalAction(GLOBAL_ACTION_BACK)
            Control.HOME -> service?.performGlobalAction(GLOBAL_ACTION_HOME)
            Control.RECENTS -> service?.performGlobalAction(GLOBAL_ACTION_RECENTS)
            Control.TASK_VIEW -> service?.performTaskViewThreeFingerSwipeUp()
            Control.STOP -> stopSelf()
            Control.DRAG -> uiPrefs.toggle(Flag.DRAG_MODE_ENABLED)
            Control.ALWAYS_SWIPE -> uiPrefs.toggle(Flag.ALWAYS_SWIPE_ENABLED)
            Control.NAVIGATION -> uiPrefs.toggle(Flag.NAV_BUTTONS_ENABLED)
            Control.LIGHT -> uiPrefs.toggle(Flag.LIGHT_OVERLAY_ENABLED)
            Control.MIRROR -> openMirrorPermission()
            Control.CLICK -> service?.clickAt(cursor.x, cursor.y)
            Control.RIGHT_CLICK -> service?.rightClickAt(cursor.x, cursor.y)
            Control.AUTO_CLICK -> autoClick.toggle()
            Control.ZOOM_IN -> service?.zoomInAt(cursor.x, cursor.y, cursor.displayW, cursor.displayH)
            Control.ZOOM_OUT -> service?.zoomOutAt(cursor.x, cursor.y, cursor.displayW, cursor.displayH)
            Control.HIDE -> {
                policy = policy.toggleVisibility()
                renderControls()
            }
            Control.SWAP -> requestSwap()
        }
    }

    private var swapJob: Job? = null

    /** Runs one swap on the IO scope and shows its result; taps are ignored until it completes. */
    private fun requestSwap() {
        if (swapJob?.isActive == true) return
        // Consent is captured here, at the tap, so a change queued before the coroutine runs cannot
        // elevate this swap. SwapDispatch rechecks it before each privileged step.
        val rootOptIn = SwapMode.rootHelperEnabled(swapPrefs)
        swapJob = serviceScope.launch {
            val result = try {
                swap(rootOptIn)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PointerService", "Swap failed", e)
                SwapResult.FAILED
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(this@PointerService, result.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Runs on a worker thread and performs one complete swap, including checks and recovery.
     * After verifying the destination, return SwapResult.MOVED. If recovery restored the original
     * layout, return SwapResult.RECOVERED. If the move succeeded but focus failed, return
     * SwapResult.FOCUS_FAILED, or SwapResult.FOCUS_LOCKED when a system setting locks focus.
     * The button displays the result once and never retries.
     */
    private suspend fun swap(rootOptIn: Boolean): SwapResult {
        val secondary = secondaryDisplay()?.displayId ?: padDisplayId.takeIf { it >= 0 }
            ?: return SwapResult.UNAVAILABLE
        // Exactly one mode, chosen by consent at the tap. There is no fallback between them.
        return SwapDispatch(
            primaryDisplayId = Display.DEFAULT_DISPLAY,
            consentNow = { SwapMode.rootHelperEnabled(swapPrefs) },
            isDisplayValid = { id ->
                id >= 0 && getSystemService(DisplayManager::class.java).getDisplay(id) != null
            },
            accessibilitySwap = { accessibilitySwap(it) },
            bridge = object : SwapBridgeCalls {
                override fun isAvailable() = PServiceBridge.isAvailable()
                override fun warmUp() { PServiceBridge.warmUp() }
                override fun resolveHome(): String = packageManager.resolveActivity(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                    PackageManager.MATCH_DEFAULT_ONLY
                )?.activityInfo?.packageName ?: "-"
                override fun run(home: String, focus: String): String? {
                    // Always "-1": the helper only moves apps. SwapDispatch applies focus afterwards.
                    val out = PServiceBridge.runEntryPoint(
                        this@PointerService, RootSwap::class.java.name,
                        "swap", Display.DEFAULT_DISPLAY.toString(), secondary.toString(), focus, home
                    )
                    Log.d("PointerService", "swap: $out")
                    return out
                }
            },
            focusLocked = { ScreenFocusLock.read(this@PointerService) },
            preFocus = { upper, lower ->
                try {
                    PointerAccessibilityService.instance?.takeIf { it.isConnected() }
                        ?.observeInputFocus(upper, lower)
                } catch (e: Exception) {
                    Log.w("PointerService", "Pre-swap focus read failed", e)
                    null
                }
            },
            tracker = swapFocusTracker,
            focusHost = { PointerAccessibilityService.instance?.takeIf { it.isConnected() } }
        ).dispatch(secondary, rootOptIn)
    }

    /** Which app last received the controller. Per service instance, never persisted. */
    private val swapFocusTracker = SwapFocusTracker()

    private fun accessibilitySwap(secondary: Int): SwapResult {
        val service = PointerAccessibilityService.instance ?: return SwapResult.UNAVAILABLE
        return AccessibilitySwap(service, packageName, secondary, tracker = swapFocusTracker).run()
    }

    private fun renderControls() {
        autoClick.reconcile() // Pass-through, hidden and editing changes must cancel at once.
        val wm = padWm ?: return
        val buttonAlpha = uiPrefs[IntSetting.BUTTON_OPACITY] * 255 / 100
        val padAlpha = if (policy.showPads) uiPrefs[IntSetting.TRACKPAD_OPACITY] / 100f else 0f
        val limits = passThroughOpacityLimits(buttonAlpha, padAlpha)
        for ((control, window) in buttons) {
            val (view, lp) = window
            val touchable = policy.buttonTouchable(control)
            val windowAlpha = if (touchable) 1f else minOf(buttonAlpha / 255f, limits[view] ?: 0f)
            // In pass-through, the window already applies the button's opacity to the whole view.
            val drawableAlpha = if (touchable) buttonAlpha else 255
            val active = when (control) {
                Control.DRAG -> policy.editing
                Control.ALWAYS_SWIPE -> uiPrefs[Flag.ALWAYS_SWIPE_ENABLED]
                Control.AUTO_CLICK -> autoClick.enabled
                else -> false
            }
            val color = when {
                active -> Color.rgb(120, 190, 255)
                control == Control.STOP -> Color.rgb(90, 50, 50)
                else -> Color.rgb(60, 60, 60)
            }
            (view.background as GradientDrawable).apply {
                setColor(color)
                alpha = drawableAlpha
            }
            view.imageAlpha = drawableAlpha
            view.alpha = if (policy.buttonVisible(control)) 1f else 0f
            view.setImageResource(when {
                control == Control.HIDE && policy.hidden -> R.drawable.ic_eye_closed
                control == Control.LIGHT && !policy.blackout -> R.drawable.ic_light_bulb_off
                else -> control.icon
            })
            setWindowInput(wm, view, lp, touchable, windowAlpha)
        }
        for ((pad, window) in pads) {
            val (view, lp) = window
            val enabled = uiPrefs[pad.setting]
            val touchable = policy.padTouchable(enabled)
            val windowAlpha = if (touchable) 1f else minOf(padAlpha, limits[view] ?: 0f)
            view.visibility = if (enabled) View.VISIBLE else View.GONE
            view.alpha = if (touchable) padAlpha else if (windowAlpha > 0f) 1f else 0f
            setWindowInput(wm, view, lp, touchable, windowAlpha)
        }
        trackpadSurfaces.forEach {
            it.setTouchInputEnabled(policy.allowGestures)
            it.visibility = if (policy.allowGestures) View.VISIBLE else View.GONE
        }
        val handles = if (policy.showHandles) View.VISIBLE else View.GONE
        trackpadResizeHandles.forEach { it.visibility = handles }
        trackpadLabels.forEach { it.visibility = handles }
        trackpadHeaderRows.forEach { it.visibility = if (policy.showHeaders) View.VISIBLE else View.GONE }
        trackpadHeaderButtons.forEach {
            (it.background as GradientDrawable).alpha = buttonAlpha
            it.imageAlpha = buttonAlpha
        }
        updateLightOverlayVisibility()
        updateLightPrimaryButtonVisibility()
    }

    private fun passThroughOpacityLimits(buttonAlpha: Int, padAlpha: Float): Map<View, Float> {
        if (!policy.passThrough) return emptyMap()
        val windows = buildList<OverlayWindow<out View>> {
            for ((control, window) in buttons) {
                if (buttonAlpha > 0 && window.view.parent != null &&
                    policy.buttonVisible(control) && !policy.buttonTouchable(control)
                ) add(window)
            }
            for ((pad, window) in pads) {
                if (padAlpha > 0f && window.view.parent != null && uiPrefs[pad.setting]) add(window)
            }
        }
        if (windows.isEmpty()) return emptyMap()
        val maximum = getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        val limits = OverlayOpacity.limits(windows.map { (_, lp) ->
            Box(lp.x, lp.y, lp.width, lp.height)
        }, maximum)
        return windows.map { it.view }.zip(limits).toMap()
    }

    private fun setWindowInput(
        wm: WindowManager, view: View, lp: WindowManager.LayoutParams, touchable: Boolean, alpha: Float
    ) {
        val mask = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val flags = if (touchable) lp.flags and mask.inv() else lp.flags or mask
        if (flags == lp.flags && alpha == lp.alpha) return
        lp.flags = flags
        lp.alpha = alpha
        safeUpdateViewLayout(wm, view, lp)
    }

    private fun cursorSizePx(metrics: DisplayMetrics): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        uiPrefs[IntSetting.CURSOR_SIZE_DP].toFloat(),
        metrics
    ).toInt().coerceAtLeast(1)

    // Resizes both windows live, without a service restart.
    private fun applyCursorSize() {
        val metrics = cursorView?.resources?.displayMetrics ?: return
        val sizePx = cursorSizePx(metrics)
        resizeCursorWindow(cursorView, cursorLp, sizePx)
        resizeCursorWindow(ghostCursorView, ghostCursorLp, sizePx)
    }

    private fun resizeCursorWindow(view: CursorDotView?, lp: WindowManager.LayoutParams?, sizePx: Int) {
        if (view == null || lp == null) return
        if (lp.width != sizePx || lp.height != sizePx) {
            lp.width = sizePx
            lp.height = sizePx
            if (view.parent != null) safeUpdateViewLayout(cursorWm, view, lp)
        }
        // A detached view (the idle ghost) still holds its construction-time params, which the
        // hotspot reads before first layout. Share the window params so it sees the current size.
        if (view.parent == null && view.layoutParams !== lp) view.layoutParams = lp
    }

    // Custom art is decoded once per (id, revision) off the main thread and shared by both windows.
    private class CursorArt(
        val id: String, val revision: Int, val bitmap: Bitmap, val hotX: Float, val hotY: Float, val tint: Boolean
    )

    private fun syncCursorArt() {
        val id = uiPrefs.getString(CURSOR_ASSET_KEY, null).orEmpty()
        val revision = uiPrefs.getInt(CURSOR_REVISION_KEY, 0)
        if (id.isEmpty()) {
            cursorArtJob?.cancel()
            cursorArtJob = null
            cursorArtKey = null
            cursorArt = null
            return
        }
        val key = id to revision
        // Same key means loaded, loading or already failed. A revision bump retries a failure.
        if (cursorArtKey == key) return
        cursorArtJob?.cancel()
        // Never keep showing another selection's art while the new one decodes. A revision bump of
        // the same id keeps its previous art until the replacement arrives.
        if (cursorArt?.id != id) {
            cursorArt = null
            applyCursorImage()
            alignCursorToPointerBus()
        }
        cursorArtKey = key
        cursorArtJob = serviceScope.launch {
            val loaded = try {
                val library = CursorLibrary(applicationContext)
                val entry = library.list().firstOrNull { it.id == id }
                if (entry == null) null else CursorArt(
                    id, revision, library.load(id), entry.hotX, entry.hotY, entry.tint
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("PointerService", "Cursor image unavailable", error)
                null
            }
            ensureActive() // Cancelled (superseded or service destroyed): skip the main-thread hop.
            mainHandler.post {
                // Drop stale results: service gone or selection/revision changed meanwhile.
                if (instance !== this@PointerService || cursorArtKey != key) return@post
                cursorArtJob = null
                cursorArt = loaded // Null falls back to the built-in shape.
                applyCursorImage()
                alignCursorToPointerBus()
            }
        }
    }

    private fun applyCursorImage() {
        val art = cursorArt
        cursorView?.setCustomImage(art?.bitmap, art?.hotX ?: 0.5f, art?.hotY ?: 0.5f, art?.tint ?: false)
        ghostCursorView?.setCustomImage(
            art?.bitmap, art?.hotX ?: 0.5f, art?.hotY ?: 0.5f, art?.tint ?: false, ghost = true
        )
    }

    private fun updateCursorAppearance() {
        applyCursorSize()
        syncCursorArt()
        val usePointerShape = uiPrefs[Flag.CURSOR_USE_POINTER_SHAPE]
        val shape = if (usePointerShape) {
            CursorDotView.CursorShape.POINTER
        } else {
            CursorDotView.CursorShape.CIRCLE
        }
        val baseColor = readCursorColor()
        val indicatorColor = scaleColor(baseColor, 0.85f)
        val edgeColor = readCursorEdgeColor()
        val opacityPct = uiPrefs[IntSetting.CURSOR_OPACITY]
        val edgeDp = uiPrefs[IntSetting.CURSOR_EDGE_DP]
        val edgeOpacityPct = uiPrefs[IntSetting.CURSOR_EDGE_OPACITY]
        val edgePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            edgeDp.toFloat(),
            resources.displayMetrics
        )
        cursorBaseAlpha = PointerConstants.Alpha.CURSOR * (opacityPct / 100f)
        cursorView?.setShape(shape)
        cursorView?.setColors(baseColor, indicatorColor)
        cursorView?.setEdge(edgePx, edgeColor, edgeOpacityPct)
        if (!cursorController.fadedOut) cursorView?.alpha = cursorBaseAlpha
        val ghostBase = toGray(baseColor)
        val ghostIndicator = scaleColor(ghostBase, 0.85f)
        val ghostEdge = toGray(edgeColor)
        ghostCursorView?.setShape(shape)
        ghostCursorView?.setColors(ghostBase, ghostIndicator)
        ghostCursorView?.setEdge(edgePx, ghostEdge, edgeOpacityPct)
        applyCursorImage()
        ghostCursorView?.alpha = cursorBaseAlpha
        alignCursorToPointerBus()
    }

    private fun alignCursorToPointerBus(): Boolean {
        val cursor = PointerBus.get()
        val moved = positionCursor(cursorView, cursorLp, cursor.x, cursor.y)
        val ghost = PointerBus.getGhostCursor()
        if (ghost.active) {
            positionCursor(ghostCursorView, ghostCursorLp, ghost.x, ghost.y)
            if (ghostCursorView?.parent == null) safeAddView(cursorWm, ghostCursorView, ghostCursorLp)
        } else if (ghostCursorView?.parent != null) {
            safeRemoveViewImmediate(cursorWm, ghostCursorView)
        }
        return moved
    }

    private fun positionCursor(
        view: CursorDotView?, lp: WindowManager.LayoutParams?, x: Float, y: Float
    ): Boolean {
        if (view == null || lp == null) return false
        // Round rather than truncate so negative offsets at the left/top edges do not drift by 1 px.
        val left = Math.round(x - view.getHotspotX())
        val top = Math.round(y - view.getHotspotY())
        if (lp.x == left && lp.y == top) return false
        lp.x = left
        lp.y = top
        if (view.parent != null) safeUpdateViewLayout(cursorWm, view, lp)
        return true
    }

    private fun readCursorColor() = Color.rgb(
        uiPrefs[IntSetting.CURSOR_COLOR_R],
        uiPrefs[IntSetting.CURSOR_COLOR_G],
        uiPrefs[IntSetting.CURSOR_COLOR_B]
    )

    private fun readCursorEdgeColor() = Color.rgb(
        uiPrefs[IntSetting.CURSOR_EDGE_COLOR_R],
        uiPrefs[IntSetting.CURSOR_EDGE_COLOR_G],
        uiPrefs[IntSetting.CURSOR_EDGE_COLOR_B]
    )

    private fun scaleColor(color: Int, factor: Float): Int {
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun toGray(color: Int): Int {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val gray = (r * 0.299f + g * 0.587f + b * 0.114f).toInt().coerceIn(0, 255)
        return Color.rgb(gray, gray, gray)
    }

    private fun applyOverlayPositions(changed: String?) {
        val wm = padWm ?: return
        for ((pad, window) in pads) {
            if (changed == null || changed == pad.positionKey) {
                updateOverlayPosition(pad.positionKey, window.view, window.layout, wm)
            }
        }
        for ((control, window) in buttons) {
            if (changed == null || changed == control.positionKey) {
                updateOverlayPosition(control.positionKey, window.view, window.layout, wm)
            }
        }
        if (policy.passThrough) renderControls()
    }

    private fun updateOverlayPosition(
        key: String,
        view: View?,
        lp: WindowManager.LayoutParams?,
        wm: WindowManager
    ) {
        if (view == null || lp == null) return
        val (rawX, rawY) = loadPosition(key, lp.x, lp.y)
        // A local drag is already positioned. Reapplying insets here would shift the anchored corner.
        if (lp.x == rawX && lp.y == rawY) return
        val (w, h) = getDisplaySize(view)
        val newX = rawX.coerceIn(0, (w - lp.width).coerceAtLeast(0))
        val newY = rawY.coerceIn(0, (h - lp.height).coerceAtLeast(0))
        if (newX != lp.x || newY != lp.y) {
            lp.x = newX
            lp.y = newY
            safeUpdateViewLayout(wm, view, lp)
        }
    }

    private fun registerScreenReceiver() {
        if (screenReceiver != null) return
        screenReceiver = object : BroadcastReceiver() {
            // onReceive.
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    // Keyguard state lags SCREEN_OFF, so the screen itself counts as locked.
                    Intent.ACTION_SCREEN_OFF -> screenOff = true
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> screenOff = false
                }
                updateOverlaysForLockState()
                // Re-check once keyguard has settled after wake, and after unlock transitions.
                mainHandler.removeCallbacks(lockRecheck)
                if (intent?.action != Intent.ACTION_SCREEN_OFF) mainHandler.postDelayed(lockRecheck, 500L)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, filter)
        updateOverlaysForLockState()
    }

    private fun unregisterScreenReceiver() {
        val receiver = screenReceiver ?: return
        try {
            unregisterReceiver(receiver)
        } catch (error: RuntimeException) {
            Log.w("PointerService", "Overlay operation failed", error)
        }
        screenReceiver = null
    }

    private fun isLocked(): Boolean =
        screenOff || (getSystemService(KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked

    // Idempotent: called for lock changes, display changes and rechecks.
    private fun updateOverlaysForLockState() {
        if (instance !== this || failed) return
        if (isLocked()) {
            if (padWm != null) detachTrackpad()
        } else if (!mirrorActive) {
            attachTrackpadOverlayToSecondary()
        }
        syncState()
    }

    private fun bindDrag(
        view: View, wm: WindowManager, lp: WindowManager.LayoutParams, key: String,
        pad: Pad? = null, primary: Boolean = false, allowTap: Boolean = false
    ) {
        val metrics = view.resources.displayMetrics
        var corner: Corner? = null
        val drag = OverlayDrag(
            enabled = { primary || (policy.editing && !policy.passThrough) },
            tapWhileEditing = primary || allowTap,
            current = { Box(lp.x, lp.y, lp.width, lp.height) },
            preview = {
                lp.x = it.x
                lp.y = it.y
                lp.width = it.width
                lp.height = it.height
                safeUpdateViewLayout(wm, view, lp)
            },
            commit = {
                savePosition(key, it.x, it.y)
                if (pad != null && corner != null) saveTrackpadSize(pad, it.width, it.height)
            }
        ) { start, dx, dy ->
            val handle = corner
            if (handle == null) {
                val bounds = getDragBounds(view, lp)
                start.copy(
                    x = (start.x + dx).coerceIn(bounds.minX, bounds.maxX),
                    y = (start.y + dy).coerceIn(bounds.minY, bounds.maxY)
                )
            } else {
                val (w, h) = getDisplaySize(view)
                start.resize(handle, dx, dy, dp(metrics, UiConstants.Sizes.TRACKPAD_MIN), w, h)
            }
        }
        view.setOnTouchListener { target, event ->
            observeOverlayInput { touch(target, event) }
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                corner = pad?.corners?.firstOrNull {
                    it.hit(event.x, event.y, target.width, target.height, dp(metrics, 40))
                }
            }
            drag.onTouch(target, event)
        }
    }

    private fun dp(metrics: DisplayMetrics, dp: Int): Int = metrics.dpToPx(dp)

    private fun updateButtonSizeFor(
        wm: WindowManager,
        view: View?,
        lp: WindowManager.LayoutParams?,
        sizePx: Int
    ) {
        if (view == null || lp == null) return
        if (lp.width == sizePx && lp.height == sizePx) return
        lp.width = sizePx
        lp.height = sizePx
        val bg = view.background as? GradientDrawable
        bg?.cornerRadius = sizePx / 2f
        val bounds = wm.maximumWindowMetrics.bounds
        lp.fit(bounds.width(), bounds.height())
        if (view.parent != null) safeUpdateViewLayout(wm, view, lp)
    }

    private fun overlayLayout(
        key: String, width: Int, height: Int, defaultX: Int, defaultY: Int
    ): WindowManager.LayoutParams {
        val (x, y) = loadPosition(key, defaultX, defaultY)
        return WindowManager.LayoutParams(
            width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }

    // Builds the blackout window only. The caller adds it through OverlayWindowManager.
    private fun ensureLightOverlay(ctx: Context) {
        if (lightOverlayView != null) return
        lightOverlayView = View(ctx).apply {
            setBackgroundColor(Color.argb(255, 0, 0, 0))
            alpha = 1f
            visibility = View.GONE
        }
        lightOverlayLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
    }

    private fun updateLightOverlayVisibility() {
        val view = lightOverlayView ?: return
        val shouldShow = policy.blackout
        view.visibility = if (shouldShow) View.VISIBLE else View.GONE
        view.alpha = if (shouldShow) 1f else 0f
    }

    private fun updateLightPrimaryButtonAppearance() {
        val button = lightPrimaryView ?: return
        val bg = button.background as? GradientDrawable ?: return
        bg.setColor(Color.argb(110, 60, 60, 60))
        if (policy.blackout) {
            button.setImageResource(R.drawable.ic_light_bulb)
        } else {
            button.setImageResource(R.drawable.ic_light_bulb_off)
        }
    }

    private fun ensureLightPrimaryButton(ctx: Context) {
        if (lightPrimaryView != null) return
        val metrics = ctx.resources.displayMetrics
        val sizePx = uiPrefs.buttonSize(metrics)
        val wm = ctx.getSystemService(WindowManager::class.java)
        val view = createFloatingButton(ctx, R.drawable.ic_light_bulb, sizePx) {
            onControlClick(Control.LIGHT)
        }
        val margin = dp(metrics, 16)
        val lp = overlayLayout("light_primary", sizePx, sizePx, margin, margin)
        val bounds = wm.maximumWindowMetrics.bounds
        lp.fit(bounds.width(), bounds.height())
        lightPrimaryView = view
        lightPrimaryLp = lp
        lightPrimaryWm = wm
        bindDrag(view, wm, lp, "light_primary", primary = true)
    }

    private fun detachLightPrimaryButton() {
        safeRemoveViewImmediate(lightPrimaryWm, lightPrimaryView)
        lightPrimaryView = null
        lightPrimaryLp = null
        lightPrimaryWm = null
    }

    private fun updateLightPrimaryButtonVisibility() {
        val shouldShow = policy.showUpperBulb
        if (!shouldShow) {
            val view = lightPrimaryView
            if (view != null && view.parent != null) {
                safeRemoveView(lightPrimaryWm, view)
            }
            return
        }
        val wm = lightPrimaryWm ?: return
        val view = lightPrimaryView ?: return
        val lp = lightPrimaryLp ?: return
        if (view.parent == null) {
            safeAddView(wm, view, lp)
        } else {
            safeUpdateViewLayout(wm, view, lp)
        }
        updateLightPrimaryButtonAppearance()
    }

    private fun updateLightPrimaryButtonSize() {
        val wm = lightPrimaryWm ?: return
        val metrics = lightPrimaryView?.resources?.displayMetrics ?: return
        updateButtonSizeFor(wm, lightPrimaryView, lightPrimaryLp, uiPrefs.buttonSize(metrics))
    }

    private data class DragBounds(
        val minX: Int,
        val maxX: Int,
        val minY: Int,
        val maxY: Int
    )

    private fun getDragBounds(v: View, lp: WindowManager.LayoutParams): DragBounds {
        val (displayW, displayH) = getDisplaySize(v)

        var minX = 0
        var minY = 0
        var rightInset = 0
        var bottomInset = 0

        val insets = v.rootWindowInsets
        if (insets != null) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            minX = bars.left
            minY = bars.top
            rightInset = bars.right
            bottomInset = bars.bottom
        }

        val maxX = (displayW - lp.width - rightInset).coerceAtLeast(minX)
        val maxY = (displayH - lp.height - bottomInset).coerceAtLeast(minY)
        return DragBounds(minX = minX, maxX = maxX, minY = minY, maxY = maxY)
    }

    private fun WindowManager.LayoutParams.fit(screenWidth: Int, screenHeight: Int) {
        x = x.coerceIn(0, (screenWidth - width).coerceAtLeast(0))
        y = y.coerceIn(0, (screenHeight - height).coerceAtLeast(0))
    }

    private fun getDisplaySize(view: View): Pair<Int, Int> {
        return displaySize(view.display ?: view.context.display)
    }

    private fun displaySize(display: Display?): Pair<Int, Int> =
        display.realSizePx(resources.displayMetrics)

    private fun applyTrackpadSizes(wm: WindowManager, metrics: DisplayMetrics) {
        for ((pad, window) in pads) {
            val (view, lp) = window
            val (width, height) = getDisplaySize(view)
            val (w, h) = padSize(pad, metrics, width, height)
            if (lp.width == w && lp.height == h) continue
            lp.width = w
            lp.height = h
            lp.fit(width, height)
            safeUpdateViewLayout(wm, view, lp)
        }
    }

    private fun padSize(pad: Pad, metrics: DisplayMetrics, width: Int, height: Int): Pair<Int, Int> {
        val fallback = dp(metrics, UiConstants.Sizes.DEFAULT_TRACKPAD_SIZE)
        val (w, h) = loadTrackpadSize(pad, fallback, fallback)
        val min = dp(metrics, UiConstants.Sizes.TRACKPAD_MIN)
        return w.coerceIn(min.coerceAtMost(width), width) to h.coerceIn(min.coerceAtMost(height), height)
    }

    private fun loadPosition(key: String, defaultX: Int, defaultY: Int): Pair<Int, Int> {
        val prefs = positionPrefs
        val x = prefs.getInt("${key}_x", defaultX)
        val y = prefs.getInt("${key}_y", defaultY)
        return x to y
    }

    private fun loadTrackpadSize(pad: Pad, defaultW: Int, defaultH: Int): Pair<Int, Int> {
        val w = uiPrefs.getInt(pad.widthKey, -1)
        val h = uiPrefs.getInt(pad.heightKey, -1)
        if (w > 0 && h > 0) {
            return w to h
        }
        val legacyPrefs = getSharedPreferences(Stores.LEGACY_SIZES, MODE_PRIVATE)
        val legacyW = legacyPrefs.getInt("pad_size_w", defaultW)
        val legacyH = legacyPrefs.getInt("pad_size_h", defaultH)
        return legacyW to legacyH
    }

    private fun savePosition(key: String, x: Int, y: Int) {
        val prefs = positionPrefs
        prefs.edit {
            putInt("${key}_x", x)
                .putInt("${key}_y", y)
        }
    }

    private fun saveTrackpadSize(pad: Pad, width: Int, height: Int) {
        uiPrefs.edit {
            putInt(pad.widthKey, width)
                .putInt(pad.heightKey, height)
        }
    }

    private fun getPrimaryDisplayContext(): Context {
        val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val primary = dm.getDisplay(Display.DEFAULT_DISPLAY)
        return if (primary != null) {
            createDisplayContext(primary)
        } else {
            this
        }
    }

    private fun safeAddView(
        wm: WindowManager?,
        view: View?,
        lp: WindowManager.LayoutParams?
    ): Boolean {
        if (wm == null || view == null || lp == null) return false
        return try {
            wm.addView(view, lp)
            true
        } catch (error: RuntimeException) {
            Log.w("PointerService", "Overlay operation failed", error)
            false
        }
    }

    private fun safeUpdateViewLayout(
        wm: WindowManager?,
        view: View?,
        lp: WindowManager.LayoutParams?
    ) {
        if (wm == null || view == null || lp == null) return
        try {
            wm.updateViewLayout(view, lp)
        } catch (error: RuntimeException) {
            Log.w("PointerService", "Overlay operation failed", error)
        }
    }

    private fun safeRemoveView(
        wm: WindowManager?,
        view: View?
    ) {
        if (wm == null || view?.parent == null) return
        try {
            wm.removeView(view)
        } catch (error: RuntimeException) {
            Log.w("PointerService", "Overlay operation failed", error)
        }
    }

    private fun safeRemoveViewImmediate(
        wm: WindowManager?,
        view: View?
    ) {
        if (wm == null || view?.parent == null) return
        try {
            wm.removeViewImmediate(view)
        } catch (error: RuntimeException) {
            Log.w("PointerService", "Overlay operation failed", error)
        }
    }

    private fun buildNotification(): Notification {
        val channelId = PointerConstants.Notification.CHANNEL_ID
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        val ch = NotificationChannel(
            channelId,
            PointerConstants.Notification.CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        nm.createNotificationChannel(ch)

        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or
                    (PendingIntent.FLAG_IMMUTABLE)
        )

        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(PointerConstants.Notification.TITLE)
            .setContentText("Overlay + accessibility enabled")
            .setContentIntent(pi)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

}
