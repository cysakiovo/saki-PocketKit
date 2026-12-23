# 代码来源与复用登记（BORROWED）

本文件登记 saki-PocketKit（旧名 VideoCut）中非本项目原创、从外部项目复制或移植的代码，以及只参考思路但不复制代码的来源。与 [THIRD_PARTY_LICENSES.md](../THIRD_PARTY_LICENSES.md)、README 鸣谢表、应用内「关于 → 鸣谢名单」说的是同一套事实。

本项目自有源码以 GPL-3.0-only 发布（自 1.8.0 起；1.0.1 及更早按 MIT，不追溯）。迁入代码仍适用其原许可，版权归原作者，不并入本项目自有许可：crop / gesture 共 37 个文件源自 ImageToolbox（Apache-2.0），photoeditor 共 15 个文件源自 saki-LinkDeck（GPL-3.0-or-later）。Apache-2.0 与 GPL-3.0 兼容，但这 37 个文件保留其 Apache-2.0 头原文（含版权行与许可声明），不被本项目许可覆盖。

自直播扩展阶段 1–4 起，kernel 中 31 个直播适配器 / 签名文件移植或改编自 [pure_live](https://github.com/liuchuancong/pure_live)（AGPL-3.0-only，版权归原作者），保留 `SPDX-License-Identifier: AGPL-3.0-only` 与逐文件来源。这些文件保持 AGPL-3.0-only，不并入 GPL-3.0-only；因整包（APK / kernel-pack）包含 AGPL 组件，对外分发时须同时遵守 AGPL-3.0（含提供对应源码、保留许可与版权声明），**不再宣称整包仅为 GPL-3.0-only**。项目自有部分仍按 GPL-3.0-only 发布。

## 一、迁入代码（复制到本仓库）

| 来源 URL | commit | SPDX | 复制的内容 | 本仓库路径 | 改动说明 |
|---|---|---|---|---|---|
| https://github.com/T8RIN/ImageToolbox（经 saki-LinkDeck 分支 m5-base 的 photo 树带入） | 上游未固定（随 saki-LinkDeck fb20167 带入） | Apache-2.0 | `crop/` 34 个 + `gesture/` 3 个，共 37 个 .kt；文件头保留上游 Apache-2.0 原文，版权行为 `Copyright (c) 2026 T8RIN (Malik Mukhametzyanov)` | `app/src/main/java/com/saki/videocut/photo/crop/`、`app/src/main/java/com/saki/videocut/photo/gesture/` | 仅改包名：`com.t8rin.cropper` → `com.saki.videocut.photo.crop`、`com.t8rin.gesture` → `com.saki.videocut.photo.gesture`（`grep -rn ^import com.t8rin` 结果 0）；个别文件去掉 coil3 / core:resources 依赖，改用本项目 `SafeBitmapDecoder` 与 Compose 自带 `compositeOver`；改动行用 `// Modified by saki-LinkDeck, 2026-12-08:` 注释标出；业务逻辑未改 |
| https://github.com/cysakiovo/saki-LinkDeck（分支 m5-base） | fb20167cfaef5b63c00708bf3bf7e302b4ccdb52 | GPL-3.0-or-later | `feature/photo/src/main/java/com/saki/linkdeck/feature/photo/` 下 15 个 .kt（修图编辑器）；文件头保留 `SPDX-License-Identifier: GPL-3.0-or-later` 与 `Copyright (c) 2026 saki-LinkDeck contributors` | `app/src/main/java/com/saki/videocut/photoeditor/` | 仅改包名：`com.saki.linkdeck.feature.photo` → `com.saki.videocut.photoeditor`；`PhotoViewModel.kt` 的资源引用改指本仓库 `R`；业务逻辑未改 |
| https://github.com/yt-dlp/yt-dlp | 未固定（参考 2024 年实现） | Unlicense | `tokenFor` / `jsNumberToString` 的 JS 数制转换逻辑 | `app/src/main/java/com/saki/videocut/extract/TwitterExtractor.kt` | 移植为 Kotlin，接口字段与调用流程按本仓库重构 |
| https://github.com/yt-dlp/yt-dlp | 未固定（参考 2024 年实现） | Unlicense | `JsInterp` 的签名解算流程 | `app/src/main/java/com/saki/videocut/extract/YoutubeExtractor.kt` | 移植为 Kotlin，只保留 signatureCipher 需要的子集 |
| https://github.com/yt-dlp/yt-dlp | 未固定（参考 2024 年实现） | Unlicense | `mixinKeyEncTab` 数值表（B 站 wbi 协议常量，属事实数据） | `app/src/main/java/com/saki/videocut/bili/Wbi.kt` | 直接搬常量数值表，未复制代码结构 |

迁入明细（52 个文件，与 P0 提交 `a22b670` 一致）：

- Apache-2.0 / ImageToolbox（37 个）
  - `photo/crop/`（34 个）：crop/CropModifier.kt、crop/ImageCropper.kt、crop/ImageCropperState.kt、crop/TouchRegion.kt、crop/crop/CropAgent.kt、crop/draw/ImageDrawCanvas.kt、crop/draw/Overlay.kt、crop/image/ImageScope.kt、crop/image/ImageWithConstraints.kt、crop/model/AspectRatios.kt、crop/model/CropAspectRatio.kt、crop/model/CropData.kt、crop/model/CropOutline.kt、crop/model/CropOutlineContainer.kt、crop/model/CropOutlineProperties.kt、crop/model/OutlineType.kt、crop/settings/CropDefaults.kt、crop/settings/CropType.kt、crop/settings/Paths.kt、crop/state/CropState.kt、crop/state/CropStateImpl.kt、crop/state/DynamicCropState.kt、crop/state/StaticCropState.kt、crop/state/TransformState.kt、crop/util/DimensionUtil.kt、crop/util/DrawScopeUtils.kt、crop/util/ImageContentScaleUtil.kt、crop/util/OffsetUtil.kt、crop/util/ShapeUtils.kt、crop/util/ZoomLevel.kt、crop/util/ZoomUtil.kt、crop/widget/AspectRatioSlectionCard.kt、crop/widget/CropFrameDisplayCard.kt、crop/widget/GridImageLayout.kt
  - `photo/gesture/`（3 个）：AwaitPointerMotionEvent.kt、PointerMotionModifier.kt、TransformGesture.kt
- GPL-3.0-or-later / saki-LinkDeck（15 个）
  - `photoeditor/`（15 个）：PhotoScreen.kt、PhotoViewModel.kt、decode/ImageSizeProbe.kt、decode/MemoryBudget.kt、decode/SafeBitmapDecoder.kt、exif/ExifTools.kt、export/ExportPipeline.kt、ops/BitmapOps.kt、ops/FormatEncoder.kt、save/MediaSaver.kt、session/NormalizedRect.kt、session/OpLog.kt、session/PhotoOp.kt、ui/PhotoEditor.kt、ui/PhotoPanels.kt

本仓库自行编写、不属迁入范围的文件（GPL-3.0-only，版权 cysakiovo，文件头按此声明）：

- `photo/core/BatchRename.kt`、`photo/core/ExifGeometry.kt`、`photo/core/OverlayMath.kt`
- `photo/gallery/GalleryScreen.kt`、`photo/gallery/GalleryState.kt`、`photo/PhotoModeHost.kt`
- `photo/model/OverlayPreset.kt`、`photo/batch/BatchEngine.kt`、`photo/batch/BatchOp.kt`、`photo/batch/BatchRenderer.kt`、`photo/batch/BatchRunner.kt`、`photo/batch/BatchScreen.kt`

### pure_live 直播移植（阶段 1–4，31 个 .kt）

- 来源：<https://github.com/liuchuancong/pure_live>，许可证 AGPL-3.0（仓库声明 `AGPL-3.0`；全文见 [licenses/AGPL-3.0.txt](../licenses/AGPL-3.0.txt)），SPDX：`AGPL-3.0-only`。
- 主参考 commit：`21a333fddae9c0014c6a1c0f1e76547d73094ed7`（`master`，2026-12-23 缓存于 `/tmp/pure_live_ref`）。Kick 适配器目录在该 commit 前已移除，参考历史提交 `8435e9e24651486604d4083e572800c7109a4d49`（2026-09-24）。
- 范围：`kernel/src/main/java/com/saki/videocut/kernel/impl/live/` 下 31 个文件（下表）。接口地址、参数、签名/加密算法与解析流程来自上游参考代码或据此抓取的公开响应；改写为 Kotlin、适配本项目 `LivePlatform` 契约，去掉 Flutter / Dart 依赖与界面层，不包含上游素材、图标、配色或品牌。
- 版权与许可：版权归 pure_live 原作者；31 个文件头保留 `SPDX-License-Identifier: AGPL-3.0-only` 及来源说明，不并入本项目 GPL-3.0-only。含这些文件的 APK / kernel-pack 分发须遵守 AGPL-3.0。
- 未纳入实现：Bigo、niconico 仅做过评估（Bigo HLS 自定义 XOR 保护、niconico WSS seat 会话），实现未入库，见 [live-platforms.md](live-platforms.md)。

> 上表上游文件前缀除特别注明外为 `lib/shared/platforms/`；本仓库文件前缀为 `kernel/src/main/java/com/saki/videocut/kernel/impl/live/`。

| 平台 | 上游文件（pure_live，`@ 21a333f`） | 本仓库文件 | 改动说明 |
|---|---|---|---|
| 抖音 | `douyin/douyin_site.dart`、`douyin_search.dart`、`douyin_audience.dart` | `DouyinLivePlatform.kt` | 改写为 `LivePlatform`；匿名接口 + 分区搜索兜底；线路归一去重并统一 https |
| 抖音签名 | `douyin/abogus.dart`、`douyin_utils.dart`、`douyin_xbogus.dart` | `DouyinSign.kt` | 纯 Kotlin 实现 SM3 / a_bogus / X-Bogus / msToken；带单测向量 |
| 快手 | `kuaishou/kuaishou_site.dart`、`kuaishou_danmaku.dart` | `KuaishouLivePlatform.kt` | 改写为 `LivePlatform`；不迁弹幕 |
| 网易 CC | `cc/cc_site.dart` | `NeteaseCcLivePlatform.kt` | 改写为 `LivePlatform` |
| YY | `yy/yy_site.dart` | `YyLivePlatform.kt` | 改写为 `LivePlatform` |
| AcFun | `acfun/acfun_api.dart`、`acfun_site.dart`、`acfun_directory.dart` | `AcfunLivePlatform.kt` | 改写为 `LivePlatform` |
| 猫耳 FM | `missevan/missevan_api.dart`、`missevan_site.dart` | `MaoyinLivePlatform.kt` | 改写为 `LivePlatform` |
| 映客 | `inke/inke_site.dart`、`inke_api.dart` | `InkeLivePlatform.kt` | 改写为 `LivePlatform` |
| 克拉克拉 | `kilakila/kilakila_site.dart`、`kilakila_api.dart`、`kilakila_link.dart` | `KilakilaLivePlatform.kt` | 改写为 `LivePlatform`；未移植分享链接 AES/MD5 编解码 |
| 小红书 | `xiaohongshu/xiaohongshu_api.dart`、`xiaohongshu_share.dart`、`xiaohongshu_link.dart`、`xiaohongshu_site.dart` | `XiaohongshuLivePlatform.kt` | 改写为 `LivePlatform`（仅 PLAY） |
| 微博 | `weibo/weibo_api.dart`、`weibo_site.dart`、`weibo_link.dart` | `WeiboLivePlatform.kt` | 改写为 `LivePlatform` |
| 京东 | `jdlive/jd_live_site.dart`、`jd_live_api.dart`、`jd_live_link.dart` | `JdLivePlatform.kt` | 改写为 `LivePlatform` |
| 酷狗 | `kugoulive/kugou_live_api.dart`、`kugou_live_site.dart`、`kugou_live_link.dart` | `KugouLivePlatform.kt` | 改写为 `LivePlatform` |
| 百度 | `baidulive/baidu_live_site.dart`、`baidu_live_api.dart`、`baidu_live_link.dart` | `BaiduLivePlatform.kt` | 改写为 `LivePlatform` |
| 六间房 | `sixroom/sixroom_site.dart`、`sixroom_api.dart`、`sixroom_link.dart` | `LiujianfangLivePlatform.kt` | 改写为 `LivePlatform` |
| LOOK | `looklive/look_live_api.dart`、`look_live_site.dart`、`look_live_link.dart` | `LookLivePlatform.kt` | 改写为 `LivePlatform`；公开网页端 AES/RSA 表单 |
| Twitch | `twitch/twitch_site.dart`、`twitch_models.dart`、`twitch_web_integrity.dart` | `TwitchLivePlatform.kt` | 改写为 `LivePlatform`；未移植 Client-Integrity / 原生 TLS / Chromium 兜底 |
| SOOP | `soop/soop_site.dart` | `SoopLivePlatform.kt` | 改写为 `LivePlatform` |
| YouTube Live | `youtube/youtube_api.dart`、`youtube_link.dart`、`youtube_site.dart` | `YoutubeLivePlatform.kt` | 改写为 `LivePlatform`（仅 PLAY） |
| TikTok | `tiktok/tiktok_api.dart`、`tiktok_link.dart`、`tiktok_site.dart` | `TiktokLivePlatform.kt` | 改写为 `LivePlatform`（仅 PLAY） |
| Kick | `lib/core/site/kick/kick_api.dart`、`kick_site.dart`、`kick_hls.dart`、`kick_link.dart`（历史提交 `8435e9e2`） | `KickLivePlatform.kt` | 改写为 `LivePlatform`；使用 App 现有 OkHttp，无 TLS 指纹绕过；跳过无 RESOLUTION 的 audio_only 变体 |
| CHZZK | `chzzk/chzzk_api.dart`、`chzzk_site.dart`、`chzzk_link.dart` | `ChzzkLivePlatform.kt` | 改写为 `LivePlatform` |
| 17LIVE | `seventeenlive/seventeenlive_api.dart`、`seventeenlive_site.dart`、`seventeenlive_link.dart` | `SeventeenLivePlatform.kt` | 改写为 `LivePlatform` |
| LiveMe | `liveme/liveme_api.dart`、`liveme_link.dart`、`liveme_signer.dart`、`liveme_site.dart` | `LivemeLivePlatform.kt` | 改写为 `LivePlatform`；公开签名按参考复现 |
| SHOWROOM | `showroom/showroom_api.dart`、`showroom_site.dart`、`showroom_link.dart` | `ShowroomLivePlatform.kt` | 改写为 `LivePlatform`；只取 HLS，跳过 WebRTC |
| Picarto | `picarto/picarto_api.dart`、`picarto_hls.dart`、`picarto_site.dart` | `PicartoLivePlatform.kt` | 改写为 `LivePlatform` |
| TwitCasting | `twitcasting/twitcasting_api.dart`、`twitcasting_site.dart` | `TwitcastingLivePlatform.kt` | 改写为 `LivePlatform` |
| FC2 | `fc2live/fc2_api.dart`、`fc2_link.dart`、`fc2_control_session.dart`、`fc2_site.dart` | `Fc2LivePlatform.kt` | 改写为 `LivePlatform` |
| Steam | `steambroadcast/steam_broadcast_api.dart`、`steam_broadcast_link.dart`、`steam_broadcast_site.dart` | `SteamLivePlatform.kt` | 改写为 `LivePlatform` |
| PandaTV | `pandalive/pandalive_api.dart`、`pandalive_link.dart`、`pandalive_site.dart` | `PandaTvLivePlatform.kt` | 改写为 `LivePlatform` |
| 斗鱼签名 | `lib/core/network/douyu_utils.dart`、`douyu/douyu_site.dart` | `DouyuSigner.kt` | 参考签名/播放解析算法；阶段 1 已入库（`08d3698`），本轮补 AGPL 头与登记 |

## 二、只参考、未复制代码

| 来源 URL | SPDX | 参考范围 | 是否复制代码 |
|---|---|---|---|
| https://github.com/MoyerZhang-Claude/link-downloader | GPL-3.0 | 文件模式（FileGet）的链接提取流程与界面组织 | 否 |
| https://github.com/JunkFood02/Seal | GPL-3.0-only | 下载队列与任务列表的交互方式 | 否 |
| https://github.com/T8RIN/ImageToolbox | Apache-2.0 | 图片编辑页的信息层级、批量操作入口 | 是（37 个 crop/gesture 文件，见 §一） |
| https://github.com/NyakkuShigure/yutto | GPL-3.0 | B 站接口调用流程与参数组织 | 否 |
| https://github.com/10miaomiao/bilimiao2 | GPL-3.0 | B 站接口调用流程、字幕地址 https 修正等行为 | 否 |
| https://github.com/nilaoda/BBDown | MIT | B 站下载与解析流程 | 否 |
| https://github.com/SocialSisterYi/bilibili-API-collect | CC-BY-NC-4.0（仅文档） | B 站接口字段与签名算法文档 | 否（只查阅文档，未搬代码） |
| https://github.com/afiuh/bilibili-api-collect | CC-BY-NC-4.0（仅文档） | 同一份接口文档的 fork 镜像，查字段时对照 | 否（只查阅文档，未搬代码） |
| https://github.com/android/snippets | Apache-2.0 | Compose 写法与 API 用法示例 | 否 |
| https://github.com/android/nowinandroid | Apache-2.0 | 模块划分与状态提升的工程组织思路 | 否 |
| https://github.com/coil-kt/coil | Apache-2.0 | 图片加载 API 用法 | 否（1.8.0 未引入依赖） |

## 三、不可直接复用（无许可、未确认或许可冲突）

| 来源 URL | 许可状态 | 结论 |
|---|---|---|
| PanDL 系列 / cloud-drive-link-parsing | 仓库根目录无 LICENSE，视为保留所有权利 | 只读思路，未复制任何代码，未引入依赖 |
| bilibili-API-collect | CC-BY-NC-4.0（仅文档） | 仅作接口资料查阅；本项目不据此分发任何衍生作品 |

> pure_live 已核实为 AGPL-3.0，并已按 AGPL 迁入 31 个文件（见 §一「pure_live 直播移植」）；它不再属于「未复制代码」。
> 交互行为（直播广场的封面卡片墙、直播源切换标识、点卡片进房间）仍只参考，未复制其 Flutter 代码、素材、图标、配色或品牌。Bigo / niconico 仅评估，无代码入库。

## 四、校验

```bash
# 迁入文件总数（应为 52：crop 34 + gesture 3 + photoeditor 15）
find app/src/main/java/com/saki/videocut/photo app/src/main/java/com/saki/videocut/photoeditor -name '*.kt' | wc -l
# Apache-2.0 头应 37 个
grep -rl 'ImageToolbox is an image editor' app/src/main/java | wc -l
# photoeditor 的 GPL-3.0-or-later 头应 15 个
grep -rl 'SPDX-License-Identifier: GPL-3.0-or-later' app/src/main/java/com/saki/videocut/photoeditor | wc -l
# 上游包名残留应为 0
grep -rn '^import com.t8rin' app/src/main/java | wc -l
# pure_live AGPL 头应 31 个（29 个平台 + DouyinSign + DouyuSigner）
grep -rl 'SPDX-License-Identifier: AGPL-3.0-only' kernel/src/main/java/com/saki/videocut/kernel/impl/live | wc -l
# Bigo / niconico 实现不应入库（应无输出）
find kernel/src/main/java -name 'BigoLivePlatform.kt' -o -name 'NiconicoLivePlatform.kt' | wc -l
# 许可残留检查（应无输出）
grep -ri 'polyform|noncommercial' --include='*.md' --include='*.kt' --include='*.xml' .
```

最近更新：2026-12-23（阶段 1–4 完成：31 个 pure_live 移植文件按 AGPL-3.0 登记；Bigo / niconico 只评估、无代码入库）。
