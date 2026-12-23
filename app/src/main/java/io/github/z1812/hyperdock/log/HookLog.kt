package io.github.z1812.hyperdock.log

import android.content.Context
import android.net.Uri
import android.os.Bundle
import java.io.File

/**
 * Hook 进程（安全中心 / SystemUI）的日志出口。
 *
 * ## 通路（2026-12-23 重做）
 *
 * Hook 进程拿不到模块的私有目录（uid 1000 写不进 u0_a561 的 0700 目录），也没有别的共享可写路径，
 * 所以**正文经 [HookLogProvider]（ContentProvider）交给模块 App**，由 App 写进
 * `files/logs/`，与 App 自己写的日志合并成同一份文件。
 *
 * 为什么不是广播：MIUI 会拦掉发给未运行 App 的广播（"process is not permitted to auto start"），
 * 只有 App 进程活着才收得到；ContentProvider 走 ActivityManager 的 provider 启动路径。
 *
 * - 攒批：每 [BATCH_INTERVAL_MS] 刷一批，最多 [HookLogQueue.BATCH_SIZE] 行；
 *   WARN/ERROR 立即唤醒刷盘，让错误行尽量活着送到。
 * - 队列有界（[HookLogQueue.MAX_PENDING]），满了丢最旧；每分钟 [BUDGET_BYTES_PER_MINUTE]
 *   字节预算，超了丢当前批并记入 dropped。
 * - 取不到 Context 或调用失败时**不丢行**：留在队列里，下次刷盘再试（[HookContext] 会重试解析）。
 *   解析失败原因（[HookContext.lastSource]）随下一批带给 App。
 * - 本类永不向调用方抛异常：日志不能拖垮宿主。
 *
 * ## 诊断
 *
 * 每次 `attach` 都会追加一条 `hook log ready ...` 的 [LogFormat.PART_HOOK] 行并立即刷出，
 * 即使「调试日志」开关是关的也发——日志页看到 `[Hook]` 行就说明通道整条是通的。
 */
class HookLog private constructor() {

    private val lock = Object()
    private val queue = HookLogQueue()

    @Volatile
    private var contextProvider: (() -> Context?)? = null

    @Volatile
    private var attached = false

    /** 当前进程的短名（从 /proc/self/cmdline 读，如 `securitycenter:ui`）。 */
    @Volatile
    var processLabel: String = ""
        private set

    @Volatile
    private var hostPackage: String = ""

    /** 只在 [lock] 内改。 */
    private var budgetMinute = 0L
    private var budgetBytes = 0L
    private var dirty = false

    @Volatile
    private var firstBatchSentLogged = false

    /**
     * 接到模块主入口的初始化。多次调用只生效一次。
     *
     * @param contextProvider 延迟解析 Context（onPackageLoaded 时 Application 可能还没建好）
     */
    fun attach(contextProvider: () -> Context?, hostPackage: String) {
        synchronized(lock) {
            if (attached) return
            attached = true
            this.contextProvider = contextProvider
            this.hostPackage = hostPackage
            this.processLabel = currentProcessName()
        }
        worker.start()
        // 无论调试开关与否都发一条：这是「Hook → App 日志通道是否打通」的自证行
        append(
            timeMs = System.currentTimeMillis(),
            tag = "HyperDock",
            message = "hook log ready host=$hostPackage pid=${android.os.Process.myPid()} ctx=${HookContext.lastSource}",
            immediate = true,
        )
    }

    /** 记录一行；调用方负责级别过滤（见 LogUtil）。 */
    fun append(timeMs: Long, tag: String, message: String, immediate: Boolean = false) {
        val text = runCatching {
            LogFormat.line(timeMs, LogFormat.PART_HOOK, processLabel.ifEmpty { hostPackage }, tag, message)
        }.getOrNull() ?: return
        synchronized(lock) {
            queue.add(text)
            dirty = true
            if (immediate) (lock as Object).notifyAll()
        }
    }

    /** 进程退出前的最后机会：同步把队列里这一批发出去。 */
    fun flushNow() {
        runCatching { drain() }
    }

    // ───────────────────────── 内部 ─────────────────────────

    /** 串行化 drain：worker 与进程退出前的 flushNow 可能同时触发，避免同一批发两遍。 */
    private val sendLock = Any()

    private fun drain() = synchronized(sendLock) { drainLocked() }

    private fun drainLocked() {
        val now = System.currentTimeMillis()
        // 连续失败（比如模块 App 处于 stopped 状态）时指数退避，避免每 1.5 秒空转
        if (now < nextSendAttemptAt) return

        val batch = synchronized(lock) { queue.nextBatch() }
        if (batch.isEmpty()) return

        val context = contextProvider?.invoke()
        if (context == null) {
            // 取不到 Context：行留在队列里，等下一轮。诊断原因随以后成功的批次带出。
            if (now - lastNoContextLogAt > 10_000L) {
                lastNoContextLogAt = now
                runCatching {
                    android.util.Log.w(
                        "HyperDock",
                        "hook log waiting for context (queued=${synchronized(lock) { queue.size() }}): ${HookContext.lastSource}",
                    )
                }
            }
            return
        }

        val nowMinute = now / MINUTE_MS
        synchronized(lock) {
            if (nowMinute != budgetMinute) {
                budgetMinute = nowMinute
                budgetBytes = 0
            }
            val chars = batch.sumOf { it.length + 1 }
            if (budgetBytes + chars > BUDGET_BYTES_PER_MINUTE) {
                queue.dropFront(batch.size)
                return
            }
            budgetBytes += chars
        }

        if (send(context, batch)) {
            synchronized(lock) { queue.removeFront(batch.size) }
            sendFailureStreak = 0
            nextSendAttemptAt = 0L
            if (!firstBatchSentLogged) {
                firstBatchSentLogged = true
                runCatching {
                    android.util.Log.i(
                        "HyperDock",
                        "hook log first batch sent host=$hostPackage pid=${android.os.Process.myPid()} " +
                            "lines=${batch.size} ctx=${HookContext.lastSource}",
                    )
                }
            }
        } else {
            // 行仍在队列里：退避后再试（队列满时自然会丢最旧）
            if (sendFailureStreak < 6) sendFailureStreak++
            val shift = (sendFailureStreak - 1).coerceIn(0, 5)
            val delayMs = (BATCH_INTERVAL_MS shl shift).coerceAtMost(MAX_RETRY_DELAY_MS)
            nextSendAttemptAt = System.currentTimeMillis() + delayMs
        }
    }

    @Volatile
    private var lastNoContextLogAt = 0L

    @Volatile
    private var nextSendAttemptAt = 0L

    @Volatile
    private var sendFailureStreak = 0

    private fun send(context: Context, batch: List<String>): Boolean = runCatching {
        val text = batch.joinToString("\n")
        val extras = synchronized(lock) {
            Pair(queue.dropped, queue.size())
        }
        val args = Bundle().apply {
            putString(LogPipeProtocol.EXTRA_TEXT, text)
            putString(LogPipeProtocol.EXTRA_HOST, hostPackage)
            putInt(LogPipeProtocol.EXTRA_PID, android.os.Process.myPid())
            putString(LogPipeProtocol.EXTRA_CONTEXT, HookContext.lastSource)
            putInt(LogPipeProtocol.EXTRA_DROPPED, extras.first)
            putInt(LogPipeProtocol.EXTRA_QUEUED, extras.second)
        }
        val result = context.contentResolver.call(
            Uri.parse("content://${LogPipeProtocol.AUTHORITY}"),
            LogPipeProtocol.METHOD_APPEND,
            null,
            args,
        )
        result != null
    }.getOrElse { error ->
        if (sendFailureStreak == 0) {
            runCatching {
                android.util.Log.w(
                    "HyperDock",
                    "hook log provider call failed: ${error.javaClass.simpleName} ${error.message}",
                )
            }
        }
        false
    }

    private val worker: Thread = Thread({
        while (true) {
            try {
                synchronized(lock) {
                    if (!dirty) (lock as Object).wait(BATCH_INTERVAL_MS)
                    dirty = false
                }
                drain()
            } catch (_: Throwable) {
                // 守护线程永不退出
            }
        }
    }, "hyperdock-hook-log").apply { isDaemon = true }

    private fun currentProcessName(): String = runCatching {
        val raw = File("/proc/self/cmdline").readBytes().toString(Charsets.UTF_8)
        raw.takeWhile { it != '\u0000' }.trim()
    }.getOrNull().orEmpty().ifEmpty { hostPackage }

    companion object {
        private const val BATCH_INTERVAL_MS = 1_500L
        private const val MAX_RETRY_DELAY_MS = 30_000L
        private const val MINUTE_MS = 60_000L

        /** 每进程每分钟最多送 256 KB，防止异常循环把调用/存储写爆。 */
        private const val BUDGET_BYTES_PER_MINUTE = 256 * 1024

        @Volatile
        private var instance: HookLog? = null

        fun of(): HookLog = instance ?: synchronized(this) {
            instance ?: HookLog().also { instance = it }
        }
    }
}
