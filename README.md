[English](README.en.md) | [简体中文](README.md)

# saki-PocketKit

<p align="center"><img src="docs/brand/saki-pocketkit-logo.png" width="720" alt="saki-PocketKit"></p>

一个 APP 装四种工具：**VideoCut 视频**、**FileGet 文件**、**Livehub 直播**、**PicLab 图片**。顶部切换模式，各模式有自己的页签、历史与外观设置。全部数据只保存在本机。

[![License](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%207.0%2B-3DDC84.svg)](docs/developer-guide.md)
[![ABI](https://img.shields.io/badge/ABI-arm64--v8a-lightgrey.svg)](docs/developer-guide.md)
[![Release](https://img.shields.io/github/v/release/cysakiovo/saki-PocketKit?label=Release&color=ff69b4)](https://github.com/cysakiovo/saki-PocketKit/releases)

- 显示名 / 安装标识：`saki-PocketKit` / `com.saki.pocketkit`（源码 namespace 仍为 `com.saki.videocut`）
- 运行环境：Android 7.0（API 24）及以上，仅 `arm64-v8a`
- 技术栈：Kotlin + Jetpack Compose + Media3 + OkHttp + Gson + ncnn

## 四个模式

| 模式 | 三个页签 | 做什么 |
| --- | --- | --- |
| VideoCut 视频 | 首页 / 本地 / 历史 | 视频链接解析、图文提取（独立图文页 / 保存图片）、在线预览、下载完整 MP4、字幕、剪辑、补帧、画质增强 |
| FileGet 文件 | 提取 / 下载 / 历史 | 提取直链、队列下载、暂停/继续/重试、续传与下载历史 |
| Livehub 直播 | 发现 / 收藏 / 历史 | 34 个直播源的推荐 / 搜索 / 分区、官方网页登录 / Cookie / OAuth 账号登录、M3U 导入与 m3u8、flv 直链播放 |
| PicLab 图片 | 图库 / 修图 / 批量 | 裁剪、旋转、翻转、调尺寸、转格式、清 EXIF、批量处理 |

各模式能做什么、怎么做、边界在哪：见 [用户说明](docs/user-guide.md)。

## 当前版本与安全迁移（请先读）

当前正式版 **2.4.1**（versionCode 13；修复设置 / 个性化 / 账号 / 「我的」返回层级与首次返回失效，修复虎牙 / 抖音网页登录页与登录弹窗；内核巡检后更新到 1.2.0，修复腾讯短视频直链、虎牙分区 / 搜索并重新发布稳定通道；登录扩展与图文提取仍属实验性）。上一正式版为 **2.4.0**（versionCode 12）；2.1.3 是签名迁移的过渡版。完整变化见 [CHANGELOG.md](CHANGELOG.md)。

- 2.1.2 及更早的 APK 使用已公开的 debug 测试密钥签名。**旧版签名不可信**，不要从群文件、网盘或第三方镜像安装旧版或“改版包”。
- 2.1.3 开始，应用内更新会校验离线私钥签名的更新清单，并识别新的发布证书；它自身仍用旧密钥签名以便覆盖 2.1.2。
- **2.2.0** 起对外 APK 由新的 release 密钥签名并带 Android 9+ 的 APK v3 密钥轮换：Android 9+ 可从 2.1.3 应用内升级并在系统层切换到新证书；Android 7/8 不支持 v3 轮换，2.2.0 为兼容旧系统仍带旧证书的 v2 签名，这些设备上的系统签名身份仍是旧证书（2.1.3 起的签名清单更新仍然有效）。
- 更新链路仍默认保留国内镜像；清单与 APK 的完整性由签名和 SHA-256 校验保证。**只从 [官方 Releases](https://github.com/cysakiovo/saki-PocketKit/releases) 下载**，并核对 Release 公布的 SHA-256。

## 下载与安装

1. 打开 [Releases](https://github.com/cysakiovo/saki-PocketKit/releases)，下载最新版 APK 并核对页面公布的 SHA-256。
2. 安装包只含 `arm64-v8a`，需 64 位 ARM 手机；首次安装要在系统里允许安装未知来源应用。
3. 2.1.2 及更早用户先按 Release 说明升级到 2.1.3，再升级 2.2.0；Android 7/8 的签名机制限制见上。
4. 源码构建、CI 与测试流程见 [开发说明](docs/developer-guide.md)。本仓库的构建只在 GitHub Actions 进行。

## 支持范围

- 视频模式 20 个专用解析器实现：**14 个已验证的国内平台** + **6 个实验性境外平台**（YouTube、X、TikTok、Instagram、Facebook、Vimeo，均需自备代理）。
- 直播模式 34 个直播源（32 个站内解析 + 2 个仅浏览器入口），支持推荐 / 搜索 / 分区、M3U 导入与直链播放；账号页支持 B 站 / 斗鱼 / 虎牙 / 抖音 / 快手 / YY 官方网页登录（B 站保留原生扫码），YouTube 可用 Google OAuth、Twitch 可用 Twitch OAuth（需维护者配置客户端），其余保留粘贴 Cookie。登录与 OAuth 的能力、配置和限制见 [直播账号登录](docs/live-login.md)；除已单独说明的迁移项外，新增平台仍属实验性。
- YouTube 的 n 参数与 PO token 尚未实现；境外平台未在真机网络逐项实测。不要把实验性功能当作已验证能力。
- 详细状态、限制与不支持范围见 [平台支持矩阵](docs/support-matrix.md)；常见问题见 [FAQ](docs/faq.md)。

## 截图

2.1.2 真机截图（2.1.3 界面未变）；截图使用浅色纯色背景，未使用个人配置。

| 开屏 | 桌面图标 |
| --- | --- |
| ![开屏](docs/screenshots/2.1.2/splash-strip.jpg) | ![桌面图标](docs/screenshots/2.1.2/icon.jpg) |
| VideoCut | FileGet |
| ![VideoCut](docs/screenshots/2.1.2/video.jpg) | ![FileGet](docs/screenshots/2.1.2/fileget.jpg) |
| Livehub | PicLab |
| ![Livehub](docs/screenshots/2.1.2/livehub.jpg) | ![PicLab](docs/screenshots/2.1.2/piclab.jpg) |

更多截图与存档见 [docs/screenshots](docs/screenshots/)。

## 隐私与安全

- 只存本机：SESSDATA、平台 Cookie、OAuth token、历史、外观设置、下载与导出的媒体都在手机本机，不上传、不统计。见 [PRIVACY.md](PRIVACY.md)。
- 安全问题请按 [SECURITY.md](SECURITY.md) 私下报告，不要在公开 Issue 贴漏洞细节或登录凭据。
- 平台图标与商标归各平台所有者所有，仅用于标识来源。

## 文档

- [使用说明（四模式）](docs/user-guide.md)
- [平台支持矩阵](docs/support-matrix.md)
- [常见问题](docs/faq.md)
- [开发说明](docs/developer-guide.md)
- [更新清单签名格式](docs/update-manifest.md)
- [发布与签名迁移流程](docs/release-process.md)
- [变更记录](CHANGELOG.md) · [第三方许可](THIRD_PARTY_LICENSES.md) · [参考来源](docs/BORROWED.md)

## 许可证

本项目自有源码采用 GNU General Public License v3.0（SPDX：`GPL-3.0-only`），自 1.8.0 起适用：可以自由使用、修改、分发，也可以商用；分发修改后的版本须以同样条款开源。1.0.1 及更早版本按发布时的 MIT 提供，许可变更不追溯。

第三方组件许可见 [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)。其中 `kernel` 的 31 个直播适配器 / 签名文件移植或改编自 [pure_live](https://github.com/liuchuancong/pure_live)（AGPL-3.0-only），保留 AGPL 头与来源，不并入 GPL-3.0-only；含这些组件的 APK / kernel-pack 对外分发须同时遵守 AGPL-3.0（提供对应源码与许可声明）。逐文件来源见 [docs/BORROWED.md](docs/BORROWED.md)，AGPL 全文见 [licenses/AGPL-3.0.txt](licenses/AGPL-3.0.txt)。

发现 Bug 或想加功能，欢迎提 [Issue](https://github.com/cysakiovo/saki-PocketKit/issues) 或参与 [CONTRIBUTING.md](CONTRIBUTING.md)。
