package io.github.z1812.hyperdock.compose.page.settings

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.z1812.hyperdock.PrefKeys
import io.github.z1812.hyperdock.R
import io.github.z1812.hyperdock.compose.component.DetailPage
import io.github.z1812.hyperdock.compose.component.PreferenceDropdown
import io.github.z1812.hyperdock.compose.component.PreferenceSwitch
import io.github.z1812.hyperdock.compose.component.SectionTitle
import io.github.z1812.hyperdock.compose.component.SettingsActionWithArrow
import io.github.z1812.hyperdock.compose.data.PrefsRepository
import io.github.z1812.hyperdock.compose.data.rememberBooleanPreference
import io.github.z1812.hyperdock.compose.data.rememberStringPreference
import io.github.z1812.hyperdock.compose.data.rememberStringSetPreference
import io.github.z1812.hyperdock.utils.IconNormalizer
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val MODE_WHITELIST = "whitelist"
private const val MODE_BLACKLIST = "blacklist"

@Composable
internal fun AllAppsPage(
    prefs: PrefsRepository,
    onBack: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenOrder: () -> Unit,
    onOpenLeftDock: () -> Unit,
) {
    val enabled = rememberBooleanPreference(prefs, PrefKeys.ALL_APPS_CUSTOM_ENABLED, false)
    val mode = rememberStringPreference(prefs, PrefKeys.ALL_APPS_CUSTOM_MODE, MODE_BLACKLIST)

    DetailPage(title = stringResource(R.string.all_apps), onBack = onBack) {
        item {
            SectionTitle(stringResource(R.string.all_apps))
            Card(modifier = Modifier.fillMaxWidth()) {
                PreferenceSwitch(
                    title = stringResource(R.string.all_apps_custom_enabled),
                    summary = stringResource(R.string.all_apps_custom_enabled_summary),
                    icon = null,
                    checked = enabled.value,
                ) {
                    enabled.value = it
                    prefs.putBoolean(PrefKeys.ALL_APPS_CUSTOM_ENABLED, it)
                }
                PreferenceDropdown(
                    title = stringResource(R.string.all_apps_custom_mode),
                    summary = null,
                    icon = null,
                    items = listOf(
                        stringResource(R.string.all_apps_blacklist),
                        stringResource(R.string.all_apps_whitelist),
                    ),
                    selectedIndex = if (mode.value == MODE_WHITELIST) 1 else 0,
                    enabled = enabled.value,
                ) { index ->
                    val next = if (index == 1) MODE_WHITELIST else MODE_BLACKLIST
                    mode.value = next
                    prefs.putString(PrefKeys.ALL_APPS_CUSTOM_MODE, next)
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                SettingsActionWithArrow(
                    title = stringResource(R.string.all_apps_custom_apps),
                    summary = stringResource(R.string.all_apps_custom_apps_summary),
                    icon = null,
                    onClick = onOpenApps,
                )
                SettingsActionWithArrow(
                    title = stringResource(R.string.all_apps_custom_order),
                    summary = stringResource(R.string.all_apps_custom_order_summary),
                    icon = null,
                    onClick = onOpenOrder,
                )
                SettingsActionWithArrow(
                    title = stringResource(R.string.left_dock_apps_title),
                    summary = stringResource(R.string.left_dock_apps_summary),
                    icon = null,
                    onClick = onOpenLeftDock,
                )
            }
        }
    }
}

@Composable
internal fun CustomAppsPage(prefs: PrefsRepository, onBack: () -> Unit) {
    val context = LocalContext.current
    val selected = rememberStringSetPreference(prefs, PrefKeys.ALL_APPS_CUSTOM_PACKAGES)
    val order = rememberStringPreference(prefs, PrefKeys.ALL_APPS_CUSTOM_ORDER, "")
    val appsState = produceState<List<LaunchableApp>?>(initialValue = null, key1 = context) {
        value = withContext(Dispatchers.IO) { loadAllLaunchableApps(context) }
    }
    val apps = appsState.value
    // 进入页面时把已勾选应用置顶，并按「调整顺序」里记录的用户顺序排列；
    // 勾选过程中只改变 Checkbox，不立即重排列表。
    val orderedApps = remember(apps, order.value) {
        apps?.let { source ->
            val selectedAtLoad = selected.value
            val recorded = order.value.split(',').filter { it.isNotBlank() }
                .withIndex().associate { it.value to it.index }
            source.sortedWith(
                compareBy<LaunchableApp> { if (it.packageName in selectedAtLoad) 0 else 1 }
                    .thenBy { recorded[it.packageName] ?: Int.MAX_VALUE }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label },
            )
        }
    }
    var query by remember { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }
    val filteredApps = remember(orderedApps, query) {
        val source = orderedApps ?: emptyList()
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) source else source.filter {
            it.label.lowercase().contains(needle) || it.packageName.lowercase().contains(needle)
        }
    }

    fun toggle(packageName: String) {
        val next = if (packageName in selected.value) {
            selected.value - packageName
        } else {
            selected.value + packageName
        }
        selected.value = next
        // 只更新配置状态，不重新加载/重排当前页面。
        prefs.putStringSet(PrefKeys.ALL_APPS_CUSTOM_PACKAGES, next)
        // 同步维护显示顺序：新勾选的追加到队尾，取消勾选的从顺序里摘掉。
        // 这样「调整顺序」页打开时看到的就是用户勾选的先后次序，而不是字母序。
        val recorded = order.value.split(',').filter { it.isNotBlank() }
        val nextOrder = if (packageName in next) {
            if (packageName in recorded) recorded else recorded + packageName
        } else {
            recorded.filterNot { it == packageName }
        }
        val joined = nextOrder.joinToString(",")
        if (joined != order.value) {
            order.value = joined
            prefs.putString(PrefKeys.ALL_APPS_CUSTOM_ORDER, joined)
        }
    }

    DetailPage(title = stringResource(R.string.all_apps_custom_apps), onBack = onBack) {
        item {
            SearchBar(
                inputField = {
                    InputField(
                        query = query,
                        onQueryChange = { query = it },
                        onSearch = {},
                        expanded = searchExpanded,
                        onExpandedChange = { searchExpanded = it },
                        label = stringResource(R.string.search_apps),
                    )
                },
                onExpandedChange = { searchExpanded = it },
                expanded = searchExpanded,
                outsideEndAction = {
                    Text(
                        text = stringResource(R.string.cancel),
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .clickable(
                                interactionSource = null,
                                indication = null,
                            ) { searchExpanded = false },
                        color = MiuixTheme.colorScheme.primary,
                    )
                },
            ) {}
        }
        if (apps == null) {
            item {
                AnimatedVisibility(
                    visible = true,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(size = 28.dp)
                    }
                }
            }
        } else if (filteredApps.isEmpty()) {
            item { Text(stringResource(R.string.all_apps_no_apps)) }
        } else {
            items(filteredApps.size, key = { filteredApps[it].packageName }) { index ->
                val app = filteredApps[index]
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
                            state = ToggleableState(app.packageName in selected.value),
                            onClick = { toggle(app.packageName) },
                        )
                    }
                }
            }
        }
    }
}

internal data class LaunchableApp(
    val packageName: String,
    val label: String,
    val icon: Bitmap,
)

/**
 * 白名单模式下已选应用的顺序调整页。
 *
 * 顺序存进 [PrefKeys.ALL_APPS_CUSTOM_ORDER]（逗号分隔包名）。只把「当前已勾选且
 * 记录过顺序」的应用按记录顺序展示；已勾选但未记录的（例如旧配置迁移）按包名
 * 字母序追加在尾部，第一次调整后即被记录。
 *
 * 用 3 列网格而非竖排列表：原生全部应用面板本身就是网格，网格里看到的相对位置
 * 就是滑出侧边栏后的真实位置，改完心里有数。
 */
@Composable
internal fun CustomAppsOrderPage(prefs: PrefsRepository, onBack: () -> Unit) {
    val context = LocalContext.current
    val selected = rememberStringSetPreference(prefs, PrefKeys.ALL_APPS_CUSTOM_PACKAGES)
    val order = rememberStringPreference(prefs, PrefKeys.ALL_APPS_CUSTOM_ORDER, "")
    val appsState = produceState<List<LaunchableApp>?>(initialValue = null, key1 = context) {
        value = withContext(Dispatchers.IO) { loadAllLaunchableApps(context) }
    }
    val apps = appsState.value
    // 待交换的另一格；点第一格选中，点第二格完成交换。
    var pendingSwap by remember { mutableStateOf<String?>(null) }

    // 排序列表 = order 里仍处于已勾选集合的包名 + 已勾选但未记录的（按字母序垫后）。
    val orderedSelected: List<LaunchableApp> = remember(apps, selected.value, order.value) {
        val source = apps ?: return@remember emptyList()
        val byPkg = source.associateBy { it.packageName }
        val recorded = order.value.split(',').filter { it.isNotBlank() }
        val kept = recorded.filter { it in selected.value }.mapNotNull { byPkg[it] }
        val appended = selected.value
            .filterNot { pkg -> recorded.contains(pkg) }
            .mapNotNull { byPkg[it] }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        kept + appended
    }

    fun saveOrder(next: List<LaunchableApp>) {
        val joined = next.joinToString(",") { it.packageName }
        order.value = joined
        prefs.putString(PrefKeys.ALL_APPS_CUSTOM_ORDER, joined)
    }

    /** 把 [packageName] 与当前选中的格子互换位置；未选中时它就是"选中"。 */
    fun onCellClick(packageName: String) {
        val first = pendingSwap
        when {
            first == null -> pendingSwap = packageName
            first == packageName -> pendingSwap = null
            else -> {
                val a = orderedSelected.indexOfFirst { it.packageName == first }
                val b = orderedSelected.indexOfFirst { it.packageName == packageName }
                if (a >= 0 && b >= 0) {
                    saveOrder(orderedSelected.toMutableList().apply {
                        this[a] = orderedSelected[b]
                        this[b] = orderedSelected[a]
                    })
                }
                pendingSwap = null
            }
        }
    }

    DetailPage(title = stringResource(R.string.all_apps_custom_order), onBack = onBack) {
        if (apps == null) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(size = 28.dp)
                }
            }
        } else if (orderedSelected.isEmpty()) {
            item { Text(stringResource(R.string.all_apps_order_empty)) }
        } else {
            item {
                Text(
                    text = stringResource(R.string.all_apps_order_hint),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            // 每行 3 格切块放进 item，避免在 DetailPage 的 LazyColumn 里再嵌一个可滚动网格。
            orderedSelected.chunked(3).forEachIndexed { rowIndex, rowApps ->
                item(key = "row_$rowIndex") {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        rowApps.forEachIndexed { column, app ->
                            val index = rowIndex * 3 + column
                            OrderCell(
                                app = app,
                                position = index + 1,
                                selected = pendingSwap == app.packageName,
                                modifier = Modifier.weight(1f),
                                onClick = { onCellClick(app.packageName) },
                            )
                            if (column < 2) Spacer(Modifier.width(8.dp))
                        }
                        // 末行不足 3 格时补占位，保证每格宽度与上面各行一致。
                        repeat(2 - rowApps.lastIndex) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/** 网格里的一格：图标 + 名称 + 序号。选中态用主色描边。 */
@Composable
private fun OrderCell(
    app: LaunchableApp,
    position: Int,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val borderColor = if (selected) MiuixTheme.colorScheme.primary else Color.Transparent
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .border(2.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 序号做成压在图标左上角的小圆徽章：直接平铺文本会和图标图案叠在一起。
        Box {
            AllAppsIcon(app.icon, Modifier.size(48.dp))
            Text(
                text = position.toString(),
                color = Color.White,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(x = (-6).dp, y = (-6).dp)
                    .background(MiuixTheme.colorScheme.primary, CircleShape)
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = app.label,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = MiuixTheme.colorScheme.onSurface,
            fontSize = MiuixTheme.textStyles.body2.fontSize,
            textAlign = TextAlign.Center,
        )
    }
}

internal fun loadAllLaunchableApps(context: Context): List<LaunchableApp> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val pm = context.packageManager
    return pm.queryIntentActivities(intent, 0)
        .mapNotNull { resolve ->
            val info = resolve.activityInfo ?: return@mapNotNull null
            val label = runCatching { info.loadLabel(pm).toString() }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: info.packageName
            val icon = runCatching { info.loadIcon(pm).toBitmap(context) }.getOrNull()
                ?: return@mapNotNull null
            LaunchableApp(info.packageName, label, icon)
        }
        .distinctBy { it.packageName }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
}

private fun Drawable.toBitmap(context: Context): Bitmap {
    val size = (48 * context.resources.displayMetrics.density).toInt().coerceAtLeast(48)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    // 按固有比例 contain，不能 setBounds 到整幅：Drawable 会拉伸填满 bounds，
    // 长方形应用图标会被压成正方形。
    val bounds = IconNormalizer.containBounds(this, size)
    setBounds(bounds.left, bounds.top, bounds.right, bounds.bottom)
    draw(Canvas(bitmap))
    return bitmap
}

@Composable
internal fun AllAppsIcon(icon: Bitmap, modifier: Modifier) {
    Image(
        bitmap = icon.asImageBitmap(),
        contentDescription = null,
        modifier = modifier,
    )
}
