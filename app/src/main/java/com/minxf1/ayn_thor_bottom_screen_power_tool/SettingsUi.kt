package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.app.Activity
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.edit
import java.util.Locale
import kotlin.math.roundToInt

@JvmInline value class Dp(val value: Int)
@JvmInline value class Px(val value: Int)

data class SizeBounds(val min: Px, val maxWidth: Px, val maxHeight: Px)

data class ToggleRow(val row: LinearLayout, val toggle: Switch)

/** View factories shared by every settings section. Keeps the toggle and size-input registries for live updates. */
class SettingsUi(val activity: Activity, val prefs: SharedPreferences) {
    private val toggles = mutableMapOf<String, Switch>()
    private val sizeInputs = mutableMapOf<String, EditText>()

    fun px(dp: Dp) = Px(activity.resources.displayMetrics.dpToPx(dp.value))
    fun string(@StringRes id: Int) = activity.getString(id)
    fun space(dp: Int) = TextView(activity).apply { height = dp }

    fun trackpadSizeBounds(): SizeBounds {
        val min = px(Dp(UiConstants.Sizes.TRACKPAD_MIN))
        val (width, height) = (activity.secondaryDisplay() ?: activity.display)
            .realSizePx(activity.resources.displayMetrics)
        return SizeBounds(
            min,
            Px(width.coerceAtLeast(min.value)),
            Px(height.coerceAtLeast(min.value))
        )
    }

    fun buttonSizeRange(): IntRange = activity.resources.displayMetrics.buttonRange()

    /** Mirrors external preference changes (restore, runtime toggles) into visible controls. */
    fun onPreferenceChanged(key: String?) {
        if (key == null) return
        toggles[key]?.let { it.isChecked = prefs.getBoolean(key, it.isChecked) }
        val edit = sizeInputs[key] ?: return
        if (edit.hasFocus()) return
        val value = prefs.getInt(key, edit.text.toString().toIntOrNull() ?: 0)
        if (edit.text.toString() != value.toString()) edit.setText(value.toString())
    }

    fun optionsContainer(paddingTop: Int = UiConstants.Spacing.OPTIONS_TOP) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setPadding(0, paddingTop, 0, 0)
    }

    fun collapseOnClick(header: View, options: View) {
        header.setOnClickListener {
            options.visibility = if (options.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
    }

    private fun LinearLayout.pad(value: Int) = setPadding(value, value, value, value)

    fun sectionHeader(@StringRes title: Int, @StringRes subtitle: Int) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        pad(UiConstants.Spacing.CARD_PADDING)
        setBackgroundColor(UiConstants.Colors.SURFACE_DARK)
        addView(TextView(activity).apply {
            setText(title)
            textSize = UiConstants.Text.TITLE
            setTextColor(UiConstants.Colors.WHITE)
        })
        addView(TextView(activity).apply {
            setText(subtitle)
            textSize = UiConstants.Text.SUBTITLE
            setTextColor(UiConstants.Colors.TEXT_SECONDARY)
        })
    }

    private fun iconView(@DrawableRes res: Int, flip: Boolean, size: Int, endMargin: Int, top: Int = 0) =
        ImageView(activity).apply {
            setImageResource(res)
            setColorFilter(UiConstants.Colors.TEXT_PRIMARY)
            val end = px(Dp(endMargin)).value
            val topPx = px(Dp(top)).value
            layoutParams = LinearLayout.LayoutParams(px(Dp(size)).value, px(Dp(size)).value).apply {
                marginEnd = end
                topMargin = topPx
            }
            if (flip) scaleX = -1f
        }

    private fun fill() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

    fun groupHeader(@StringRes label: Int, @DrawableRes icon: Int, flip: Boolean = false) =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            pad(UiConstants.Spacing.ROW_PADDING)
            setBackgroundColor(UiConstants.Colors.SURFACE)
            addView(iconView(icon, flip, UiConstants.Sizes.ICON, UiConstants.Spacing.ICON_MARGIN))
            addView(TextView(activity).apply {
                textSize = UiConstants.Text.BODY
                setText(label)
                setTextColor(UiConstants.Colors.TEXT_PRIMARY)
                layoutParams = fill()
            })
        }

    fun subgroupHeader(@StringRes title: Int, @StringRes subtitle: Int, @DrawableRes icon: Int, flip: Boolean = false) =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            pad(UiConstants.Spacing.ROW_PADDING)
            setBackgroundColor(UiConstants.Colors.SURFACE_ALT)
            addView(iconView(icon, flip, UiConstants.Sizes.ICON, UiConstants.Spacing.ICON_MARGIN))
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = fill()
                addView(TextView(activity).apply {
                    textSize = UiConstants.Text.SECTION
                    setText(title)
                    setTextColor(UiConstants.Colors.TEXT_EMPHASIS)
                    setTypeface(typeface, Typeface.BOLD)
                })
                addView(TextView(activity).apply {
                    textSize = UiConstants.Text.CAPTION
                    setText(subtitle)
                    setTextColor(UiConstants.Colors.TEXT_SECONDARY)
                })
            })
        }

    /** A collapsible group: header plus options container, returned so the caller can fill the options. */
    fun subgroup(
        @StringRes title: Int, @StringRes subtitle: Int, @DrawableRes icon: Int, flip: Boolean = false
    ): Pair<View, LinearLayout> {
        val header = subgroupHeader(title, subtitle, icon, flip)
        val options = optionsContainer(UiConstants.Spacing.SUBGROUP_TOP)
        collapseOnClick(header, options)
        return header to options
    }

    fun toggleRow(
        label: String, setting: Flag, @DrawableRes icon: Int, flip: Boolean = setting == Flag.SHOW_TRACKPAD_LEFT
    ) = toggleRowWithSwitch(label, setting, icon, flip).row

    fun toggleRow(@StringRes label: Int, setting: Flag, @DrawableRes icon: Int, flip: Boolean = false) =
        toggleRow(string(label), setting, icon, flip)

    fun toggleRowWithSwitch(
        label: String, setting: Flag, @DrawableRes icon: Int, flip: Boolean = false,
        onChange: ((Boolean) -> Unit)? = null
    ): ToggleRow {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            pad(UiConstants.Spacing.ROW_PADDING)
            setBackgroundColor(UiConstants.Colors.SURFACE)
        }
        val enabledColor = ColorStateList.valueOf(UiConstants.Colors.TEXT_SECONDARY)
        val disabledColor = ColorStateList.valueOf(UiConstants.Colors.BLACK)
        val toggle = Switch(activity).apply {
            isChecked = prefs[setting]
            val initial = if (isChecked) enabledColor else disabledColor
            thumbTintList = initial
            trackTintList = initial
            setOnCheckedChangeListener { _, checked ->
                if (prefs[setting] != checked) prefs.edit { putBoolean(setting.key, checked) }
                val color = if (checked) enabledColor else disabledColor
                thumbTintList = color
                trackTintList = color
                onChange?.invoke(checked)
            }
        }
        toggles[setting.key] = toggle
        row.setOnClickListener { if (toggle.isEnabled) toggle.isChecked = !toggle.isChecked }
        row.addView(iconView(icon, flip, UiConstants.Sizes.ICON, UiConstants.Spacing.ICON_MARGIN))
        row.addView(TextView(activity).apply {
            textSize = UiConstants.Text.BODY
            text = label
            setTextColor(UiConstants.Colors.TEXT_PRIMARY)
            layoutParams = fill()
        })
        row.addView(toggle)
        row.addView(space(UiConstants.Spacing.ROW_END_GAP))
        return ToggleRow(row, toggle)
    }

    /** A switch backed by [store] instead of the settings prefs, so it stays out of backup and import. */
    fun storeSwitchRow(
        @StringRes label: Int, @StringRes explanation: Int, @DrawableRes icon: Int,
        store: SharedPreferences, key: String
    ): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            pad(UiConstants.Spacing.ROW_PADDING)
            setBackgroundColor(UiConstants.Colors.SURFACE)
        }
        val toggle = Switch(activity).apply {
            isChecked = store.getBoolean(key, false)
            setOnCheckedChangeListener { _, checked -> store.edit { putBoolean(key, checked) } }
        }
        row.setOnClickListener { toggle.isChecked = !toggle.isChecked }
        row.addView(iconView(icon, false, UiConstants.Sizes.ICON, UiConstants.Spacing.ICON_MARGIN))
        row.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = fill()
            addView(TextView(activity).apply {
                textSize = UiConstants.Text.BODY
                setText(label)
                setTextColor(UiConstants.Colors.TEXT_PRIMARY)
            })
            addView(TextView(activity).apply {
                textSize = UiConstants.Text.CAPTION
                setText(explanation)
                setTextColor(UiConstants.Colors.TEXT_SECONDARY)
            })
        })
        row.addView(toggle)
        row.addView(space(UiConstants.Spacing.ROW_END_GAP))
        return row
    }

    fun intSlider(@StringRes label: Int, setting: IntSetting, @DrawableRes icon: Int? = null, suffix: String = ""): LinearLayout {
        val start = setting.range.first
        val initial = prefs[setting]
        return slider(string(label), icon, setting.range.last - start, initial - start, "$initial$suffix") {
            val value = start + it
            prefs.edit { putInt(setting.key, value) }
            "$value$suffix"
        }
    }

    fun floatSlider(@StringRes label: Int, setting: FloatSetting, @DrawableRes icon: Int): LinearLayout {
        val steps = 100
        val initial = prefs[setting]
        val span = setting.max - setting.min
        val progress = ((initial - setting.min) * steps / span).roundToInt()
        return slider(string(label), icon, steps, progress, format(initial)) {
            val value = setting.min + span * it / steps
            prefs.edit { putFloat(setting.key, value) }
            format(value)
        }
    }

    private fun format(value: Float) = String.format(Locale.US, "%.1f", value)

    private fun slider(
        label: String, @DrawableRes icon: Int?, maximum: Int, initial: Int, caption: String,
        onChange: (Int) -> String
    ): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            pad(UiConstants.Spacing.ROW_PADDING)
            setBackgroundColor(UiConstants.Colors.SURFACE)
        }
        val top = LinearLayout(activity)
        if (icon != null) {
            top.addView(iconView(icon, false, UiConstants.Sizes.ICON_SMALL, UiConstants.Spacing.SMALL_GAP, UiConstants.Spacing.ICON_TOP_MARGIN))
        }
        top.addView(TextView(activity).apply {
            text = label
            textSize = UiConstants.Text.BODY
            setTextColor(UiConstants.Colors.TEXT_PRIMARY)
            layoutParams = fill()
        })
        val value = TextView(activity).apply {
            text = caption
            textSize = UiConstants.Text.SUBTITLE
            setTextColor(UiConstants.Colors.TEXT_SECONDARY)
        }
        top.addView(value)
        row.addView(top)
        row.addView(SeekBar(activity).apply {
            max = maximum
            progress = initial
            progressTintList = ColorStateList.valueOf(UiConstants.Colors.TEXT_SECONDARY)
            thumbTintList = progressTintList
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) value.text = onChange(progress)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        })
        return row
    }

    fun numberInput(@StringRes label: Int, key: String, min: Px, max: Px): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            pad(UiConstants.Spacing.ROW_PADDING)
            setBackgroundColor(UiConstants.Colors.SURFACE)
        }
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextColor(UiConstants.Colors.TEXT_PRIMARY)
            setBackgroundColor(UiConstants.Colors.INPUT_BG)
            val h = px(Dp(UiConstants.Spacing.SMALL_GAP)).value
            val v = px(Dp(UiConstants.Spacing.TINY_GAP)).value
            setPadding(h, v, h, v)
            val initial = if (key == BUTTON_SIZE_KEY) prefs.buttonSize(resources.displayMetrics)
                else prefs.getInt(key, px(Dp(UiConstants.Sizes.DEFAULT_TRACKPAD_SIZE)).value)
            setText(initial.toString())
            setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) commitSize(this, key, min, max) }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    commitSize(this, key, min, max)
                    clearFocus()
                    true
                } else false
            }
            layoutParams = LinearLayout.LayoutParams(
                px(Dp(UiConstants.Sizes.INPUT_WIDTH)).value,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        sizeInputs[key] = input
        row.addView(TextView(activity).apply {
            textSize = UiConstants.Text.BODY
            setText(label)
            setTextColor(UiConstants.Colors.TEXT_PRIMARY)
            layoutParams = fill()
        })
        row.addView(input)
        return row
    }

    private fun commitSize(editText: EditText, key: String, min: Px, max: Px) {
        val clamped = (editText.text.toString().toIntOrNull() ?: min.value).coerceIn(min.value, max.value)
        if (editText.text.toString() != clamped.toString()) editText.setText(clamped.toString())
        prefs.edit { putInt(key, clamped) }
    }

    fun copyPadSize(from: Pad, to: Pad) {
        val bounds = trackpadSizeBounds()
        val fallback = px(Dp(UiConstants.Sizes.DEFAULT_TRACKPAD_SIZE)).value
        val width = prefs.getInt(from.widthKey, fallback).coerceIn(bounds.min.value, bounds.maxWidth.value)
        val height = prefs.getInt(from.heightKey, fallback).coerceIn(bounds.min.value, bounds.maxHeight.value)
        prefs.edit { putInt(to.widthKey, width).putInt(to.heightKey, height) }
        sizeInputs[to.widthKey]?.setText(width.toString())
        sizeInputs[to.heightKey]?.setText(height.toString())
    }
}
