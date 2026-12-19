package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Client for the Thor firmware's own root helper ("pservice", binder "PServerBinder").
 * No Shizuku, no su, no manifest permissions. Requires stock firmware with
 * "Force SELinux" OFF (permissive, the default). All calls BLOCK: use from IO threads only.
 */
object PServiceBridge {
    private const val TAG = "PServiceBridge"
    private const val BINDER_NAME = "PServerBinder"
    private const val TX_EXEC = 0
    private const val PROBE_RETRY_MS = 10_000L

    @Volatile private var rootConfirmed = false
    @Volatile private var lastFailedProbe = 0L
    @Volatile private var cachedBinder: IBinder? = null
    private val execLock = Any()
    private val scriptSeq = AtomicLong()

    /** Warm the probe off-thread; never blocks the caller. Called by swap dispatch only after root opt-in, not at service start. */
    fun warmUp() {
        if (rootConfirmed) return
        Thread({ isAvailable() }, "pservice-probe").apply { isDaemon = true }.start()
    }

    /** True only if the daemon answers AND runs us as uid 0. Success is cached; failures retry. */
    fun isAvailable(): Boolean {
        if (rootConfirmed) return true
        synchronized(this) {
            if (rootConfirmed) return true
            val now = SystemClock.uptimeMillis()
            if (now - lastFailedProbe < PROBE_RETRY_MS) return false
            val root = try {
                exec("id")?.contains("uid=0") == true
            } catch (t: Throwable) {
                false
            }
            if (root) rootConfirmed = true else lastFailedProbe = now
            Log.d(TAG, "pservice root available=$root")
            return root
        }
    }

    private fun binder(): IBinder? {
        cachedBinder?.takeIf { it.isBinderAlive }?.let { return it }
        return try {
            val b = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, BINDER_NAME) as? IBinder
            cachedBinder = b
            b
        } catch (t: Throwable) {
            Log.w(TAG, "getService($BINDER_NAME): ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /** Run one short command as root. Returns stdout (FIRST LINE ONLY — firmware quirk), or null. */
    private fun exec(command: String): String? = synchronized(execLock) {
        val b = binder() ?: return@synchronized null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeStringArray(arrayOf(command, "0")) // contract: [cmd, "0"], no interface token
            if (!b.transact(TX_EXEC, data, reply, 0)) null
            else reply.createByteArray()?.toString(Charsets.UTF_8) ?: ""
        } catch (t: Throwable) {
            Log.w(TAG, "transact: ${t.javaClass.simpleName}: ${t.message}")
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /**
     * The daemon drops long commands (~300+ chars) and returns only the first output line,
     * so anything real goes through a unique temp script. Unique file per call: concurrent
     * calls must never overwrite each other's script.
     */
    private fun execScript(context: Context, body: String, label: String): String? {
        val file = File(context.cacheDir, "ps_${label}_${scriptSeq.incrementAndGet()}.sh")
        return try {
            file.writeText(body)
            exec("sh ${file.absolutePath}")?.trim()
        } catch (t: Throwable) {
            Log.w(TAG, "script '$label': ${t.message}")
            null
        } finally {
            file.delete()
        }
    }

    /**
     * Run one of this app's entry-point classes in a root app_process VM.
     * Hidden-API enforcement does not apply there (same as the `am` binary).
     * The tool must print exactly one "OK …" / "ERR …" line; we filter for it.
     */
    fun runEntryPoint(context: Context, className: String, vararg args: String): String? {
        val apk = context.applicationInfo.sourceDir
        val quotedArgs = args.joinToString(" ") { shellQuote(it) }
        val body = "CLASSPATH=${shellQuote(apk)} app_process /system/bin " +
            "${shellQuote(className)} $quotedArgs 2>&1 | grep -m1 -E '^(OK|ERR)'\n"
        return execScript(context, body, className.substringAfterLast('.'))
    }

    /** POSIX single-quote escaping: a quote inside the value cannot break out. */
    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}