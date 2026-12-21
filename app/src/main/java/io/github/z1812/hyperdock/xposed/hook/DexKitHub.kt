package io.github.z1812.hyperdock.xposed.hook

import io.github.z1812.hyperdock.xposed.ConfigManager
import io.github.z1812.hyperdock.xposed.LogUtil as Log
import org.luckypray.dexkit.DexKitBridge

/**
 * 进程级共享的 DexKit 桥。
 *
 * `DexKitBridge.create()` 每次都重新解析宿主 dex（安全中心几十 MB，耗时几十到几百毫秒），
 * 而各个 Hook 在初始化阶段与滑出路径上原本各建各的桥，同一个进程里要重复解析七八次。
 * 桥本身只读、可并发查询，因此这里按 ClassLoader 缓存一份，全进程复用。
 *
 * 注意：桥不能 close——它要活到进程结束；各调用方也**不能**再在 `use {}` 里关闭它。
 */
internal object DexKitHub {

    private const val TAG = "HyperDock[DexKit]"

    @Volatile private var nativeLoaded = false
    private val bridges = HashMap<ClassLoader, DexKitBridge>()
    private val sourceBridges = HashMap<String, DexKitBridge>()
    private val lock = Any()

    /** 确保 native 库只加载一次；返回是否可用。 */
    fun ensureNative(): Boolean {
        if (nativeLoaded) return true
        return synchronized(lock) {
            if (nativeLoaded) return true
            nativeLoaded = runCatching { System.loadLibrary("dexkit") }.isSuccess
            if (!nativeLoaded) Log.w(TAG, "dexkit native library unavailable")
            nativeLoaded
        }
    }

    /**
     * 取得该 ClassLoader 对应的共享桥；不可用时返回 null（调用方自行兜底）。
     *
     * 首次创建会计时并输出到日志，便于定位「首开慢」是否来自 DexKit 解析。
     */
    fun bridge(loader: ClassLoader): DexKitBridge? {
        bridges[loader]?.let { return it }
        if (!ensureNative()) return null
        return synchronized(lock) {
            bridges[loader]?.let { return it }
            val started = android.os.SystemClock.elapsedRealtime()
            val created = runCatching { DexKitBridge.create(loader, false) }.getOrElse { error ->
                Log.w(TAG, "bridge create failed: ${error.message}")
                return null
            }
            bridges[loader] = created
            Log.i(
                TAG,
                "bridge created for ${loader.javaClass.name} in " +
                    "${android.os.SystemClock.elapsedRealtime() - started}ms (reused by all hooks)",
            )
            created
        }
    }

    /** 宿主类未携带 ClassLoader（bootstrap 类）时的兜底：用模块自身 ClassLoader。 */
    fun moduleLoader(): ClassLoader = DexKitHub::class.java.classLoader ?: ClassLoader.getSystemClassLoader()

    /**
     * 在共享桥上执行一次查询。查询异常不抛给 Hook，统一返回 null，
     * 与原各处 `runCatching { ... }.getOrNull()` 的语义保持一致。
     */
    inline fun <T> query(loader: ClassLoader, block: (DexKitBridge) -> T): T? =
        bridge(loader)?.let { bridge -> runCatching { block(bridge) }.getOrNull() }

    /**
     * 宿主 ClassLoader 解析失败时的兜底：直接按 APK 源文件路径建桥。
     * 与按 ClassLoader 的桥分开缓存，两者格式不同不能混用。
     */
    fun sourceBridge(sourceDir: String): DexKitBridge? {
        sourceBridges[sourceDir]?.let { return it }
        if (!ensureNative()) return null
        return synchronized(lock) {
            sourceBridges[sourceDir]?.let { return it }
            runCatching { DexKitBridge.create(sourceDir) }.getOrElse { error ->
                Log.w(TAG, "source bridge create failed: ${error.message}")
                return null
            }.also { sourceBridges[sourceDir] = it }
        }
    }

    inline fun <T> querySource(sourceDir: String, block: (DexKitBridge) -> T): T? =
        sourceBridge(sourceDir)?.let { bridge -> runCatching { block(bridge) }.getOrNull() }

    /** 是否开启耗时日志（模块设置里的 debug_log，与既有日志开关共用）。 */
    fun perfEnabled(): Boolean = ConfigManager.isDebugLogEnabled()

    /**
     * 滑出路径（主线程）计时。滑出慢是用户直接感知的问题，因此这组计时
     * 与 [timed] 分开，只统计「侧边栏打开」这一次调用内的各段耗时。
     */
    inline fun <T> timedOpen(label: String, block: () -> T): T {
        if (!perfEnabled()) return block()
        val started = android.os.SystemClock.elapsedRealtime()
        return try {
            block()
        } finally {
            Log.i(
                "HyperDock[Perf]",
                "open/$label took ${android.os.SystemClock.elapsedRealtime() - started}ms",
            )
        }
    }

    /** 计时辅助：记录一段初始化/钩子逻辑的耗时，仅在 debug_log 打开时输出。 */
    inline fun <T> timed(label: String, block: () -> T): T {
        if (!perfEnabled()) return block()
        val started = android.os.SystemClock.elapsedRealtime()
        return try {
            block()
        } finally {
            Log.d(TAG, "$label took ${android.os.SystemClock.elapsedRealtime() - started}ms")
        }
    }
}
