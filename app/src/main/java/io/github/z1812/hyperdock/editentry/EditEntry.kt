package io.github.z1812.hyperdock.editentry

import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * 「侧栏编辑态的加号入口」共享协议。
 *
 * - Hook 进程（安全中心 :ui）用 [launch] 拉起模块 App 的指定子页面；
 * - Hook 进程把原生左侧栏应用清单通过模块 App 的 ContentProvider 写进本文件
 *   [STATE_PREFS]，App 页面轮询读取（只读快照）；
 * - App 页面改应用清单时写 PrefKeys.LEFT_DOCK_APPS / LEFT_DOCK_WRITE_SEQ，
 *   由 RemotePreferences 同步到 Hook，再由 Hook 写回原生 global_dock_apps。
 */
object EditEntry {
    /** Intent extra：要直接打开的页面。 */
    const val EXTRA_ROUTE = "hyperdock_edit_route"

    /** 打开「全部应用 → 自定义应用」（白名单未启用时先打开全部应用页）。 */
    const val ROUTE_APPS_FILTER = "apps_filter"

    /** 直接打开新增的「左栏应用」管理页。 */
    const val ROUTE_LEFT_DOCK = "left_dock_apps"

    /** 右侧全部小窗应用底部＋按钮的自建条目 id（不含 hyperdock:: 前缀）。 */
    const val ID_OPEN_APPS_FILTER = "dock_edit_right"

    /** 左侧 dock 底部＋按钮的条目 id。 */
    const val ID_OPEN_LEFT_DOCK = "dock_edit_left"

    const val MODULE_PKG = "io.github.z1812.hyperdock"
    const val MODULE_ACTIVITY = "io.github.z1812.hyperdock.MainActivity"
    const val PROVIDER_AUTHORITY = "io.github.z1812.hyperdock.logs"

    /** Hook → App：投放左侧栏应用清单快照（仅系统 uid / 本 App / 宿主包可调用）。 */
    const val METHOD_DOCK_SNAPSHOT = "put_left_dock_snapshot"
    const val EXTRA_APPS_JSON = "apps_json"
    const val EXTRA_REFRESH_SEQ = "refresh_seq"
    const val EXTRA_WRITE_SEQ = "write_seq"
    const val EXTRA_UPDATED_AT = "updated_at"

    /** App 进程本地保存最近一次快照的 SharedPreferences 文件名。 */
    const val STATE_PREFS = "hyperdock_left_dock_state"

    /**
     * App → 安全中心 Hook 的直接命令通道。
     * 不再只依赖 RemotePreferences 的跨进程变更回调（实测覆盖安装新版模块后，
     * 旧的安全中心进程可能收不到后续变更通知，页面就会一直显示服务未就绪）。
     */
    const val SIDEBAR_PKG = "com.miui.securitycenter"
    const val ACTION_DOCK_COMMAND = "io.github.z1812.hyperdock.action.LEFT_DOCK_COMMAND"
    const val EXTRA_CMD = "cmd"
    const val CMD_REFRESH = "refresh"
    const val CMD_APPLY = "apply"
    const val EXTRA_DOCK_APPS = "dock_apps"

    fun sendDockCommand(
        context: Context,
        cmd: String,
        apps: Collection<String>?,
        refreshSeq: Int,
        writeSeq: Int,
    ) {
        runCatching {
            val intent = Intent(ACTION_DOCK_COMMAND).apply {
                setPackage(SIDEBAR_PKG)
                putExtra(EXTRA_CMD, cmd)
                putExtra(EXTRA_REFRESH_SEQ, refreshSeq)
                putExtra(EXTRA_WRITE_SEQ, writeSeq)
                if (apps != null) putStringArrayListExtra(EXTRA_DOCK_APPS, ArrayList(apps))
            }
            context.sendBroadcast(intent)
        }
    }

    fun isEditEntry(id: String): Boolean =
        id == ID_OPEN_APPS_FILTER || id == ID_OPEN_LEFT_DOCK

    fun isLeftAppsEntry(id: String): Boolean = id == ID_OPEN_LEFT_DOCK

    /** 从 Hook 进程启动模块 App 的指定页面。调用方需保证不会在后台被拦截。 */
    fun launch(context: Context, route: String): Boolean = runCatching {
        val intent = Intent().apply {
            setClassName(MODULE_PKG, MODULE_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(EXTRA_ROUTE, route)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    /**
     * 从原始字符串数组中取出「普通应用」的包名集合：快捷方式（JSON 对象串）保持不动。
     * 普通应用格式为 `pkg,,uid`。
     */
    fun appPackageOf(entry: String?): String? {
        val value = entry?.takeIf { it.isNotBlank() } ?: return null
        if (value.trimStart().startsWith("{")) return null
        return value.substringBefore(",,").takeIf { it.isNotBlank() }
    }

    data class LeftDockSnapshot(
        val appsJson: String,
        val refreshSeq: Int,
        val writeSeq: Int,
        val updatedAt: Long,
    )

    fun readSnapshot(context: Context): LeftDockSnapshot? = runCatching {
        val prefs = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
        val json = prefs.getString(EXTRA_APPS_JSON, null) ?: return null
        LeftDockSnapshot(
            appsJson = json,
            refreshSeq = prefs.getInt(EXTRA_REFRESH_SEQ, -1),
            writeSeq = prefs.getInt(EXTRA_WRITE_SEQ, -1),
            updatedAt = prefs.getLong(EXTRA_UPDATED_AT, 0L),
        )
    }.getOrNull()

    /** App 进程内由 Hook 的 ContentProvider 调用，保存快照供页面读取。 */
    fun writeSnapshot(context: Context, extras: Bundle) {
        val prefs = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(EXTRA_APPS_JSON, extras.getString(EXTRA_APPS_JSON).orEmpty())
            .putInt(EXTRA_REFRESH_SEQ, extras.getInt(EXTRA_REFRESH_SEQ, -1))
            .putInt(EXTRA_WRITE_SEQ, extras.getInt(EXTRA_WRITE_SEQ, -1))
            .putLong(EXTRA_UPDATED_AT, extras.getLong(EXTRA_UPDATED_AT, System.currentTimeMillis()))
            .apply()
    }
}
