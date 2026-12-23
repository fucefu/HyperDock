package io.github.z1812.hyperdock.log

import android.content.Context
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * 模块侧的日志引擎：**落盘 + 状态 + 读取**。
 *
 * 设计参照 muse-web 的 `AppLog`，但按 HyperDock 的实际情况改了两点：
 *
 * 1. **谁写同一个目录**——模块 App 直接写本进程 `files/logs/`；安全中心、SystemUI 两个
 *    Hook 进程经共享数据目录写同一处（见 `HookLog`）。因此一律 `append`，不整份重写，
 *    避免多进程互相覆盖。
 * 2. **崩溃兜底同步写**——进程快死时队列来不及冲刷，[crash] 直接在调用线程写一笔再放行，
 *    保证「界面上崩了」这件事至少留下堆栈。
 *
 * 纪律：任何 IO 异常都吞掉，日志永远不能成为启动失败或界面卡顿的原因。
 */
object AppLog {

    /** 内存里保留的尾部行数由读取端裁剪，这里只控制读多少字节。 */
    private const val READ_TAIL_BYTES = 2L * 1024 * 1024
    private const val QUEUE_CAPACITY = 1024

    private val lock = Any()

    private var executor: ThreadPoolExecutor? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var currentFile: File? = null

    @Volatile
    private var status: String = "not written yet"

    @Volatile
    private var installed = false

    /** 本进程真实进程名（`android:process` 可能让它不等于包名），用于日志分区标记。 */
    @Volatile
    private var processName: String = ""

    /** 只在 [lock] 内改：已清理过的日期，避免每行都扫目录。 */
    private var lastCleanupName: String? = null

    fun install(context: Context) {
        val ctx = context.applicationContext ?: context
        appContext = ctx
        processName = runCatching { ctx.applicationInfo?.processName }.getOrNull().orEmpty()
        synchronized(this) {
            if (executor == null) {
                executor = ThreadPoolExecutor(
                    1, 1, 0L, TimeUnit.MILLISECONDS,
                    ArrayBlockingQueue(QUEUE_CAPACITY),
                    { runnable -> Thread(runnable, "hyperdock-log").apply { isDaemon = true } },
                    // 日志爆量时丢最旧的，绝不反压调用方
                    ThreadPoolExecutor.DiscardOldestPolicy(),
                )
            }
        }
        if (!installed) {
            installed = true
            installCrashHandler()
        }
    }

    /** 接管之后的异常也走这里（同时保留默认处理器，不吞崩溃）。 */
    private fun installCrashHandler() {
        CrashBridge.installUncaughtHandler { threadName, error -> crash(threadName, error) }
        // 只留一条启动人头，便于判断线上装的到底是哪次构建
        log("Startup", "app log ready build=" + io.github.z1812.hyperdock.BuildConfig.BUILD_TIME)
    }

    fun log(tag: String, message: String) {
        val at = System.currentTimeMillis()
        enqueue { append(LogFormat.line(at, LogFormat.PART_APP, processName, tag, message)) }
    }

    /** 崩溃：不走队列，同步尽力写一笔。 */
    fun crash(threadName: String?, throwable: Throwable?) {
        val text = LogFormat.crashLine(System.currentTimeMillis(), LogFormat.PART_APP, threadName, throwable)
        synchronized(lock) { runCatching { appendLocked(text) } }
    }

    /**
     * 把 Hook 进程送来的多行日志原样并入（正文已由 Hook 侧格式化并脱敏）。
     * 入队到单线程执行器，保证与 App 自己的写入串行、不互相踩。
     */
    fun importLines(text: String) {
        if (text.isBlank()) return
        enqueue {
            synchronized(lock) {
                try {
                    appendLocked(text.trimEnd())
                } catch (error: Throwable) {
                    status = "unavailable: ${describe(error)}"
                }
            }
        }
    }

    /** 最近日志（读当前文件尾部）。 */
    fun recentText(): String {
        val file = currentFile ?: return ""
        return runCatching { readTail(file) }.getOrDefault("")
    }

    /** 当前日志文件绝对路径；目录还没建好时返回预期路径。 */
    fun currentPath(): String = runCatching {
        currentFile?.absolutePath
            ?: logDir()?.let { File(it, LogFormat.fileNameFor(System.currentTimeMillis())) }?.absolutePath.orEmpty()
    }.getOrDefault("")

    fun statusText(): String = status

    /** 把已入队的内容冲刷进文件（导出/查看前调用）。 */
    fun flush() {
        val pool = executor ?: return
        runCatching {
            val latch = java.util.concurrent.CountDownLatch(1)
            // 队尾排一个空任务，它执行完即代表前面所有写任务都已执行
            pool.execute { latch.countDown() }
            latch.await(1500, TimeUnit.MILLISECONDS)
        }
    }

    // ───────────────────────── 内部 ─────────────────────────

    private fun enqueue(task: Runnable) {
        runCatching { executor?.execute(task) }
    }

    private fun append(text: String) {
        synchronized(lock) {
            try {
                appendLocked(text)
            } catch (error: Throwable) {
                status = "unavailable: ${describe(error)}"
            }
        }
    }

    private fun appendLocked(text: String) {
        val file = logFile() ?: error("log dir unavailable")
        if (file.length() >= LogFormat.MAX_FILE_BYTES) {
            // 单文件封顶：今天的文件满了就丢新行（不切新文件，否则「今天永不删」会无限增长）
            status = file.absolutePath + " (file full)"
            return
        }
        file.appendBytes((text + "\n").toByteArray(StandardCharsets.UTF_8))
        currentFile = file
        status = file.absolutePath
        cleanupLocked(file)
    }

    private fun logFile(): File? {
        val dir = logDir() ?: return null
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return null
        return File(dir, LogFormat.fileNameFor(System.currentTimeMillis()))
    }

    private fun logDir(): File? {
        val base = appContext?.filesDir ?: return null
        return File(base, LogFormat.DIR_NAME)
    }

    private fun cleanupLocked(todayFile: File) {
        val todayName = todayFile.name
        if (todayName == lastCleanupName) return
        lastCleanupName = todayName
        runCatching {
            val dir = todayFile.parentFile ?: return
            val infos = dir.listFiles()?.mapNotNull { file ->
                if (file.isFile) LogFormat.LogFileInfo(file.name, file.length(), file.lastModified()) else null
            } ?: return
            LogFormat.filesToDelete(infos, todayName, System.currentTimeMillis())
                .forEach { runCatching { File(dir, it).delete() } }
        }
    }

    private fun readTail(file: File): String {
        if (!file.isFile) return ""
        val length = file.length()
        if (length <= 0) return ""
        val start = (length - READ_TAIL_BYTES).coerceAtLeast(0L)
        return file.inputStream().use { input ->
            var skipped = 0L
            while (skipped < start) {
                val n = input.skip(start - skipped)
                if (n <= 0) break
                skipped += n
            }
            input.readBytes().toString(StandardCharsets.UTF_8)
        }
    }

    private fun describe(error: Throwable): String {
        val text = LogFormat.redact(error.javaClass.simpleName + ": " + (error.message ?: ""))
            .replace('\n', ' ')
        return if (text.length > 160) text.take(160) else text
    }
}
