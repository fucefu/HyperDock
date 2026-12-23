package io.github.z1812.hyperdock.log

/**
 * Hook → 模块 App 的日志跨进程协议（ContentProvider.call 的 authority / 方法名 / bundle 键）。
 *
 * 为什么不是「Hook 直接写模块的 files/logs」：Hook 跑在宿主进程（uid 1000 system），
 * 模块 App 是普通应用（uid u0_a561），`/data/data/<模块>/files/logs` 是 0700 私有目录，
 * 宿主进程无论如何都写不进去（DAC 直接拒绝，且 Hook 进程没有任何 capability）。
 *
 * 为什么也不是广播：实机验证，MIUI 的 BroadcastQueueInjector 会以
 * 「process is not permitted to auto start」丢掉发给未运行 App 的广播，只有 App 活着才收得到。
 * ContentProvider 走 ActivityManager 的 provider 启动路径，App 不在时由系统拉起它。
 */
object LogPipeProtocol {

    /**
     * 日志 ContentProvider 的 authority。Hook 进程对 `content://<authority>` 调
     * `call("append", ...)`，由系统把模块 App 进程（未运行时）拉起来处理。
     *
     * 为什么不是广播：小米的 `BroadcastQueueInjector` 会以「process is not permitted to auto start」
     * 丢弃发给未运行 App 的广播（实机验证），后台的日志就丢了；ContentProvider 走
     * ActivityManager 的 provider 启动路径，不经过该限制。
     */
    const val AUTHORITY = "io.github.z1812.hyperdock.logs"

    /** ContentProvider.call 的方法名：追加一批日志。 */
    const val METHOD_APPEND = "append"

    /** 多行日志正文（每行已由 [LogFormat.line] 格式化并脱敏）。 */
    const val EXTRA_TEXT = "text"

    /** 发送方宿主包名（com.miui.securitycenter / com.android.systemui）。 */
    const val EXTRA_HOST = "host"

    /** 发送方 pid。 */
    const val EXTRA_PID = "pid"

    /** 取 Context 的来源或失败原因（AndroidAppHelper / ActivityThread... / unresolved(...)）。 */
    const val EXTRA_CONTEXT = "context_source"

    /** 本进程因队列满或超预算累计丢弃的行数。 */
    const val EXTRA_DROPPED = "dropped"

    /** 发送时队列里尚未送出的行数。 */
    const val EXTRA_QUEUED = "queued"
}
