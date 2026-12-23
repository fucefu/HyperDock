package io.github.z1812.hyperdock.xposed.hook.Sidebar

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import io.github.z1812.hyperdock.PrefKeys
import io.github.z1812.hyperdock.editentry.EditEntry
import io.github.z1812.hyperdock.log.HookContext
import io.github.z1812.hyperdock.xposed.ConfigManager
import io.github.z1812.hyperdock.xposed.LogUtil as Log
import io.github.z1812.hyperdock.xposed.hook.BaseHook
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import java.lang.ref.WeakReference
import org.json.JSONArray

/**
 * 侧栏「原地编辑态」的两个＋入口与左侧栏应用清单桥接。
 *
 * 宿主版本：安全中心 13.8.1 / HyperOS 4。相关宿主类：
 * - com.miui.dock.allapps.w     全部应用面板（含 btEdit 铅笔 / btDone 勾）；本 Hook 只捕获实例
 * - d8.d                        左侧栏应用偏好 global_dock_apps 的读写入口
 * - f8.b                        dock_app_status_changed 广播，通知 y7.w 重载 dock 模型
 *
 * 说明：宿主类名在当前版本是稳定的；找不到时不注入也不影响原有侧栏功能。
 */
internal object SidebarEditEntryHook : BaseHook() {
    private const val TAG = "HyperDock[EditEntry]"
    private const val PANEL_CLASS = "com.miui.dock.allapps.w"
    private const val FINISH_DELAY_MS = 450L

    private var module: XposedModule? = null
    private var initialized = false
    @Volatile private var panelRef: WeakReference<Any>? = null
    @Volatile private var hostContext: Context? = null
    private val main = Handler(Looper.getMainLooper())

    override fun getTag(): String = TAG

    fun install(module: XposedModule, param: PackageLoadedParam) {
        val process = runCatching { Application.getProcessName() }.getOrNull().orEmpty()
        val isMain = process.isEmpty() || process == "com.miui.securitycenter"
        val isUi = process.isEmpty() || process == "com.miui.securitycenter:ui"
        if (!isMain && !isUi) return
        val loader = runCatching { param.defaultClassLoader }.getOrNull() ?: return
        this.module = module
        // 桥在主进程与 :ui 进程都装：从设置进入时主进程通常仍在，
        // 不必依赖侧栏 :ui 进程还活着或偏好回调重新送达。
        runCatching { LeftDockBridge.init(module, loader, ::log, ::logWarn) }
            .onFailure { logWarn("left dock bridge install failed (${it.javaClass.simpleName} ${it.message})") }
        // 原地编辑面板在侧栏 :ui 进程；主进程不需要面板 Hook。
        if (!isUi || initialized) return
        initialized = true
        runCatching { onInit(module, param) }
            .onFailure { logWarn("edit entry hook install failed: ${it.javaClass.simpleName} ${it.message}") }
    }

    override fun onInit(module: XposedModule, param: PackageLoadedParam) {
        val loader = runCatching { param.defaultClassLoader }.getOrNull() ?: return
        val panelClass = runCatching { Class.forName(PANEL_CLASS, false, loader) }.getOrNull()
        if (panelClass == null) {
            logWarn("panel class unavailable; edit entries disabled")
            return
        }
        var hooked = 0
        panelClass.declaredConstructors.forEach { ctor ->
            runCatching {
                ctor.isAccessible = true
                module.hook(ctor).intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val self = chain.thisObject
                        if (self != null) {
                            panelRef = WeakReference(self)
                            hostContext = (self as? View)?.context?.applicationContext
                        }
                    }
                    result
                }
                hooked++
            }.onFailure { logWarn("panel constructor hook failed: ${it.message}") }
        }
        log("panel hooks installed=$hooked")
    }

    /**
     * 点＋时：先触发原生「完成」按钮把本次编辑落盘并退出编辑态，
     * 稍等片刻再拉起 HyperDock 页面（避免旧内存列表回写覆盖新配置）。
     */
    fun finishEditAndOpen(context: Context?, route: String) {
        val ctx = hostContext ?: context?.applicationContext ?: HookContext.current()
        main.post {
            val panel = panelRef?.get() as? View
            var clicked = false
            if (panel != null) {
                val panelContext = panel.context
                val doneId = runCatching {
                    panelContext.resources.getIdentifier("btDone", "id", panelContext.packageName)
                }.getOrDefault(0)
                val done = if (doneId != 0) panel.findViewById<View>(doneId) else null
                if (done != null) {
                    clicked = runCatching { done.performClick() }.getOrDefault(false)
                }
            }
            log("finishEdit btDone clicked=$clicked route=$route")
            main.postDelayed({
                val launched = ctx?.let { EditEntry.launch(it, route) } ?: false
                log("open HyperDock route=$route launched=$launched ctx=${ctx?.packageName}")
            }, FINISH_DELAY_MS)
        }
    }

    private fun log(message: String) {
        module?.let { runCatching { Log.log(it, Log.INFO, TAG, message) } }
            ?: android.util.Log.i(TAG, message)
    }

    private fun logWarn(message: String) {
        module?.let { runCatching { Log.log(it, Log.WARN, TAG, message) } }
            ?: android.util.Log.w(TAG, message)
    }
}

/**
 * 左侧栏应用清单桥接（运行在安全中心 :ui 进程内）。
 *
 * 数据源：原生偏好 global_dock_apps（JSON 字符串数组；应用条目 "pkg,,uid"，快捷方式条目为 JSON 对象串）。
 * - 页面打开：App 递增 LEFT_DOCK_REFRESH_SEQ → 这里把当前清单推给模块 App；
 * - 页面勾选：App 写 LEFT_DOCK_APPS + LEFT_DOCK_WRITE_SEQ → 这里按集合合并应用条目（快捷方式原样保留），
 *   写回原生存档后广播 dock_app_status_changed 让 y7.w / 侧栏重载，再回推新快照。
 */
internal object LeftDockBridge {
    private const val TAG = "HyperDock[LeftDockBridge]"
    private const val DOCK_PREFS_CLASS = "d8.d"

    private var module: XposedModule? = null
    private var loader: ClassLoader? = null
    private var logFn: (String) -> Unit = {}
    private var warnFn: (String) -> Unit = {}
    private val main = Handler(Looper.getMainLooper())
    private var lastRefresh = -1
    private var lastWrite = -1
    private var installed = false

    fun init(
        module: XposedModule,
        loader: ClassLoader,
        log: (String) -> Unit,
        warn: (String) -> Unit,
    ) {
        if (installed) return
        installed = true
        this.module = module
        this.loader = loader
        this.logFn = log
        this.warnFn = warn
        // 同步取基线：否则初始化期间的首次配置回调会把「尚未处理过」的写序号
        // 误判成页面刚提交的改动，可能用一份缺失的旧集合重写原生列表。
        lastRefresh = ConfigManager.getInt(PrefKeys.LEFT_DOCK_REFRESH_SEQ, 0)
        lastWrite = ConfigManager.getInt(PrefKeys.LEFT_DOCK_WRITE_SEQ, 0)
        ConfigManager.addChangeListener {
            main.post { poll() }
        }
        registerCommandReceiver()
        log("bridge installed process=${runCatching { Application.getProcessName() }.getOrNull()}")
    }

    private var commandReceiver: BroadcastReceiver? = null
    private var receiverAttempts = 0

    /** App 页面直连命令：refresh 读原生清单回传；apply 带目标集合并立即写回。 */
    private fun registerCommandReceiver() {
        if (commandReceiver != null) return
        val ctx = securityContext()
        if (ctx == null) {
            if (receiverAttempts++ < 20) {
                main.postDelayed({ registerCommandReceiver() }, 500)
            } else {
                warn("command receiver skipped: no context")
            }
            return
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != EditEntry.ACTION_DOCK_COMMAND) return
                val cmd = intent.getStringExtra(EditEntry.EXTRA_CMD).orEmpty()
                val refresh = intent.getIntExtra(EditEntry.EXTRA_REFRESH_SEQ, -1)
                val write = intent.getIntExtra(EditEntry.EXTRA_WRITE_SEQ, -1)
                val apps = intent.getStringArrayListExtra(EditEntry.EXTRA_DOCK_APPS)?.toSet() ?: emptySet()
                main.post { handleCommand(cmd, apps, refresh, write) }
            }
        }
        runCatching {
            ctx.registerReceiver(receiver, IntentFilter(EditEntry.ACTION_DOCK_COMMAND), Context.RECEIVER_EXPORTED)
            commandReceiver = receiver
        }.onFailure { warn("command receiver register failed: ${it.javaClass.simpleName} ${it.message}") }
    }

    private fun handleCommand(cmd: String, apps: Set<String>, refreshSeq: Int, writeSeq: Int) {
        val refresh = if (refreshSeq >= 0) refreshSeq else ConfigManager.getInt(PrefKeys.LEFT_DOCK_REFRESH_SEQ, 0)
        val write = if (writeSeq >= 0) writeSeq else ConfigManager.getInt(PrefKeys.LEFT_DOCK_WRITE_SEQ, 0)
        val current = readNativeEntries() ?: run {
            warn("command $cmd skipped: native dock list unavailable")
            return
        }
        var result = current
        when (cmd) {
            EditEntry.CMD_REFRESH -> Unit
            EditEntry.CMD_APPLY -> {
                val next = mergeApps(current, apps)
                if (next != current) {
                    if (!writeNativeEntries(next)) {
                        warn("command apply failed: native write failed")
                        return
                    }
                    log("command apply desired=${apps.size} old=${current.size} new=${next.size}")
                }
                result = next
            }
            else -> {
                warn("unknown dock command: $cmd")
                return
            }
        }
        lastRefresh = refresh
        lastWrite = write
        pushSnapshot(result, refresh, write)
    }

    private fun poll() {
        val refresh = ConfigManager.getInt(PrefKeys.LEFT_DOCK_REFRESH_SEQ, 0)
        val write = ConfigManager.getInt(PrefKeys.LEFT_DOCK_WRITE_SEQ, 0)
        val refreshChanged = refresh != lastRefresh
        val writeChanged = write != lastWrite
        if (!refreshChanged && !writeChanged) return
        if (lastRefresh < 0 || lastWrite < 0) {
            lastRefresh = refresh
            lastWrite = write
            return
        }

        var entries: List<String>? = null
        if (writeChanged) {
            val desired = ConfigManager.getStringSet(PrefKeys.LEFT_DOCK_APPS, emptySet())
            val current = readNativeEntries()
            if (current == null) {
                warn("apply skipped: native dock list unavailable")
                return
            }
            val next = mergeApps(current, desired)
            if (next != current) {
                if (writeNativeEntries(next)) {
                    entries = next
                    log("apply desired=${desired.size} old=${current.size} new=${next.size}")
                } else {
                    warn("apply failed: native write failed")
                    return
                }
            } else {
                entries = current
            }
        }
        if (entries == null) entries = readNativeEntries() ?: return
        lastRefresh = refresh
        lastWrite = write
        pushSnapshot(entries, refresh, write)
    }

    private fun readNativeEntries(): List<String>? = runCatching {
        val cls = Class.forName(DOCK_PREFS_CLASS, false, loader)
        val method = cls.getDeclaredMethod("u").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val list = method.invoke(null) as? List<String> ?: return@runCatching null
        list.toList()
    }.onFailure { warn("read global_dock_apps failed: ${it.javaClass.simpleName} ${it.message}") }.getOrNull()

    private fun writeNativeEntries(entries: List<String>): Boolean = runCatching {
        val json = JSONArray()
        entries.forEach { json.put(it) }
        val cls = Class.forName(DOCK_PREFS_CLASS, false, loader)
        val write = cls.getDeclaredMethod("C", String::class.java).apply { isAccessible = true }
        write.invoke(null, json.toString())
        val ctx = securityContext()
        if (ctx != null) {
            val broadcast = Class.forName("f8.b", false, loader)
                .getDeclaredMethod("a", Context::class.java).apply { isAccessible = true }
            broadcast.invoke(null, ctx)
        }
        true
    }.onFailure { warn("write global_dock_apps failed: ${it.javaClass.simpleName} ${it.message}") }.getOrDefault(false)

    /** 只动普通应用条目；快捷方式（JSON 对象串）原样保留，应用保持原顺序，新增应用追加在后。 */
    private fun mergeApps(current: List<String>, desired: Set<String>): List<String> {
        val out = ArrayList<String>(current.size + desired.size)
        val remaining = desired.toMutableSet()
        for (entry in current) {
            if (entry.isBlank()) continue
            if (entry.trimStart().startsWith("{")) {
                out.add(entry)
                continue
            }
            val pkg = EditEntry.appPackageOf(entry) ?: continue
            if (pkg in desired) {
                out.add(entry)
                remaining.remove(pkg)
            }
        }
        val ctx = securityContext() ?: return out
        for (pkg in remaining.sorted()) {
            val info = runCatching { ctx.packageManager.getApplicationInfo(pkg, 0) }.getOrNull() ?: continue
            out.add("$pkg,,${info.uid}")
        }
        return out
    }

    private fun pushSnapshot(entries: List<String>, refresh: Int, write: Int) {
        val ctx = HookContext.current() ?: run {
            warn("snapshot skipped: no context")
            return
        }
        runCatching {
            val json = JSONArray()
            entries.forEach { json.put(it) }
            val extras = Bundle().apply {
                putString(EditEntry.EXTRA_APPS_JSON, json.toString())
                putInt(EditEntry.EXTRA_REFRESH_SEQ, refresh)
                putInt(EditEntry.EXTRA_WRITE_SEQ, write)
                putLong(EditEntry.EXTRA_UPDATED_AT, System.currentTimeMillis())
            }
            val uri = Uri.parse("content://${EditEntry.PROVIDER_AUTHORITY}")
            val result = ctx.contentResolver.call(uri, EditEntry.METHOD_DOCK_SNAPSHOT, null, extras)
            log("snapshot pushed entries=${entries.size} refresh=$refresh write=$write ok=${result != null}")
        }.onFailure { warn("snapshot push failed: ${it.javaClass.simpleName} ${it.message}") }
    }

    private fun securityContext(): Context? {
        val fromHost = runCatching {
            val cls = Class.forName("com.miui.securitycenter.Application", false, loader)
            cls.getDeclaredMethod("B").invoke(null) as? Context
        }.getOrNull()
        return fromHost ?: HookContext.current()
    }

    private fun log(message: String) {
        logFn(message)
    }

    private fun warn(message: String) {
        warnFn(message)
    }
}
