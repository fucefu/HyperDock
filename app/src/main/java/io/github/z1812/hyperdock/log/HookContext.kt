package io.github.z1812.hyperdock.log

import android.content.Context

/**
 * 在 Hook 进程里找一个可用的 [Context]——只为 `contentResolver.call`（把日志批次交给模块 App）。
 *
 * ## 为什么不用 `Context.createApplicationContext(...)`
 *
 * 实机验证：`Context.createApplicationContext` 在 `Context` 上是**抽象实例方法**，
 * 反射 `invoke(null, appInfo, 0)` 直接抛 `NullPointerException: null receiver`，
 * 导致 `initializeLogging()` 整个失败、Hook 侧日志十几年（十几版）一条都出不来。
 *
 * ## 现在走的两条路（依次尝试，任何一条可用即可）
 *
 * 1. `android.app.AndroidAppHelper.currentApplication()`：LSPosed 框架自带，返回宿主 Application；
 * 2. `ActivityThread.currentActivityThread()` → `getApplication()` / `getSystemContext()`。
 *
 * 两条都会失败时返回 null——此时日志仍会进内存队列，下次刷盘再试，不会丢。
 * 解析过程写进 [lastSource]，随日志批次一起回传，日志页能看到到底走到了哪一步。
 */
object HookContext {

    @Volatile
    private var cached: Context? = null

    @Volatile
    var lastSource: String = "unresolved"
        private set

    fun current(): Context? {
        cached?.let { return it }
        val attempts = ArrayList<String>(3)

        // 1) LSPosed 框架自带的旧式助手（内部同样是 ActivityThread 反射，但由框架类加载）
        try {
            val helper = Class.forName("android.app.AndroidAppHelper")
            val app = helper.getMethod("currentApplication").invoke(null) as? Context
            if (app != null) {
                cached = app.applicationContext ?: app
                lastSource = "AndroidAppHelper"
                return cached
            }
            attempts += "AndroidAppHelper=null"
        } catch (t: Throwable) {
            attempts += "AndroidAppHelper=${t.javaClass.simpleName}"
        }

        // 2) ActivityThread.currentActivityThread() → getApplication() / getSystemContext()
        try {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getDeclaredMethod("currentActivityThread").invoke(null)
            if (thread != null) {
                val app = runCatching {
                    at.getDeclaredMethod("getApplication").invoke(thread) as? Context
                }.getOrNull()
                if (app != null) {
                    cached = app.applicationContext ?: app
                    lastSource = "ActivityThread.getApplication"
                    return cached
                }
                val sys = runCatching {
                    at.getDeclaredMethod("getSystemContext").invoke(thread) as? Context
                }.getOrNull()
                if (sys != null) {
                    cached = sys
                    lastSource = "ActivityThread.getSystemContext"
                    return cached
                }
                attempts += "ActivityThread=null"
            } else {
                attempts += "ActivityThread.thread=null"
            }
        } catch (t: Throwable) {
            attempts += "ActivityThread=${t.javaClass.simpleName}"
        }

        val encoded = "unresolved(" + attempts.joinToString("; ") + ")"
        if (lastSource != encoded) {
            // 只在状态变化时打 logcat：Context 没拿到时刷盘线程每 1.5 秒会重试一次
            android.util.Log.w("HyperDock", "hook context unresolved: $encoded")
        }
        lastSource = encoded
        return null
    }
}