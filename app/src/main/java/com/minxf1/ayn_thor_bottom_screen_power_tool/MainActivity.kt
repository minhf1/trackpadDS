package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.example.ayn_thor_bottom_screen_power_tool.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Clicking while starting or active stops the overlay; stopped and failed states offer a start. */
internal val OverlayState.stopsOnClick: Boolean
    get() = this == OverlayState.STARTING || this == OverlayState.RUNNING || this == OverlayState.MIRRORING

@StringRes
internal fun OverlayState.statusText(): Int = when (this) {
    OverlayState.STOPPED -> R.string.overlay_status_stopped
    OverlayState.STARTING -> R.string.overlay_status_starting
    OverlayState.RUNNING -> R.string.overlay_status_running
    OverlayState.MIRRORING -> R.string.overlay_status_mirroring
    OverlayState.ERROR -> R.string.overlay_status_error
}

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences(Stores.UI, MODE_PRIVATE) }
    private val ui by lazy { SettingsUi(this, prefs) }
    private val backup by lazy { SettingsBackup(this) }
    private lateinit var notice: LinearLayout
    private lateinit var startBtn: Button
    private lateinit var status: TextView
    private var preferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private val overlayPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(this)) proceedStartFlow()
    }
    private val accessibilityPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (isPointerA11yEnabled()) proceedStartFlow()
    }
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshPermissionNotice()
        if (granted) proceedStartFlow()
    }
    private val backupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) exportSettingsToUri(uri) }
    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) importSettingsFromUri(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backup.seedLayout()
        title = "${getString(R.string.app_name)} v${getAppVersionName()}"

        val padding = UiConstants.Spacing.SCREEN_PADDING
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(UiConstants.Colors.BLACK)
        }

        root.addView(buildBanner(R.string.banner_kofi, "https://ko-fi.com/minxf1", R.drawable.support_me_on_kofi_dark))
        root.addView(ui.space(UiConstants.Spacing.SMALL_GAP))
        root.addView(buildBanner(R.string.banner_discord, "https://discord.gg/MzwXzC4K6s", R.drawable.discord_logo_link))
        root.addView(ui.space(UiConstants.Spacing.SMALL_GAP))

        notice = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(notice)

        status = TextView(this).apply {
            textSize = UiConstants.Text.SUBTITLE
            setTextColor(UiConstants.Colors.TEXT_SECONDARY)
        }
        root.addView(status)
        startBtn = Button(this)
        root.addView(startBtn)
        renderOverlayState(PointerService.state.value)
        root.addView(ui.space(UiConstants.Spacing.SMALL_GAP))

        val sections = SettingsSections(ui)
        val gap = UiConstants.Spacing.SECTION_GAP
        root.addView(sections.buttons())
        root.addView(ui.space(gap))
        root.addView(sections.opacity())
        root.addView(ui.space(gap))
        root.addView(sections.behavior())
        root.addView(ui.space(gap))
        root.addView(sections.size())
        root.addView(ui.space(gap))
        root.addView(sections.backup(
            onBackup = { backupLauncher.launch("overlay_settings.json") },
            onImport = { importLauncher.launch(arrayOf("application/json", "text/plain")) }
        ))

        setContentView(ScrollView(this).apply {
            setBackgroundColor(UiConstants.Colors.BLACK)
            addView(root)
        })

        preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            ui.onPreferenceChanged(key)
        }
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        lifecycleScope.launch {
            PointerService.state.collect { renderOverlayState(it) }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionNotice()
        renderOverlayState(PointerService.state.value)
    }

    override fun onDestroy() {
        preferenceListener?.let { prefs.unregisterOnSharedPreferenceChangeListener(it) }
        preferenceListener = null
        super.onDestroy()
    }

    private fun getAppVersionName(): String = try {
        packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName ?: "?"
    } catch (_: PackageManager.NameNotFoundException) {
        "?"
    }

    private fun isPointerA11yEnabled(): Boolean {
        val am = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any {
            it.resolveInfo.serviceInfo.packageName == packageName &&
                it.resolveInfo.serviceInfo.name.contains("PointerAccessibilityService")
        }
    }

    private fun buildPermissionNotice(): LinearLayout? {
        val missing = buildList {
            if (!Settings.canDrawOverlays(this@MainActivity)) add(R.string.permission_overlay)
            if (!isPointerA11yEnabled()) add(R.string.permission_accessibility)
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                add(R.string.permission_notification)
            }
        }
        if (missing.isEmpty()) return null

        val padding = UiConstants.Spacing.CARD_PADDING
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(UiConstants.Colors.SURFACE)
            addView(TextView(context).apply {
                setText(R.string.permission_title)
                textSize = UiConstants.Text.SECTION
                setTextColor(UiConstants.Colors.WHITE)
            })
            addView(ui.space(UiConstants.Spacing.TINY_GAP))
            for (item in missing) {
                addView(TextView(context).apply {
                    text = "- ${getString(item)}"
                    textSize = UiConstants.Text.SUBTITLE
                    setTextColor(UiConstants.Colors.TEXT_SECONDARY)
                })
            }
        }
    }

    private fun proceedStartFlow() {
        if (!Settings.canDrawOverlays(this)) {
            overlayPermission.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName".toUri()))
            return
        }
        if (!isPointerA11yEnabled()) {
            accessibilityPermission.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startForegroundService(Intent(this, PointerService::class.java))
    }

    private fun refreshPermissionNotice() {
        notice.removeAllViews()
        buildPermissionNotice()?.let {
            notice.addView(it)
            notice.addView(ui.space(UiConstants.Spacing.SMALL_GAP))
        }
    }

    private fun renderOverlayState(state: OverlayState) {
        status.setText(state.statusText())
        if (state.stopsOnClick) {
            startBtn.setText(R.string.stop_overlay)
            startBtn.setOnClickListener { stopService(Intent(this, PointerService::class.java)) }
        } else {
            startBtn.setText(R.string.start_overlay)
            startBtn.setOnClickListener { proceedStartFlow() }
        }
    }

    private fun buildBanner(@StringRes text: Int, url: String, @DrawableRes imageRes: Int): LinearLayout {
        val padding = UiConstants.Spacing.CARD_PADDING
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(UiConstants.Colors.BANNER_BG)
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
            addView(TextView(context).apply {
                setText(text)
                textSize = UiConstants.Text.BANNER
                setTextColor(UiConstants.Colors.TEXT_PRIMARY)
                gravity = Gravity.CENTER_VERTICAL
                setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(ImageView(context).apply {
                setImageResource(imageRes)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ui.px(Dp(UiConstants.Sizes.BANNER_WIDTH)).value,
                    ui.px(Dp(UiConstants.Sizes.BANNER_HEIGHT)).value
                ).apply { marginStart = ui.px(Dp(UiConstants.Spacing.BANNER_ICON_MARGIN)).value }
            })
        }
    }

    // Backup and restore read and write documents, so they run off the main thread.
    private fun exportSettingsToUri(uri: Uri) {
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { backup.export(uri) }.onFailure { Log.w(TAG, "Backup failed", it) }.isSuccess
            }
            toast(if (saved) R.string.backup_done else R.string.backup_failed)
        }
    }

    private fun importSettingsFromUri(uri: Uri) {
        lifecycleScope.launch {
            val restored = withContext(Dispatchers.IO) {
                runCatching { backup.restore(uri) }.onFailure { Log.w(TAG, "Import failed", it) }.isSuccess
            }
            toast(if (restored) R.string.import_done else R.string.import_failed)
            if (restored) recreate()
        }
    }

    private fun toast(@StringRes message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private companion object {
        const val TAG = "TrackpadDS"
    }
}
