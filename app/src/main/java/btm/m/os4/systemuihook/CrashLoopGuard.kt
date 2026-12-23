// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.util.Log
import io.github.libxposed.api.XposedModule
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Global consecutive-crash auto-safe-mode guard.
 *
 * Writes a tiny counter to `/data/system/hc_crash_guard_system` on boot. If `system_server`
 * restarts 3 times within 120 seconds without surviving 20 seconds, creates
 * `/data/system/hc_auto_safe_system` (and attempts `hc_home_auto_safe`) so hooks are disabled
 * globally across scoped processes instead of boot-looping.
 */
internal object CrashLoopGuard {
    private const val TAG = "HyperChangerSafeGuard"
    private const val CRASH_THRESHOLD = 3
    private const val WINDOW_SEC = 120L
    private const val HEALTHY_UPTIME_MS = 20_000L

    private val armed = AtomicBoolean(false)
    private val guardFile = File("/data/system/hc_crash_guard_system")
    private val safeFlagFile = File("/data/system/hc_auto_safe_system")
    private val homeSafeFlagFile = File("/data/user/0/com.miui.home/files/hc_home_auto_safe")

    @JvmStatic
    fun isGlobalSafeModeActive(): Boolean =
        runCatching { safeFlagFile.exists() }.getOrDefault(false)

    @JvmStatic
    fun checkAndArm(module: XposedModule, packageName: String): Boolean {
        // Global check: any scoped package that can read the flag respects safe mode immediately.
        if (isGlobalSafeModeActive()) {
            HookModuleLogger.log(
                module,
                Log.WARN,
                TAG,
                "Global safe mode active (/data/system/hc_auto_safe_system); skipping hooks in $packageName",
            )
            return false
        }
        if (packageName == "com.miui.home") {
            val homeFlag = runCatching { homeSafeFlagFile.exists() }.getOrDefault(false)
            if (homeFlag) {
                HookModuleLogger.log(
                    module,
                    Log.WARN,
                    TAG,
                    "Launcher safe mode active (hc_home_auto_safe); skipping hooks in $packageName",
                )
                return false
            }
        }
        if (packageName != "system") return true

        return runCatching {
            if (!armed.compareAndSet(false, true)) return@runCatching true

            val nowSec = System.currentTimeMillis() / 1000L
            var count = 0
            var lastSec = 0L
            if (guardFile.isFile) {
                val parts = guardFile.readText().trim().split(Regex("\\s+"))
                if (parts.size == 2) {
                    count = parts[0].toIntOrNull() ?: 0
                    lastSec = parts[1].toLongOrNull() ?: 0L
                }
            }
            if (lastSec <= 0L || nowSec < lastSec || (nowSec - lastSec) > WINDOW_SEC) {
                count = 0
            }
            count += 1
            guardFile.writeText("$count $nowSec\n")

            if (count >= CRASH_THRESHOLD) {
                safeFlagFile.writeText("$nowSec $count\n")
                runCatching { safeFlagFile.setReadable(true, false) }
                runCatching {
                    homeSafeFlagFile.parentFile?.mkdirs()
                    homeSafeFlagFile.writeText("$nowSec $count\n")
                }
                HookModuleLogger.log(
                    module,
                    Log.ERROR,
                    TAG,
                    "Crash loop detected ($count system_server restarts within ${WINDOW_SEC}s); entering global auto safe mode",
                )
                return@runCatching false
            }

            Thread({
                runCatching {
                    Thread.sleep(HEALTHY_UPTIME_MS)
                    val doneSec = System.currentTimeMillis() / 1000L
                    guardFile.writeText("0 $doneSec\n")
                }
            }, "hc-crash-guard").apply {
                isDaemon = true
                start()
            }
            true
        }.getOrDefault(true)
    }
}
