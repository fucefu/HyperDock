<div align="center">

<img src="docs/icon.svg" width="120" height="120" style="border-radius: 24px;" alt="HyperDock Icon"/>

# HyperDock

**为澎湃 OS3/4 打造的侧边栏（全局 Dock）增强模块**

[![GitHub Release](https://img.shields.io/github/v/release/fucefu/HyperDock?style=flat-square&logo=github&color=black)](https://github.com/fucefu/HyperDock/releases)
![Downloads](https://img.shields.io/github/downloads/fucefu/HyperDock/total?style=flat-square)
[![License](https://img.shields.io/github/license/fucefu/HyperDock?style=flat-square&color=orange)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-green?style=flat-square&logo=android)](https://android.com)
[![LSPosed](https://img.shields.io/badge/Framework-LSPosed-blueviolet?style=flat-square)](https://github.com/LSPosed/LSPosed)
[![HyperOS](https://img.shields.io/badge/ROM-澎湃OS3%2F4-orange?style=flat-square)](https://hyperos.mi.com)
[![Build](https://img.shields.io/badge/Build-Compose-7F52FF?style=flat-square&logo=kotlin)](https://developer.android.com/compose)

</div>

---

## ✨ 功能介绍

<table>
<tr>
<td width="50%">

### 🪟 自动展开面板
侧边栏滑出时直接展开全部应用面板，与侧边栏作为一个整体动画，无需二次点击。

</td>
<td width="50%">

### 🧩 栏目自定义
自由选择全部应用面板中显示的栏目并调整顺序，面板完全按你的习惯来。

</td>
</tr>
<tr>
<td width="50%">

### 🌊 错位展开
全部应用面板以独立动画展开，与侧边栏形成错位的层次感。

</td>
<td width="50%">

### ⚡ 面板预加载
保留已初始化的面板实例，加快侧边栏后续打开速度。

</td>
</tr>
<tr>
<td width="50%">

### 📱 全部应用自定义
白名单 / 黑名单两种模式，自由控制全部应用面板中显示的应用。

</td>
<td width="50%">

### 🧭 快捷方式
将系统开关、第三方磁贴、任意 Activity 添加到侧边栏，支持自定义排序与点击后自动收起侧边栏。

</td>
</tr>
<tr>
<td width="50%">

### 🏝️ HyperIsland 联动
一键触发 [HyperIsland](https://github.com/1812z/HyperIsland) 的录屏岛与实况录制。

</td>
<td width="50%">

### 🚀 快速启动
从侧边栏直接启动选定应用的任意 Activity，常用功能一步直达。

</td>
</tr>
</table>

---

> [!NOTE]
> 本仓库是 [@1812z](https://github.com/1812z) 的 [HyperDock](https://github.com/1812z/HyperDock)
> 的个人 fork 分支，在上游基础上补齐了日志子系统与若干稳定性修复。
> 上游 Releases 见 [1812z/HyperDock](https://github.com/1812z/HyperDock/releases)。
> 本分支相对上游的改动见 [CHANGELOG.md](CHANGELOG.md)。

## 🧾 日志

设置 → 杂项 → 日志 可查看三个进程（模块 App / 安全中心 / 系统界面）合并后的日志：

- 按天一个文件 `files/logs/hyperdock-yyyy-MM-dd.log`，保留 7 天、总计 5 MB；
- 写入前统一脱敏（完整 URL、`user:pass@`、Bearer、token/password 等键值、UUID、长 hex / base64）；
- 状态区可见「Hook 通道」一行：宿主进程、pid、累计行数、取 Context 的来源与丢弃数，
  通道没通时不必翻 logcat 也能判断卡在哪一步；
- 支持复制全部、另存为文件、分享。

Hook 进程（uid 与模块 App 不同、无 capability）无法直接写模块私有目录，也不走会被厂商
拦截的广播，而是经 `ContentProvider` 把批次交给模块 App 落盘；App 未运行时由系统拉起。

---

## 📦 使用

1. 安装 APK 并在 LSPosed 中启用模块
2. 勾选作用域：**安全中心（com.miui.securitycenter）** 与 **系统界面（com.android.systemui）**
3. 重启系统界面与安全中心进程，滑出侧边栏即可体验；之后到「设置 → 杂项 → 日志」确认
   「Hook 通道」已显示上报信息

---

## 🔨 构建

需要 JDK 21 与 Android SDK。debug 构建使用仓库内的 `signing/debug.keystore`
（调试签名，不含任何个人凭据），release 构建通过环境变量 `KEYSTORE_PATH` / `KEYSTORE_PASSWORD` /
`KEY_ALIAS` / `KEY_PASSWORD` 或 `keystore.properties` 提供签名：

```bash
./gradlew :app:assembleDebug     # 调试包，版本号带构建时间
./gradlew :app:assembleRelease   # 发布包，需要签名配置
./gradlew :app:testDebugUnitTest # 日志脱敏 / 轮转 / 队列的单测
```

---

## Star History

<a href="https://star-history.dera.page/#fucefu/HyperDock&type=date&legend=top-left">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://star-history.dera.page/svg?repos=fucefu/HyperDock&type=date&theme=dark&legend=top-left" />
   <source media="(prefers-color-scheme: light)" srcset="https://star-history.dera.page/svg?repos=fucefu/HyperDock&type=date&legend=top-left" />
   <img alt="Star History Chart" src="https://star-history.dera.page/svg?repos=fucefu/HyperDock&type=date&legend=top-left" />
 </picture>
</a>

---

## 📄 许可证

本项目沿用上游 [MIT License](LICENSE)，版权归 [@1812z](https://github.com/1812z) 所有。

## 🙏 致谢

| 来源 | 贡献 |
| --- | --- |
| [@1812z](https://github.com/1812z) · [1812z/HyperDock](https://github.com/1812z/HyperDock) | 本项目的基础与全部上游功能 |
| [@1812z](https://github.com/1812z) · [1812z/HyperIsland](https://github.com/1812z/HyperIsland) | 录屏岛 / 实况录制联动 |
| [LSPosed](https://github.com/LSPosed/LSPosed) | libxposed API 与框架 |

<div align="center">

Made with ❤️ for HyperOS users

[![Star History](https://img.shields.io/github/stars/fucefu/HyperDock?style=social)](https://github.com/fucefu/HyperDock)

</div>
