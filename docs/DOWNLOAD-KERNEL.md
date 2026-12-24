# 下载解析内核（可更新）

> 对应 App 2.4.1 / kernel 1.2.0。把全部视频解析渠道（20 个平台专用解析器 + 通用 / WebView / Unsupported 兜底）
> 做成独立于 App 发布、可在线更新的组件；站点改版导致解析失效时，用户不必等新版 App。

## 模块

| 模块 | 内容 |
|---|---|
| `:kernel-api` | 共享稳定层：`model`（Platform / VideoInfo / PlayResult / MediaStream 等）、`extract`（Extractor / SourceRef / ExtractException / ExtractHttp）、`bili`（BiliApi / BiliParser / BiliHttp / Wbi 核心）、`live`（LivePlatform / 直播模型 / 错误码 / LiveHttp）、`kernel.api`（ExtractorKernel / KernelRuntime / KernelApi） |
| `:kernel` | 全部视频解析器 + 直播平台实现（`live/BiliLivePlatform` 等，注册在 `DownloadKernelImpl.livePlatforms`），发布包名 `com.saki.videocut.kernel.impl`；入口 `DownloadKernelImpl : ExtractorKernel`；版本在 `kernel/version.properties` |
| `:kernel-pack` | 仅把 `:kernel` 打成可独立签名 / 加载的 APK，不带共享 API 与第三方库 |
| `:app` | 依赖 `:kernel-api` + `:kernel`（内置版，离线兜底）；`app/src/main/java/com/saki/videocut/kernelhost/` 负责更新、校验、加载与回退 |

## 版本与兼容

- 内核 versionCode / versionName / apiVersion / minAppVersionCode 在 `kernel/version.properties`；`apiVersion` 与 `KernelApi.API_VERSION` 必须相等，`minAppVersionCode` 不能高于 App 的 versionCode。
- **API 2（阶段 0 直播）**：`ExtractorKernel.livePlatforms` 是新增 ABI；`KernelApi.API_VERSION=2` 且 `kernel/version.properties` 的 `apiVersion=2`，旧 `apiVersion=1` 的更新内核会被拒绝。发布新的签名内核前，App 自带 kernel 仍可直接使用内置直播平台。
- **API 3（2026-12-24 直播账号凭据）**：`LiveAuth` 增加 `cookies: Map<String, String>` 与 `cookieFor(platform)` / `headersFor(platform, headers)`；`KernelApi.API_VERSION=3`、`kernel/version.properties` 的 `apiVersion=3`。API 2 的 App 与内核互拒；Cookie 由 App 侧 Keystore 加密保存，只按平台 key 注入推荐/搜索请求，不写日志。
- **API 4（2026-12-24 2.4.0 登录扩展）**：`LiveAuth` 增加 `tokens`（OAuth access token）与 `clientIds`（公开 OAuth Client-Id），新增 `tokenFor(platform)` / `clientIdFor(platform)`，`toString()` 脱敏；`LivePage` 增加可选 `noteCode`；`LiveErrorCode` 增加 `RATE_LIMITED`。`KernelApi.API_VERSION=4`、`kernel/version.properties` 的 `versionCode=2` / `versionName=1.1.0` / `apiVersion=4`。旧 API 3 内核被拒绝并回退内置内核。OAuth token 由 App 侧 Keystore 加密保存，按平台 key 只注入明确声明的 API 请求；OAuth 与网页登录细节见 [live-login.md](live-login.md)。
- **同一 API 4 周期追加图文能力（2026-12-24，2.4.0）**：新增 `ImageTextPost` / `ImageTextImage` 模型与 `ImageTextExtractor` 接口；`ImageTextKernel` 是独立可选接口（`imageTextExtractors` 专用 + `imageTextFallback` 通用兜底），内置 `DownloadKernelImpl` 实现它。`ExtractorKernel` 本身不变，API 4 的内核若没有 `ImageTextKernel`，App 自动跳过图文、仅走视频链路；旧 API 3 内核仍被拒绝。`ImageTextError.NOT_IMAGE_TEXT` 只表示「该链接不是图文（视频/直播）」，App 据此回退视频；其它异常按图文错误展示。图文解析器同样随内核热更新，接口约定见 `kernel-api/src/main/java/com/saki/videocut/extract/ImageTextExtractor.kt`。
- **kernel 1.2.0（versionCode 3，2.4.1 巡检）**：API 仍为 4。修复腾讯视频 `x/page` 短视频的 getkey 返回文件名（`.f622` 等）与档位推导名不一致导致直链 403；虎牙分区 / 搜索 HTML 改用桌面 UA（微信 UA 会被跳手机版）；LOOK / 芒果 TV 的 Base64 改用 okio（不再依赖 `android.util.Base64`，纯 JVM 可测）。稳定通道从残留的 1.0.0（code 1 / API 1）更新到 1.2.0（code 3 / API 4）。
- 检查顺序：先比较 versionCode 是否高于 max(内置, 生效, pending)，只有更新的包才检查 API 与最低 App 版本；渠道上残留的旧版本 / 旧 API 清单显示「已是最新」，不报「不兼容」。
- 更新版本必须高于 max(内置 versionCode, 当前生效 versionCode, 已下载 pending versionCode)。
- App 升级后，若内置内核 versionCode ≥ 更新内核 versionCode，自动丢弃更新并回退内置。

## 更新与校验

- 清单 `kernel.json`（固定 tag Release）：
  `schema, channel, versionName, versionCode, apiVersion, minAppVersionCode, assetName, size, sha256, publishedAt, changelog`。
- 通道固定标签：`download-kernel-stable` / `download-kernel-preview`，Release 标 prerelease，不影响 App 的 `releases/latest`。
- 获取顺序：App 更新源偏好为「国内镜像」时先镜像（ghfast.top + GitHub Release URL）再直连；为「GitHub 直连 / OSS」时先直连再镜像。内核不走 OSS。
- 下载后校验：文件大小、SHA-256、APK 签名证书 SHA-256（App 内置 pin `KernelConfig.CERT_SHA256`）、加载后版本号与清单一致。
- 自动检查：默认开启，启动时若距上次成功检查 ≥ 24 小时且处于不计费网络（Wi‑Fi）则静默检查并下载到 pending，下次冷启动生效。
- 手动检查 / 「更新内核后重试」：任意网络；下载校验成功且当前无任务时立即激活，否则提示下次启动生效。
- 恢复内置：立即切回内置并清理已下载的更新；启动时发现坏包 / 校验失败会自动回退并记录 warning。
- 加载失败（LinkageError、类缺失、类型不符等）也回退内置，不阻塞解析。

## 签名密钥（重要）

- 内核单独签名：`/root/work/_apps/_keystore/pocketkit-kernel.jks`（alias `saki-kernel`，PKCS12），口令 `pocketkit-kernel.txt`，均已 600；ECS 备份 `/root/work/_apps/_keystore/`。
- 证书 SHA-256 已写入 `KernelConfig.CERT_SHA256`。**换密钥必须发新版 App 同步更新 pin**；密钥丢失则已安装用户无法接收新内核，只能发新版 App 换 pin。
- 签名工具：`java -jar /root/tools/apksigner.jar`（build-tools 37.0.0），v1+v2+v3（minSdk 24）。
- 发布：`tools/publish_kernel.py` 会核对签名证书与 App pin 一致后才上传。

## 发布流程

1. 改解析器 / `kernel/version.properties`（versionCode +1，必要时 versionName）。
2. 提交并推送分支，等 CI 绿。
3. 打内核 tag：稳定 `kernel-v<versionName>`，预览 `kernel-preview-v<versionName>`（或手动在 Actions 里跑 `Kernel APK` 并选 channel）。
4. kernel.yml 构建 `:kernel-pack:assembleRelease`，把未签名 APK `saki-kernel-<versionCode>-unsigned.apk` 挂到对应固定 tag 的 prerelease。
5. 本地（手机）：
   ```bash
   TOK=$(GITHUB_APP_ID=6079614 GITHUB_APP_KEY=/root/.github_app/private-key.pem \
       python3 /root/tools/gh_app_token.py --owner cysakiovo)
   GITHUB_TOKEN=$TOK python3 tools/publish_kernel.py --channel stable --notes '修复 …'
   ```
   脚本会下载未签名包、签名、核对证书、生成 kernel.json，并上传签名 APK + `kernel.json`（唯一命名 APK 防缓存，最后替换清单；同名旧资产会被删除）。
6. 核对：Release 页有 `saki-kernel-<code>.apk` 与 `kernel.json`，且仍为 prerelease；在 App 设置 → 更新 → 下载解析内核 点检查更新验证。

## App 侧入口

- 设置 → 更新 → 下载解析内核：当前 / 内置 / 待生效版本、检查更新、自动检查开关、稳定 / 预览通道、恢复内置按钮、状态与错误行。
- 解析 / 取流失败后节流查一次内核；有新版本时错误弹窗出现「更新内核后重试」。
- 代码：`kernelhost/KernelConfig.kt`（通道、URL、pin）、`KernelManifest.kt`（清单解析与规则）、`KernelUpdater.kt`（下载校验）、`KernelLoader.kt`（DEX 加载与签名校验）、`KernelStore.kt`、`ExtractorKernelHost.kt`（生命周期）。

## 不在内核里的东西

直播界面 / 播放器 / 直播源开关 / 弹幕 / B 站扫码登录 UI、字幕 / 评论、下载传输层（OkHttp / HLS / Media3 / 合并）、应用更新本身仍随 App 发布。直播平台解析（`LivePlatform` 实现）已随内核热更新；本期内核不处理签名媒体 URL 过期后的自动重新解析（由播放页 `onReload` 触发重新取流）。
