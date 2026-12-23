package io.github.z1812.hyperdock.log

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import io.github.z1812.hyperdock.editentry.EditEntry

/**
 * Hook → 模块 App 的日志入口（manifest 注册的 ContentProvider，exported）。
 *
 * Hook 进程（安全中心 / SystemUI，uid 1000）对 `content://io.github.z1812.hyperdock.logs`
 * 调 `call("append", null, bundle)`；App 进程不在时由系统拉起 App，然后：
 * 1. 把正文交 [AppLog.importLines] 追加进 App 自己的日志文件；
 * 2. 把通道状态（宿主、pid、取 Context 的来源、丢弃行数）记进 [LogPipeState]。
 *
 * 为什么不用广播：MIUI 的 `BroadcastQueueInjector` 会以「process is not permitted to auto start」
 * 丢弃发给未运行 App 的广播（实机验证），只有 App 活着时才收得到；ContentProvider
 * 走 ActivityManager 的 provider 启动路径，不受该限制。
 *
 * 只接受系统 uid 或本模块自己发来的调用，其他应用会收到 SecurityException。
 */
class HookLogProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == EditEntry.METHOD_DOCK_SNAPSHOT) {
            val appContext = context?.applicationContext ?: return null
            if (!isAllowedCaller()) {
                throw SecurityException("uid ${Binder.getCallingUid()} is not allowed to write HyperDock dock state")
            }
            val bundle = extras ?: return null
            EditEntry.writeSnapshot(appContext, bundle)
            return Bundle.EMPTY
        }
        if (method != LogPipeProtocol.METHOD_APPEND) return null
        val appContext = context?.applicationContext ?: return null
        if (!isAllowedCaller()) {
            throw SecurityException("uid ${Binder.getCallingUid()} is not allowed to write HyperDock logs")
        }
        val bundle = extras ?: return null
        ingest(
            context = appContext,
            text = bundle.getString(LogPipeProtocol.EXTRA_TEXT).orEmpty(),
            host = bundle.getString(LogPipeProtocol.EXTRA_HOST).orEmpty(),
            pid = bundle.getInt(LogPipeProtocol.EXTRA_PID, -1),
            contextSource = bundle.getString(LogPipeProtocol.EXTRA_CONTEXT).orEmpty(),
            dropped = bundle.getInt(LogPipeProtocol.EXTRA_DROPPED, 0),
            queued = bundle.getInt(LogPipeProtocol.EXTRA_QUEUED, 0),
        )
        return Bundle.EMPTY
    }

    private fun isAllowedCaller(): Boolean {
        val uid = Binder.getCallingUid()
        if (uid == Process.SYSTEM_UID || uid == Process.myUid()) return true
        val pm = context?.packageManager ?: return false
        val name = runCatching { pm.getNameForUid(uid) }.getOrNull()
        return name in ALLOWED_PACKAGES
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        /** 已知会承载 Hook 的宿主包名（uid 非 1000 时按包名兜底）。 */
        private val ALLOWED_PACKAGES = setOf("com.miui.securitycenter", "com.android.systemui")

        /** 与 [HookLog.send] 的 bundle 键一一对应；跑了就记录状态并写盘，永不抛给调用方。 */
        internal fun ingest(
            context: Context,
            text: String,
            host: String,
            pid: Int,
            contextSource: String,
            dropped: Int,
            queued: Int,
        ) {
            val lines = if (text.isBlank()) 0 else text.count { it == '\n' } + 1
            runCatching {
                LogPipeState.record(
                    context = context,
                    nowMs = System.currentTimeMillis(),
                    host = host,
                    pid = pid,
                    contextSource = contextSource,
                    dropped = dropped,
                    queued = queued,
                    lines = lines,
                )
            }
            runCatching { if (text.isNotBlank()) AppLog.importLines(text) }
        }
    }
}

/** Hook 通道状态（模块 App 侧持久化，供日志页展示）。 */
object LogPipeState {

    private const val PREFS = "hyperdock_log_state"
    private const val KEY_ACTIVE_AT = "hook_active_at"
    private const val KEY_HOST = "host"
    private const val KEY_PID = "pid"
    private const val KEY_CONTEXT = "context_source"
    private const val KEY_DROPPED = "dropped"
    private const val KEY_QUEUED = "queued"
    private const val KEY_BATCHES = "batches"
    private const val KEY_LINES = "lines"

    /** 收到一批 Hook 日志后记录通道状态。 */
    fun record(
        context: Context,
        nowMs: Long,
        host: String,
        pid: Int,
        contextSource: String,
        dropped: Int,
        queued: Int,
        lines: Int,
    ) {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit()
                .putLong(KEY_ACTIVE_AT, nowMs)
                .putString(KEY_HOST, host)
                .putInt(KEY_PID, pid)
                .putString(KEY_CONTEXT, contextSource)
                .putInt(KEY_DROPPED, dropped)
                .putInt(KEY_QUEUED, queued)
                .putInt(KEY_BATCHES, prefs.getInt(KEY_BATCHES, 0) + 1)
                .putInt(KEY_LINES, prefs.getInt(KEY_LINES, 0) + lines)
                .apply()
        }
    }

    data class HookReport(
        val activeAt: Long,
        val host: String,
        val pid: Int,
        val contextSource: String,
        val dropped: Int,
        val queued: Int,
        val batches: Int,
        val lines: Int,
    )

    /** 最近一次 Hook 上报；从未收到过时为 null。 */
    fun lastReport(context: Context): HookReport? = runCatching {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val activeAt = prefs.getLong(KEY_ACTIVE_AT, 0L)
        if (activeAt <= 0L) return null
        HookReport(
            activeAt = activeAt,
            host = prefs.getString(KEY_HOST, "").orEmpty(),
            pid = prefs.getInt(KEY_PID, -1),
            contextSource = prefs.getString(KEY_CONTEXT, "").orEmpty(),
            dropped = prefs.getInt(KEY_DROPPED, 0),
            queued = prefs.getInt(KEY_QUEUED, 0),
            batches = prefs.getInt(KEY_BATCHES, 0),
            lines = prefs.getInt(KEY_LINES, 0),
        )
    }.getOrNull()
}
