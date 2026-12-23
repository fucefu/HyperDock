package io.github.z1812.hyperdock.log

/**
 * 进程级未捕获异常：先写本模块日志，再交还原处理器（不吞崩溃）。
 *
 * 只做这一件事。之前这里还有「接管 `android.util.Log.println` 把系统日志引一份进文件」的
 * 逻辑（SystemLogBridge），已被移除：它会跟日志线程互相递归，且把宿主进程所有日志都灌进来
 * 会把广播打爆；模块自己的日志走 [LogUtil] 已经足够覆盖排查需要。
 */
object CrashBridge {

    fun installUncaughtHandler(sink: (threadName: String?, error: Throwable?) -> Unit) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { sink(thread?.name, error) }
            if (previous != null) previous.uncaughtException(thread, error)
        }
    }
}
