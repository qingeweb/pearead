# 上游引用与二次开发声明

## 项目性质

**梨子阅读（pearead）** 是基于上游项目 [ch6vip/novel-sound](https://github.com/ch6vip/novel-sound) 的**二次开发**版本，主要工作集中在 App 界面壳、Android 4.4–6 墨水屏原生版（`android44-lite/`）、多端同步、阅读排版、书源/订阅源管理与本地化适配。

本仓库公开的是上述二次开发的源码与文档；**本项目不声称拥有上游项目及其核心库的所有权或版权**。

## 上游版权与许可

- 上游项目：https://github.com/ch6vip/novel-sound
- 上游版权：Copyright © 2026 ch6vip
- 上游许可：GNU General Public License v3.0（全文见 [LICENSE](LICENSE)）
- 本项目沿用 GPL-3.0 许可，并保留上游版权声明与修改说明。按 GPL-3.0 要求，分发基于本项目的安装包时应同时提供对应修改部分的源码及本许可/声明文件。

## 预编译核心库（重要）

`prebuilt/core/` 下的 `fqapi_core-*-android-*.so` 等文件为**上游提供的预编译二进制库，源码未公开**，由上游仓库 `prebuilt/core` 发布页提供。

- 本项目仅在运行时**引用**该核心库，未对其进行反编译、源码公开或版权主张；
- 本仓库**不包含**核心库二进制文件（已通过 `.gitignore` 排除），构建时请从上游 https://github.com/ch6vip/novel-sound/tree/master/prebuilt/core 获取对应版本后放入 `prebuilt/core/`；
- 软件内「检查更新」功能所获取的内置番茄书源、插件与核心库协议基线同样来自上游仓库，版权归上游及各自作者所有。

## 其他上游与第三方组件

- Legado（开源阅读）书源/订阅源规则格式及其社区源，版权归各自作者所有；软件仅按用户导入的规则执行网络请求。
- Flutter / Android 依赖库的许可见软件「关于 → 开源许可」及 `pubspec.yaml`、`android/build.gradle.kts` 中声明；Wenku8 Flutter 界面来源与许可文本见 `assets/licenses/wenku8`。

## 源码地址

本项目仓库：https://github.com/zhangqingi/pearead
上游仓库：https://github.com/ch6vip/novel-sound
