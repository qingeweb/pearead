> **二次开发声明**：本项目「梨子阅读（pearead）」基于上游 [ch6vip/novel-sound](https://github.com/ch6vip/novel-sound)（GPL-3.0，Copyright © 2026 ch6vip）进行二次开发，主要改动为 App 界面壳、Android 4.4–6 墨水屏原生版（`android44-lite/`）、多端同步、阅读排版与本地化适配。
> 上游 `prebuilt/core/` 中的 `fqapi_core` 核心库为**预编译二进制、源码不公开**，本项目仅引用、不主张其版权，且本仓库不包含该二进制文件；构建前请从上游获取。完整说明见 [NOTICE.md](NOTICE.md)。
> 程序沿用 GPL-3.0 许可（见 [LICENSE](LICENSE)）；分发 APK 时按 GPL-3.0 提供对应修改源码与许可说明。WebDAV 凭据由构建期本地配置注入，仓库不含明文凭据。

<p align="center">
  <img src="assets/images/app_logo.webp" width="120" alt="梨子阅读">
</p>

<h1 align="center">梨子阅读</h1>

<p align="center">
  <strong>把小说、短剧、漫剧、漫画和听书聚到一起。</strong><br>
  在线阅读 · 本地导入 · 多端同步 · 墨水屏适配
</p>

<p align="center">
  <a href="https://github.com/zhangqingi/pearead"><img src="https://img.shields.io/badge/GitHub-zhangqingi%2Fpearead-087E8B" alt="源码仓库"></a>
  <img src="https://img.shields.io/badge/Android-4.4%20%7C%2016-2E7D32" alt="支持 Android 4.4–16">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue" alt="GPL-3.0 开源协议"></a>
</p>

<p align="center">
  <a href="#主要功能">主要功能</a> ·
  <a href="#下载与安装">下载安装</a> ·
  <a href="#常见问题">常见问题</a> ·
  <a href="#参与与反馈">参与与反馈</a> ·
  <a href="#致谢与许可">致谢与许可</a>
</p>

---

梨子阅读是一款面向 Android 的阅读与影音应用，支持在线阅读与本地电子书导入，签名与解密在设备本地完成。针对低配与墨水屏设备单独提供 lite 版（Android 4.4–6，纯黑白界面）。

## 主要功能

- **阅读**：在线小说、TXT / EPUB 导入；字号、字体、翻页方式与主题可调，支持深色、纯黑与墨水屏模式。
- **听书与影音**：系统朗读、有声书与短剧/漫剧/漫画浏览，自动保存进度。
- **书架与同步**：收藏分组、本地备份与恢复、WebDAV 多端同步；书签与划线随本地备份迁移。
- **自定义来源**：支持书源/订阅源规则导入与管理。

## 下载与安装

安装包通过以下两个渠道发布，任选其一：

- **百度网盘**：https://pan.baidu.com/s/1dp3OW2r_tYhsibbmsb1IzA （提取码：`6666`）
- **GitHub Releases**：https://github.com/zhangqingi/pearead/releases

| 安装包 | 适用设备 | 说明 |
| --- | --- | --- |
| `梨子阅读-<版本>-arm64.apk` | Android 7–16，64 位 | 大多数现代手机推荐 |
| `梨子阅读-<版本>-armv7.apk` | Android 7–16，32 位 | 旧款 32 位设备 |
| `梨子阅读-<版本>-lite.apk` | Android 4.4–6 | 低配/墨水屏原生版，纯黑白界面 |

应用内「关于 → 检查更新」会自动检测新版本并提示下载。主题与短剧入口等个性化设置不跨设备同步。

### 开始使用

1. 在首页浏览或搜索作品名称、编号；
2. 在书架菜单选择「导入图书」打开本地 TXT / EPUB；
3. 阅读时点击屏幕中间调整排版与主题；在「我的 → 备份与导入」导出或恢复书架与进度。

## 常见问题

<details>
<summary><b>没网也能用吗？</b></summary>

可以看已导入的电子书、读已缓存的章节、播放已下载的媒体。搜索和获取新内容需要联网，启动时可选择「离线阅读」。

</details>

<details>
<summary><b>一直加载、搜索失败或播放不了，怎么办？</b></summary>

先检查网络，换个网络或重启应用再试。在线内容依赖第三方服务，对方调整或网络波动可能导致暂时不可用。

持续失败请在[本项目 Issues](https://github.com/zhangqingi/pearead/issues)反馈，附上应用版本、设备型号、作品名称或编号以及错误截图。

</details>

<details>
<summary><b>换设备怎么搬书架和进度？</b></summary>

在「我的 → 备份与导入」导出备份文件，传到新设备后选择「从备份文件恢复」，预览并确认。

也可以在「我的 → 备份与导入 → 多端同步」选择 WebDAV，填写 HTTPS 地址和凭据，让所有设备使用同一目录。坚果云等缺少强 ETag 的服务请选择「WebDAV 兼容模式」。本地电子书文件请单独保留，下载缓存、阅读时长和设置不在备份内。

</details>

<details>
<summary><b>系统朗读没有声音？</b></summary>

检查媒体音量，并确认设备安装了语音引擎和中文音色；在「设置 → 听书 → 系统朗读」选择可用语音。

</details>

## 参与与反馈

使用中遇到问题或有功能建议，欢迎在[本项目 Issues](https://github.com/zhangqingi/pearead/issues)提交反馈；想一起改进项目，可查看[贡献指南](CONTRIBUTING.md)。

## 致谢与许可

- **上游项目**：[ch6vip/novel-sound](https://github.com/ch6vip/novel-sound)，Copyright © 2026 ch6vip，GPL-3.0。本项目为其二次开发版本，保留上游版权声明与修改说明，详见 [NOTICE.md](NOTICE.md)。
- **上游核心库**：`fqapi_core` 为上游预编译二进制、源码不公开，本仓库仅引用、不随源码分发，也不主张其版权。
- **其他致谢**：Wenku8 界面项目（见 `assets/licenses/wenku8/PORTING.md`）、LINUX DO 社区，以及 ZIP 书源插件体系形态设计来源 [@CoCo-1114](https://github.com/CoCo-1114)。
- **许可与范围**：App 本体采用 [GPL-3.0](LICENSE) 开源协议。代码贡献限于 App 壳与本仓公开的原生适配；第三方组件按各自许可与署名分发。在线内容来自第三方，版权归各自权利人，本项目与内容提供方无隶属关系，不托管作品，不绕过付费或访问权限。

书架、进度和缓存保存在设备上。如开启云端同步，相关内容会发送到你选择的服务，使用前请阅读应用内说明。
