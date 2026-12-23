package io.github.z1812.hyperdock.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * 日志纯逻辑的回归测试：脱敏与轮转。
 *
 * 这两块一旦写错代价最高——脱敏漏了会把 token 写进分享出去的日志文件，
 * 轮转写错会在用户手机上堆几十 MB。所以只测它们，不测 IO。
 */
class LogFormatTest {

    private val tz = TimeZone.getTimeZone("Asia/Shanghai")

    // ───────────────────────── 文件名 ─────────────────────────

    @Test
    fun fileNamesAreDateBased() {
        val format = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
            .apply { timeZone = tz }
        // 用真实时区换算出来的同一时刻两种格式必须自洽，不把「我算的时刻」当成事实
        val at = 1766400000000L
        assertEquals("hyperdock-" + format.format(java.util.Date(at)).take(10) + ".log", LogFormat.fileNameFor(at, tz))
        val exportStamp = format.format(java.util.Date(at)).replace("-", "")
            .replace(" ", "-").replace(":", "")
        assertEquals("hyperdock-log-$exportStamp.txt", LogFormat.exportFileNameFor(at, tz))
    }

    @Test
    fun onlyOwnLogFilesCount() {
        assertTrue(LogFormat.isLogFileName("hyperdock-2026-01-02.log"))
        assertTrue(LogFormat.isLogFileName("hyperdock-2026-01-02 (1).log"))
        assertTrue(LogFormat.isLogFileName("hyperdock-2026-01-02.txt"))
        assertFalse(LogFormat.isLogFileName("hyperdock_config.json"))
        assertFalse(LogFormat.isLogFileName("other-2026-01-02.log"))
        assertFalse(LogFormat.isLogFileName(null))
        assertEquals("hyperdock-2026-01-02.log", LogFormat.canonicalLogName("hyperdock-2026-01-02 (3).log"))
    }

    // ───────────────────────── 行格式 ─────────────────────────

    @Test
    fun lineHasStampPartAndCompactTag() {
        val text = LogFormat.line(1766400000000L, LogFormat.PART_HOOK, "HyperDock[SidebarExpand]", "open took 120ms")
        assertTrue(text.endsWith("open took 120ms"))
        assertTrue(text.contains("[Hook]"))
        // 前缀只出现一次：tag 已剥成短名，不重复 HyperDock
        assertFalse(text.contains("HyperDock"))
        assertTrue(text.contains("SidebarExpand"))
    }

    @Test
    fun tagIsStrippedWithoutLeftoverBracket() {
        // 回归：2026-12-22 用户日志里出现「App]」，因 normalizeTag 对带方括号写法取了错偏移。
        // 分区 `[App]` 天然含 "App]"，所以必须切出标签列再判断，不能整行 contains。
        val app = LogFormat.line(0L, LogFormat.PART_APP, "HyperDock[App]", "hello")
        val appTag = app.substringAfterLast("[App]").trim().substringBefore(' ')
        assertEquals("标签列应为 App", "App", appTag)

        val hook = LogFormat.line(0L, LogFormat.PART_HOOK, "HyperDock[SidebarExpand]", "hello")
        val hookTag = hook.substringAfterLast("[Hook]").trim().substringBefore(' ')
        assertEquals("标签列应为 SidebarExpand", "SidebarExpand", hookTag)

        // 裸前缀不能被剥成空串
        val bare = LogFormat.line(0L, LogFormat.PART_APP, "HyperDock", "hello")
        val bareTag = bare.substringAfterLast("[App]").trim().substringBefore(' ')
        assertEquals("裸 TAG 不应被剥空", "HyperDock", bareTag)
    }

    @Test
    fun multilineMessageIsFoldedToOneLine() {
        val text = LogFormat.line(0L, LogFormat.PART_APP, "T", "a\nb\rc")
        assertFalse(text.substringAfter("T").contains('\n'))
    }

    // ───────────────────────── 脱敏 ─────────────────────────

    @Test
    fun urlsAreRedacted() {
        val out = LogFormat.redact("launch url failed: https://example.com/p?token=abc")
        assertFalse(out.contains("example.com"))
        assertTrue(out.contains("[uri]"))
    }

    @Test
    fun hyperIslandRecordingLinkIsRedacted() {
        val out = LogFormat.redact("recorder start  https://api.example.cn/job/123/start?sign=zz")
        assertFalse(out.contains("api.example.cn"))
    }

    @Test
    fun secretKeyValuesAreRedacted() {
        val out = LogFormat.redact("body={\"password\":\"hunter2\", \"api_key\": sk-live-123}")
        assertFalse(out.contains("hunter2"))
        assertFalse(out.contains("sk-live-123"))
        assertTrue(out.contains("password"))
    }

    @Test
    fun bearerAndUuidAndHexAreRedacted() {
        val out = LogFormat.redact(
            "hdr=Bearer abc.def-123 id=123e4567-e89b-12d3-a456-426614174000 " +
                "hash=0123456789abcdef0123456789abcdef id2=7e57af1c",
        )
        assertFalse(out.contains("abc.def-123"))
        assertFalse(out.contains("123e4567-e89b"))
        assertFalse(out.contains("0123456789abcdef"))
        // 短随机串（服务 id 之类）必须保留，否则日志不可读
        assertTrue(out.contains("7e57af1c"))
    }

    @Test
    fun ordinaryLogLinesSurviveIntact() {
        val line = "12-22 21:35:01.123 [Hook] SidebarExpand    hooks=${'$'}count applied columns=2 dock=true"
        assertEquals(line, LogFormat.redact(line))
    }

    @Test
    fun logDepthPathsAreNotMistakenForBase64() {
        val out = LogFormat.redact("/data/user/0/io.github.z1812.hyperdock/files/logs/hyperdock-2026-12-22")
        assertTrue(out.contains("hyperdock-2026-12-22"))
        assertFalse(out.contains("[b64]"))
    }

    // ───────────────────────── 轮转 ─────────────────────────

    private fun info(name: String, size: Long, ageMs: Long, now: Long) =
        LogFormat.LogFileInfo(name, size, now - ageMs)

    @Test
    fun rotationDropsExpiredButNeverToday() {
        val now = 1_000_000_000_000L
        val day = 24 * 60 * 60 * 1000L
        val files = listOf(
            info("hyperdock-2026-01-01.log", 1_000, 10 * day, now), // 超龄
            info("hyperdock-2026-01-02.log", 1_000, 3 * day, now), // 保留
            info("hyperdock-2026-01-03.log", 1_000, 0, now), // 今天，永远保留
        )
        val doomed = LogFormat.filesToDelete(files, "hyperdock-2026-01-03.log", now)
        assertEquals(listOf("hyperdock-2026-01-01.log"), doomed)
    }

    @Test
    fun rotationTotalCapDeletesOldestFirst() {
        val now = 1_000_000_000_000L
        val files = listOf(
            info("hyperdock-2026-01-01.log", 400, 5_000, now),
            info("hyperdock-2026-01-02.log", 400, 4_000, now),
            info("hyperdock-2026-01-03.log", 400, 0, now),
        )
        val doomed = LogFormat.filesToDelete(files, "hyperdock-2026-01-03.log", now, maxTotalBytes = 800)
        // 超 800 → 从最旧删，直到不超；今天的绝不删
        assertEquals(listOf("hyperdock-2026-01-01.log"), doomed)
    }

    @Test
    fun rotationIgnoresForeignFiles() {
        val now = 1_000_000_000_000L
        val files = listOf(
            info("notes.txt", 10_000, 0, now),
            info("hyperdock_config.json", 10_000, 0, now),
        )
        assertTrue(LogFormat.filesToDelete(files, "hyperdock-2026-01-03.log", now).isEmpty())
        assertTrue(LogFormat.filesToDelete(emptyList(), "x", now).isEmpty())
        assertTrue(LogFormat.filesToDelete(null, "x", now).isEmpty())
    }
}
