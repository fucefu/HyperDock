# Changelog

本项目 fork 自 [@1812z](https://github.com/1812z) 的 [1812z/HyperDock](https://github.com/1812z/HyperDock)（MIT）。
格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号沿用上游 `1.2.0`，
fork 侧改动以日期段落记录，不另起四段式版本号。

## [fork-v1.2.0-r4] - 2026-12-28

### 新增
- `xposed/hook/AllAppsLoadPerfHook.kt`（仅安全中心 `:ui` 进程）：修复「全部应用 / 快捷方式」加载慢，逐项对应真机计时：
  - `com.miui.common.g.c`：先用一次 `getInstalledPackagesAsUser(0, 999)` 批量查 user 999；结果为空直接返回 false（等价原来的 catch），不再让每个包都抛 `NameNotFoundException` 打栈；存在双开包时仍走原方法。
  - `MiuiMultiWindowUtils.getFreeformSuggestionList`：60s 内存缓存，并把结果存成 `hyperdock_perf_cache` 的 `freeform_v1` 快照（记录时间 + 已装包 `包名:versionCode` 与系统 freeform 黑名单的签名）。过期或新进程时签名一致就立即返回旧列表，并在后台线程重算预热（约 0.83–0.90s，不挡界面）；签名不一致则同步重算。
  - `PackageItemInfo.loadLabel`：持久化缓存（key=`包名|labelRes|versionCode`，文件头校验 locale），命中直接返回字符串；避免每包约 3.5ms 的 `getText` / `getResourcesForApplication` 加载。
- 实测（安全中心 `:ui`）：触摸→全部应用 254 项由 4.515s 降到 label 缓存命中 0.594s、freeform TTL 过期后 0.874s；`:ui` 重启后首次展开不再同步等 1.0–1.5s 的 freeform 重算。

### 修改
- `xposed/HyperDockModule.kt`：在 `com.miui.securitycenter` 分支接入 `AllAppsLoadPerfHook`（+2 行）。
- `gradle.properties`：`appVersionCode` 6 → 7。
- `.github/workflows/build-apk.yml`：`workflow_dispatch` 的 `tag` 默认值更新为 `fork-v1.2.0-r4`。

## [fork-v1.2.0-r3] - 2026-12-25

### 修复
- 侧边栏「快捷功能」点击无反应：`SidebarShortcutController.handleInjectedClick` 只把带 `hyperdock::` 前缀的 QuickInfo 交给模块 `launchById()` 分流，原生 `Model.Shortcut` 回落到宿主 `v7.m.onClick → v7.n.B(view)` 的原生启动，不再被 `sendQsBridgeClick(...)` 的兜底 `return true` 吞掉。
- `SidebarShortcutController.resetNativeIcon` 新增子 View 点击监听清理：原生重绑时清掉注入时期挂到子 View 的 `OnClickListener` 并 `isClickable = false` 复位（`setOnClickListener(null)` 不会复位 clickable），避免 ViewHolder 复用后点到旧注入动作或子 View 继续消费触摸。

### 修改
- `gradle.properties`：`appVersionCode` 5 → 6。
- `.github/workflows/build-apk.yml`：`workflow_dispatch` 的 `tag` 默认值更新为 `fork-v1.2.0-r3`。

## [fork-v1.2.0-r2] - 2026-12-25

### 修改
- 侧边栏快捷方式类发现（`SidebarShortcutController.discoverClasses`）：把对 73 个 model / 参数类型
  逐一的 `findMethod` 全量扫描合并为一次 `anyOf` 扫描（`java.util.List`、`android.view.View`
  两个精确参数类型 + `com.miui.dock.allapps.` 包前缀参数类型）。真机 `:ui` 冷启动实测
  `shortcut prepare` 从 1930–3418ms 降到 342ms，模块同步初始化从约 2.7s 降到约 0.8s。
- `SidebarShortcutController.prepare` 与 `discoverClasses` 增加分段耗时日志（沿用 `debug_log`
  开关），便于后续定位冷启动耗时。

### 修复
- 宿主候选类的方法签名引用 javac-only 类型（`javax.lang.model.type.TypeMirror`）时，
  反射 `declaredMethods` 会抛 `NoClassDefFoundError` 导致整轮 prepare 失败；现在
  `findAdapterClass` / `findShortcutHolderClass` / `findSpanSizeMethods` / `findModelItemType`
  与 holder 字段扫描按候选 `runCatching` 隔离，坏类跳过、继续匹配真正的 holder。

## [fork-v1.2.0-r1] - 2026-12-23

### 新增
- Hook 日志链路：新增 `log/HookLogProvider.kt`（ContentProvider，authority
  `io.github.z1812.hyperdock.logs`），Hook 进程（安全中心 / 系统界面）把日志批次交给模块 App，
  App 未运行时由系统拉起 App 写盘。
- `log/HookContext.kt`：在 Hook 进程里解析可用的 `Context`（`AndroidAppHelper` →
  `ActivityThread.getApplication()` / `getSystemContext()`），并记录解析来源/失败原因。
- `log/HookLogQueue.kt`：有界日志批次队列（每批 ≤100 行 / ≤100KB，单行 ≤4000 字符，上限 2000 行丢最旧）。
- `log/CrashBridge.kt`：进程级未捕获异常写日志，保留原处理器。
- 设置 → 杂项 → 日志页：状态区显示日志文件路径、Hook 进程最近上报时间、Hook 通道
  （宿主 / pid / 累计行数 / Context 来源 / 丢弃数）、模块作用域、命名规则；操作区提供复制全部、
  另存为文件、分享、清空显示；最近日志可页内预览或「窗口查看」大窗口。
- JVM 单测：`LogFormatTest`（脱敏 / 轮转 / 命名 / 行格式）与 `HookLogQueueTest`（批次与丢弃策略）。
- 侧栏原地编辑态（点铅笔后）两个「＋」入口：右侧「全部小窗应用」列表底部新增「添加应用」磁贴
  （`SidebarShortcutController` 按编辑态 `editState != NONE` 识别），左侧 dock 列表底部新增「＋」代理条目
  （`SidebarDockSlotHook`）；点击先完成并退出原生编辑，再打开 HyperDock。
- 新增 `editentry/EditEntry.kt`（深链路由、快照与命令广播协议）与
  `compose/page/settings/LeftAppsPage.kt`（「左栏应用」管理页，直接读写安全中心原生
  `global_dock_apps`，保留快捷方式条目）；`SidebarEditEntryHook` 在安全中心主进程与 `:ui`
  进程安装 `LeftDockBridge`，以显式广播命令通道 + `HookLogProvider` 回传快照（偏好变更回调
  覆盖安装新版模块后可能不再送达，广播作主通道、偏好同步保留为兜底）。
- 「设置 → 全部应用」卡片在「自定义应用」「调整顺序」之后新增「左栏应用」入口，直达新增管理页。

### 修改
- `xposed/HyperDockModule.kt`：日志初始化不再反射 `Context.createApplicationContext`
  （抽象实例方法，`invoke(null, …)` 必然抛 `NullPointerException: null receiver`），
  改为挂载 `HookLog` 并延迟解析 `Context`。
- `xposed/LogUtil.kt`：Hook 进程日志进入 `HookLog` 批次队列；模块 App 进程读本地偏好判断调试开关。
- `log/HookLog.kt`：改为「内存队列 + ContentProvider」；发送失败不丢行并指数退避（1.5s → 30s），
  发送串行化避免重复投递。
- `log/AppLog.kt`：移除日志页会话订阅与广播刷新（页面改为每秒轮询）；`importLines(text)` 简化。
- `app/build.gradle.kts`：`BUILD_TIME` 取构建时刻，`versionName` 带构建时间；debug 使用项目内
  `signing/debug.keystore`。

### 移除
- `log/SystemLogBridge.kt`：全量拦截 `android.util.Log.println` 会与日志线程互相递归，
  并把宿主进程日志全部灌入。
- `log/LogRefreshReceiver.kt`（含 `LogStaging`）：MIUI 会丢弃发给未运行 App 的广播
  （`process is not permitted to auto start`），且跨应用读取宿主数据目录在 Android 11+ 不可用。
- Hook 侧「直写模块私有目录」及其降级链：宿主进程与应用进程属主不同，按 DAC 无法写入。
