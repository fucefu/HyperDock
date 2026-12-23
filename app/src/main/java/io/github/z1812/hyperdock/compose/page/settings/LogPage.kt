package io.github.z1812.hyperdock.compose.page.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.z1812.hyperdock.HyperDockApp
import io.github.z1812.hyperdock.R
import io.github.z1812.hyperdock.compose.component.DetailPage
import io.github.z1812.hyperdock.compose.component.SectionTitle
import io.github.z1812.hyperdock.compose.component.SettingsActionWithArrow
import io.github.z1812.hyperdock.log.AppLog
import io.github.z1812.hyperdock.log.LogFormat
import io.github.z1812.hyperdock.log.LogPipeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

/** 页面轮询节拍：每秒读一次日志尾与 Hook 通道状态。 */
private const val POLL_MS = 1_000L
private const val PREVIEW_LINES = 400

/** 预览框高度，固定不变——日志再多也只在框内滚动。 */
private val PREVIEW_HEIGHT = 300.dp

/** 独立查看窗口高度：占屏幕主体，上下留白避免贴边。 */
private val VIEWER_HEIGHT = 460.dp

/**
 * 日志详情页（设置 → 杂项 → 日志）。
 *
 * 与 muse-web 的日志弹窗同构：顶部显示文件真实状态，下面是日志，
 * 底部是复制、另存、分享、清空——区别在于 HyperDock 的日志由三个进程共同写入
 * （Hook 进程经 HookLogProvider 交给 App，最终都落到同一个文件）。
 *
 * 刷新机制（2026-12-23 简化）：页面每 1 秒读一次日志尾与 Hook 通道状态（先 flush 队列）。
 * 不再注册会话/广播提醒——页面只在用户盯着时轮询，足够且实现更简单。
 */
@Composable
internal fun LogPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarState = remember { SnackbarHostState() }
    var pendingExport by remember { mutableStateOf<String?>(null) }
    /** 点了「清空」后记下的内容长度：只影响预览，文件不动。 */
    var hiddenBefore by remember { mutableIntStateOf(0) }
    /** 独立大窗口（点「最近日志」标题右侧的按钮打开）。 */
    var viewerOpen by remember { mutableStateOf(false) }

    // 每秒读一次日志尾与 Hook 通道状态；flush 保证 App 自己队列里刚写的行已落盘
    val snapshot by produceState(LogSnapshot("", 0L, null)) {
        while (true) {
            value = withContext(Dispatchers.IO) {
                AppLog.flush() // 只在 IO 线程里等，绝不卡 UI
                val report = LogPipeState.lastReport(context)
                LogSnapshot(AppLog.recentText(), report?.activeAt ?: 0L, report)
            }
            delay(POLL_MS)
        }
    }
    val content = snapshot.text
    val hookSeen = snapshot.hookSeenAt
    val report = snapshot.report

    val visible = if (hiddenBefore in 1..content.length) content.substring(hiddenBefore) else content
    val preview = remember(visible) { tailLines(visible, PREVIEW_LINES) }

    val emptyText = stringResource(R.string.log_empty)
    val copiedText = stringResource(R.string.log_copied)
    val savedText = stringResource(R.string.log_saved)
    val saveFailedText = stringResource(R.string.log_save_failed)
    val clearedText = stringResource(R.string.log_cleared)

    fun toast(message: String) {
        scope.launch { snackbarState.showSnackbar(message) }
    }

    fun snapshot(onReady: (String) -> Unit) {
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                AppLog.flush()
                AppLog.recentText()
            }
            if (text.isBlank()) toast(emptyText) else onReady(text)
        }
    }

    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val data = pendingExport
        pendingExport = null
        if (uri == null || data == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")
                        ?.bufferedWriter(Charsets.UTF_8)
                        ?.use { it.write(data) }
                        ?: error("cannot open output stream")
                }
            }.isSuccess
            toast(if (ok) savedText else saveFailedText)
        }
    }

    DetailPage(
        title = stringResource(R.string.log_title),
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbarState) },
    ) {
        item {
            SectionTitle(stringResource(R.string.log_status))
            Card(modifier = Modifier.fillMaxWidth()) {
                StatusRow(
                    title = stringResource(R.string.log_status_file),
                    summary = AppLog.statusText(),
                )
                StatusRow(
                    title = stringResource(R.string.log_status_hook),
                    summary = hookStatusText(context, hookSeen),
                )
                StatusRow(
                    title = stringResource(R.string.log_status_sink),
                    summary = sinkStatusText(context, report),
                )
                StatusRow(
                    title = stringResource(R.string.log_status_scope),
                    summary = scopeStatusText(context),
                )
                StatusRow(
                    title = stringResource(R.string.log_status_name),
                    summary = stringResource(R.string.log_status_hint),
                )
            }
        }
        item {
            SectionTitle(stringResource(R.string.log_actions))
            Card(modifier = Modifier.fillMaxWidth()) {
                SettingsActionWithArrow(stringResource(R.string.log_copy)) {
                    snapshot { data ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("HyperDock", data))
                        toast(copiedText)
                    }
                }
                SettingsActionWithArrow(stringResource(R.string.log_save)) {
                    snapshot { data ->
                        pendingExport = data
                        createDocument.launch(LogFormat.exportFileNameFor(System.currentTimeMillis()))
                    }
                }
                SettingsActionWithArrow(stringResource(R.string.log_share)) {
                    snapshot { data ->
                        runCatching {
                            context.startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, data)
                                        putExtra(Intent.EXTRA_TITLE, context.getString(R.string.log_title))
                                    },
                                    context.getString(R.string.log_share),
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }.onFailure { toast(saveFailedText) }
                    }
                }
                SettingsActionWithArrow(stringResource(R.string.log_clear)) {
                    hiddenBefore = content.length
                    toast(clearedText)
                }
            }
        }
        item {
            // 标题右侧放「窗口查看」按钮：页内只留摘要，看全文进独立大窗口
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    SectionTitle(stringResource(R.string.log_preview))
                }
                TextButton(
                    text = stringResource(R.string.log_open_viewer),
                    onClick = { viewerOpen = true },
                )
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                LogViewport(
                    text = preview.ifBlank { emptyText },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(PREVIEW_HEIGHT),
                )
            }
        }
    }

    LogViewerDialog(
        show = viewerOpen,
        text = preview.ifBlank { emptyText },
        onDismiss = { viewerOpen = false },
    )
}

/**
 * 独立的大窗口日志查看器：内容可滚动，关掉回页面。
 *
 * 与页内预览共用 `tailLines` 的结果，所以打开瞬间不会出现「标题里有、窗口里没有」的空档；
 * 打开时窗口内自动滚到最新一行。
 */
@Composable
private fun LogViewerDialog(
    show: Boolean,
    text: String,
    onDismiss: () -> Unit,
) {
    WindowDialog(
        show = show,
        title = stringResource(R.string.log_viewer_title),
        summary = stringResource(R.string.log_viewer_summary),
        onDismissRequest = onDismiss,
    ) {
        val scroll = rememberScrollState()
        LaunchedEffect(text, show) {
            if (scroll.maxValue > 0) scroll.scrollTo(scroll.maxValue)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(VIEWER_HEIGHT)
                .clip(RoundedCornerShape(12.dp))
                .background(MiuixTheme.colorScheme.surface.copy(alpha = 0.6f))
                .verticalScroll(scroll),
        ) {
            Text(
                text = text,
                style = MiuixTheme.textStyles.footnote1,
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                text = stringResource(R.string.log_btn_close),
                onClick = onDismiss,
            )
        }
    }
}

/**
 * 日志视口：固定高度，**只在框内滚动**。
 *
 * 实现要点：只挂一个 `verticalScroll`，不挂任何消费型 nestedScroll——
 * 框内滚到头时，剩余手势按 Compose 默认规则交给外层页面，页面照常能划。
 * （上一版额外挂了「吃事件」的连接，把整页手势也吃掉了，页面直接划不动，已移除。）
 *
 * 自动行为：新内容到达时滚到底，保持最新一行可见。
 */
@Composable
private fun LogViewport(text: String, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    LaunchedEffect(text) {
        if (scroll.maxValue > 0) scroll.scrollTo(scroll.maxValue)
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MiuixTheme.colorScheme.surface.copy(alpha = 0.6f))
            .verticalScroll(scroll),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun StatusRow(title: String, summary: String) {
    BasicComponent(title = title, summary = summary, onClick = null)
}

private data class LogSnapshot(
    val text: String,
    val hookSeenAt: Long,
    val report: LogPipeState.HookReport?,
)

private fun tailLines(text: String, count: Int): String {
    if (text.isBlank()) return ""
    val lines = text.trimEnd().split('\n')
    return if (lines.size <= count) lines.joinToString("\n") else lines.takeLast(count).joinToString("\n")
}

private fun hookStatusText(context: Context, activeAt: Long): String {
    if (activeAt <= 0L) return context.getString(R.string.log_hook_never)
    val minutes = ((System.currentTimeMillis() - activeAt) / 60_000L).coerceAtLeast(0L)
    return context.getString(R.string.log_hook_active, minutes)
}

/**
 * Hook 自检：日志页有没有 `[Hook]` 行，不应靠翻日志猜。
 * 这里直接问框架拿到了哪些作用域——作用域没勾上，Hook 进程就永远不会写日志。
 */
private fun scopeStatusText(context: Context): String {
    val info = runCatching { (context.applicationContext as HyperDockApp).getFrameworkInfo() }.getOrNull()
    if (info == null) return context.getString(R.string.log_scope_unavailable)
    val scope = (info["scope"] as? List<*>)?.filterIsInstance<String>().orEmpty()
    val needed = NEEDED_SCOPE.filter { it in scope }
    val missing = NEEDED_SCOPE.filterNot { it in scope }
    return when {
        needed.isEmpty() -> context.getString(R.string.log_scope_missing, NEEDED_SCOPE.joinToString(", "))
        missing.isEmpty() -> context.getString(R.string.log_scope_ok)
        else -> context.getString(R.string.log_scope_partial, missing.joinToString(", "))
    }
}

/** 侧边栏 Hook 必须勾选的两个作用域。 */
private val NEEDED_SCOPE = listOf("com.miui.securitycenter", "com.android.systemui")

/**
 * Hook 通道状态：最近一批上报是谁发的、取 Context 走的哪条路、有没有丢弃。
 *
 * 这行有内容就说明「Hook → ContentProvider → App 落盘」整条链路是通的；一直显示未收到，
 * 就看上面的「Hook 进程」与「模块作用域」两行，或用 logcat 看初始化错误。
 */
private fun sinkStatusText(context: Context, report: LogPipeState.HookReport?): String {
    if (report == null) return context.getString(R.string.log_sink_never)
    val host = report.host.takeIf { it.isNotEmpty() } ?: "?"
    val source = report.contextSource.takeIf { it.isNotEmpty() } ?: "?"
    return context.getString(
        R.string.log_sink_ok,
        host,
        report.pid,
        report.lines,
        source,
        report.dropped,
    )
}
