package io.github.z1812.hyperdock.compose.data

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import io.github.z1812.hyperdock.PrefKeys
import io.github.z1812.hyperdock.quicklaunch.QuickLaunchFormat
import io.github.z1812.hyperdock.systemtile.SystemTileCatalogCache
import io.github.z1812.hyperdock.systemtile.SystemTileSpecs

/**
 * 清理指向已卸载应用的残留快捷方式配置。
 *
 * ## 为什么需要它
 *
 * `SHORTCUTS_ADDED` 存的是快捷方式的稳定 id，写入之后不会自动失效：
 *
 * - 设置页「已添加」区用 `catalog` 反查（见 `ShortcutPage` 的 `orderedAdded`），而
 *   catalog 靠 `queryIntentServices` 动态枚举 —— 应用一卸载，条目就从列表里消失，
 *   用户**没有入口**手动删除它。
 * - 侧边栏注入侧以前只做字符串解析，于是残留条目会一直渲染成一条灰色占位图标、
 *   标题显示成包名、点了没反应的快捷方式。
 *
 * 所以清理必须由模块侧主动做：渲染侧校验（[io.github.z1812.hyperdock.xposed.hook.Sidebar.SidebarShortcutController]
 * 的 `serviceExists`）只能让残留**不显示**，配置里的脏 id 仍然在，一旦重装同名应用
 * 就会"复活"，也会被配置备份带走。
 *
 * ## 清理范围
 *
 * 主键 `SHORTCUTS_ADDED` 之外，所有按 id 记录附属信息的键都要同步清掉，否则下次
 * 添加同 id 条目会带出上一次的自定义标签 / 图标 / 着色：
 *
 * | 键 | 形态 |
 * |---|---|
 * | `SHORTCUTS_ORDER` | 逗号分隔的 id 串 |
 * | `SHORTCUTS_CUSTOM_LABELS` | `id=标签` |
 * | `SHORTCUTS_CUSTOM_ICON_URIS` | `id=uri` |
 * | `SHORTCUTS_COLOR_ICONS` | 裸 id |
 * | `SIDEBAR_QUICK_SLOT` | 单个 id，指向被删条目时清空 |
 */
object ShortcutPruner {

    private const val TAG = "HyperDock[Prune]"

    /**
     * 执行一次清理。
     *
     * 幂等：没有任何残留时不做任何写入（避免每次启动都触发一轮配置同步）。
     *
     * @return 被移除的 id 数量，便于调用方打日志。
     */
    fun prune(prefs: PrefsRepository, context: Context): Int {
        val added = prefs.getStringSet(PrefKeys.SHORTCUTS_ADDED)
        if (added.isEmpty()) return 0
        val valid = ShortcutValidator(context)
        val stale = added.filterNot(valid::isValid)
        if (stale.isEmpty()) return 0
        val staleSet = stale.toSet()

        prefs.putStringSet(PrefKeys.SHORTCUTS_ADDED, added - staleSet)

        val order = prefs.getString(PrefKeys.SHORTCUTS_ORDER, "")
            .split(',')
            .filter { it.isNotBlank() && it !in staleSet }
        prefs.putString(PrefKeys.SHORTCUTS_ORDER, order.joinToString(","))

        // 附属键都是 `id=值`，按前缀匹配删除，避免 id 里含 '=' 时误伤。
        pruneKeyed(prefs, PrefKeys.SHORTCUTS_CUSTOM_LABELS, staleSet)
        pruneKeyed(prefs, PrefKeys.SHORTCUTS_CUSTOM_ICON_URIS, staleSet)

        val colors = prefs.getStringSet(PrefKeys.SHORTCUTS_COLOR_ICONS)
        val nextColors = colors - staleSet
        if (nextColors.size != colors.size) {
            prefs.putStringSet(PrefKeys.SHORTCUTS_COLOR_ICONS, nextColors)
        }

        // 速记格（两列模式）也按 id 引用条目；指向已删条目时清空，回落到"不留这一格"。
        val slot = prefs.getString(PrefKeys.SIDEBAR_QUICK_SLOT, "")
        if (slot.isNotBlank() && slot in staleSet) {
            prefs.putString(PrefKeys.SIDEBAR_QUICK_SLOT, "")
        }

        Log.w(TAG, "pruned ${stale.size} stale shortcut(s): $stale")
        return stale.size
    }

    private fun pruneKeyed(prefs: PrefsRepository, key: String, stale: Set<String>) {
        val current = prefs.getStringSet(key)
        if (current.isEmpty()) return
        val next = current.filterNot { entry ->
            val id = entry.substringBefore('=')
            id in stale
        }.toSet()
        if (next.size != current.size) prefs.putStringSet(key, next)
    }

    /**
     * 判定一条快捷方式 id 是否仍然指向真实存在的目标。
     *
     * id 的几种形态见 [io.github.z1812.hyperdock.xposed.hook.Sidebar.SidebarShortcutCatalog]：
     * 系统磁贴目录 id / `hyperisland_*` / `activity:<payload>|<entryId>` / `包名/服务类名`。
     */
    private class ShortcutValidator(private val context: Context) {

        /**
         * 本机实际可用的系统磁贴 id。
         *
         * `null` 表示目录尚未就绪（首次安装、SystemUI 广播还没到）—— 此时**无法判定**
         * 一条裸 id 是"废弃磁贴"还是"本机动态磁贴"，只能放过。
         */
        private val catalogIds: Set<String>? by lazy {
            val catalog = SystemTileCatalogCache.load(context)
            if (catalog.isEmpty()) null else catalog.map { it.id }.toSet()
        }

        private val builtinIds: Set<String> = SystemTileSpecs.ALL.map { it.id }.toSet()

        private val pm: PackageManager get() = context.packageManager

        fun isValid(id: String): Boolean = when {
            id.isBlank() -> false
            // HyperIsland 条目：模块自带功能，不依赖任何外部包。
            id in ShortcutCatalog.hyperIslandIds -> true
            QuickLaunchFormat.isQuickLaunch(id) -> quickLaunchAlive(id)
            // 先认目录再按 `'/'` 分流：SystemUI 回传的 spec 未必在 [SystemTileSpecs] 表内
            // （`custom(...)` 这类动态磁贴就是原样当 id 存下的），若先走服务查询，
            // 这些合法条目会被当成残留误删。
            id in builtinIds || id in catalogIds.orEmpty() -> true
            '/' in id -> serviceAlive(id)
            // 剩下的裸 id：目录就绪且两头都查不到，才是真正废弃的磁贴。
            else -> catalogIds == null
        }

        private fun quickLaunchAlive(id: String): Boolean {
            val payload = QuickLaunchFormat.shortcutPayload(id) ?: return false
            // URL 条目没有组件可查，不该因查不到而消失。
            if (QuickLaunchFormat.isUrl(payload)) {
                return QuickLaunchFormat.urlOf(payload).isNotBlank()
            }
            val component = ComponentName.unflattenFromString(payload) ?: return false
            return runCatching { pm.getActivityInfo(component, 0) }.isSuccess
        }

        private fun serviceAlive(id: String): Boolean {
            // 与 Hook 侧一致：去掉 ComponentName.flattenToString 可能带出的反斜杠转义。
            val component = ComponentName.unflattenFromString(id.replace("\\", "")) ?: return false
            return runCatching { pm.getServiceInfo(component, 0) }.isSuccess
        }
    }
}
