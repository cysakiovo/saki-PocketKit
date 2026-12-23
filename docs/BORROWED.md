# 代码来源与复用登记（BORROWED）

本文件登记 saki-PocketKit（旧名 VideoCut）中非本项目原创、从外部项目复制或移植的代码，以及只参考思路但不复制代码的来源。与 [THIRD_PARTY_LICENSES.md](../THIRD_PARTY_LICENSES.md)、README 鸣谢表、应用内「关于 → 鸣谢名单」说的是同一套事实。

本项目自有源码以 GPL-3.0-only 发布（自 1.8.0 起；1.0.1 及更早按 MIT，不追溯）。迁入代码仍适用其原许可，版权归原作者，不并入本项目自有许可：crop / gesture 共 37 个文件源自 ImageToolbox（Apache-2.0），photoeditor 共 15 个文件源自 saki-LinkDeck（GPL-3.0-or-later）。Apache-2.0 与 GPL-3.0 兼容，整包按 GPL-3.0-only 分发，但这 37 个文件保留其 Apache-2.0 头原文（含版权行与许可声明），不被本项目许可覆盖。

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
| https://github.com/liuchuancong/pure_live（`master` @ `21a333f`，AGPL-3.0）及其各 fork | AGPL-3.0 | 只参考直播列表的交互行为（1.8.1 的直播广场：封面卡片墙 + 卡片区右上角的直播源切换标识 + 点卡片进房间）与平台能力调研；**未复制代码、素材、图标、配色或品牌**。若后续移植任何适配器 / 签名算法，须在 §一 登记来源 commit 与文件，并按 AGPL-3.0 处理（不得再宣称整包仅为 GPL-3.0-only） |
| bilibili-API-collect | CC-BY-NC-4.0（仅文档） | 仅作接口资料查阅；本项目不据此分发任何衍生作品 |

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
# 许可残留检查（应无输出）
grep -ri 'polyform|noncommercial' --include='*.md' --include='*.kt' --include='*.xml' .
```

最近更新：2026-12-23（更正 PureLive 为 AGPL-3.0；阶段 0 只迁本仓库既有直播逻辑进 kernel，未复制参考实现代码）。
