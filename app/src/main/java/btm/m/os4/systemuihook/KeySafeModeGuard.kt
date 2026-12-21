// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.KeyEvent
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware-key emergency safe mode guard inside `system_server`.
 *
 * Holding both Volume Up + Volume Down simultaneously for 2 seconds writes
 * `/data/system/hc_auto_safe_system` (and attempts `/data/user/0/com.miui.home/files/hc_home_auto_safe`)
 * so the next reboot disables all HyperChanger system_server and launcher native hooks.
 * Never consumes or alters any key event.
 */
internal object KeySafeModeGuard {
    private const val TAG = "HyperChangerKeySafe"
    private const val HOLD_MS = 2_000L

    private val installed = AtomicBoolean(false)
    private val triggered = AtomicBoolean(false)
    @Volatile private var volUpDown = false
    @Volatile private var volDownDown = false
    @Volatile private var pendingContext: Context? = null

    private val safeSystemFlag = File("/data/system/hc_auto_safe_system")
    private val safeHomeFlag = File("/data/user/0/com.miui.home/files/hc_home_auto_safe")

    private val handlerThread by lazy {
        HandlerThread("hc-key-safe-guard").apply { start() }
    }
    private val handler by lazy { Handler(handlerThread.looper) }

    private val triggerRunnable = Runnable {
        if (!volUpDown || !volDownDown) return@Runnable
        if (!triggered.compareAndSet(false, true)) return@Runnable
        val nowSec = System.currentTimeMillis() / 1000L
        runCatching {
            safeSystemFlag.writeText("$nowSec key_chord\n")
        }
        runCatching {
            safeHomeFlag.parentFile?.mkdirs()
            safeHomeFlag.writeText("$nowSec key_chord\n")
        }
        runCatching {
            val ctx = pendingContext
            val vibrator = ctx?.getSystemService(Vibrator::class.java)
            vibrator?.vibrate(VibrationEffect.createOneShot(250L, VibrationEffect.DEFAULT_AMPLITUDE))
        }
        Log.w(TAG, "Hardware key chord detected (VolUp+VolDown 2s); safe mode flags written for next reboot")
    }

    fun install(module: HyperSystemUiModule, loader: ClassLoader) {
        if (!installed.compareAndSet(false, true)) return
        runCatching {
            val pwmClass = loader.loadClass("com.android.server.policy.PhoneWindowManager")
            val method = pwmClass.getDeclaredMethod(
                "interceptKeyBeforeQueueing",
                KeyEvent::class.java,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            val contextField = runCatching {
                pwmClass.getDeclaredField("mContext").apply { isAccessible = true }
            }.getOrNull()

            module.installHook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:key-safe-mode")
                .intercept { chain ->
                    runCatching {
                        val event = chain.getArg(0) as? KeyEvent
                        if (event != null) {
                            val code = event.keyCode
                            val action = event.action
                            if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
                                if (pendingContext == null && contextField != null && chain.thisObject != null) {
                                    pendingContext = contextField.get(chain.thisObject) as? Context
                                }
                                if (action == KeyEvent.ACTION_DOWN) {
                                    if (code == KeyEvent.KEYCODE_VOLUME_UP) volUpDown = true
                                    if (code == KeyEvent.KEYCODE_VOLUME_DOWN) volDownDown = true
                                    if (volUpDown && volDownDown && !triggered.get()) {
                                        handler.removeCallbacks(triggerRunnable)
                                        handler.postDelayed(triggerRunnable, HOLD_MS)
                                    }
                                } else if (action == KeyEvent.ACTION_UP) {
                                    if (code == KeyEvent.KEYCODE_VOLUME_UP) volUpDown = false
                                    if (code == KeyEvent.KEYCODE_VOLUME_DOWN) volDownDown = false
                                    handler.removeCallbacks(triggerRunnable)
                                }
                            }
                        }
                    }
                    chain.proceed()
                }
            HookModuleLogger.log(module, Log.INFO, TAG, "Installed hardware-key safe mode guard (VolUp+VolDown 2s)")
        }.onFailure { err ->
            installed.set(false)
            HookModuleLogger.log(module, Log.WARN, TAG, "Could not install hardware-key safe mode guard", err)
        }
    }
}
