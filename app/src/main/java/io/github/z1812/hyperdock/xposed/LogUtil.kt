package io.github.z1812.hyperdock.xposed

import android.content.Context
import io.github.z1812.hyperdock.PrefKeys
import io.github.z1812.hyperdock.log.AppLog
import io.github.z1812.hyperdock.log.HookLog
import io.github.libxposed.api.XposedModule
import java.io.PrintWriter
import java.io.StringWriter

/**
 * 公共日志入口：**一次调用同时写 logcat 与日志文件**。
 *
 * - logcat：保持既有排查习惯（`adb logcat -s HyperDock:D`），LSPosed 日志里也能看到；
 * - 文件：模块 App 直接写 `files/logs/`；Hook 进程（安全中心 / SystemUI）走
 *   [HookLog] → HookLogProvider → 模块 App 落到同一个文件，用户在设置里「日志」页即可
 *   查看、复制、另存，不需要 adb。
 *
 * 级别过滤：**DEBUG / VERBOSE 受「输出调试日志」开关控制；WARN / ERROR 永远写**。
 *
 * ## 一个必须记住的坑（实机验证）
 *
 * 模块 App 进程里 `ConfigManager.module()` 恒为 null。因此旧实现的调试开关在 App 进程
 * 永远读出 `false`，App 侧的 `LogUtil.d(...)` **一条都写不进来**——日志页只剩上手打点的
 * 那几条人头。现在 App 进程改读本地偏好文件 [PrefKeys.DEBUG_LOG]，与设置页开关同源。
 */
object LogUtil {
    const val VERBOSE = 2
    const val DEBUG = 3
    const val INFO = 4
    const val WARN = 5
    const val ERROR = 6
    const val ASSERT = 7

    /** 模块 App 进程接入后的 Context，用于读本地调试开关。 */
    @Volatile
    private var appDebugEnabled: Boolean? = null

    @Volatile
    private var appContext: Context? = null

    fun v(tag: String, message: String, error: Throwable? = null) =
        log(VERBOSE, tag, message, error)

    fun d(tag: String, message: String, error: Throwable? = null) =
        log(DEBUG, tag, message, error)

    fun i(tag: String, message: String, error: Throwable? = null) =
        log(INFO, tag, message, error)

    fun w(tag: String, message: String, error: Throwable? = null) =
        log(WARN, tag, message, error)

    fun e(tag: String, message: String, error: Throwable? = null) =
        log(ERROR, tag, message, error)

    /** 模块 App 启动时调用：绑定上下文并读一次本地调试开关。 */
    fun attachAppContext(context: Context) {
        appContext = context.applicationContext ?: context
        appDebugEnabled = readLocalDebugFlag()
    }

    /** 设置页切换开关时调用，让 App 进程立刻生效。 */
    fun updateAppDebugFlag(enabled: Boolean) {
        appDebugEnabled = enabled
    }

    fun log(priority: Int, tag: String, message: String, error: Throwable? = null) {
        // 调试开关只管 DEBUG/VERBOSE；警告与错误始终保留
        if (priority <= DEBUG && !isDebugEnabled()) return
        val text = if (error == null) message else message + "\n" + stackTrace(error)

        val module = ConfigManager.module()
        if (module != null) {
            log(module, priority, tag, message, error)
        } else {
            // 模块 App 自己进程：没有 XposedModule，直接落文件 + logcat
            writeToFile(priority, tag, text)
            android.util.Log.println(priority, tag, text)
        }
    }

    fun log(
        module: XposedModule,
        priority: Int,
        tag: String,
        message: String,
        error: Throwable? = null,
    ) {
        if (priority <= DEBUG && !isDebugEnabled()) return
        val text = if (error == null) message else message + "\n" + stackTrace(error)
        runCatching { module.log(priority, tag, text) }
        writeToFile(priority, tag, text)
    }

    /**
     * 两个进程两套来源：
     * - Hook 进程：走 RemotePreferences（配置由模块 App 同步过来）；
     * - 模块 App：走本地偏好文件——旧实现错用了 RemotePreferences，导致恒为关闭。
     */
    private fun isDebugEnabled(): Boolean {
        if (ConfigManager.module() != null) return ConfigManager.isDebugLogEnabled()
        return appDebugEnabled ?: readLocalDebugFlag().also { appDebugEnabled = it }
    }

    private fun readLocalDebugFlag(): Boolean = runCatching {
        val ctx = appContext ?: return@runCatching false
        ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).getBoolean(PrefKeys.DEBUG_LOG, false)
    }.getOrDefault(false)

    /** Hook 进程入内存队列（由 HookLog 经 HookLogProvider 交给 App 落盘）；App 进程写自己的私有目录。两条路都不抛异常。 */
    private fun writeToFile(priority: Int, tag: String, text: String) {
        runCatching {
            if (ConfigManager.module() != null) {
                HookLog.of().append(
                    timeMs = System.currentTimeMillis(),
                    tag = tag,
                    message = text,
                    immediate = priority >= WARN,
                )
            } else {
                AppLog.log(tag, text)
            }
        }
    }

    private fun stackTrace(error: Throwable): String {
        val trace = StringWriter()
        PrintWriter(trace).use { error.printStackTrace(it) }
        return trace.toString()
    }

    /** 与 `PrefsRepository.PREFS_NAME` 一致；此处不引用 Compose 层，避免 Hook 进程拉入 UI 类。 */
    private const val PREF_FILE = "HyperDockPreferences"
}

fun XposedModule.log(message: String) {
    LogUtil.log(this, LogUtil.DEBUG, "HyperDock", message)
}

fun XposedModule.logWarn(message: String) =
    LogUtil.log(this, LogUtil.WARN, "HyperDock", message)

fun XposedModule.logError(message: String) =
    LogUtil.log(this, LogUtil.ERROR, "HyperDock", message)

fun log(message: String) {
    LogUtil.d("HyperDock", message)
}

fun logWarn(message: String) =
    LogUtil.w("HyperDock", message)

fun logError(message: String) =
    LogUtil.e("HyperDock", message)
