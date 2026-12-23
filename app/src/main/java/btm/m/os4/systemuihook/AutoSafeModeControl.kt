// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

/**
 * Pure app-side controller for reading and toggling global/auto/hardware-key safe mode flags.
 * Uses `su -M -c` so mount-namespace isolation never hides `/data/user/<userId>/...` files.
 */
internal data class AutoSafeModeState(
    val systemActive: Boolean = false,
    val homeActive: Boolean = false,
    val otherScopeActive: Boolean = false,
) {
    val anyActive: Boolean get() = systemActive || homeActive || otherScopeActive
    fun summary(): String = if (anyActive) {
        val parts = buildList {
            if (systemActive) add("全局/系统框架")
            if (homeActive) add("桌面")
            if (otherScopeActive) add("其他作用域")
        }.joinToString("、")
        "已处于安全模式（$parts）；关闭开关可清除全部安全模式与崩溃保护文件"
    } else {
        "当前正常运行；连续崩溃或同时按住音量上+下 2 秒会自动全局开启并关闭总开关"
    }
}

internal object AutoSafeModeControl {
    private const val SYS_FLAG = "/data/system/hc_auto_safe_system"
    private const val SYS_GUARD = "/data/system/hc_crash_guard_system"
    private const val HOME_FLAG = "/data/user/0/com.miui.home/files/hc_home_auto_safe"
    private const val HOME_GUARD = "/data/user/0/com.miui.home/files/hc_home_crash_guard"

    private fun runSu(cmd: String): Pair<Int, String> = runCatching {
        val proc = ProcessBuilder("su", "-M", "-c", cmd).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText().trim()
        val code = proc.waitFor()
        code to out
    }.getOrDefault(-1 to "")

    fun readState(): AutoSafeModeState {
        val (code, out) = runSu(
            """
            s=0; h=0; o=0;
            [ -f $SYS_FLAG ] && s=1;
            for f in /data/system/hc_auto_safe_*; do [ -f "\$f" ] && s=1; done;
            for f in /data/user/*/com.miui.home/files/hc_home_auto_safe /data/user_de/*/com.miui.home/files/hc_home_auto_safe; do [ -f "\$f" ] && h=1; done;
            for f in /data/user/*/*/files/hc_auto_safe* /data/user_de/*/*/files/hc_auto_safe*; do [ -f "\$f" ] && o=1; done;
            echo "\$s:\$h:\$o"
            """.trimIndent().replace("
", " ")
        )
        if (code != 0) return AutoSafeModeState()
        val parts = out.lineSequence().lastOrNull().orEmpty().trim().split(":")
        return AutoSafeModeState(
            systemActive = parts.getOrNull(0) == "1",
            homeActive = parts.getOrNull(1) == "1",
            otherScopeActive = parts.getOrNull(2) == "1",
        )
    }

    fun setEnabled(enable: Boolean): Boolean {
        val cmd = if (enable) {
            "mkdir -p /data/user/0/com.miui.home/files && echo manual > $SYS_FLAG && chmod 0644 $SYS_FLAG && echo manual > $HOME_FLAG && chmod 0600 $HOME_FLAG"
        } else {
            "rm -f $SYS_FLAG $SYS_GUARD /data/system/hc_auto_safe_* /data/system/hc_crash_guard_* " +
                "/data/user/*/com.miui.home/files/hc_home_auto_safe /data/user/*/com.miui.home/files/hc_home_crash_guard " +
                "/data/user_de/*/com.miui.home/files/hc_home_auto_safe /data/user_de/*/com.miui.home/files/hc_home_crash_guard " +
                "/data/user/*/*/files/hc_auto_safe* /data/user/*/*/files/hc_crash_guard* " +
                "/data/user_de/*/*/files/hc_auto_safe* /data/user_de/*/*/files/hc_crash_guard*"
        }
        return runSu(cmd).first == 0
    }
}
