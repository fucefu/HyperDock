package io.github.z1812.hyperdock.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hook 侧日志队列的纯逻辑回归：批量边界、丢最旧、预览不消费。 */
class HookLogQueueTest {

    @Test
    fun nextBatchIsPreviewOnly() {
        val queue = HookLogQueue()
        queue.add("a")
        queue.add("b")
        assertEquals(listOf("a", "b"), queue.nextBatch())
        // 还没发送成功，行必须还在
        assertEquals(listOf("a", "b"), queue.nextBatch())
        queue.removeFront(1)
        assertEquals(listOf("b"), queue.nextBatch())
    }

    @Test
    fun batchRespectsSizeCap() {
        val queue = HookLogQueue(batchSize = 3)
        repeat(10) { queue.add("line-$it") }
        assertEquals(listOf("line-0", "line-1", "line-2"), queue.nextBatch())
        assertEquals(10, queue.size())
    }

    @Test
    fun batchRespectsCharCap() {
        val queue = HookLogQueue(maxBatchChars = 10)
        queue.add("12345")
        queue.add("67890")
        queue.add("x")
        // 前两行合计 10 字符放得下；第三行再加就超，必须截断批次
        assertEquals(listOf("12345", "67890"), queue.nextBatch())
    }

    @Test
    fun firstLineAlwaysFitsEvenIfOverCap() {
        val queue = HookLogQueue(maxBatchChars = 3, maxLineChars = 100)
        queue.add("long line")
        assertEquals(listOf("long line"), queue.nextBatch())
    }

    @Test
    fun overflowDropsOldestAndCounts() {
        val queue = HookLogQueue(maxPending = 3)
        repeat(5) { queue.add("l$it") }
        assertEquals(listOf("l2", "l3", "l4"), queue.nextBatch())
        assertEquals(2, queue.dropped)
    }

    @Test
    fun oversizedLineIsTruncated() {
        val queue = HookLogQueue(maxLineChars = 5)
        queue.add("abcdefgh")
        assertEquals(listOf("abcde…"), queue.nextBatch())
    }

    @Test
    fun dropFrontCountsAsDropped() {
        val queue = HookLogQueue()
        queue.add("a")
        queue.add("b")
        queue.dropFront(2)
        assertTrue(queue.isEmpty())
        assertEquals(2, queue.dropped)
    }

    @Test
    fun removeFrontNeverOverRemoves() {
        val queue = HookLogQueue()
        queue.add("a")
        queue.removeFront(99)
        assertTrue(queue.isEmpty())
        assertFalse(queue.isEmpty() && queue.nextBatch().isNotEmpty())
    }
}
