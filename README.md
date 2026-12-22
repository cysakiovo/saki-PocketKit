[简体中文](README.md) | [English](README.en.md)

# saki-PocketKit

<p align="center"><img src="docs/brand/saki-pocketkit-logo.png" width="720" alt="saki-PocketKit"></p>


一个 APP（显示名 **saki-PocketKit**，1.8.0 起启用）装四个模式：**VideoCut 视频**、**FileGet 文件**、**Livehub 直播**、**PicLab 图片**。顶部切换模式，每个模式有自己的三个底栏页签，外观、设置与历史各自独立。

源码公开，按 GNU General Public License v3.0（SPDX：GPL-3.0-only）发布：可以自由使用、修改、分发，也可以商用；分发修改后的版本时须以同样条款开放源代码。

[![License](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%207.0%2B-3DDC84.svg)](docs/developer-guide.md)
[![ABI](https://img.shields.io/badge/ABI-arm64--v8a-lightgrey.svg)](docs/developer-guide.md)
[![Release](https://img.shields.io/github/v/release/cysakiovo/saki-PocketKit?label=Release&color=ff69b4)](https://github.com/cysakiovo/saki-PocketKit/releases)

- 显示名 / 包名：`saki-PocketKit` / `com.saki.videocut`（包名与 1.7.0 一致，覆盖安装即可升级）
- 运行环境：Android 7.0（API 24）及以上，仅打包 `arm64-v8a`
- 技术栈：Kotlin + Jetpack Compose + Media3 1.5.1 + OkHttp + Gson + ncnn（原生推理层）

## 四个模式

| 模式 | 显示名 | 三个页签 | 做什么 |
| --- | --- | --- | --- |
| 视频 | VideoCut | 首页 / 本地 / 历史 | 粘贴链接解析、在线预览、下载成完整 MP4、字幕提取、本地剪辑、补帧与画质增强 |
| 文件 | FileGet | 提取 / 下载 / 历史 | 粘贴网盘或直链链接提取文件、排队下载、查看下载历史 |
| 直播 | Livehub | 发现 / 收藏 / 历史 | 浏览与收藏直播频道、回看观看历史 |
| 图片 | PicLab | 图库 / 修图 / 批量 | 裁剪、旋转、翻转、调尺寸、转格式、清 EXIF、批量处理 |

顶部四个模式的顺序固定为 视频 → 文件 → 直播 → 图片，切换模式不重启应用、不清空历史，正在跑的后台任务（下载、补帧、批量导出）会继续执行。

> v1.8.0 是四模式合版的第一版：视频模式能力完整；图片模式可裁剪 / 旋转 / 翻转 / 调尺寸 / 转格式 / 清 EXIF / 批量处理；文件模式可提取直链、队列下载与断点续传；直播模式可解析哔哩哔哩、虎牙、斗鱼与 m3u8、flv 直链并全屏播放（斗鱼受平台签名限制，当前只能查看房间信息）。各模式能做什么、不能做什么，见 [docs/user-guide.md](docs/user-guide.md)。

> 当前版本 **v2.1.2**（versionCode 8）：下载解析内核可独立更新、新品牌开屏与桌面图标、开屏整体放慢约 30%。完整变更见 [CHANGELOG](CHANGELOG.md)；真机开屏、四模式与升级截图见 [截图展示](#截图展示)。

## 目录

- [四个模式](#四个模式)
- [亮点速览（视频模式）](#亮点速览视频模式)
- [截图展示](#截图展示)
- [支持平台（视频模式）](#支持平台视频模式)
- [安装方法](#安装方法)
- [使用教程（四模式）](#使用教程四模式)
- [未实测项目（1.8.0）](#未实测项目180)
- [常见问题 FAQ](#常见问题-faq)
- [隐私与声明](#隐私与声明)
- [项目结构](#项目结构)
- [从源码构建](#从源码构建)
- [鸣谢](#鸣谢)
- [更新日志](#更新日志)
- [征求建议](#征求建议)
- [许可证](#许可证)
- [给个 Star 吧](#给个-star-吧)

## 亮点速览（视频模式）

以下集中在视频模式，文件、直播、图片三个模式的说明见 [docs/user-guide.md](docs/user-guide.md)。

1. **一键解析**：粘贴链接自动识别平台，20 个平台专用解析器 + 通用网页解析 + WebView 兜底。
2. **分 P 与清晰度**：列出全部可用清晰度；多 P 视频可单选，也可勾选后批量下载。
3. **在线预览**：解析完直接播放，不必先下载。
4. **下载成完整 MP4**：DASH 音视频分轨下载后本地无损合并；HLS（m3u8）分段下载；直链直接下。
5. **字幕提取**：走 B 站官方字幕接口，可选轨道，一键复制或下载 txt。
6. **本地剪辑**：截取、裁剪、旋转、镜像、调色、变速、音量、静音、水印、多段拼接、截帧、提取音频。
7. **补帧与画质增强**：RIFE v4.6 任意时间点插帧 + Real-ESRGAN 超分，模型随包，输出另存新文件。
8. **历史与最近解析**：解析记录可搜索、复制链接、在线预览、删除；首页「最近解析」一键回到详情。
9. **可定制的外观**：纯色 / 渐变 / 自定义图片背景、主题色与调色盘、深色模式、沉浸式全屏、底部导航或可收起侧边栏。
10. **应用内更新**：三源（国内镜像 / GitHub 直连 / 阿里云 OSS 兜底）、断点续传、SHA-256 校验。
11. **可更新的下载解析内核**：20 个平台解析器 + 通用 / WebView 兜底统一为独立内核，可在设置里手动或自动从 GitHub Release 更新（稳定 / 预览通道），也可在解析失败时一键「更新内核后重试」；SHA-256、签名证书与 API 兼容性校验，失败自动回退内置。

剪辑、补帧、增强的导出结果一律另存为新文件，原视频不会被修改或删除。

## 截图展示

以下 2.1.2 真机截图来自 OPPO K12（Android 16）。为保护个人设置，截图使用浅色主题 + 纯色背景，未展示用户自定义背景；截图期间产生的测试解析记录已清空。

### 2.1.2 真机截图

| 开屏：字标上浮 → 完整内容 | 桌面图标（系统应用详情） |
| --- | --- |
| ![开屏](docs/screenshots/2.1.2/splash-strip.jpg) | ![桌面图标](docs/screenshots/2.1.2/icon.jpg) |
| 视频 VideoCut | 文件 FileGet |
| ![VideoCut 首页](docs/screenshots/2.1.2/video.jpg) | ![FileGet 首页](docs/screenshots/2.1.2/fileget.jpg) |
| 直播 Livehub | 图片 PicLab |
| ![Livehub](docs/screenshots/2.1.2/livehub.jpg) | ![PicLab](docs/screenshots/2.1.2/piclab.jpg) |
| 应用内更新（2.1.1 → 2.1.2，OSS 源） | 已是最新版本 |
| ![更新提示](docs/screenshots/2.1.2/update-dialog.jpg) | ![已是最新版本](docs/screenshots/2.1.2/update-checked.jpg) |

更多实机验证说明见 [docs/screenshots/2.1.2/README.md](docs/screenshots/2.1.2/README.md)；B 站解析实测见 [parse.jpg](docs/screenshots/2.1.2/parse.jpg)。

### 旧版界面截图（1.5.0，仅存档）

以下是旧版视频模式与设置页截图，仅作界面存档；其中的旧品牌、旧版本号和已调整的设置项不再对应当前版本。

| 首页 | 平台选择 |
| --- | --- |
| ![首页](docs/screenshots/01-home-parse.jpg) | ![平台选择](docs/screenshots/02-platform-picker.jpg) |
| 本地文件 | 解析历史 |
| ![本地文件](docs/screenshots/05-files.jpg) | ![解析历史](docs/screenshots/10-history.jpg) |
| 我的 | 关于 |
| ![我的](docs/screenshots/11-profile.jpg) | ![关于](docs/screenshots/17-about-dev-note.jpg) |
| 个性化 | 个性化 · 背景 |
| ![个性化](docs/screenshots/12-personalize.jpg) | ![个性化 · 背景](docs/screenshots/13-personalize-bg.jpg) |
| 设置 | 设置 · 后台任务与诊断 |
| ![设置](docs/screenshots/18-settings.jpg) | ![设置 · 后台任务与诊断](docs/screenshots/19-settings-tasks.jpg) |
| 自定义图片背景 · 首页 | 自定义图片背景 · 本地文件 |
| ![自定义图片背景 · 首页](docs/screenshots/20-home-custom-bg.jpg) | ![自定义图片背景 · 本地文件](docs/screenshots/21-files-custom-bg.jpg) |

## 支持平台（视频模式）

解析链路：专用解析器 → 通用网页解析（og:video / JSON-LD / 直链嗅探）→ WebView 嗅探（m3u8 / mp4）→ 中文原因提示。

| 平台 | 解析方式 | 备注 |
| --- | --- | --- |
| B 站（bilibili） | 专用解析器 | 支持 BV 号 / av 号 / b23.tv 短链 / 分 P 链接；高清与字幕需 SESSDATA |
| 快手 | 专用解析器 | 云端 IP 易被风控拦截，家宽网络预期可用 |
| 抖音 | 专用解析器 | 分享页 SSR 取流，实测 1080p / 720p / 540p 无水印直链；图文与直播回放不支持 |
| 腾讯视频 | 专用解析器 | 实测可用 |
| 爱奇艺 | 专用解析器 | 实测可用 |
| 优酷 | 专用解析器 | 实测可用，云端 IP 偶发风控 |
| 芒果 TV | 专用解析器 | 实测可用 |
| 搜狐视频 | 专用解析器 | 实测可用，含 www.sohu.com 文章 / 视频页 |
| 微博 | 专用解析器 | 实测可用 |
| 好看视频 | 专用解析器 | 实测可用 |
| 央视频 | 专用解析器 | 实测可用，支持新版 VIDA 页面与专辑分页 |
| 皮皮虾 | 专用解析器 | 实测可用，选中档位显示真实体积 |
| AcFun（A 站） | 专用解析器 | 实测可用 |
| 知乎 | 专用解析器 | 实测可用 |
| YouTube | 专用解析器 | **需自行准备网络代理**；已实现 signatureCipher 解混淆，仅过离线夹具，未真机实测；n 参数与 PO token 未实现 |
| X（Twitter） | 专用解析器 | **需自行准备网络代理**；一帖多视频按分 P 建模，可多选批量下载 |
| TikTok | 专用解析器 | **需自行准备网络代理**；按开源实现编写，未实测 |
| Instagram | 专用解析器 | **需自行准备网络代理**；按开源实现编写，未实测 |
| Facebook | 专用解析器 | **需自行准备网络代理**；按开源实现编写，未实测 |
| Vimeo | 专用解析器 | **需自行准备网络代理**；按开源实现编写，未实测 |
| 其他网页 | 通用解析 + WebView 兜底 | 能嗅探到 m3u8 / mp4 就能下，不保证成功 |
| 微信视频号 / 抖音精选（青桃）/ 番茄短剧 / 红果短剧 | 不支持 | 命中即给出中文原因：需要登录态、签名或 DRM 加密流 |

说明：

- 解析依赖各平台的公开接口，平台改版或风控策略变化都会导致解析失败，这是预期内的限制。
- 西瓜视频、小红书、全民小视频、秒拍没有专用解析器，会落到通用解析 / WebView 兜底，成功率不保证。

## 安装方法

### 方式一：下载 APK

1. 打开仓库的 [Releases](https://github.com/cysakiovo/saki-PocketKit/releases) 页面，下载 `saki-PocketKit-<版本>-debug.apk`。2.0.0 起安装标识为 `com.saki.pocketkit`，与旧版不互通，需先卸载旧版再安装。
2. 安装包只含 `arm64-v8a`，请确认手机是 64 位 ARM 架构（近几年的主流机型都是）。
3. 首次安装需要在系统里允许「安装未知应用 / 未知来源应用」，安装完成后可随时关掉。
4. 之后升级直接覆盖安装即可，历史记录、下载文件、外观设置与 SESSDATA 都会保留。

> 0.0.6 起安装包 applicationId 为 `com.saki.videocut`；0.0.5 及更早是 `com.meow.bilicut`，两者互不覆盖。从 0.0.5 及更早升级需要先卸载旧版，旧版的历史、下载文件、外观设置与 SESSDATA 不会迁移。

若 Releases 里还没有 v1.0.0 资产，可先按下面的方式从源码构建。

### 方式二：从源码构建

见 [从源码构建](#从源码构建)，完整说明（含 NDK / CMake 原生层）在 [docs/developer-guide.md](docs/developer-guide.md)。

## 使用教程（四模式）

四个模式的完整说明（能做什么 / 怎么用 / 当前版本边界）见 [docs/user-guide.md](docs/user-guide.md)。下面是各模式的最短路径。

### 视频模式（VideoCut）

1. **粘贴链接**：打开「首页」，把视频链接粘进输入框（支持「视频链接 / BV 号 / av 号」）。B 站额外支持 b23.tv 短链与分 P 链接。
2. **选平台或自动识别**：输入框左侧的小方块是平台选择，默认自动识别；点它弹出平台面板，可指定某个平台解析器，面板底部「自动识别」恢复默认。
3. **解析**：点「解析」。成功后下方出现「视频详情」，失败会弹出中文原因。
4. **选分 P 与清晰度**：详情里可切换当前分 P，勾选多个分 P 后「下载所选」批量下载；清晰度列表里置灰的档位需要登录态，点它会弹出 SESSDATA 引导。
5. **在线预览 / 下载**：点「在线预览」直接播放；点「下载 MP4」下当前分 P，或「下载所选」批量下；「下载封面」另存封面图。
6. **本地文件**：切到「本地」Tab，可「导入」手机里的视频 / 音频 / 图片。视频条目提供「播放」「编辑」「补帧/增强」「保存相册」「删除」；未完整下载的文件会标红并提示「文件不完整」。
7. **剪辑**：本地视频 →「编辑」。底部工具标签依次是剪辑（起止点）、画面（裁剪比例 / 旋转 / 水平镜像 / 输出分辨率）、调色（亮度 / 对比度 / 饱和度）、速度与音频（播放速度 / 音量 / 静音）、水印、拼接；右上角「导出视频」，更多菜单里有「截取当前帧」与「提取音频」。
8. **补帧 / 增强**：本地视频 →「补帧/增强」。先看探测出的时长 / 分辨率 / 帧率，再设目标帧率（24–120，须高于源帧率）与超分倍率（1.5x / 2.0x，可关）；建议先「跑微基准（10 帧）」或勾「只处理前 5 秒」预览效果，再点「开始」。结果另存新文件，可「保存相册」或「去剪辑」。
9. **字幕提取**：首页视频详情 →「提取字幕」（目前仅支持 B 站，且需先在「我的」填 SESSDATA，否则列表为空）。弹窗里选轨道，可「复制」或「下载 txt」。
10. **历史**：切到「历史」Tab，可搜索标题 / BV 号 / UP 主 / 链接，单条「复制链接」「在线预览」「删除」，或「清空」全部；首页「最近解析」点击后回到详情。
11. **个性化**：「我的」→「个性化」。可设背景（纯色 / 渐变 / 自定义图片，含模糊与遮罩）、卡片与顶栏底栏不透明度、主题色与提示色（可跟随背景自动取色）、深色模式、沉浸式全屏、播放页详情卡片不透明度、导航样式（底部导航栏 / 可收起侧边栏）。
12. **更新**：「我的」→「应用版本」。点「检查更新」，可在「更新源」里选国内镜像 / GitHub 直连 / 阿里云 OSS；有新版本时弹窗显示更新说明与安装包大小，下载支持断点续传，校验通过后拉起系统安装。
### 文件模式（FileGet）

1. 切到顶部「FileGet」→「提取」：粘贴链接或整段分享文本，点「提取」，逐条确认后加入下载。
2. 「下载」：看进度与速度，可暂停 / 继续 / 重试 / 取消；顶部滑块调并发数（1~5，默认 3）。
3. 「历史」：可重新下载、直接打开、删除单条或清空。

### 直播模式（Livehub）

1. 切到顶部「Livehub」→「发现」：粘贴直播间链接（哔哩哔哩 / 斗鱼 / 虎牙）或 `.m3u8` / `.flv` 直链，点「解析」。
2. 「收藏」：把当前直播间收藏，下次一点即播；再点一次取消收藏。
3. 「历史」：按时间倒序保留最近播放过的直播间（上限 200 条），可重播、删除单条或清空。

### 图片模式（PicLab）

1. 切到顶部「PicLab」→「图库」，选一张或多张图片；选单张直接进入「修图」。
2. 修图页按面板依次：裁剪 → 变换（旋转 / 翻转）→ 尺寸 → 格式 → EXIF，随时可撤销 / 重做。
3. 「批量」：确认要套用的操作与目标格式后统一导出；导出前可改文件名、画质与 EXIF 处理方式，原图不会被覆盖。

## 未实测项目（1.8.0）

1.8.0 的构建只在 GitHub Actions 上做过编译与单元测试，下面这些是**没有真机跑过**的部分，遇到问题请先按「预期行为」自查再反馈：

- **图片模式**：迁入的裁剪 / 手势代码原本运行在更高的 SDK 与更新的 Compose 版本上，本项目是 minSdk 24 + Compose 1.7.5，裁剪框对位、双指缩放与旋转的观感未做真机比对。
- **批量处理**：EXIF 方向不一致的照片先转正再套用水印位置这条链路、以及重名文件在相册里被系统追加 `(1)` 的情况未实机验证。
- **直播模式**：虎牙默认走 FLV（Media3 内置 FlvExtractor），未真机验证；若黑屏或无声请改用 HLS 线路。斗鱼拿不到播放地址（需要风控签名），当前只能显示房间信息。B 站直播线路的长期稳定性未做压测。
- **文件模式**：断点续传在杀进程后从 `.part` 恢复、MediaStore.Downloads 落盘位置在不同厂商 ROM 上的表现、用文件管理器打开私有目录文件，均未实机验证。
- **开屏页**：静态开屏与短句在真机上的观感（尤其 60Hz 屏与开启「减少动画」时）未做比对。
- **系统适配**：Android 7 / 12 / 14 三档的静态开屏首帧、横屏进入直播全屏后的系统栏复位、文件后台下载的前台服务通知、进程被杀后回到上次模式与页签，均未逐档真机验证。

## 常见问题 FAQ

**Q：解析失败怎么办？**
A：先确认链接能在浏览器里正常打开，再试这几步：换网络（云端 IP 更容易被风控）、在首页平台方块里手动指定平台、如果是 B 站高清或字幕就先去「我的」填 SESSDATA。解析器依赖各平台公开接口，平台改版或风控会导致失败，属于预期内限制。仍无法解决可加交流群反馈：QQ 群 1139161107（进群验证需完整填写应用名称 saki-VideoCut，注意区分大小写）。**待用户确认**：应用显示名自 1.8.0 起为 saki-PocketKit，QQ 群验证名是否同步修改需群主确认，本条群规则暂未改动。

**Q：B 站为什么只有 480P？**
A：1080P 及以上清晰度需要登录态。在「我的」页填入浏览器里的 SESSDATA Cookie 后重新解析即可，填完点「显示」可核对。

**Q：SESSDATA 会被上传吗？**
A：不会。SESSDATA 只保存在手机本机的应用数据里，仅用于向 B 站接口证明登录态，不上传任何服务器，不统计。卸载应用或在系统设置里清除应用数据即可彻底删除。

**Q：境外平台解析不了？**
A：YouTube、X、TikTok、Instagram、Facebook、Vimeo 需要自行准备网络代理，App 不会替你代理。其中 YouTube、TikTok、Instagram、Facebook、Vimeo 只按开源实现编写，未在真机网络下实测。

**Q：补帧很慢、手机发热？**
A：补帧与超分是纯 CPU 推理（当前构建未启用 GPU），耗时取决于分辨率与目标帧率。建议先用「跑微基准（10 帧）」看单帧耗时，或勾「只处理前 5 秒」确认效果；处理期间可随时「取消」。发热严重时应用会自动降速，必要时暂停。

**Q：下载的文件提示「文件不完整」？**
A：说明下载中断过，播放到缺失片段会报错。在「本地」页删除该文件后重新下载即可。

**Q：更新失败 / 提示「距离上次 OSS 检查不足 24 小时」？**
A：冷却按更新源区分——仓库路线（国内镜像 / GitHub 直连）不设冷却，随时可以点「检查更新」；阿里云 OSS 试用有读取次数限制，每台设备 24 小时最多查一次（升级到新版本后自动重置）。下载失败时可在「更新源」里换一个源重试，镜像失败会自动换 OSS 兜底；系统未允许「安装未知应用」时，弹窗会引导去设置里打开后重试。

**Q：为什么只有 arm64-v8a？**
A：补帧与超分的原生推理层（ncnn + RIFE / Real-ESRGAN）只提供了 arm64 的预编译依赖，打包其它 ABI 会让包体翻倍且没有实际收益。32 位设备与 x86 模拟器无法安装。

## 隐私与声明

- **只存本机**：SESSDATA、解析历史、外观设置、下载与导出的媒体文件全部保存在手机本机，不上传、不统计。完整说明见 [PRIVACY.md](PRIVACY.md)，应用内「我的 → 关于 → 隐私协议」可跳转查看。
- **安全声明**：首次启动会弹出安全声明，同意后不再提示。
- **可用性**：解析能力依赖各平台公开接口，可用性会随平台策略变化而变化。
- **性质**：本应用是个人开发作品，源码以 GPL-3.0-only 公开：可以自由使用、修改、分发，也可以用于商业用途；分发修改后的版本时须以同样条款开放源代码。
- **平台图标**：界面里的平台徽标用的是各平台 App 的真实图标，仅用于标识链接来源，版权与商标归各平台所有者所有，本项目不主张任何权利。

## 项目结构

| 目录 | 内容 |
| --- | --- |
| `app/src/main/java/com/saki/videocut/` | Kotlin 源码：`mode` 四模式契约（AppMode / ModeSpec / ModeSpecs / ModeEnv）与占位界面、`model` 数据模型、`data` 本地存储、`bili` B 站专用、`media` 下载合并与剪辑、`enhance` 补帧超分、`photo` 图片编辑（crop / gesture）、`photoeditor` 图片后处理与 EXIF、`update` 应用内更新、`kernelhost` 下载解析内核更新与加载、`util` 报错归类 / 诊断导出 / 语言、`ui` Compose 页面与组件 |

| `app/src/main/java/com/saki/videocut/filemode/` `live/` `photo/` | 文件 / 直播 / 图片三个模式的界面与逻辑（FileModeHost / LiveModeHost / BatchScreen 等） |
| `app/src/main/java/com/saki/videocut/splash/` `egg/` | 开屏短句（SplashGate / SplashLinePicker）与标题连点彩蛋（EasterEggs / EggLines / EggScene） |
| `kernel-api/` `kernel/` `kernel-pack/` | 下载解析内核：共享 API / 模型（kernel-api）、20 个平台解析器与通用 / WebView 兜底实现（kernel）、独立打包 APK（kernel-pack） |

| `app/src/main/cpp/` | 原生推理层（CMake + ncnn + RIFE / Real-ESRGAN JNI） |
| `app/src/main/res/` | 资源；文案按模块拆分在 `values*/strings_*.xml`（简中 / 英 / 日 / 繁体） |
| `app/src/main/assets/enhance/` | 随包模型（rife-v4.6、realesr-general-x4v3） |
| `app/src/test/` | JVM 单测与解析器离线样本 |
| `tools/` | 构建、发布、二进制校验、原生主机测试脚本 |
| `docs/` | 文档，索引见 [docs/README.md](docs/README.md) |
| `.github/` | CI、Dependabot、Issue 模板 |

逐文件说明见 [docs/developer-guide.md](docs/developer-guide.md) 的「目录结构」。

## 从源码构建

```bash
bash tools/setup_env.sh      # 首次：JDK 17 + Gradle 8.9 + Android SDK 35
bash tools/build.sh          # 产物 dist/saki-PocketKit-<版本>-debug.apk
bash tools/build.sh release  # 需签名，配置见详细文档
```

原生层（NDK 26.1.10909125 + CMake 3.22.1）、目录结构、测试、更新通道发布命令等详见 [docs/developer-guide.md](docs/developer-guide.md)。

## 鸣谢

本表与应用内「我的 → 关于 → 鸣谢名单」对应同一套来源事实：应用内按来源合并展示（共 24 条），本表按组件/来源粒度分列，并额外收录仅参考、未随包分发的来源，因此条目数与顺序不完全相同；逐项记录（含 commit、SPDX 与复制范围）见 [docs/BORROWED.md](docs/BORROWED.md)。

| 项目 | 作者 | 用途 | 许可证 |
| --- | --- | --- | --- |
| bilibili-API-collect | SocialSisterYi | B 站接口文档与 wbi 签名算法配方参考（原仓库已停止维护） | CC-BY-NC-4.0 |
| bilibili-api-collect（fork） | afiuh | 原仓库删库后仍在参考的接口文档镜像 | CC-BY-NC-4.0 |
| yt-dlp | pukkandan（作者）与 Grub4K、bashonly、coletdjnz（维护者） | wbi 签名核对、多平台解析与字幕提取流程参考 | Unlicense |
| yutto | Nyakku Shigure（yutto-dev） | wbi 签名核对与 B 站下载流程参考 | GPL-3.0 |
| bilimiao2 | 10miaomiao | 字幕地址 https 修正等播放实现参考 | GPL-3.0 |
| BBDown | nilaoda | 字幕接口与下载流程调研对照 | MIT |
| AndroidX Media3（ExoPlayer / Transformer） | Google AndroidX | 在线预览播放、音视频流合并与剪辑转码 | Apache-2.0 |
| OkHttp | Square | 网络请求与接口调用 | Apache-2.0 |
| Gson | Google | 接口返回 JSON 解析 | Apache-2.0 |
| kotlinx.coroutines | JetBrains | 异步任务与后台下载调度 | Apache-2.0 |
| Jetpack Compose / Material3 | Google AndroidX | 界面与主题 | Apache-2.0 |
| ncnn | Tencent | 补帧 / 超分推理后端（Vulkan 与 CPU） | BSD 3-Clause |
| rife-ncnn-vulkan | nihui | RIFE 补帧模型的 ncnn 实现与权重 | MIT |
| Practical-RIFE | hzwer | RIFE v4.6 补帧模型权重 | MIT |
| Real-ESRGAN | Xintao Wang | realesr-general-x4v3 超分模型权重 | BSD 3-Clause |
| realesrgan-mobile | Ibrahim Ghadre | 上述超分权重的 ncnn 转换版本 | MIT |
| android/snippets | Android Open Source Project | 共享轴转场动效参考 | Apache-2.0 |
| Coil | Coil Contributors | 仅借鉴图片加载思路（内存 LRU / 并发请求去重 / 磁盘缓存淘汰），未引入依赖、未随包分发 | Apache-2.0 |
| nowinandroid | Google / AOSP | 仅借鉴写法（列表稳定 key、不可变数据标注、首帧后延后重活），未随包分发 | Apache-2.0 |
| saki-LinkDeck | cysakiovo | 图片模式的 photoeditor 模块迁入（15 个 .kt，含裁剪、手势、编辑管线） | GPL-3.0-or-later |
| link-downloader | MoyerZhang-Claude | 文件模式的网盘链接提取与下载队列流程参考（未复制代码） | GPL-3.0 |
| Seal | JunkFood02 | 下载队列与任务状态的交互参考（未复制代码） | GPL-3.0-only |
| ImageToolbox | T8RIN | 迁入 37 个裁剪 / 手势文件（photo/crop 34、photo/gesture 3，文件头保留 Apache-2.0 原文与版权行） | Apache-2.0 |
| AndroidX ExifInterface | Google AndroidX | 图片 EXIF 读取与清除 | Apache-2.0 |

第三方组件的许可全文见 [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)，迁入与参考来源的逐项记录见 [docs/BORROWED.md](docs/BORROWED.md)。

表中第三方条目的许可证写作 `GPL-3.0` 时，表示上游仓库没有标注 `-only` / `-or-later`，按上游 LICENSE 原文照录；本项目自有源码统一写作 `GPL-3.0-only`。

下表列出的来源**没有复用**：PanDL / cloud-drive-link-parsing 仓库根目录没有 LICENSE（保留所有权利），只读了思路、没有复制任何代码；PureLive 及其各 fork 许可未确认且为 Flutter 实现，只参考了行为；bilibili-API-collect 是 CC-BY-NC-4.0 的文档，只当资料查阅，没有搬代码。

## 更新日志

### 1.8.0（2026-12-09）

**新增**

- 四模式骨架：顶部切换 VideoCut 视频 / FileGet 文件 / Livehub 直播 / PicLab 图片，每个模式三个底栏页签，切换不重启、不清空历史。
- 图片模式（PicLab）接入：裁剪、旋转、翻转、调尺寸、转格式、清 EXIF、批量处理，全部在本机完成。
- 文件模式（FileGet）接入：粘贴链接或整段文本提取直链，队列下载支持暂停/继续/重试/取消与断点续传，后台走前台服务通知。
- 直播模式（Livehub）接入：哔哩哔哩 / 虎牙 / 斗鱼房间解析与通用 m3u8、flv 直链播放，支持收藏与最近播放；斗鱼当前只能看房间信息。
- 彩蛋：13 处藏在加载、空列表、解析失败等处，连点顶栏标题七次也能触发一个。

**其它**

- 底栏「工具」页已下线，原推荐工具卡片与封面资源一并删除，该位置现为当前模式的三个页签；「我的」改到底栏最后一项并在顶栏右上保留入口。
- 显示名由 saki-VideoCut 改为 saki-PocketKit；2.0.0 起安装标识也改为 `com.saki.pocketkit`，与旧版不互通，需卸载重装。
- 安装包与更新源资源名统一为 `saki-PocketKit-` 前缀。
- 许可自本版本起改为 GNU GPL-3.0-only：可以商用，分发修改版须同样条款开源；1.0.1 及更早版本仍按 MIT，不追溯。

更早的版本记录见 [CHANGELOG.md](CHANGELOG.md)。

## 征求建议

这个项目是一个人做的，很需要外面的眼睛。想要的功能、用着别扭的地方、解析失效的平台、翻译读着别扭的句子，甚至单纯一句吐槽，都欢迎来 [Issue](https://github.com/cysakiovo/saki-PocketKit/issues) 说一声；代码和文档的 review 也同样欢迎，哪怕只是改一个错别字的 PR 也很好。所有建议都欢迎，哪怕只是一个小想法 / 一句吐槽，没有「太小不值得提」这回事。第一次参与的话，[CONTRIBUTING.md](CONTRIBUTING.md) 里有从零开始的完整步骤。

## 许可证

- 本项目自有源码：GNU General Public License v3.0（SPDX：GPL-3.0-only），自 1.8.0 起适用，全文见 [LICENSE](LICENSE)。可以自由使用、修改、分发，也可以商用；分发修改后的版本时须以同样条款开放源代码。
- 第三方组件：各自适用其许可，见 [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)，迁入与参考来源逐项记录在 [docs/BORROWED.md](docs/BORROWED.md)，应用内「我的 → 关于 → 鸣谢名单」同步列出。
- 历史版本：1.0.1 及更早版本在其发布时按 MIT 提供，许可变更不追溯。
- 平台图标与商标归各平台所有者所有，不在本项目授权范围内（见 D-11），本项目不主张任何权利。
- 商用无需另行授权：GPL-3.0 本身允许商业使用；只是请勿改名换皮后倒卖，也欢迎赞助作者（QQ 群 1139161107）。

## 给个 Star 吧

ฅ^•ﻌ•^ฅ 如果它帮到你了，就去仓库点个 Star 吧，星星越多主人更新越有劲喵~

发现 Bug 或想加功能，欢迎提 [Issue](https://github.com/cysakiovo/saki-PocketKit/issues)。
