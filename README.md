# saki-VideoCut

安卓端多平台视频工具：粘贴链接 → 解析分P与清晰度 → 在线预览 / 下载 MP4 → 本地剪辑、截帧、提取音频、拼接、提取字幕、补帧与画质增强。

- 界面名与代码包名：`saki-VideoCut` / `com.saki.videocut`（namespace）。
- 0.0.6 起安装包 applicationId 也是 `com.saki.videocut`（0.0.5 及更早是 `com.meow.bilicut`）：两者互不覆盖，装 0.0.6 必须先卸载旧版，旧版的历史、下载文件、外观设置、SESSDATA 不会迁移；0.0.6 之后的版本可正常覆盖安装与应用内更新。

## 功能

1. 链接解析：粘贴任意视频链接自动识别平台；B 站支持 `https://www.bilibili.com/video/BV...`、`av` 号、`b23.tv` 短链，多P可选。
2. 清晰度：自动列出可用清晰度；需要登录的清晰度在填入 SESSDATA 后可选。
3. 在线预览：直接播放 B 站 DASH 视频流 + 音频流。
4. 下载：DASH 视频/音频分别下载后本地无损合并成完整 MP4；也支持 durl 直链与封面下载。
5. 本地文件：导入手机里的视频/音频/图片，播放、删除、保存到相册。
6. 剪辑：起止点裁剪、裁剪比例、旋转、镜像、输出分辨率、亮度/对比度/饱和度、变速、音量、静音、文字水印。
7. 导出：导出视频、导出并拼接多个视频、截取当前帧（JPG）、提取音频（M4A）。
8. 导航：底部 4 Tab（首页 / 本地 / 历史 / 我的）；宽屏或「我的 → 导航样式」选侧栏时改为可收起侧边栏（收起 56dp / 横屏 168dp / 常规 196dp，横屏自动收起并隐藏顶栏）。
9. 历史：解析成功的链接自动入库（去重、倒序、截断 200 条），可搜索标题/BV/UP/原始输入、单条删除、清空；点击直接回到详情。
10. 自定义背景：纯色 / 6 组渐变预设 / 自选图片，可调模糊（0–30dp）、遮罩（0–0.85）、卡片透明度；另有 5 种主题色与深色模式。
11. 沉浸式全屏：默认隐藏状态栏与导航栏（边缘下滑临时唤出），「我的 → 沉浸式全屏」可关；播放页/剪辑页在沉浸式下整屏铺满。
12. 平台选择：链接框左侧小方块显示当前平台的真实 App 图标，点击弹出可上下滑动的平台面板；选中后链接直接进入对应解析器（失败照常报错），「自动识别」恢复默认。
13. 支持平台列表：首页「支持的平台」卡片列出全部专用解析器；视频详情副标题前显示平台徽标与平台名。
14. 字幕提取：B 站官方字幕接口（需 SESSDATA），可选轨道、一键复制、下载 txt。
15. 播放页：横屏左视频右信息两栏、右上角全屏按钮；在线预览下方显示简介、发布时间、播放量/弹幕/点赞/投币/收藏/评论/转发。
16. 剪辑页：预览不顶格（圆角黑底）、顶栏「导出视频」主按钮 + 更多菜单、时间轴与区间手柄、底部工具标签（剪辑/画面/调色/速度与音频/水印/拼接）。
17. 主题色：默认樱花粉，另有海盐蓝、薄荷绿、暮光紫、落日橙与自定义调色盘（HSV 调色盘，可取任意颜色）。
18. 鸣谢名单：「我的 → 关于」内默认收起，点击展开。
19. 公告与安全声明：启动弹公告（点「我知道了」或点弹窗外空白处都能关闭，可勾「今日不再提示」）；首次启动弹安全声明（含「你填写的隐私信息只存本机、不上传」条款），同意后不再弹。
20. 应用内更新：启动静默检查（失败不打扰）；「我的 → 关于 → 检查更新」手动检查；有新版本时弹窗显示版本号与更新说明、下载进度条，下载完拉起系统安装；SHA-256 不一致会删除文件并提示；未授权「安装未知应用」时引导去系统设置。
21. 个性化持久化：外观、主题色、背景、SESSDATA 双份写入（新旧两份 SharedPreferences）并全部 `commit()`，升级不丢。

## 目录

```
app/src/main/java/com/saki/videocut/
  MainActivity.kt / AppState.kt / AppViewModel.kt   界面入口、状态、ViewModel
  model/Models.kt                                    数据模型
  data/LocalStore.kt, MediaStoreSaver.kt             本地文件与相册保存
  data/HistoryStore.kt, SettingsStore.kt              解析历史、设置（SharedPreferences + Gson）
  bili/                                              B 站链接解析、接口请求、下载、字幕（SubtitleApi.kt）
  extract/                                           19 个平台解析器 + 通用/WebView 兜底 + Registry/ExtractorHub
  media/                                             合并/转封装、剪辑导出、截帧、HLS 下载
  ui/PlatformBadge.kt SubtitleDialog.kt ColorPicker.kt 平台徽标、字幕弹窗、调色盘
  ui/AppShell.kt                                     导航骨架（底部栏 / 可收起侧边栏）
  ui/HomeScreen.kt FilesScreen.kt HistoryScreen.kt ProfileScreen.kt
  ui/PlayerScreen.kt EditorScreen.kt                  播放器与编辑器
  ui/Theme.kt RemoteImage.kt Common.kt               主题与背景层、封面加载、通用组件
  ui/Dialogs.kt                                      公告 / 安全声明 / 更新弹窗
  ui/EnhanceScreen.kt                                补帧与画质增强页
  update/                                            应用内更新（UpdateConfig / UpdateModels / UpdateManager）
  enhance/                                           补帧超分管线、解码编码、模型安装、前台服务
  cpp/                                               原生层（CMake + ncnn + RIFE / Real-ESRGAN JNI）
  res/drawable-nodpi/plat_*.png                      各平台真实 App 图标（徽标）
tools/setup_env.sh                                   安装 JDK17 + Gradle 8.9 + Android SDK 35
tools/build.sh                                       构建 APK 到 dist/（debug / release）
```

## 构建

```bash
bash tools/setup_env.sh     # 首次
bash tools/build.sh          # 产物 dist/saki-VideoCut-<版本>-debug.apk
bash tools/build.sh release  # 需 keystore，见「应用内更新与签名」
```

依赖仓库镜像见 `settings.gradle.kts`（阿里云优先）。

## 测试

```bash
source tools/env.sh && ./gradlew --no-daemon testDebugUnitTest   # BiliParser 17 + GenericDuration 9 + Update 单测
```

## 支持平台

实测可用：B 站、腾讯视频、微博、好看视频、央视网、皮皮虾、A 站、知乎、爱奇艺、芒果 TV、搜狐视频、优酷（云 IP 偶发风控）。
快手：解析器按实测配方实现（离线 SSR 页面解析 + 直链 206 已验证），云端 IP 被风控拦截，真机家宽预期可用。
抖音：独立解析器 DouyinExtractor（分享页 SSR 两次请求取 window._ROUTER_DATA），实测 1080p/720p/540p 无水印直链；依赖分享页结构，图文与直播回放不支持。
仅按开源实现编写、本机网络不可达未实测：YouTube、X(Twitter)、TikTok、Instagram、Facebook、Vimeo。
通用兜底：GenericExtractor（页面 og:video / JSON-LD / 直链嗅探）、WebViewExtractor（WebView 嗅探 m3u8/mp4）。
已识别但明确不支持：西瓜、小红书、微信视频号、抖音精选、番茄短剧、红果短剧、全民小视频、秒拍。

## 备注

- 本地文件播放用 `DefaultDataSource.Factory(context, http)`，不要用 `DefaultHttpDataSource`（不支持 file://）。
- 解析器里的 `Regex` 改完要跑一次 class-init 冒烟，编译通过不代表正则合法。

- 高清晰度（1080P 及以上）与部分接口需要登录态：在「我的」页填入浏览器里的 `SESSDATA` Cookie；无登录态最高 480P。
- 播放地址按四层兜底依次尝试（`bili/BiliApi.kt` 的 `fetchPlay`）：
  1. `/x/player/wbi/playurl` + wbi 签名（`bili/Wbi.kt`）+ 浏览器 UA；
  2. `/x/player/playurl` + 浏览器 UA；
  3. `/x%2Fplayer%2Fplayurl`（编码路径）+ okhttp UA；
  4. durl 兜底 `fnval=1&platform=html5&high_quality=1`。
  实测门槛是 UA 不是签名：okhttp UA 走普通 playurl 一律 412。
- 产物：`dist/saki-VideoCut-<版本>-debug.apk`（debug 签名，可直接装到手机，允许「安装未知来源应用」）。
- 剪辑内核仍用 media3 Transformer；调研过 11 个开源安卓剪辑项目，均无「作者授权内置」表述且多数带 GPL/AGPL 或许可自相矛盾，故未内置，详见 `_refs/notes/embed-editor.md`。
- 仅供个人学习与本地处理使用。

## 补帧与画质增强

- 入口：本地文件列表里的「增强」，独立页面（`ui/EnhanceScreen.kt`），后台服务 `enhance/EnhanceService.kt`。
- 补帧：RIFE v4.6，任意 t 插帧，镜头切换自动复制帧，目标帧率须高于源且不超过 120。
- 超分：Real-ESRGAN `realesr-general-x4v3`，倍率 1.5x / 2.0x，输出不超过 3840x2160。
- 管线：MediaCodec 解码 -> 纯 Kotlin YUV/RGB 转换 -> ncnn 推理 -> MediaCodec H.264 编码，音轨原样拷贝。
- 推理后端优先 Vulkan，不可用时回落 CPU；任务开始前跑 10 帧微基准估算耗时。
- 模型：随包放在 `app/src/main/assets/enhance/`，首次使用拷到应用私有目录（约 13 MB）。
- 原生库：`app/src/main/cpp/`（CMake + ncnn 预编译静态库），只打包 `arm64-v8a`。
- 限制：debug 包也强制 `-O2`；真机性能与发热阈值（SEVERE / CRITICAL）尚未在真机验证。

## 第三方许可

- 补帧 / 超分相关组件的许可全文见 `THIRD_PARTY_LICENSES.md`（ncnn BSD 3-Clause、rife-ncnn-vulkan MIT、Practical-RIFE MIT、Real-ESRGAN BSD 3-Clause、realesrgan-mobile MIT）。
- 应用内「我的 -> 关于 -> 鸣谢名单」列出了全部参考过的仓库与作者。

## 应用内更新与签名

- 更新地址集中在一个常量：`update/UpdateConfig.kt` 的 `host` 来自 `BuildConfig.UPDATE_HOST`，构建时由 `gradle.properties` 的 `update.host` 注入（也可用 `-Pupdate.host=你的域名或IP`）。保持占位值 `update.example.invalid` 时更新功能不启用（静默检查直接返回，不打扰）。
- 只对更新主机放开明文 HTTP：`app/build.gradle.kts` 的 `GenerateNetworkSecurityConfig` 任务生成 `res/xml/network_security_config.xml`，基础配置沿用现状（解析器里腾讯/搜狐/爱奇艺/优酷仍有 http 接口），更新主机单独追加 `domain-config`。
- 更新服务器需要提供 `GET http://<host>/update/version.json`：

```json
{
  "versionCode": 2,
  "versionName": "0.0.2",
  "apkUrl": "http://<host>/update/saki-VideoCut-0.0.2-release.apk",
  "sha256": "<apk 的 sha256>",
  "size": 57158984,
  "changelog": "更新说明",
  "force": false
}
```

- 下载的 APK 放在应用专属缓存目录 `cacheDir/update/`，先写 `.part`，SHA-256 不符即删除并报错；启动时清理旧版本 APK。
- release 签名：`local.properties` 里填 `release.storeFile` / `release.storePassword` / `release.keyAlias` / `release.keyPassword`，或用环境变量 `SAKI_KEYSTORE_PATH` / `SAKI_KEYSTORE_PASSWORD` / `SAKI_KEY_ALIAS` / `SAKI_KEY_PASSWORD`。keystore 与密码文件已在 `.gitignore` 里，不会进仓库。
- 版本号：`app/build.gradle.kts` 的 `versionName = "0.0.X"`，每次改动 X +1；`versionCode` 同步递增。

## 平台图标与商标

- 平台徽标用的是各平台 App 的真实图标（`res/drawable-nodpi/plat_<id>.png`，来源见 `_refs/notes/platform-icons.md`），仅用于在界面里标识「这个链接来自哪个平台」。
- 图标版权与商标归各平台所有者所有，本项目不主张任何权利；如需公开发布或商用，请自行评估并替换成文字徽标。

## 0.0.8 更新（2026-12-06）

- 新增抖音独立解析器 `extract/DouyinExtractor.kt`（与 TikTok 不互通，见 DECISIONS D-17），已注册到 `Registry.kt`。
- 本地文件页：未完整下载的 mp4/m4v/mov/m4a 显示红色感叹号与提示（`media/MediaIntegrity.kt` 逐个读顶层 box，12 个单测）。
- 播放页详情卡片改纯色底，不透明度可在「我的 → 个性化」里调（`Appearance.playerInfoAlpha`，默认 0.92）。
- 底部导航指示器滑动动画；首页 ↔ 个性化横向滑入滑出；全 App 可滚动页面右侧滑动提示条（`ui/ScrollHint.kt`）。
- 检查更新 12 小时冷却（每设备同版本只查一次，升级后重置）。
- 历史卡片新增「复制链接」「在线预览」；首页「最近解析」点击后回首页并滚到视频详情。
- 公告「今日不再提示」挪到「我知道了」旁；关于页改为 Bug 反馈群与个人开发者说明。
- 置灰清晰度点击弹 SESSDATA 引导（隔行文字教程 + 隐私说明 + 交流群）。
- 补帧/增强与剪辑导出不会覆盖原视频（输出与输入同路径时直接拒绝）。
- 更新通道：0.0.8 已发布到阿里云 OSS（https，`update/saki-VideoCut-0.0.8-debug.zip` + `update/version.json`）。

## 0.0.9 更新（2026-12-06）
- 央视：支持新版 VIDA 页面与专辑分页，2009 年老片封面兜底（9 条真实 URL 实测）。
- YouTube：实现 signatureCipher 解混淆（纯 Kotlin 迷你 JS 解释器解 base.js）；n 参数与 PO token 未实现；本机访问不到 YouTube，只过了离线夹具。
- 皮皮虾：选中档显示真实体积（Range + HEAD 探测）。
- 搜狐：支持 www.sohu.com 文章/视频页，接口固定带 site=2，仍走 m3u8。
- X（Twitter）：一帖多视频按分P建模，可多选批量下载；在线预览与本地播放都能切换分P。
- 解析失败按报错类型弹礼貌的报错弹窗并指引去 QQ 群反馈；进群门槛改为完整填写应用名称 saki-VideoCut（区分大小写）。
- 顶栏/底栏/侧栏去掉分隔线改为轻微变色；平台卡片改回扁平气泡并加展开过渡；首页顶部空隙修复；首页↔个性化改共享轴转场；侧栏与编辑器面板按屏幕尺寸自适应。
- 粘贴框标题不再罗列平台，改为小提示「解析境外视频需自行准备梯子」。
- 鸣谢名单新增 android/snippets（AOSP，Apache-2.0）。
