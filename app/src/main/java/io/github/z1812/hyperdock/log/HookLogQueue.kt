package io.github.z1812.hyperdock.log

import java.util.ArrayDeque

/**
 * Hook 侧待发送日志的纯逻辑队列（不依赖 Android，方便 JVM 单测）。
 *
 * 规则：
 * - 队列满了丢**最旧**的，保住崩溃前最近的行；
 * - 一批不超过 [batchSize] 行、也不超过 [maxBatchChars] 字符（ContentProvider 的 Binder 事务有 ~1MB 上限，宁可按多批提交）；
 * - 单行超过 [maxLineChars] 截断，防止一条巨型堆栈把整批顶爆；
 * - 「取出」只是 [nextBatch] 预览，发送成功后再 [removeFront]，失败自然留到下一轮重试。
 */
class HookLogQueue(
    private val maxPending: Int = MAX_PENDING,
    private val batchSize: Int = BATCH_SIZE,
    private val maxBatchChars: Int = MAX_BATCH_CHARS,
    private val maxLineChars: Int = MAX_LINE_CHARS,
) {
    private val pending = ArrayDeque<String>()

    /** 累计丢弃行数（队列满 / 超预算）。 */
    var dropped: Int = 0
        private set

    fun add(line: String) {
        val text = if (line.length > maxLineChars) line.take(maxLineChars) + "…" else line
        while (pending.size >= maxPending) {
            pending.removeFirst()
            dropped++
        }
        pending.addLast(text)
    }

    /** 下一批要发的行（不删除）。 */
    fun nextBatch(): List<String> {
        if (pending.isEmpty()) return emptyList()
        val batch = ArrayList<String>(minOf(pending.size, batchSize))
        var chars = 0
        for (line in pending) {
            if (batch.size >= batchSize) break
            if (batch.isNotEmpty() && chars + line.length > maxBatchChars) break
            batch.add(line)
            chars += line.length
        }
        return batch
    }

    /** 发送成功后移除已经发出的前 [count] 行。 */
    fun removeFront(count: Int) {
        repeat(count.coerceAtMost(pending.size)) { pending.removeFirst() }
    }

    /** 超预算时丢弃前 [count] 行并计入丢弃数。 */
    fun dropFront(count: Int) {
        val n = count.coerceAtMost(pending.size)
        repeat(n) { pending.removeFirst() }
        dropped += n
    }

    fun size(): Int = pending.size

    fun isEmpty(): Boolean = pending.isEmpty()

    companion object {
        const val MAX_PENDING = 2_000
        const val BATCH_SIZE = 100
        const val MAX_BATCH_CHARS = 100_000
        const val MAX_LINE_CHARS = 4_000
    }
}
