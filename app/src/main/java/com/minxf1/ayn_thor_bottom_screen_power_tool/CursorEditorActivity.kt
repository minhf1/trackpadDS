package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.core.graphics.scale
import androidx.lifecycle.lifecycleScope
import com.example.ayn_thor_bottom_screen_power_tool.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Dedicated cursor style editor. Everything is a draft until Apply: selection, size, hotspot and tint.
 * The draft survives rotation through the saved instance state. Library I/O runs on [Dispatchers.IO].
 */
internal class CursorEditorActivity : ComponentActivity() {
    private val library by lazy { CursorLibrary(applicationContext) }
    private val prefs by lazy { getSharedPreferences(Stores.UI, Context.MODE_PRIVATE) }

    private var entries: List<CursorEntry> = emptyList()
    private val thumbs = HashMap<String, Bitmap>()
    private var bitmap: Bitmap? = null

    // Draft. An empty assetId selects a built-in shape.
    private var assetId = ""
    private var pointerShape = Flag.CURSOR_USE_POINTER_SHAPE.default
    private var sizeDp = IntSetting.CURSOR_SIZE_DP.default
    private var hotX = 0.5f
    private var hotY = 0.5f
    private var tint = false
    private var draftRestored = false
    private var busy = false

    private lateinit var hotEditor: HotspotEditorView
    private lateinit var sample: SampleTargetView
    private lateinit var libraryRow: LinearLayout
    private lateinit var manageRow: View
    private lateinit var customCard: View
    // The editor uses the platform Material theme, so keep the platform switch.
    @Suppress("UseSwitchCompatOrMaterialCode")
    private lateinit var tintSwitch: Switch
    private lateinit var hotReadout: TextView
    private lateinit var sizeLabel: TextView
    private lateinit var sizeBar: SeekBar
    private lateinit var status: TextView
    private lateinit var importButton: Button
    private lateinit var applyButton: Button

    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importImage(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            assetId = savedInstanceState.getString(STATE_ASSET, "")
            pointerShape = savedInstanceState.getBoolean(STATE_POINTER, pointerShape)
            sizeDp = IntSetting.CURSOR_SIZE_DP.clamp(savedInstanceState.getInt(STATE_SIZE, sizeDp))
            hotX = savedInstanceState.getFloat(STATE_HOT_X, 0.5f)
            hotY = savedInstanceState.getFloat(STATE_HOT_Y, 0.5f)
            tint = savedInstanceState.getBoolean(STATE_TINT, false)
            draftRestored = true
        } else {
            assetId = prefs.getString(CURSOR_ASSET_KEY, "").orEmpty()
            pointerShape = prefs[Flag.CURSOR_USE_POINTER_SHAPE]
            sizeDp = prefs[IntSetting.CURSOR_SIZE_DP]
        }
        setContentView(buildUi())
        sizeBar.progress = sizeDp
        refresh()
        loadLibrary()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ASSET, assetId)
        outState.putBoolean(STATE_POINTER, pointerShape)
        outState.putInt(STATE_SIZE, sizeDp)
        outState.putFloat(STATE_HOT_X, hotX)
        outState.putFloat(STATE_HOT_Y, hotY)
        outState.putBoolean(STATE_TINT, tint)
    }

    // ---- Library and draft state ----

    private suspend fun <T> io(block: () -> T): Result<T> = try {
        Result.success(withContext(Dispatchers.IO) { block() })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun reason(e: Throwable) = e.message?.takeIf { it.isNotBlank() } ?: getString(R.string.cursor_editor_error_unknown)

    private fun say(text: String) {
        status.text = text
        status.contentDescription = text
        status.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun fail(@StringRes template: Int, e: Throwable) = say(getString(template, reason(e)))

    private fun makeThumb(source: Bitmap): Bitmap {
        val target = dp(THUMB_DP)
        val scale = target / max(source.width, source.height).toFloat()
        if (scale >= 1f) return source
        return source.scale(
            max(1, (source.width * scale).roundToInt()), max(1, (source.height * scale).roundToInt())
        )
    }

    private fun loadLibrary() {
        say(getString(R.string.cursor_editor_loading))
        val have = thumbs.keys.toSet()
        lifecycleScope.launch {
            val result = io {
                val list = library.list()
                val made = HashMap<String, Bitmap>()
                for (entry in list) {
                    if (entry.id in have) continue
                    // One unreadable image must not hide the rest of the library.
                    runCatching { makeThumb(library.load(entry.id)) }.getOrNull()?.let { made[entry.id] = it }
                }
                list to made
            }
            result.onSuccess { (list, made) ->
                entries = list
                thumbs.keys.retainAll(list.map { it.id }.toSet())
                thumbs.putAll(made)
                say("")
                reconcileSelection()
            }.onFailure {
                say(getString(R.string.cursor_editor_error_library, reason(it)))
                if (assetId.isNotEmpty()) selectBuiltIn(pointerShape)
            }
        }
    }

    /** Applies the loaded library to the draft: a vanished asset falls back to the built-in pointer. */
    private fun reconcileSelection() {
        val entry = entries.firstOrNull { it.id == assetId }
        if (assetId.isNotEmpty() && entry == null) {
            selectBuiltIn(true)
            return
        }
        if (entry != null) {
            if (!draftRestored) {
                hotX = entry.hotX; hotY = entry.hotY; tint = entry.tint
            }
            loadBitmap(entry.id)
        }
        draftRestored = false
        refresh()
    }

    private fun loadBitmap(id: String) {
        lifecycleScope.launch {
            val result = io { library.load(id) }
            if (assetId != id) return@launch // The user moved on while this decoded.
            result.onSuccess {
                bitmap = it
                refresh()
            }.onFailure { fail(R.string.cursor_editor_error_load, it) }
        }
    }

    private fun selectBuiltIn(pointer: Boolean) {
        assetId = ""
        pointerShape = pointer
        bitmap = null
        refresh()
    }

    private fun selectEntry(entry: CursorEntry) {
        if (assetId == entry.id) return
        assetId = entry.id
        hotX = entry.hotX; hotY = entry.hotY; tint = entry.tint
        bitmap = null
        say("")
        refresh()
        loadBitmap(entry.id)
    }

    private fun currentEntry() = entries.firstOrNull { it.id == assetId }

    private fun importImage(uri: Uri) {
        if (busy) return
        setBusy(true)
        lifecycleScope.launch {
            val result = io {
                val name = CursorEditorMath.cleanName(displayName(uri), getString(R.string.cursor_editor_import_default_name))
                val entry = library.importImage(uri, name)
                val full = library.load(entry.id)
                Triple(entry, full, makeThumb(full))
            }
            setBusy(false)
            result.onSuccess { (entry, full, thumb) ->
                entries = entries.filterNot { it.id == entry.id } + entry
                thumbs[entry.id] = thumb
                assetId = entry.id
                hotX = entry.hotX; hotY = entry.hotY; tint = entry.tint
                bitmap = full
                refresh()
                say(getString(R.string.cursor_editor_imported, entry.name))
            }.onFailure { fail(R.string.cursor_editor_error_import, it) }
        }
    }

    private fun displayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment
    } catch (_: Exception) {
        uri.lastPathSegment
    }

    private fun setBusy(value: Boolean) {
        busy = value
        importButton.isEnabled = !value
        updateApply()
    }

    /** Apply needs a decoded image whenever a custom cursor is selected, so a failed decode cannot be saved. */
    private fun updateApply() {
        applyButton.isEnabled = !busy && (assetId.isEmpty() || bitmap != null)
    }

    private fun renameSelected() {
        val entry = currentEntry() ?: return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
            setText(entry.name)
            selectAll()
            contentDescription = getString(R.string.cursor_editor_rename_field)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.cursor_editor_rename_title)
            .setView(input)
            .setPositiveButton(R.string.cursor_editor_ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty() || name == entry.name) return@setPositiveButton
                lifecycleScope.launch {
                    val renamed = entry.copy(name = name)
                    io { library.update(renamed) }
                        .onSuccess {
                            entries = entries.map { if (it.id == renamed.id) renamed else it }
                            rebuildLibrary()
                            say(getString(R.string.cursor_editor_renamed, name))
                        }
                        .onFailure { fail(R.string.cursor_editor_error_rename, it) }
                }
            }
            .setNegativeButton(R.string.cursor_editor_cancel, null)
            .show()
    }

    private fun confirmDelete() {
        val entry = currentEntry() ?: return
        AlertDialog.Builder(this)
            .setTitle(R.string.cursor_editor_delete_title)
            .setMessage(getString(R.string.cursor_editor_delete_message, entry.name))
            .setPositiveButton(R.string.cursor_editor_delete) { _, _ ->
                lifecycleScope.launch {
                    io { library.delete(entry.id) }
                        .onSuccess {
                            entries = entries.filterNot { it.id == entry.id }
                            thumbs.remove(entry.id)
                            if (assetId == entry.id) selectBuiltIn(true) else refresh()
                            say(getString(R.string.cursor_editor_deleted, entry.name))
                        }
                        .onFailure { fail(R.string.cursor_editor_error_delete, it) }
                }
            }
            .setNegativeButton(R.string.cursor_editor_cancel, null)
            .show()
    }

    private fun resetToDefault() {
        sizeDp = IntSetting.CURSOR_SIZE_DP.default
        sizeBar.progress = sizeDp
        selectBuiltIn(Flag.CURSOR_USE_POINTER_SHAPE.default)
    }

    private fun applyDraft() {
        if (busy || (assetId.isNotEmpty() && bitmap == null)) return
        setBusy(true)
        val id = assetId
        val pointer = pointerShape
        val size = sizeDp
        val stored = currentEntry()
        val edited = stored?.copy(hotX = hotX, hotY = hotY, tint = tint)
        lifecycleScope.launch {
            val result = io {
                if (stored != null && edited != null && edited != stored) library.update(edited)
                // One edit so the cursor service never sees a half-applied style.
                val saved = prefs.edit()
                    .putString(CURSOR_ASSET_KEY, id)
                    .putInt(IntSetting.CURSOR_SIZE_DP.key, size)
                    .putBoolean(Flag.CURSOR_USE_POINTER_SHAPE.key, pointer)
                    .commit()
                check(saved) { "preferences were not written" }
            }
            setBusy(false)
            result.onSuccess { finish() }.onFailure { fail(R.string.cursor_editor_error_save, it) }
        }
    }

    // ---- Rendering the draft ----

    private fun cursorColor() = Color.rgb(
        prefs[IntSetting.CURSOR_COLOR_R], prefs[IntSetting.CURSOR_COLOR_G], prefs[IntSetting.CURSOR_COLOR_B]
    )

    private fun refresh() {
        val custom = assetId.isNotEmpty()
        customCard.visibility = if (custom) View.VISIBLE else View.GONE
        manageRow.visibility = if (custom) View.VISIBLE else View.GONE
        hotEditor.visibility = if (custom) View.VISIBLE else View.GONE
        hotEditor.setImage(bitmap, hotX, hotY, if (tint) cursorColor() else null)
        if (tintSwitch.isChecked != tint) tintSwitch.isChecked = tint
        refreshHotspot()
        refreshSample()
        rebuildLibrary()
        updateApply()
    }

    private fun refreshHotspot() {
        hotReadout.text = getString(
            R.string.cursor_editor_hotspot_value, CursorEditorMath.percent(hotX), CursorEditorMath.percent(hotY)
        )
    }

    private fun refreshSample() {
        sizeLabel.text = getString(R.string.cursor_editor_size, sizeDp)
        val image = if (assetId.isNotEmpty()) bitmap else null
        sample.show(
            sizeDp = sizeDp,
            image = image,
            hotX = hotX,
            hotY = hotY,
            tint = tint,
            pointerShape = pointerShape,
            dotColor = cursorColor(),
            opacityPct = prefs[IntSetting.CURSOR_OPACITY],
            edgePx = dp(prefs[IntSetting.CURSOR_EDGE_DP]).toFloat(),
            edgeColor = Color.rgb(
                prefs[IntSetting.CURSOR_EDGE_COLOR_R], prefs[IntSetting.CURSOR_EDGE_COLOR_G], prefs[IntSetting.CURSOR_EDGE_COLOR_B]
            ),
            edgeOpacityPct = prefs[IntSetting.CURSOR_EDGE_OPACITY]
        )
    }

    private fun nudge(dx: Int, dy: Int) {
        val image = bitmap ?: return
        hotX = CursorEditorMath.nudge(hotX, dx, image.width)
        hotY = CursorEditorMath.nudge(hotY, dy, image.height)
        hotEditor.setImage(image, hotX, hotY, if (tint) cursorColor() else null)
        refreshHotspot()
        refreshSample()
    }

    private fun setHotspot(x: Float, y: Float) {
        hotX = x; hotY = y
        hotEditor.setImage(bitmap, hotX, hotY, if (tint) cursorColor() else null)
        refreshHotspot()
        refreshSample()
    }

    private fun rebuildLibrary() {
        libraryRow.removeAllViews()
        libraryRow.addView(builtInTile(R.string.cursor_editor_builtin_pointer, true))
        libraryRow.addView(builtInTile(R.string.cursor_editor_builtin_dot, false))
        for (entry in entries) {
            val item = tile(entry.name, assetId == entry.id) { selectEntry(entry) }
            (item.getChildAt(0) as FrameLayout).addView(android.widget.ImageView(this).apply {
                setImageBitmap(thumbs[entry.id])
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(dp(THUMB_DP), dp(THUMB_DP), Gravity.CENTER))
            libraryRow.addView(item)
        }
    }

    private fun builtInTile(@StringRes label: Int, pointer: Boolean): View {
        val tile = tile(getString(label), assetId.isEmpty() && pointerShape == pointer) {
            selectBuiltIn(pointer)
        }
        val holder = tile.getChildAt(0) as FrameLayout
        holder.addView(CursorDotView(this).apply {
            setShape(if (pointer) CursorDotView.CursorShape.POINTER else CursorDotView.CursorShape.CIRCLE)
            setColors(cursorColor(), cursorColor())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
        return tile
    }

    /** Library tile: slot 0 is the image holder, slot 1 the name. */
    private fun tile(name: String, selected: Boolean, onClick: () -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(6), dp(6), dp(6), dp(6))
        background = rounded(if (selected) 0xFF16324F.toInt() else UiConstants.Colors.SURFACE_ALT, 10, if (selected) UiConstants.Colors.BUTTON_BG_ACTIVE else 0xFF2E2E2E.toInt())
        contentDescription = getString(R.string.cursor_editor_library_item, name)
        stateDescription = getString(if (selected) R.string.cursor_editor_selected else R.string.cursor_editor_not_selected)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        addView(FrameLayout(context), LinearLayout.LayoutParams(dp(THUMB_DP), dp(THUMB_DP)))
        addView(text(name, UiConstants.Text.CAPTION, UiConstants.Colors.TEXT_PRIMARY).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(THUMB_DP + 16), ViewGroup.LayoutParams.WRAP_CONTENT))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) }
    }

    // ---- View construction ----

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun text(value: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun button(@StringRes label: Int, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        setText(label)
        isAllCaps = false
        setTextColor(UiConstants.Colors.TEXT_EMPHASIS)
        minHeight = dp(48)
        minimumHeight = dp(48)
        stateListAnimator = null
        background = rounded(if (primary) UiConstants.Colors.BUTTON_BG_ACTIVE else 0xFF2C2C2C.toInt(), 10)
        contentDescription = getString(label)
        setOnClickListener { onClick() }
    }

    private fun iconButton(symbol: String, @StringRes description: Int, onClick: () -> Unit) = button(description, onClick = onClick).apply {
        text = symbol
        textSize = 20f
        minWidth = dp(48)
        minimumWidth = dp(48)
    }

    private fun card(vararg children: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = rounded(UiConstants.Colors.SURFACE, 14)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
        children.forEach { addView(it) }
    }

    private fun row(vararg children: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        children.forEach {
            addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            })
        }
    }

    private fun buildUi(): View {
        hotEditor = HotspotEditorView(this).apply {
            contentDescription = getString(R.string.cursor_editor_preview_hotspot)
            onHotspotChanged = { x, y -> setHotspot(x, y) }
        }
        sample = SampleTargetView(this).apply {
            contentDescription = getString(R.string.cursor_editor_preview_sample)
        }
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        val previewColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(8), dp(8))
            addView(text(getString(R.string.cursor_editor_preview_label), UiConstants.Text.SECTION, UiConstants.Colors.TEXT_EMPHASIS, true))
            addView(hotEditor, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, if (landscape) 0 else dp(260), if (landscape) 1f else 0f
            ).apply { topMargin = dp(8); bottomMargin = dp(8) })
            addView(sample, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)).apply {
                topMargin = dp(8)
            })
        }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(if (landscape) 16 else 4), dp(16), dp(8))
            addView(text(getString(R.string.cursor_editor_title), UiConstants.Text.TITLE, UiConstants.Colors.TEXT_EMPHASIS, true).apply {
                setPadding(0, 0, 0, dp(12))
                isFocusable = true
            })
            addView(buildLibraryCard())
            addView(buildSizeCard())
            addView(buildCustomCard())
            status = text("", UiConstants.Text.SUBTITLE, UiConstants.Colors.TEXT_PRIMARY).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                visibility = View.GONE
                setPadding(dp(4), dp(4), dp(4), dp(8))
            }
            addView(status)
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(UiConstants.Colors.SURFACE)
            addView(button(R.string.cursor_editor_reset) { resetToDefault() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
            addView(button(R.string.cursor_editor_cancel) { finish() }, LinearLayout.LayoutParams(dp(120), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
            applyButton = button(R.string.cursor_editor_apply, primary = true) { applyDraft() }
            addView(applyButton, LinearLayout.LayoutParams(dp(120), ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val content: View = if (landscape) {
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(previewColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
                addView(ScrollView(context).apply { addView(controls) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            }
        } else {
            ScrollView(this).apply {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(previewColumn)
                    addView(controls)
                })
            }
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiConstants.Colors.SURFACE_DARK)
            addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            // Targeting SDK 36 draws edge to edge on newer Android, so keep content clear of system bars.
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            }
        }
    }

    private fun buildLibraryCard(): View {
        libraryRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            contentDescription = getString(R.string.cursor_editor_library)
            addView(libraryRow)
        }
        importButton = button(R.string.cursor_editor_import) {
            openDocument.launch(arrayOf("image/png", "image/webp", "image/svg+xml"))
        }
        manageRow = row(
            button(R.string.cursor_editor_rename) { renameSelected() },
            button(R.string.cursor_editor_delete) { confirmDelete() }
        )
        return card(
            text(getString(R.string.cursor_editor_library), UiConstants.Text.SECTION, UiConstants.Colors.TEXT_EMPHASIS, true)
                .apply { setPadding(0, 0, 0, dp(8)) },
            scroller,
            importButton.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(8) }
            },
            text(getString(R.string.cursor_editor_import_hint), UiConstants.Text.CAPTION, UiConstants.Colors.TEXT_SECONDARY),
            manageRow.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(8) }
            }
        )
    }

    private fun buildSizeCard(): View {
        sizeLabel = text("", UiConstants.Text.BODY, UiConstants.Colors.TEXT_PRIMARY)
        val range = IntSetting.CURSOR_SIZE_DP.range
        sizeBar = SeekBar(this).apply {
            min = range.first
            max = range.last
            contentDescription = getString(R.string.cursor_editor_size_slider)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    sizeDp = IntSetting.CURSOR_SIZE_DP.clamp(progress)
                    refreshSample()
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        return card(sizeLabel, sizeBar)
    }

    private fun buildCustomCard(): View {
        tintSwitch = Switch(this).apply {
            text = getString(R.string.cursor_editor_tint)
            setTextColor(UiConstants.Colors.TEXT_PRIMARY)
            minHeight = dp(48)
            contentDescription = getString(R.string.cursor_editor_tint)
            setOnCheckedChangeListener { _, checked ->
                if (tint != checked) {
                    tint = checked
                    hotEditor.setImage(bitmap, hotX, hotY, if (tint) cursorColor() else null)
                    refreshSample()
                }
            }
        }
        hotReadout = text("", UiConstants.Text.BODY, UiConstants.Colors.TEXT_PRIMARY)
        val presets = row(
            button(R.string.cursor_editor_hotspot_center) { setHotspot(0.5f, 0.5f) },
            button(R.string.cursor_editor_hotspot_top_left) { setHotspot(0f, 0f) }
        )
        val nudges = row(
            iconButton("◀", R.string.cursor_editor_nudge_left) { nudge(-1, 0) },
            iconButton("▲", R.string.cursor_editor_nudge_up) { nudge(0, -1) },
            iconButton("▼", R.string.cursor_editor_nudge_down) { nudge(0, 1) },
            iconButton("▶", R.string.cursor_editor_nudge_right) { nudge(1, 0) }
        )
        fun spaced(view: View) = view.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
        }
        customCard = card(
            tintSwitch,
            text(getString(R.string.cursor_editor_tint_hint), UiConstants.Text.CAPTION, UiConstants.Colors.TEXT_SECONDARY),
            spaced(text(getString(R.string.cursor_editor_hotspot), UiConstants.Text.SECTION, UiConstants.Colors.TEXT_EMPHASIS, true)),
            text(getString(R.string.cursor_editor_hotspot_hint), UiConstants.Text.CAPTION, UiConstants.Colors.TEXT_SECONDARY),
            spaced(hotReadout),
            spaced(presets),
            spaced(nudges)
        )
        return customCard
    }

    private companion object {
        const val THUMB_DP = 56
        const val STATE_ASSET = "draft_asset"
        const val STATE_POINTER = "draft_pointer"
        const val STATE_SIZE = "draft_size"
        const val STATE_HOT_X = "draft_hot_x"
        const val STATE_HOT_Y = "draft_hot_y"
        const val STATE_TINT = "draft_tint"
    }
}
