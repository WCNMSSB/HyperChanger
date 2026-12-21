// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

/**
 * Pure app-side controller for reading and toggling the auto/hardware-key safe mode flags.
 * Kept free of compile-only Xposed API imports so ModuleSafetyPage can load it safely.
 */
internal data class AutoSafeModeState(
    val systemActive: Boolean = false,
    val homeActive: Boolean = false,
) {
    val anyActive: Boolean get() = systemActive || homeActive
    fun summary(): String = if (anyActive) {
        val parts = buildList {
            if (systemActive) add("系统框架")
            if (homeActive) add("桌面")
        }.joinToString("、")
        "已处于安全模式（$parts）；关闭开关即可退出，重启后恢复"
    } else {
        "当前正常运行；连续崩溃或同时按住音量上+下 2 秒会自动开启"
    }
}

internal object AutoSafeModeControl {
    private const val SYS_FLAG = "/data/system/hc_auto_safe_system"
    private const val SYS_GUARD = "/data/system/hc_crash_guard_system"
    private const val HOME_FLAG = "/data/user/0/com.miui.home/files/hc_home_auto_safe"
    private const val HOME_GUARD = "/data/user/0/com.miui.home/files/hc_home_crash_guard"

    private fun runSu(cmd: String): Pair<Int, String> = runCatching {
        val proc = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText().trim()
        val code = proc.waitFor()
        code to out
    }.getOrDefault(-1 to "")

    fun readState(): AutoSafeModeState {
        val (code, out) = runSu(
            "s=0; h=0; [ -f $SYS_FLAG ] && s=1; [ -f $HOME_FLAG ] && h=1; echo \$s:\$h"
        )
        if (code != 0) return AutoSafeModeState()
        val parts = out.lineSequence().lastOrNull().orEmpty().trim().split(":")
        return AutoSafeModeState(
            systemActive = parts.getOrNull(0) == "1",
            homeActive = parts.getOrNull(1) == "1",
        )
    }

    fun setEnabled(enable: Boolean): Boolean {
        val cmd = if (enable) {
            "mkdir -p /data/user/0/com.miui.home/files && echo manual > $SYS_FLAG && echo manual > $HOME_FLAG"
        } else {
            "rm -f $SYS_FLAG $SYS_GUARD $HOME_FLAG $HOME_GUARD"
        }
        return runSu(cmd).first == 0
    }
}
