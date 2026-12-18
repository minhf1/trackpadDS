package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.app.ActivityOptions
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

class MirrorPermissionActivity : ComponentActivity() {
    private lateinit var projectionManager: MediaProjectionManager
    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        // Only proceed when MediaProjection permission is granted and data is present.
        if (result.resultCode == RESULT_OK && result.data != null) {
            startMirrorFlow(result.resultCode, result.data!!)
        }
        finish()
    }

    // Requests MediaProjection permission on launch.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projectionManager = getSystemService(MediaProjectionManager::class.java)
        if (savedInstanceState == null) projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    // Starts the mirror service and launches the mirror activity on a secondary display if available.
    private fun startMirrorFlow(resultCode: Int, data: Intent) {
        val service = PointerService.instance ?: return
        // Never mirror onto the primary display; without a secondary display do not start capture.
        val secondary = secondaryDisplay() ?: return
        if (!service.startMirrorMode(resultCode, data)) return

        val mirrorIntent = Intent(this, MirrorActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            val options = ActivityOptions.makeBasic().apply {
                launchDisplayId = secondary.displayId
            }
            startActivity(mirrorIntent, options.toBundle())
        } catch (error: RuntimeException) {
            // Launch failed: end the session so projection stops and the regular overlays return.
            Log.e("MirrorPermission", "Cannot open mirror activity", error)
            service.mirrorSession?.close()
            return
        }
        scheduleStaleSessionCleanup(service.mirrorSession)
    }

    // Closes only this session if it never got a ready surface. Captures no Activity.
    private fun scheduleStaleSessionCleanup(session: MirrorSession?) {
        if (session == null) return
        Handler(Looper.getMainLooper()).postDelayed({
            if (PointerService.instance?.mirrorSession === session && !session.hasAttachedSurface) {
                Log.w("MirrorPermission", "Mirror surface never became ready; closing session")
                session.close()
            }
        }, STALE_SESSION_TIMEOUT_MS)
    }

    private companion object {
        const val STALE_SESSION_TIMEOUT_MS = 15_000L
    }
}
