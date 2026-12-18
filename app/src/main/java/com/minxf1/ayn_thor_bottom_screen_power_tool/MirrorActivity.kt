package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Activity
import kotlin.math.roundToInt
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.window.OnBackInvokedDispatcher
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import androidx.core.content.edit
import com.example.ayn_thor_bottom_screen_power_tool.R

class MirrorActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var castContainer: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private var tiles = MirrorTile.DEFAULT
    private var arrangement: MirrorArrangement? = null
    private var mosaic: MirrorMosaic? = null
    private var board: MirrorBoard? = null
    private var gestureTile: PlacedTile? = null
    private val editing get() = editor != null || arrangement != null
    private val crop get() = tiles.first().source
    private var editor: MirrorCropEditor? = null
    private val displayedCrop get() = if (editor == null) crop else MirrorCrop.FULL
    private var capture: MirrorSession? = null
    private var primaryW = 0
    private var primaryH = 0
    private val enableGestureExclusion = true
    private var lockEdgeX = false
    private var lockEdgeY = false
    private var lockedX = 0f
    private var lockedY = 0f
    private var mirrorDragEnabled = false
    private val mirrorButtons = mutableMapOf<MirrorControl, ImageButton>()
    private var mirrorRenderClick = true
    private var lastRootW = 0
    private var lastRootH = 0
    private var mirrorDownX = 0f
    private var mirrorDownY = 0f
    private var mirrorDownTimeMs = 0L
    private var forwarding = false
    private var mirrorMoved = false
    private var displayListener: DisplayManager.DisplayListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val session = PointerService.instance?.mirrorSession
        if (session == null) {
            finish()
            return
        }
        capture = session
        // Never mirror onto the primary display: that would capture itself.
        val ownDisplayId = display?.displayId ?: Display.DEFAULT_DISPLAY
        if (ownDisplayId == Display.DEFAULT_DISPLAY) {
            session.close()
            finish()
            return
        }
        session.onClosed = { finish() }
        // Back dismisses a pending selection before leaving the mirror.
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            if (editor != null) editor?.cancel() else if (arrangement != null) finishLayout(null) else finish()
        }
        // Shut down safely if the secondary display disappears.
        val displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {
                if (displayId == ownDisplayId) {
                    capture?.close()
                    finish()
                }
            }
        }
        displayManager.registerDisplayListener(listener, null)
        displayListener = listener

        // Resolve primary display metrics for touch mapping.
        val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val primary = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val (realW, realH) = getPrimaryRealSize(primary)
        primaryW = realW
        primaryH = realH

        // Root container and prefs that drive mirror behavior.
        root = FrameLayout(this).apply {
            setBackgroundColor(UiConstants.Colors.BLACK)
        }
        val uiPrefs = getSharedPreferences(Stores.UI, MODE_PRIVATE)
        mirrorRenderClick = uiPrefs[Flag.MIRROR_RENDER_CLICK]
        mirrorDragEnabled = uiPrefs[Flag.MIRROR_SHOW_DRAG] &&
            getSharedPreferences(Stores.MIRROR, MODE_PRIVATE).getBoolean(MirrorConstants.Prefs.DRAG_ENABLED, false)
        // Cast container draws a border around the mirrored content.
        if (uiPrefs[Flag.MIRROR_SHOW_CROP]) {
            val stored = getSharedPreferences(Stores.MIRROR, MODE_PRIVATE).all[MirrorConstants.Prefs.REGION]
            tiles = MirrorTile.restore(stored as? String)
        }
        castContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                gravity = Gravity.CENTER
            }
            foreground = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(MirrorConstants.Layout.CAST_BORDER_DP), UiConstants.Colors.CAST_BORDER)
            }
        }
        // SurfaceView hosts the mirrored frames and forwards touches to the service.
        surfaceView = SurfaceView(this).apply {
            pivotX = 0f
            pivotY = 0f
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setOnTouchListener { _, event -> forward(event) }
        }

        castContainer.addView(surfaceView)
        root.addView(castContainer)
        setContentView(root)

        // Resolve which mirror controls should be visible.
        // EXIT is added last so it stays topmost even when restored positions overlap.
        for (item in MirrorControl.entries.sortedBy { it == MirrorControl.EXIT }) {
            // Exit is always available, regardless of its visibility setting.
            if (item != MirrorControl.EXIT && !uiPrefs[item.setting]) continue
            val button = createMirrorButton(root, item.positionKey, item.control.icon, item.slot) {
                val service = PointerAccessibilityService.instance
                when (item) {
                    MirrorControl.EXIT -> finish()
                    MirrorControl.BACK -> service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    MirrorControl.HOME -> service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                    MirrorControl.RECENTS -> service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                    MirrorControl.DRAG -> toggleMirrorDrag()
                    MirrorControl.CROP -> openCrop()
                }
            }
            mirrorButtons[item] = button
            button.contentDescription = item.control.label
            root.addView(button)
        }
        updateMirrorDragAppearance()
        updateCropAppearance()

        // Attach/detach the mirror surface in the service.
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            // surfaceCreated.
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (mosaic == null) session.attach(holder.surface)
            }
            // surfaceChanged.
            override fun surfaceChanged(
                holder: SurfaceHolder,
                format: Int,
                width: Int,
                height: Int
            ) {}
            // surfaceDestroyed.
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                session.detach(holder.surface)
            }
        })

        // Recompute layout/exclusion when size changes.
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            maybeUpdateLayout()
        }
        root.post { maybeUpdateLayout() }

        if (enableGestureExclusion) {
            root.post { updateGestureExclusion(root) }
        }
    }

    @SuppressLint("GestureBackNavigation")
    @Deprecated("Use the registered back callback")
    override fun onBackPressed() {
        if (editor != null) editor?.cancel() else if (arrangement != null) finishLayout(null) else finish()
    }

    override fun onDestroy() {
        displayListener?.let { (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(it) }
        displayListener = null
        PointerAccessibilityService.instance?.touchHoldCancel()
        capture?.let {
            it.onClosed = null
            if (!isChangingConfigurations) it.close()
        }
        super.onDestroy()
    }

    private fun maybeUpdateLayout() {
        val w = root.width
        val h = root.height
        if (w <= 0 || h <= 0) return
        if (w == lastRootW && h == lastRootH) return
        lastRootW = w
        lastRootH = h
        updateCastLayout()
        updateMirrorButtonDefaults(root)
        if (enableGestureExclusion) {
            updateGestureExclusion(root)
        }
    }

    private fun createMirrorButton(
        root: FrameLayout,
        key: String,
        icon: Int,
        index: Int,
        action: () -> Unit
    ): ImageButton {
        val sizePx = getButtonSizePx()
        val uiPrefs = getSharedPreferences(Stores.UI, MODE_PRIVATE)
        val button = createCircularButton(
            this, icon, sizePx,
            UiConstants.Colors.BUTTON_BG, UiConstants.Colors.WHITE, ImageView.ScaleType.CENTER,
            { uiPrefs[Flag.HAPTIC_MIRROR_BUTTONS] }, action
        ).apply {
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx).apply {
                gravity = Gravity.TOP or Gravity.START
            }
        }
        applyMirrorButtonPosition(root, button, key, index)
        val lp = button.layoutParams as FrameLayout.LayoutParams
        button.setOnTouchListener(OverlayDrag(
            enabled = { mirrorDragEnabled },
            // Exit and the drag toggle stay tappable while editing; a real drag still moves them.
            tapWhileEditing = key == MirrorControl.DRAG.positionKey || key == MirrorControl.EXIT.positionKey,
            current = { Box(lp.leftMargin, lp.topMargin, button.width, button.height) },
            preview = {
                lp.leftMargin = it.x
                lp.topMargin = it.y
                button.layoutParams = lp
            },
            commit = { position ->
                getSharedPreferences(Stores.MIRROR, MODE_PRIVATE).edit {
                    putInt("${key}_x", position.x)
                    putInt("${key}_y", position.y)
                }
            }
        ) { start, dx, dy ->
            start.copy(
                x = (start.x + dx).coerceIn(0, (root.width - start.width).coerceAtLeast(0)),
                y = (start.y + dy).coerceIn(0, (root.height - start.height).coerceAtLeast(0))
            )
        })
        return button
    }

    private fun applyMirrorButtonPosition(
        root: FrameLayout,
        button: ImageButton,
        key: String,
        index: Int
    ) {
        val prefs = getSharedPreferences(Stores.MIRROR, MODE_PRIVATE)
        val sizePx = getButtonSizePx()
        val gapPx = dp(MirrorConstants.Layout.BUTTON_GAP_DP)
        val margin = dp(MirrorConstants.Layout.BUTTON_MARGIN_DP)
        val defaultX = (root.width - sizePx - margin).coerceAtLeast(0)
        val defaultY = margin + index * (sizePx + gapPx)
        val x = prefs.getInt("${key}_x", defaultX)
        val y = prefs.getInt("${key}_y", defaultY)
        val lp = button.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = x.coerceIn(0, (root.width - sizePx).coerceAtLeast(0))
        lp.topMargin = y.coerceIn(0, (root.height - sizePx).coerceAtLeast(0))
        button.layoutParams = lp
    }

    private fun updateMirrorButtonDefaults(root: FrameLayout) {
        for ((item, button) in mirrorButtons) {
            applyMirrorButtonPosition(root, button, item.positionKey, item.slot)
        }
    }

    private fun toggleMirrorDrag() {
        mirrorDragEnabled = !mirrorDragEnabled
        getSharedPreferences(Stores.MIRROR, MODE_PRIVATE)
            .edit {
                putBoolean(MirrorConstants.Prefs.DRAG_ENABLED, mirrorDragEnabled)
            }
        updateMirrorDragAppearance()
    }

    private fun updateMirrorDragAppearance() {
        val button = mirrorButtons[MirrorControl.DRAG] ?: return
        val bg = button.background as? GradientDrawable ?: return
        if (mirrorDragEnabled) {
            bg.setColor(UiConstants.Colors.BUTTON_BG_ACTIVE)
        } else {
            bg.setColor(UiConstants.Colors.BUTTON_BG)
        }
    }

    private fun forward(event: MotionEvent): Boolean {
        if (editing) return true
        if (capture?.ready != true || primaryW <= 0 || primaryH <= 0) return false
        if (event.actionMasked != MotionEvent.ACTION_DOWN && !forwarding) return false
        // Convert screen touch to mirrored content coordinates.
        val castRect = getCastRect(castContainer)
        val layout = board
        val mapped = if (layout != null) {
            val x = event.rawX - castRect.left
            val y = event.rawY - castRect.top
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                gestureTile = layout.hit(tiles, x, y)
            }
            val tile = gestureTile ?: return false
            tile.map(x, y, primaryW, primaryH)
        } else {
            MirrorTouchMapper.map(
                event.rawX, event.rawY,
                MirrorCastRect(castRect.left, castRect.top, castRect.width(), castRect.height()),
                primaryW, primaryH, crop
            )
        }
        var x = mapped.x
        var y = mapped.y
        val slop = ViewConfiguration.get(this@MirrorActivity).scaledTouchSlop.toFloat()
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                forwarding = true
                // Lock to edge when touch starts outside the cast area (mapped x/y are already clamped).
                lockEdgeX = mapped.outsideX
                lockEdgeY = mapped.outsideY
                if (lockEdgeX) lockedX = x
                if (lockEdgeY) lockedY = y
                if (lockEdgeX) x = lockedX
                if (lockEdgeY) y = lockedY
                mirrorDownX = x
                mirrorDownY = y
                mirrorDownTimeMs = event.eventTime
                mirrorMoved = false
                // Begin mirrored touch stream.
                PointerAccessibilityService.instance?.touchHoldDown(x, y)
                if (mirrorRenderClick) {
                    PointerService.instance?.updateMirrorTouch(x, y, true)
                }
                true
            }
            MotionEvent.ACTION_MOVE -> {
                if (lockEdgeX) x = lockedX
                if (lockEdgeY) y = lockedY
                if (!mirrorMoved) {
                    val dx = x - mirrorDownX
                    val dy = y - mirrorDownY
                    if ((dx * dx + dy * dy) > (slop * slop)) {
                        mirrorMoved = true
                    }
                }
                // Continue mirrored touch stream.
                PointerAccessibilityService.instance?.touchHoldMove(x, y)
                if (mirrorRenderClick) {
                    PointerService.instance?.updateMirrorTouch(x, y, true)
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                if (lockEdgeX) x = lockedX
                if (lockEdgeY) y = lockedY
                // End mirrored touch stream.
                PointerAccessibilityService.instance?.touchHoldUp(x, y)
                if (mirrorRenderClick) {
                    PointerService.instance?.updateMirrorTouch(x, y, false)
                    val durationMs = event.eventTime - mirrorDownTimeMs
                    val isTap = !mirrorMoved &&
                        durationMs <= ViewConfiguration.getTapTimeout()
                    if (isTap) {
                        PointerService.instance?.showMirrorClickRingAt(x, y)
                    }
                }
                forwarding = false
                lockEdgeX = false
                lockEdgeY = false
                mirrorMoved = false
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                // Cancel mirrored touch stream.
                PointerAccessibilityService.instance?.touchHoldCancel()
                if (mirrorRenderClick) {
                    PointerService.instance?.updateMirrorTouch(x, y, false)
                }
                forwarding = false
                lockEdgeX = false
                lockEdgeY = false
                mirrorMoved = false
                true
            }
            else -> false
        }
    }

    private fun openCrop() {
        if (editing || primaryW <= 0 || primaryH <= 0) return
        PointerAccessibilityService.instance?.touchHoldCancel()
        forwarding = false
        PointerService.instance?.updateMirrorTouch(0f, 0f, false)
        mirrorButtons.values.forEach { it.visibility = View.INVISIBLE }
        val draft = tiles.toMutableList()
        if (tiles == MirrorTile.DEFAULT) selectCrop(mutableListOf(), false) else arrange(draft)
    }

    private fun selectCrop(draft: MutableList<MirrorTile>, replace: Boolean) {
        arrangement?.let(root::removeView)
        arrangement = null
        val initial = if (replace) draft.last().source else MirrorCrop.FULL
        editor = MirrorCropEditor(this, initial, primaryW, primaryH) { selection ->
            if (selection != null) {
                if (replace) {
                    draft[draft.lastIndex] = draft.last().copy(source = selection)
                } else {
                    draft.add(MirrorTile(selection, scale = if (draft.isEmpty()) 1f else .5f))
                }
            }
            if (draft.isEmpty()) finishLayout(null) else arrange(draft)
        }.also { root.addView(it) }
        updateCastLayout()
    }

    private fun arrange(draft: MutableList<MirrorTile>) {
        editor?.let(root::removeView)
        editor = null
        arrangement = MirrorArrangement(this, draft, ::redrawTiles,
            { replace -> selectCrop(draft, replace) }, ::finishLayout).also { root.addView(it) }
        updateCastLayout()
    }

    private fun finishLayout(selected: List<MirrorTile>?) {
        if (selected != null) {
            tiles = selected
            getSharedPreferences(Stores.MIRROR, MODE_PRIVATE).edit {
                if (tiles == MirrorTile.DEFAULT) remove(MirrorConstants.Prefs.REGION)
                else putString(MirrorConstants.Prefs.REGION, MirrorTile.encode(tiles))
            }
        }
        editor?.let(root::removeView)
        arrangement?.let(root::removeView)
        editor = null
        arrangement = null
        updateCastLayout()
        mirrorButtons.values.forEach { it.visibility = View.VISIBLE }
        updateCropAppearance()
    }

    private fun redrawTiles() {
        val space = board ?: return
        mosaic?.show((arrangement?.draft ?: tiles).map(space::place))
    }

    private fun showBoard(w: Int, h: Int) {
        // Inset the placement preview so all four handles clear Back and Home gestures.
        // Lock uses the full canvas and exactly the same normalized tile positions.
        val toolbar = arrangement?.toolbarHeight ?: 0
        val margin = if (arrangement != null) dp(40) else 0
        val available = (h - toolbar).coerceAtLeast(1)
        val previewScale = minOf((w - 2f * margin) / w, (available - 2f * margin) / h).coerceIn(.1f, 1f)
        val vw = (w * previewScale).roundToInt().coerceAtLeast(1)
        val vh = (h * previewScale).roundToInt().coerceAtLeast(1)
        val x = (w - vw) / 2
        val y = (available - vh) / 2
        val space = MirrorBoard(vw, vh, primaryW, primaryH)
        board = space
        castContainer.layoutParams = FrameLayout.LayoutParams(vw, vh, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = y
        }
        arrangement?.position(space, x, y)
        if (mosaic == null) {
            val session = capture ?: return
            surfaceView.visibility = View.GONE
            mosaic = MirrorMosaic(this, session, primaryW, primaryH).also { panel ->
                panel.setOnTouchListener { _, event -> forward(event) }
                castContainer.addView(panel, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
        redrawTiles()
    }

    private fun updateCropAppearance() {
        val button = mirrorButtons[MirrorControl.CROP] ?: return
        val active = tiles != MirrorTile.DEFAULT
        button.isSelected = active
        (button.background as? GradientDrawable)?.setColor(
            if (active) UiConstants.Colors.BUTTON_BG_ACTIVE else UiConstants.Colors.BUTTON_BG
        )
    }

    // Crop offsets use absolute upper-display pixels, independent of locale.
    @SuppressLint("RtlHardcoded")
    private fun updateCastLayout() {
        val w = root.width
        val h = root.height
        if (w <= 0 || h <= 0 || primaryW <= 0 || primaryH <= 0) return
        if (arrangement != null || (editor == null && (tiles.size > 1 || tiles.first().scale != 1f ||
            tiles.first().cx != .5f || tiles.first().cy != .5f))) {
            showBoard(w, h)
            return
        }
        board = null
        mosaic?.let(castContainer::removeView)
        mosaic = null
        surfaceView.visibility = View.VISIBLE
        val available = (h - (editor?.toolbarHeight ?: 0)).coerceAtLeast(1)
        val selected = displayedCrop
        val (vw, vh) = selected.fittedSize(w, available, primaryW, primaryH)
        val x = (w - vw) / 2
        val y = (available - vh) / 2
        castContainer.layoutParams = FrameLayout.LayoutParams(vw, vh, Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = x
            topMargin = y
        }
        // Keep the capture buffer at the original size. Transform the view, never the virtual display.
        val (sw, sh) = MirrorCrop.FULL.fittedSize(w, h, primaryW, primaryH)
        if (surfaceView.layoutParams.width != sw || surfaceView.layoutParams.height != sh) {
            surfaceView.layoutParams = FrameLayout.LayoutParams(sw, sh, Gravity.TOP or Gravity.LEFT)
        }
        val image = selected.imageIn(vw, vh)
        surfaceView.scaleX = image.width / sw
        surfaceView.scaleY = image.height / sh
        surfaceView.translationX = image.left
        surfaceView.translationY = image.top
        editor?.setImageBounds(x, y, vw, vh)
    }

    private fun updateGestureExclusion(root: FrameLayout) {
        val excludeWidth = dp(MirrorConstants.Layout.GESTURE_EXCLUSION_WIDTH_DP)
        val rect = Rect(
            root.width - excludeWidth,
            0,
            root.width,
            root.height
        )
        root.systemGestureExclusionRects = listOf(rect)
    }

    private fun getCastRect(castContainer: FrameLayout): RectF {
        val location = IntArray(2)
        castContainer.getLocationOnScreen(location)
        val left = location[0].toFloat()
        val top = location[1].toFloat()
        return RectF(
            left,
            top,
            left + castContainer.width,
            top + castContainer.height
        )
    }

    private fun getPrimaryRealSize(primary: Display?): Pair<Int, Int> {
        return primary.realSizePx(resources.displayMetrics)
    }

    private fun dp(v: Int): Int = resources.displayMetrics.dpToPx(v)

    private fun getButtonSizePx(): Int {
        val prefs = getSharedPreferences(Stores.UI, MODE_PRIVATE)
        return prefs.buttonSize(resources.displayMetrics)
    }
}

