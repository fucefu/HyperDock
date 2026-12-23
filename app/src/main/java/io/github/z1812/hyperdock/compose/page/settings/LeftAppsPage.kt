package io.github.z1812.hyperdock.compose.page.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.z1812.hyperdock.PrefKeys
import io.github.z1812.hyperdock.R
import io.github.z1812.hyperdock.compose.component.DetailPage
import io.github.z1812.hyperdock.compose.data.PrefsRepository
import io.github.z1812.hyperdock.editentry.EditEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「左栏应用」管理页（从侧栏原地编辑态的左侧＋进入）。
 *
 * 数据不落模块自己的偏好：真实来源是安全中心的 global_dock_apps，由 :ui 进程里的
 * LeftDockBridge 读写并经 EditEntry 协议回传快照。本页只负责展示与提交勾选集合。
 */
@Composable
internal fun LeftAppsPage(prefs: PrefsRepository, onBack: () -> Unit) {
    val context = LocalContext.current
    val appsState = produceState<List<LaunchableApp>?>(initialValue = null, key1 = context) {
        value = withContext(Dispatchers.IO) { loadAllLaunchableApps(context) }
    }
    val apps = appsState.value
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Set<String>?>(null) }
    var error by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshSeq by remember { mutableStateOf(0) }
    var pendingWrite by remember { mutableStateOf(0) }
    var requestStartedAt by remember { mutableStateOf(0L) }

    fun requestRefresh() {
        val next = prefs.getInt(PrefKeys.LEFT_DOCK_REFRESH_SEQ, 0) + 1
        refreshSeq = next
        selected = null
        error = false
        refreshing = true
        requestStartedAt = System.currentTimeMillis()
        prefs.putInt(PrefKeys.LEFT_DOCK_REFRESH_SEQ, next)
        // 直连安全中心 Hook（主进程与 :ui 进程的接收器均可）；不依赖偏好回调一定送达。
        EditEntry.sendDockCommand(
            context = context,
            cmd = EditEntry.CMD_REFRESH,
            apps = null,
            refreshSeq = next,
            writeSeq = prefs.getInt(PrefKeys.LEFT_DOCK_WRITE_SEQ, 0),
        )
    }

    fun toggle(pkg: String) {
        val current = selected ?: return
        val next = if (pkg in current) current - pkg else current + pkg
        selected = next
        val seq = prefs.getInt(PrefKeys.LEFT_DOCK_WRITE_SEQ, 0) + 1
        pendingWrite = seq
        // 先写集合再写序号：Hook 收到序号变更时集合一定已是新的。
        prefs.putStringSet(PrefKeys.LEFT_DOCK_APPS, next)
        prefs.putInt(PrefKeys.LEFT_DOCK_WRITE_SEQ, seq)
        EditEntry.sendDockCommand(
            context = context,
            cmd = EditEntry.CMD_APPLY,
            apps = next,
            refreshSeq = prefs.getInt(PrefKeys.LEFT_DOCK_REFRESH_SEQ, 0),
            writeSeq = seq,
        )
    }

    LaunchedEffect(Unit) { requestRefresh() }

    LaunchedEffect(Unit) {
        while (true) {
            val snap = EditEntry.readSnapshot(context)
            if (snap != null && snap.refreshSeq >= refreshSeq && snap.writeSeq >= pendingWrite) {
                val packages = parseDockApps(snap.appsJson)
                if (packages != null) {
                    selected = packages
                    refreshing = false
                    error = false
                }
            } else if (selected == null && refreshing &&
                System.currentTimeMillis() - requestStartedAt > 4000L
            ) {
                refreshing = false
                error = true
            }
            delay(350)
        }
    }

    val filtered = remember(apps, query, selected) {
        val source = apps.orEmpty()
        val needle = query.trim().lowercase()
        source.filter { app ->
            needle.isEmpty() || app.label.lowercase().contains(needle) ||
                app.packageName.lowercase().contains(needle)
        }
    }

    DetailPage(title = stringResource(R.string.left_dock_apps_title), onBack = onBack) {
        item {
            Text(
                text = stringResource(R.string.left_dock_apps_summary),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        item {
            SearchBar(
                inputField = {
                    InputField(
                        query = query,
                        onQueryChange = { query = it },
                        onSearch = {},
                        expanded = true,
                        onExpandedChange = {},
                        label = stringResource(R.string.search_apps),
                    )
                },
                onExpandedChange = {},
                expanded = true,
            ) {}
        }
        when {
            selected == null && error -> item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.left_dock_apps_unavailable),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    TextButton(
                        text = stringResource(R.string.left_dock_apps_retry),
                        onClick = { requestRefresh() },
                    )
                }
            }
            apps == null || selected == null -> item {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(size = 28.dp)
                }
            }
            filtered.isEmpty() -> item {
                Text(
                    text = stringResource(R.string.all_apps_no_apps),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            else -> items(filtered.size, key = { filtered[it].packageName }) { index ->
                val app = filtered[index]
                val checked = app.packageName in selected.orEmpty()
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { toggle(app.packageName) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AllAppsIcon(app.icon, Modifier.size(44.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = app.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = app.packageName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                fontSize = MiuixTheme.textStyles.body2.fontSize,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Checkbox(
                            state = ToggleableState(checked),
                            onClick = { toggle(app.packageName) },
                        )
                    }
                }
            }
        }
    }
}

/** 解析 Hook 回传的 global_dock_apps 原始字符串数组，仅取出普通应用包名。 */
private fun parseDockApps(json: String): Set<String>? = runCatching {
    val array = JSONArray(json)
    val result = HashSet<String>()
    for (index in 0 until array.length()) {
        EditEntry.appPackageOf(array.optString(index))?.let(result::add)
    }
    result
}.getOrNull()
