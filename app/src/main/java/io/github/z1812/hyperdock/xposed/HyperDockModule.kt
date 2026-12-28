package io.github.z1812.hyperdock.xposed

import io.github.z1812.hyperdock.xposed.hook.Sidebar.SidebarCloseHook
import io.github.z1812.hyperdock.xposed.hook.Sidebar.SidebarColumnsHook
import io.github.z1812.hyperdock.xposed.hook.Sidebar.SidebarDockSlotHook
import io.github.z1812.hyperdock.xposed.hook.Sidebar.SidebarDefaultExpandHook
import io.github.z1812.hyperdock.xposed.hook.Sidebar.SidebarEditEntryHook
import io.github.z1812.hyperdock.xposed.hook.Sidebar.SidebarShortcutHook
import io.github.z1812.hyperdock.xposed.hook.Sidebar.SidebarQsBridgeHook
import io.github.z1812.hyperdock.xposed.hook.AllAppsLoadPerfHook
import io.github.z1812.hyperdock.log.HookLog
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam

/**
 * 模块主入口，继承 XposedModule。
 * 框架在各目标进程加载时回调 [onPackageLoaded]，由此分发到各子 Hook。
 */
class HyperDockModule : XposedModule() {

    private var configManagerInitialized = false
    private var loggingInitialized = false

    override fun onPackageLoaded(param: PackageLoadedParam) {
        // 此阶段模块自己的类已可用，先用 logcat 打一条「到达」——它是 Hook 通道的第一块基石，
        // 若连它都看不到，说明模块根本没在这个进程里加载（作用域/框架问题，而非日志问题）。
        android.util.Log.i("HyperDock", "onPackageLoaded pkg=${param.packageName}")
        val logReady = initializeLogging(param)
        android.util.Log.i("HyperDock", "logging ready=$logReady pkg=${param.packageName}")
        initializeConfigManager()
        log("onPackageLoaded: pkg=${param.packageName}")

        // 嵌套的 createPackageContext 会再触发一次 onPackageLoaded，此时
        // LoadedApk 刚构造、ClassLoader 还没建好，getDefaultClassLoader() 为 null。
        // 真正那次加载已经装好 Hook，这里直接跳过，否则每个 Hook 都会抛 NPE。
        if (runCatching { param.defaultClassLoader }.getOrNull() == null) {
            log("skip package load without class loader: ${param.packageName}")
            return
        }

        when (param.packageName) {
            "com.miui.securitycenter" -> {
                SidebarDefaultExpandHook.init(this, param)
                SidebarShortcutHook.init(this, param)
                SidebarCloseHook.init(this, param)
                SidebarColumnsHook.init(this, param)
                SidebarDockSlotHook.init(this, param)
                SidebarEditEntryHook.install(this, param)
                AllAppsLoadPerfHook.init(this, param)
            }
            "com.android.systemui" -> {
                SidebarQsBridgeHook.init(this, param)
            }
        }
    }

    private fun initializeConfigManager() {
        if (!configManagerInitialized) {
            ConfigManager.init(this)
            configManagerInitialized = true
        }
    }

    /**
     * 打开本进程的日志出口（内存队列 + ContentProvider 交给模块 App 落盘）。
     *
     * 实测修正：不要再用 `Context.createApplicationContext` 反射（它是抽象实例方法，
     * `invoke(null, ...)` 必抛 `NullPointerException: null receiver`，这就是此前 Hook 日志
     * 一条都出不来的根因）。现在 Context 由 [HookContext] 延迟获取，取不到也不影响队列暂存。
     *
     * @return 是否初始化成功（失败原因打到 logcat，并随模块日志输出）。
     */
    private fun initializeLogging(param: PackageLoadedParam): Boolean {
        if (loggingInitialized) return true
        return runCatching {
            HookLog.of().attach(
                contextProvider = { io.github.z1812.hyperdock.log.HookContext.current() },
                hostPackage = param.packageName,
            )
            loggingInitialized = true
            android.util.Log.i("HyperDock", "hook log attached pkg=${param.packageName}")
            runCatching {
                Runtime.getRuntime().addShutdownHook(Thread { runCatching { HookLog.of().flushNow() } })
            }
            true
        }.getOrElse { error ->
            android.util.Log.w(
                "HyperDock",
                "hook log attach failed: ${error.javaClass.simpleName} ${error.message}",
            )
            false
        }
    }
}
