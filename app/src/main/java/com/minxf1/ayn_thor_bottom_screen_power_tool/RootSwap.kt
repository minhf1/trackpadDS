package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.app.ActivityManager
import android.os.IBinder

/**
 * Root-side swap tool. Launched ONLY by PServiceBridge.runEntryPoint as:
 *   CLASSPATH=<apk> app_process /system/bin com.minxf1.…RootSwap swap <A> <B> [focus] [homePkg]
 *
 * focus: -1 = leave focus alone, -2 = follow the app that was on display A, >=0 = pin that display.
 * homePkg: launcher package to skip when picking tasks ("-" if unknown).
 *
 * Protocol: exactly one stdout line, "OK …" or "ERR …". Runs as uid 0 in a bare VM,
 * so hidden framework APIs resolve freely; exit with Runtime.halt (binder threads
 * would keep a normal exit hanging).
 */
object RootSwap {
    private const val MAX_TASKS = 200
    private const val AUTOMATION_SUFFIX = ".automation"

    /**
     * True for this app's personal and ".automation" test variant package names, by exact
     * equality, so both are protected when coinstalled. Similar prefixes do not match.
     */
    internal fun isSelfPackage(pkg: String?, applicationId: String): Boolean {
        if (pkg == null) return false
        val base = applicationId.removeSuffix(AUTOMATION_SUFFIX)
        return pkg == base || pkg == base + AUTOMATION_SUFFIX
    }

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            if (args.size < 3 || args[0] != "swap") fail("usage: swap <A> <B> [focus] [homePkg]")
            val a = args[1].toIntOrNull() ?: fail("bad display '${args[1]}'")
            val b = args[2].toIntOrNull() ?: fail("bad display '${args[2]}'")
            val focus = args.getOrNull(3)?.toIntOrNull() ?: -1
            val home = args.getOrNull(4)?.takeIf { it != "-" }
            swap(a, b, focus, home)
        } catch (t: Throwable) {
            fail(describe(t)) // reflection can throw linkage Errors, not just Exceptions
        }
    }

    private fun swap(a: Int, b: Int, focusArg: Int, homePkg: String?): Nothing {
        val atm = activityTaskManager()
        val all = tasks(atm)
        val taskA = topOn(all, a, homePkg)
        val taskB = topOn(all, b, homePkg)
        if (taskA == null && taskB == null) fail("no movable task on displays $a/$b")

        if (taskA != null && taskB != null) {
            move(atm, taskA.taskId, b)
            if (!landed(atm, taskA.taskId, b)) fail("task ${taskA.taskId} did not land on $b")
            try {
                move(atm, taskB.taskId, a)
                if (!landed(atm, taskB.taskId, a))
                    throw IllegalStateException("task ${taskB.taskId} did not land on $a")
            } catch (t: Throwable) {
                runCatching { move(atm, taskA.taskId, a) } // recovery: restore the original layout
                val restored = landed(atm, taskA.taskId, a)
                fail((if (restored) "RECOVERED " else "UNRECOVERED ") + describe(t))
            }
            val focusTarget = if (focusArg == -2) b else focusArg
            ok("${taskA.taskId} ${taskB.taskId} " + applyFocus(atm, focusTarget))
        }

        // Only one screen has an app: move it, and send the vacated screen home.
        val mover = taskA ?: taskB!!
        val from = if (taskA != null) a else b
        val to = if (taskA != null) b else a
        move(atm, mover.taskId, to)
        if (!landed(atm, mover.taskId, to)) fail("task ${mover.taskId} did not land on $to")
        goHome(from)
        ok("${mover.taskId} - " + applyFocus(atm, if (focusArg == -2) to else focusArg))
    }

    // ---- framework access (all hidden APIs, all by reflection) ----

    private fun service(name: String, stub: String): Any {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, name) as? IBinder ?: throw IllegalStateException("$name unavailable")
        return Class.forName(stub).getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)!!
    }

    private fun activityTaskManager(): Any =
        service("activity_task", "android.app.IActivityTaskManager\$Stub")

    // getTasks' signature drifts between ROMs (AYN's differs from AOSP 13): resolve by NAME
    // and build arguments from the actual parameter types.
    private fun tasks(atm: Any): List<ActivityManager.RunningTaskInfo> {
        val m = atm.javaClass.methods.firstOrNull { it.name == "getTasks" }
            ?: throw IllegalStateException("getTasks missing on this build")
        val argv = m.parameterTypes.mapIndexed { i, t ->
            when {
                t == Int::class.javaPrimitiveType -> if (i == 0) MAX_TASKS else -1
                t == Boolean::class.javaPrimitiveType -> false
                else -> null
            }
        }.toTypedArray()
        return (m.invoke(atm, *argv) as? List<*>).orEmpty()
            .filterIsInstance<ActivityManager.RunningTaskInfo>()
    }

    private fun move(atm: Any, taskId: Int, display: Int) {
        val m = atm.javaClass.methods.firstOrNull { it.name == "moveRootTaskToDisplay" }
            ?: throw IllegalStateException("moveRootTaskToDisplay missing on this build")
        m.invoke(atm, taskId, display)
    }

    // TaskInfo.displayId / isVisible are @hide fields; readable in this root VM.
    // Lint suppression: these two lookups are confined to the optional root process,
    // field availability varies by firmware, and reads are guarded.
    @Suppress("BlockedPrivateApi")
    private val displayField by lazy {
        runCatching {
            android.app.TaskInfo::class.java.getDeclaredField("displayId").apply { isAccessible = true }
        }.getOrNull()
    }
    @Suppress("BlockedPrivateApi")
    private val visibleField by lazy {
        runCatching {
            android.app.TaskInfo::class.java.getDeclaredField("isVisible").apply { isAccessible = true }
        }.getOrNull()
    }

    private fun displayOf(t: ActivityManager.RunningTaskInfo): Int =
        runCatching { displayField?.getInt(t) ?: -1 }.getOrDefault(-1)

    // Unknown visibility fails closed: the task is treated as not visible.
    private fun isVisible(t: ActivityManager.RunningTaskInfo): Boolean =
        runCatching { visibleField?.getBoolean(t) ?: false }.getOrDefault(false)

    /**
     * True for packages the swap must never move: this app (both variants), the Android
     * framework package, System UI, and the current launcher.
     */
    internal fun isProtectedPackage(pkg: String?, applicationId: String, homePkg: String?): Boolean {
        if (pkg == null) return true
        return isSelfPackage(pkg, applicationId) ||
            pkg == "android" || pkg == "com.android.systemui" ||
            (homePkg != null && pkg == homePkg)
    }

    private fun topOn(
        all: List<ActivityManager.RunningTaskInfo>, display: Int, homePkg: String?
    ): ActivityManager.RunningTaskInfo? =
        all.firstOrNull { t ->
            val top = t.topActivity ?: return@firstOrNull false
            displayOf(t) == display &&
                !isProtectedPackage(
                    top.packageName,
                    com.example.ayn_thor_bottom_screen_power_tool.BuildConfig.APPLICATION_ID,
                    homePkg
                ) &&
                isVisible(t)
        }

    private fun landed(atm: Any, taskId: Int, display: Int): Boolean {
        repeat(2) { round ->
            val t = tasks(atm).firstOrNull { it.taskId == taskId }
            if (t != null && displayOf(t) == display) return true
            if (round == 0) runCatching { Thread.sleep(200) }
        }
        return false
    }

    /** Returns FOCUS_OK / FOCUS_FAIL / FOCUS_LOCKED / FOCUS_SKIP. */
    private fun applyFocus(atm: Any, display: Int): String {
        if (display < 0) return "FOCUS_SKIP"
        // AYN's own Focus Mode can pin the controller to a screen (0=auto, 1=top, 2=bottom).
        // Best-effort: if this ROM exposes getFocusedMode and it is pinned, don't fight the user.
        val pinned = runCatching {
            val wm = service("window", "android.view.IWindowManager\$Stub")
            val get = wm.javaClass.methods.firstOrNull {
                it.name == "getFocusedMode" && it.parameterTypes.isEmpty()
            }
            get?.invoke(wm) as? Int
        }.getOrNull()
        if (pinned != null && pinned != 0) return "FOCUS_LOCKED"
        return try {
            val focusTop = atm.javaClass.methods.firstOrNull {
                it.name == "focusTopTask" && it.parameterTypes.size == 1
            }
            if (focusTop != null) {
                focusTop.invoke(atm, display)
                return "FOCUS_OK"
            }
            val top = tasks(atm).firstOrNull { displayOf(it) == display }?.taskId
                ?: return "FOCUS_FAIL"
            val set = atm.javaClass.methods.firstOrNull { it.name == "setFocusedTask" }
                ?: return "FOCUS_FAIL"
            set.invoke(atm, top)
            "FOCUS_OK"
        } catch (t: Throwable) {
            "FOCUS_FAIL"
        }
    }

    private fun goHome(display: Int) {
        runCatching {
            ProcessBuilder(
                "am", "start", "--display", display.toString(),
                "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME"
            ).redirectErrorStream(true).start().waitFor()
        }
    }

    // ---- output protocol ----

    private fun ok(line: String): Nothing {
        println("OK $line")
        System.out.flush(); System.err.flush()
        Runtime.getRuntime().halt(0)
        throw AssertionError()
    }

    private fun fail(reason: String): Nothing {
        println("ERR $reason")
        System.out.flush(); System.err.flush()
        Runtime.getRuntime().halt(1)
        throw AssertionError()
    }

    private fun describe(t: Throwable): String {
        val parts = mutableListOf<String>()
        var c: Throwable? = t
        while (c != null) {
            parts += "${c.javaClass.simpleName}: ${c.message}"
            c = c.cause
        }
        return parts.joinToString(" | ").replace('\n', ' ')
    }
}