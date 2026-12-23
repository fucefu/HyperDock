package io.github.z1812.hyperdock.log

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * 日志的纯逻辑部分：文件名、行格式、脱敏、轮转判定。
 *
 * 全部是不依赖 Android 的纯函数，单测直接跑在 JVM 上（见 `app/src/test/.../LogFormatTest`）。
 * 这里借鉴 muse-web 的 `AppLog`：先落盘再同步、按天命名、今天永不删、脱敏在写入前完成——
 * 但 HyperDock 的日志来自三个进程（模块 App / 安全中心 / SystemUI），所以行里必须带上
 * 进程与分区前缀，否则三份混在一起分不清谁是谁。
 */
object LogFormat {

    /** 日志根目录名，位于模块 App 的 `files/` 下；hook 进程经共享数据目录写同一处。 */
    const val DIR_NAME = "logs"

    /** 分区前缀：用于在对齐的时间戳之后一眼看出日志来自哪个进程。 */
    const val PART_APP = "[App]"
    const val PART_HOOK = "[Hook]"

    private const val TAG_PREFIX = "HyperDock"
    private const val CRASH_TAG = "Crash"
    private const val CRASH_THREAD_MAX = 64
    private const val FILE_PREFIX = "hyperdock-"

    /** 日志轮转参数：7 天 / 总计 5 MB / 单文件 5 MB。今天的文件永不删。 */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    const val MAX_TOTAL_BYTES = 5L * 1024 * 1024
    const val MAX_FILE_BYTES = 5L * 1024 * 1024

    private val STAMP_FORMAT = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val DAY_FORMAT = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val EXPORT_STAMP_FORMAT = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)

    // ───────────────────────── 命名 ─────────────────────────

    /** 日志主文件名：`hyperdock-yyyy-MM-dd.log`。 */
    fun fileNameFor(timeMs: Long, tz: TimeZone = TimeZone.getDefault()): String =
        filePrefixFor(timeMs, tz) + ".log"

    /** 导出文件名：`hyperdock-log-yyyyMMdd-HHmm.txt`。 */
    fun exportFileNameFor(timeMs: Long, tz: TimeZone = TimeZone.getDefault()): String =
        EXPORT_STAMP_FORMAT.applyTimeZone(tz).format(Date(timeMs)).let { "hyperdock-log-$it.txt" }

    private fun filePrefixFor(timeMs: Long, tz: TimeZone): String =
        "$FILE_PREFIX${DAY_FORMAT.applyTimeZone(tz).format(Date(timeMs))}"

    /**
     * 是否是本模块的日志文件（含历史遗留命名）。日志目录与 hook 进程共用，
     * 里面可能是任意内容，所以只认自己的命名。
     */
    fun isLogFileName(name: String?): Boolean =
        name != null && LOG_NAME.matcher(name).matches()

    /** 去掉平台可能追加的 `(1)` 重名后缀，得到本该叫的名字。 */
    fun canonicalLogName(name: String?): String {
        if (name == null) return ""
        return name.replaceFirst(Regex(" \\(\\d+\\)(\\.(?:txt|log))$"), "$1")
    }

    // 本次命名 + 历史遗留（muse 风格 .txt、旧 .log.txt、MediaStore 的 .pending- 前缀）
    private val LOG_NAME = Pattern.compile(
        "(?:\\.pending-\\d+-)?(?:hyperdock-\\d{4}-\\d{2}-\\d{2}|" +
            FILE_PREFIX + "\\d{4}-\\d{2}-\\d{2})(?: \\(\\d+\\))?\\.(?:log|txt)",
    )

    // ───────────────────────── 行格式 ─────────────────────────

    /**
     * 拼一行日志：`12-22 21:35:01.123 [Hook] SidebarExpand  hooking xxx`。
     *
     * tag 统一带 `HyperDock[` 前缀，这里剥掉以免每行都重复；不带前缀的（如 hook 里的
     * `HyperDock[ConfigManager]`）原样保留。前后各留一个空格做对齐列。
     */
    fun line(timeMs: Long, part: String, tag: String?, message: String?): String {
        val stamp = STAMP_FORMAT.applyTimeZone(TimeZone.getDefault()).format(Date(timeMs))
        val tagText = normalizeTag(tag)
        val body = message.orEmpty().replace('\r', ' ').replace("\n", " | ")
        return "$stamp ${part.padEnd(22)} ${tagText.padEnd(16)} ${redact(body)}"
    }

    /**
     * 带进程名的行：`… [App:com.android.systemui] WM-Processor  …`。
     * 诊断时「是哪台进程在刷屏」是第一手信息，App 侧能直接读到 `Application.processName`。
     */
    fun line(timeMs: Long, part: String, processName: String?, tag: String?, message: String?): String {
        val process = processName?.takeIf { it.isNotBlank() }?.let { shortProcess(it) } ?: return line(timeMs, part, tag, message)
        return line(timeMs, "[${part.trim('[', ']')}:$process]", tag, message)
    }

    /** `com.android.systemui:remoteanim` → `systemui:remoteanim`，只留末两段，够辨识又不啰嗦。 */
    fun shortProcess(processName: String): String {
        val name = processName.substringBefore(':')
        val tail = name.split('.').filter { it.isNotEmpty() }.takeLast(1).firstOrNull() ?: name
        val sub = processName.substringAfter(':', "")
        return if (sub.isEmpty()) tail else "$tail:$sub"
    }

    /**
     * 崩溃行：多行保留（堆栈才是重点），但先经过脱敏，避免把含 token 的 URL、
     * 含用户数据的包名（系统会打 `pkg=` 之类）原样落盘。
     */
    fun crashLine(timeMs: Long, part: String, threadName: String?, throwable: Throwable?): String {
        val stamp = STAMP_FORMAT.applyTimeZone(TimeZone.getDefault()).format(Date(timeMs))
        val thread = (threadName ?: "?").take(CRASH_THREAD_MAX)
        val trace = throwable?.let { error ->
            val sw = java.io.StringWriter()
            error.printStackTrace(java.io.PrintWriter(sw))
            runCatching { redact(sw.toString()) }.getOrDefault("<unprintable>")
        }.orEmpty()
        return "$stamp ${part.padEnd(22)} ${CRASH_TAG.padEnd(16)} thread=$thread\n$trace"
    }

    /**
     * tag 统一剥成短名：`HyperDock[App]` → `App`，`HyperDock[SidebarExpand]` → `SidebarExpand`，
     * `HyperDock` → `HyperDock`。
     *
     * 旧实现只判 `startsWith("HyperDock[")` 却用 `substring(length + 1)` 取尾，
     * 对 `HyperDock[App]` 会得到 `App]`；对裸 `HyperDock` 又因 `removePrefix` 变成空串。
     * 两种写法（带方括号与不带）必须分别处理。
     */
    private fun normalizeTag(tag: String?): String {
        val raw = tag?.trim().orEmpty()
        if (raw.isEmpty()) return TAG_PREFIX
        val bracketed = Regex("^${Regex.escape(TAG_PREFIX)}\\[(.+)]$").find(raw)
        if (bracketed != null) return bracketed.groupValues[1]
        return raw.removePrefix("$TAG_PREFIX ").ifEmpty { TAG_PREFIX }
    }

    // ───────────────────────── 轮转 ─────────────────────────

    /** 轮转判定用的文件快照。 */
    data class LogFileInfo(val name: String, val sizeBytes: Long, val lastModifiedMs: Long)

    /**
     * 该删哪些文件：今天的永不删；先删超龄的，再按最旧优先删到总量不超上限。
     * 非日志文件不参与。
     */
    fun filesToDelete(
        files: List<LogFileInfo>?,
        todayFileName: String,
        nowMs: Long,
        maxAgeMs: Long = MAX_AGE_MS,
        maxTotalBytes: Long = MAX_TOTAL_BYTES,
    ): List<String> {
        if (files.isNullOrEmpty()) return emptyList()
        val doomed = ArrayList<String>()
        val kept = ArrayList<LogFileInfo>()
        var total = 0L
        for (file in files) {
            if (!isLogFileName(file.name)) continue
            val isToday = canonicalLogName(file.name) == todayFileName
            if (!isToday && file.lastModifiedMs > 0 && nowMs - file.lastModifiedMs > maxAgeMs) {
                doomed += file.name
            } else {
                kept += file
                total += file.sizeBytes.coerceAtLeast(0L)
            }
        }
        kept.sortWith(compareBy({ it.lastModifiedMs }, { it.name }))
        for (file in kept) {
            if (total <= maxTotalBytes) break
            if (canonicalLogName(file.name) == todayFileName) continue
            doomed += file.name
            total -= file.sizeBytes.coerceAtLeast(0L)
        }
        return doomed
    }

    // ───────────────────────── 脱敏 ─────────────────────────

    /**
     * 脱敏。HyperDock 的日志里会出现快捷方式的 `$uri`、HyperIsland 的录制链接、
     * 以及用户自己配的 URL——这些可能带 token / 账号，落盘前一律抹掉。
     * 另外也兼容 muse-web 那套（代理链接、UUID、长 hex / base64），
     * 未来若接入类似场景不至于回退。
     */
    fun redact(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var out = URI.matcher(text).replaceAll("[uri]")
        out = PROXY_LINK.matcher(out).replaceAll("$1://[redacted]")
        out = USERINFO.matcher(out).replaceAll("$1://[redacted]@")
        out = BEARER.matcher(out).replaceAll("Bearer [redacted]")
        out = KV_QUOTED.matcher(out).replaceAll("$1$2[redacted]$2")
        out = KV_BARE.matcher(out).replaceAll("$1[redacted]")
        out = UUID_P.matcher(out).replaceAll("[uuid]")
        out = HEX_P.matcher(out).replaceAll("[hex]")
        return maskBase64(out)
    }

    private val SECRET_KEY =
        "[A-Za-z0-9_-]*(?:password|passwd|pwd|token|cookie|secret|authorization" +
            "|api[_-]?key|session|sess|uuid|private[_-]?key|public[_-]?key" +
            "|pbk|sid|credential)[A-Za-z0-9_-]*"

    /** 带 scheme 的完整 URL（去掉尾部标点，避免吃掉句号）。 */
    private val URI = Pattern.compile("(?i)\\b[a-z][a-z0-9+.-]{1,15}://[^\\s\"'<>）)，。；]+")
    private val PROXY_LINK =
        Pattern.compile("(?i)\\b(vless|vmess|ss|ssr|trojan|hysteria2?|hy2|tuic|anytls)://[^\\s\"'<>]+")
    private val USERINFO = Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]*)://[^/\\s@\"']+@")
    private val BEARER = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+")
    private val KV_QUOTED = Pattern.compile(
        "(?i)((?:[\"'])?" + SECRET_KEY + "(?:[\"'])?\\s*[:=]\\s*)([\"'])[^\"']*\\2",
    )
    private val KV_BARE = Pattern.compile(
        "(?i)((?:[\"'])?" + SECRET_KEY + "(?:[\"'])?\\s*[:=]\\s*)[^\\s,;\"'&}\\]]+",
    )
    private val UUID_P =
        Pattern.compile("(?i)\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b")
    private val HEX_P = Pattern.compile("\\b[0-9a-fA-F]{32,}\\b")
    private val B64_P = Pattern.compile("[A-Za-z0-9+/=_-]{32,}")

    /**
     * 长串只有在「数字 + 字母都有、且不是路径」时才当 base64 抹掉；
     * 像 `Download/hyperdock/logs/hyperdock-2026-12-22` 这种路径必须留着，否则日志不可读。
     */
    private fun maskBase64(text: String): String {
        val matcher: Matcher = B64_P.matcher(text)
        val sb = StringBuffer()
        while (matcher.find()) {
            val token = matcher.group()
            val hasDigit = token.any { it.isDigit() }
            val hasLetter = token.any { it.isLetter() }
            val pathLike = token.indexOf('/') >= 0 && token.indexOf('+') < 0 &&
                token.indexOf('=') < 0 && token.matches(Regex("[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)+"))
            matcher.appendReplacement(
                sb,
                Matcher.quoteReplacement(if (hasDigit && hasLetter && !pathLike) "[b64]" else token),
            )
        }
        matcher.appendTail(sb)
        return sb.toString()
    }

    /** 共享的 SimpleDateFormat 非线程安全，此处一律克隆（每次调用新实例的开销可忽略）。 */
    private fun SimpleDateFormat.applyTimeZone(tz: TimeZone?): SimpleDateFormat =
        (clone() as SimpleDateFormat).also { if (tz != null) it.timeZone = tz }
}
