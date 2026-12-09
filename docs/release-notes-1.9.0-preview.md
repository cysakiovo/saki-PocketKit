# saki-PocketKit v1.9.0-preview · 开屏动画、账号管理、直播信息区与图片模式修复

<p align="center"><img src="https://raw.githubusercontent.com/cysakiovo/saki-PocketKit/v1.9.0-preview/docs/assets/cover-saki.png" width="420" alt="saki-PocketKit"></p>

1.9.0 的预览包，把 1.8.1 之后攒下的一批改动合在一起验证：完整开屏动画、设置页重排与统一账号管理、叠在自定义背景上的文字加底衬、直播播放页信息区与可切换直播源，以及图片模式那条「选完图修图区检测不到 / 顶栏重复」的 P0 修复。versionName 是 `1.9.0-preview`、versionCode 21，和 1.8.1 装的不是同一个版本号，覆盖安装可以直接升级；包名仍是 `com.saki.videocut`。

| 模式 | 名字 | 这版的变化 |
| --- | --- | --- |
| — | 开屏 | 四件工具扇形淡入 → 口袋浮现 → 依次落袋 → Saki 手写 → 整页淡出，2.8 秒 |
| 全应用 | 设置 | 顺序改为 语言 / 账号 / 个性化；顶栏撤掉的头像入口改为底栏第 4 项齿轮 |
| 视频 | VideoCut | 页面上的说明文字加半透明底衬，自定义背景不再糊住字 |
| 文件 | FileGet | 同上；批量页与空态文案一并处理 |
| 直播 | Livehub | 播放页改上播放器下信息区；直播源面板靠右并带平台封面；源清单可配置 |
| 图片 | PicLab | 选图后直接进编辑器、去重顶栏、操作条下移、五面板单行滚动、文案四语言 |

## 下载

| 文件 | 大小 | SHA-256 |
| --- | --- | --- |
| `saki-VideoCut-1.9.0-preview-debug.apk` | {{SIZE}} | `{{SHA}}` |

这是 debug 签名的预览包，用于真机验证，不要当正式版分发。安装前如果装过 1.8.1，直接覆盖即可，历史、下载文件、外观与 SESSDATA 都会保留。

## 新增与改版

### 开屏动画

- 系统开屏图标交接后，四件彩色工具（磁带、文件夹、电视、照片）从左到右按扇形依次淡入，落位后口袋从上方浮现，四件工具再依次落袋，最后在袋身上以笔画生长的顺序写出 Saki，整页淡出。
- 全程 2.8 秒，底部一行问候短句从第 460ms 淡入并常驻到整页淡出。
- 系统开屏的放行条件仍然是「只看时间 300ms」，没有改回「等自有首帧」，那条路径会死锁（见 docs/handoff/C-splash-hang.md）。
- 系统设置的动画缩放为 0、或在设置里关掉开屏时，直接跳过，不会闪一帧。

### 设置与账号

- 设置页顺序：**语言 → 账号 → 个性化**，其后是启动、更新、补帧、悬浮窗、通知与隐私、存储、诊断，最后「更多」只留关于与鸣谢。
- 新增**账号管理页**：集中列出已保存的登录凭证（目前是哔哩哔哩 SESSDATA），可查看状态并一键移除；添加也在同一页，移除只清本机存储，不向平台发请求。
- 顶栏原来的头像入口撤掉后，个性化（模式图标透明度）与关于/鸣谢在设置页都有入口，不再是死路。

### 文字底衬

- 直接叠在页面背景上的说明文字、空态文案、底栏页签文字、标题，统一加一层不透明度下限 0.86 的底衬，配合自定义背景图时不会出现字看不清。
- 卡片、弹窗这类本来就有底色的容器里不重复加，避免出现双层色块。

### 直播

- 播放页改成**上播放器、下信息区**：标题、主播、观看人数、分区等能拿到的信息，拿不到就不显示占位。
- 「当前直播源」的选择面板改为靠右展开，每个平台名后附平台封面，可勾选启用哪些源。
- 广场卡片、封面、头像仍是三家平台的公开接口数据，网络请求清单见 PRIVACY.md。

### 图片模式修复

- 选完图直接进「修图」页并载入整批，上一张/下一张在批内切换；之前的症状是选完只更新列表、宿主拿不到图，看起来像修图区检测不到。
- 去掉编辑器自带的那排「选图/撤销/重做/重置」顶栏，操作条移到预览下方，顶栏只保留模式标题与四个模式图标。
- 五个面板入口（裁剪/旋转翻转/调尺寸/格式压缩/EXIF）从两行改成一行横向滚动，360dp 窄屏不再挤压预览。
- 编辑器全部按钮与提示改走语言资源，四语言齐全；没图时给说明文字 + 「选图」按钮。

## 已知限制

- 斗鱼仍受平台签名限制，解析链路能拿到房间信息，实际播放地址在部分房间拿不到。
- 虎牙 FLV 只在部分房间验证过，跨房间稳定性未压测。
- 直播广场的封面与头像走平台公开接口，接口变动会直接导致列表为空；此时切换平台或稍后重试。
- 账号管理目前只有哔哩哔哩一项，其它平台还没有登录凭证体系。
- 网盘解析仍只支持直链与公开提取，需要登录的网盘源还没做（在 1.9 计划里）。

## 留到正式版

- 图库改成设备全部照片的真多选（要申请媒体读取权限），长按移除单张。
- 直播弹幕、登录、录制、多画面。
- 需要登录的网盘源解析。
- H2b 图层引擎与 12MP 全链路。

## 验证

- CI：`assembleDebug` 与 `assembleRelease` 通过，lint 无 error；开屏时间轴有 11 项 JVM 单测（相位顺序、曲线单调、淡出收在放行点之前）。
- 本版**没有**做真机逐项复测，下面这些需要安装后自己过一遍：
  1. 开屏观感与节奏、深色模式对比度、小屏间距；
  2. 从图库多选 3~5 张直接进编辑器、批内翻页；
  3. 批量重命名点下去不再闪退；
  4. 四个模式底栏第 4 项齿轮都进同一个设置页；
  5. 直播广场切源、卡片进房间、全屏与退出系统栏复位；
  6. 自定义背景图下各页文字可读性。
- 崩了请附日志：`adb logcat -d | grep -n "FATAL EXCEPTION" -A 40`，取第一行异常类名与堆栈。

## English summary

Preview build of 1.9.0 (versionCode 21). Adds: a 2.8s splash animation (four tools fan in, pocket rises, tools drop in, "Saki" is written stroke by stroke, page fades), a reordered settings page with a unified account manager, translucent plates behind text drawn directly on the page background, a live player page with a room-info panel and a right-aligned source picker with platform covers, and a fix for the photo mode where picking images never reached the editor and the editor drew a duplicate toolbar. Debug-signed; install over 1.8.1. Known limits: Douyu playback URLs, Huya FLV stability, network-drive sources that require login. Not device-tested yet.
