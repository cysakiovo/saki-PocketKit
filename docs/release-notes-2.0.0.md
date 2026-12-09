<p align="center"><img src="https://raw.githubusercontent.com/cysakiovo/saki-PocketKit/v2.0.0/docs/assets/cover-saki-banner.png" width="760" alt="saki-PocketKit"></p>

<h1 align="center">saki-PocketKit 2.0.0</h1>

<p align="center">视频 · 文件 · 直播 · 图片，一个应用四件事。</p>

## 下载

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `saki-PocketKit-2.0.0-debug.apk` | {{SIZE}} | `{{SHA}}` |

- 只含 `arm64-v8a`；debug 签名（固定证书 `ci/debug.keystore`，指纹 `B2:6C:A3:D5:81:7C:45:15:89:1E:AA:ED:E8:9B:62:2C:B1:CD:8E:3F:45:55:B4:46:23:20:B7:A6:0A:94:E2:95`）。
- 系统要求：Android 7.0（API 24）及以上。

> **这一版换了安装标识，必须先卸载旧版。** 旧版 `com.saki.videocut` 与新版 `com.saki.pocketkit` 是两个应用，不能覆盖安装；卸载会清掉本地历史、下载记录、外观设置与已保存的登录凭证（SESSDATA）。照片导出到系统相册的文件不受影响。

## 改名

- 应用名、安装标识、安装包名统一为 **saki-PocketKit**：`applicationId = com.saki.pocketkit`，版本号 2.0.0 / versionCode 1（换标识后重新计）。
- 更新资产前缀同步改为 `saki-PocketKit-`。旧版不会再收到更新提示（远端 versionCode 更小），这样不会出现「下了新包却装不上」的循环。
- 桌面图标、设置里的应用信息、任务卡片显示的都是 saki-PocketKit。

## 本版内容

这一版把 1.9.0 预览版的内容全部收了进来，并补上品牌统一：

### 开屏动画

- 2.8 秒完整动画：四件工具从左到右扇形依次淡入 → 口袋浮现 → 依次落袋 → 在袋身上按笔画写出 Saki → 整页淡出；口袋下方一行问候短句从 460ms 淡入并常驻。
- 系统开屏放行仍只看时间（300ms），不改回等待自有首帧，避免死锁；系统动画缩放为 0 或设置里关掉开屏时直接跳过。

### 设置与账号

- 设置页顺序：语言 → 账号 → 个性化 → 启动 / 更新 / 补帧 / 悬浮窗 / 通知隐私 / 存储 / 诊断 → 更多。
- 新增账号管理页，集中管理已保存的登录凭证（当前为哔哩哔哩 SESSDATA），可一键移除，只清本机存储、不联网。

### 可读性

- 直接叠在页面背景上的文字统一加底衬（不透明度下限 0.86）：顶栏标题、底栏页签、空态与说明文案、图片页与批量页的分节标题。

### 直播

- 发现页改为广场：封面、主播名、头像的卡片流，直播源在卡片区右上角显示「当前直播源：哔哩哔哩」并可切换；保留收藏与历史。
- 播放页改为上播放器、下信息区（标题、观看人数、主播等）；全屏播放与退出时的系统栏复位保持原样。

### 图片

- 修正选图后修图区读不到图、修图页顶栏重复的问题；面板改为单行横向滚动，20 多处硬编码中文改为四语言文案。

## 封面

发布封面换成 saki-PocketKit 横版主视觉，仓库里同时提供五种比例：`cover-saki-banner.png`（16:9）、`cover-2x1.png`、`cover-3x1.png`、`cover-1x1.png`、`cover-4x3.png`。

## 已知限制

- 直播：B 站线路未压测，斗鱼只显示房间信息（真实播放地址解析在 1.9 待办里），虎牙 FLV 未真机验证。
- 批量重命名：50 张以上大图的内存与耗时未做真机压测。
- 开屏动画：深色模式对比度、小屏（< 1080p）间距、动画关闭路径需真机确认。
- 换包名后旧版数据不迁移，这是设计取舍，不提供迁移工具。

## 验证

- CI：`assembleDebug` + `lint` 全绿（0 error）。
- 包信息：`versionCode=1`、`versionName=2.0.0`、`package=com.saki.pocketkit`、`targetSdk=35`、`arm64-v8a`。
- 本机 JVM 单测：开屏时间轴 11 项、批处理与重命名等既有用例继续通过。
- 真机：底栏对齐、直播广场、批量重命名三处仍需主人上手确认；崩溃时请附 `adb logcat -d | grep -n "FATAL EXCEPTION" -A 40`。

## English summary

saki-PocketKit 2.0.0 unifies the app name, package id (`com.saki.pocketkit`) and release asset names. **Uninstall the old build first** — the old and new package ids are separate apps and local data is not migrated. This release also ships everything from 1.9.0-preview: the 2.8s splash animation, reordered settings with an account page, readable text plates, the live plaza with room info, and the photo-mode fixes.
