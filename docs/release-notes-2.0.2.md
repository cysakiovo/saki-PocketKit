<p align="center"><img src="https://raw.githubusercontent.com/cysakiovo/saki-PocketKit/v2.0.2/docs/assets/cover-saki-banner.png" width="420" alt="saki-PocketKit"></p>

# saki-PocketKit v2.0.2

一次小改动版：把站内播不了的直播源默认收起来，开屏底色从深蓝紫改成纯白。

## 下载

| 文件 | 说明 |
| --- | --- |
| `saki-PocketKit-2.0.2-debug.apk` | 通用调试签名包，arm64-v8a，minSdk 24 / targetSdk 35 |

- 体积：{{SIZE}} 字节
- SHA-256：`{{SHA}}`
- 版本：versionCode 3 / versionName 2.0.2
- 安装标识：`com.saki.pocketkit`

> 与 2.0.0 / 2.0.1 共用同一套调试签名，可以直接覆盖安装；从 1.8.x / 1.9.x 升级仍需先卸载（安装标识已从 `com.saki.videocut` 改为 `com.saki.pocketkit`）。

## 直播广场：不能播的源默认藏起来

- 首屏「当前直播源」菜单只列站内能播的 B 站、斗鱼、虎牙与粘贴直链，另外 31 个「仅列表」平台不再挤在里面。
- 这些源没有删除，藏在「管理直播源」里：顶部有一个总开关「显示仅列表源 · 这些平台站内不能播放，只能跳到浏览器（共 31 个）」，打开就恢复显示，选择会记住。
- 如果当前选中的恰好被隐藏，会自动回落到第一个可播源，不会留一个空白页。
- 搜索框与分区按钮依旧只对可播源生效。

## 开屏：纯白底色

- 系统开屏和自绘动画共用同一个底色，现在两处都是纯白，浅色/深色模式一致，中间不会再有深蓝紫 → 纯白的跳变。
- 白底上原来的白字看不见，所以一并调了：Saki 字标改成品牌蓝 `#2A2F86`，口袋下方的问候小字改成深灰 `#2E2629`。
- 状态栏图标跟着从浅色切成深色，纯白底上不会出现「白底白图标」。

## 已知限制

- 本版**没有做真机逐项验证**：构建期间 adb 无线调试离线，只走了 CI 编译与静态核查（资源引用、四语言键、括号配平）。
- 开屏白底的实际观感、以及「仅列表源」开关在深色模式下的对比度，都需要真机确认。
- 虎牙 FLV 直链、斗鱼真实播放地址依旧未在真机压测（沿用 2.0.1 的结论）。

## English summary

- List-only live sources (31 platforms that cannot play in-app) are now hidden by default; a new master switch in "Manage sources" brings them back and the choice is remembered. The current source falls back to the first playable one if it gets hidden.
- The splash screen background is now pure white in both light and dark mode, matching the system splash; the Saki wordmark switched to brand blue `#2A2F86` and the greeting line to dark grey `#2E2629`, with dark status-bar icons.
- No on-device verification this round (adb was offline during the build); only CI compilation and static checks were run.
