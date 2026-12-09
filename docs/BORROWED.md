# 代码来源与复用登记（BORROWED）

本文件登记 VideoCut 中非本项目原创、从外部项目复制或移植的代码，以及只参考思路但不复制代码的来源。与 [THIRD_PARTY_LICENSES.md](../THIRD_PARTY_LICENSES.md)、README 鸣谢表、应用内「关于 → 鸣谢名单」说的是同一套事实。

本项目自有源码以 GPL-3.0-only 发布（自 1.8.0 起；1.0.1 及更早按 MIT，不追溯）。迁入代码仍适用其原许可，版权归原作者。

## 一、迁入代码（复制到本仓库）

| 来源 URL | commit | SPDX | 复制的内容 | 本仓库路径 | 改动说明 |
|---|---|---|---|---|---|
| https://github.com/cysakiovo/saki-LinkDeck（分支 m5-base） | fb20167cfaef5b63c00708bf3bf7e302b4ccdb52 | GPL-3.0 | `feature/photo/src/main/java/com/saki/linkdeck/` 下 52 个 .kt：crop 34 个、gesture 3 个、feature 根（photoeditor）15 个，合计约 9800 行 | `app/src/main/java/com/saki/videocut/photo/`（crop、gesture）与 `app/src/main/java/com/saki/videocut/photoeditor/` | 仅改包名：`com.saki.linkdeck.photo` → `com.saki.videocut.photo`、`com.saki.linkdeck.feature.photo` → `com.saki.videocut.photoeditor`；`PhotoViewModel.kt` 的资源引用改指本仓库 `R`；业务逻辑未改 |
| https://github.com/yt-dlp/yt-dlp | 未固定（参考 2024 年实现） | Unlicense | `tokenFor` / `jsNumberToString` 的 JS 数制转换逻辑 | `app/src/main/java/com/saki/videocut/extract/TwitterExtractor.kt` | 移植为 Kotlin，接口字段与调用流程按本仓库重构 |
| https://github.com/yt-dlp/yt-dlp | 未固定（参考 2024 年实现） | Unlicense | `JsInterp` 的签名解算流程 | `app/src/main/java/com/saki/videocut/extract/YoutubeExtractor.kt` | 移植为 Kotlin，只保留 signatureCipher 需要的子集 |
| https://github.com/yt-dlp/yt-dlp | 未固定（参考 2024 年实现） | Unlicense | `mixinKeyEncTab` 数值表（B 站 wbi 协议常量，属事实数据） | `app/src/main/java/com/saki/videocut/bili/Wbi.kt` | 直接搬常量数值表，未复制代码结构 |

迁入明细（52 个文件，与 P0 提交 `a22b670` 一致）：

- `photo/crop/`（34 个）：crop/CropModifier.kt、crop/ImageCropper.kt、crop/ImageCropperState.kt、crop/TouchRegion.kt、crop/crop/CropAgent.kt、crop/draw/ImageDrawCanvas.kt、crop/draw/Overlay.kt、crop/image/ImageScope.kt、crop/image/ImageWithConstraints.kt、crop/model/AspectRatios.kt、crop/model/CropAspectRatio.kt、crop/model/CropData.kt、crop/model/CropOutline.kt、crop/model/CropOutlineContainer.kt、crop/model/CropOutlineProperties.kt、crop/model/OutlineType.kt、crop/settings/CropDefaults.kt、crop/settings/CropType.kt、crop/settings/Paths.kt、crop/state/CropState.kt、crop/state/CropStateImpl.kt、crop/state/DynamicCropState.kt、crop/state/StaticCropState.kt、crop/state/TransformState.kt、crop/util/DimensionUtil.kt、crop/util/DrawScopeUtils.kt、crop/util/ImageContentScaleUtil.kt、crop/util/OffsetUtil.kt、crop/util/ShapeUtils.kt、crop/util/ZoomLevel.kt、crop/util/ZoomUtil.kt、crop/widget/AspectRatioSlectionCard.kt、crop/widget/CropFrameDisplayCard.kt、crop/widget/GridImageLayout.kt
- `photo/gesture/`（3 个）：`AwaitPointerMotionEvent.kt`、`PointerMotionModifier.kt`、`TransformGesture.kt`
- `photoeditor/`（15 个）：`PhotoScreen.kt`、`PhotoViewModel.kt`、`decode/ImageSizeProbe.kt`、`decode/MemoryBudget.kt`、`decode/SafeBitmapDecoder.kt`、`exif/ExifTools.kt`、`export/ExportPipeline.kt`、`ops/BitmapOps.kt`、`ops/FormatEncoder.kt`、`save/MediaSaver.kt`、`session/NormalizedRect.kt`、`session/OpLog.kt`、`session/PhotoOp.kt`、`ui/PhotoEditor.kt`、`ui/PhotoPanels.kt`

本仓库自行编写、不属迁入范围的文件（以 GPL-3.0 授权，作者自有）：

- `photo/core/BatchRename.kt`、`photo/core/ExifGeometry.kt`、`photo/core/OverlayMath.kt`
- `photo/gallery/GalleryState.kt`、`photo/model/OverlayPreset.kt`、`photo/PhotoModeHost.kt`

## 二、只参考、未复制代码

| 来源 URL | SPDX | 参考范围 | 是否复制代码 |
|---|---|---|---|
| https://github.com/MoyerZhang-Claude/link-downloader | GPL-3.0 | 文件模式（FileGet）的链接提取流程与界面组织 | 否 |
| https://github.com/JunkFood02/Seal | GPL-3.0-only | 下载队列与任务列表的交互方式 | 否 |
| https://github.com/T8RIN/ImageToolbox | Apache-2.0 | 图片编辑页的信息层级、批量操作入口 | 否 |
| https://github.com/NyakkuShigure/yutto | GPL-3.0 | B 站接口调用流程与参数组织 | 否 |
| https://github.com/10miaomiao/bilimiao2 | GPL-3.0 | B 站接口调用流程、字幕地址 https 修正等行为 | 否 |
| https://github.com/nilaoda/BBDown | MIT | B 站下载与解析流程 | 否 |
| https://github.com/SocialSisterYi/bilibili-API-collect | CC-BY-NC-4.0（仅文档） | B 站接口字段与签名算法文档 | 否（只查阅文档，未搬代码；该许可是非商业的，故不复制） |

## 三、不可复用（无许可或未确认）

| 来源 URL | 许可状态 | 结论 |
|---|---|---|
| PanDL 系列 / cloud-drive-link-parsing | 仓库根目录无 LICENSE，视为保留所有权利 | 只读思路，未复制任何代码，未引入依赖 |
| PureLive 及其各 fork | 许可未确认，且为 Flutter/Dart 实现 | 只参考直播列表的交互行为，未复制代码 |
| bilibili-API-collect | CC-BY-NC-4.0（仅文档） | 仅作接口资料查阅；本项目不据此分发任何衍生作品 |

## 四、校验

```bash
# 迁入文件是否还在冻结目录内
find app/src/main/java/com/saki/videocut/photo app/src/main/java/com/saki/videocut/photoeditor -name '*.kt' | wc -l
# 许可残留检查（应无输出）
grep -ri "polyform\|noncommercial" --include='*.md' --include='*.kt' --include='*.xml' .
```

最近更新：2026-12-09。
