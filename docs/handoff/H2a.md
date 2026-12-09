# H2a 图片模式接入与换皮（task-6）

- 任务号：H2a / team task `task-6`
- 日期：2026-12-09
- 分支：`feat/v1.8.0`（未提交，工作区直改）
- 范围：图片模式三 tab 宿主 + 图库页 + 修图页接入 + photoeditor 换皮 + 四语言文案
- **未做编译验证**：本机内存不足，编译统一走 GitHub Actions；本文所有"验收证据"均为静态核对

## 改动文件

| 文件 | 状态 | 说明 |
| --- | --- | --- |
| `app/src/main/java/com/saki/videocut/photo/PhotoModeHost.kt` | 覆盖 | 原 12 行占位改为三 tab 宿主，签名仍为 `@Composable fun PhotoModeHost(env: ModeEnv)` |
| `app/src/main/java/com/saki/videocut/photo/gallery/GalleryState.kt` | 新增 | 已选列表状态 + 缩略图 LruCache + rememberSaveable Saver |
| `app/src/main/java/com/saki/videocut/photo/gallery/GalleryScreen.kt` | 新增 | 图库页：Photo Picker 选图、Adaptive 网格、空态/加载态/序号角标 |
| `app/src/main/java/com/saki/videocut/photoeditor/ui/PhotoEditor.kt` | 改注释 | 仅补一段换皮约定注释，零逻辑/布局改动 |
| `app/src/main/res/values/strings_photo.xml` | 新增 | 简中（默认）8 条 |
| `app/src/main/res/values-en/strings_photo.xml` | 新增 | 英文 8 条 |
| `app/src/main/res/values-ja/strings_photo.xml` | 新增 | 日文 8 条 |
| `app/src/main/res/values-zh-rTW/strings_photo.xml` | 新增 | 繁中 8 条 |

未改：`photo/crop/**`、`photo/gesture/**`、`mode/**`、`AppShell.kt`、`AppState.kt`、`AndroidManifest.xml`、`app/build.gradle.kts`、`.github/**`。

## 关键设计决策

1. **tab 分发用 id 归一化而不是硬编码字符串**
   `PhotoTab.of(rawId)` 先剥 `tab_photo_` 前缀再 `substringAfterLast('_')` 转小写，
   所以 S0 契约里的 `"gallery"/"edit"/"batch"` 与计划文档里写的 `tab_photo_gallery` 都能命中，
   契约微调不会整页白屏；未知 id 兜底到图库。

2. **每个 tab 独立保存状态**：`rememberSaveableStateHolder()` + `SaveableStateProvider(tab.id)`，
   切 tab 不丢网格滚动位置；`GalleryState` 自己用 Saver 只持久化 Uri 字符串（ArrayList<String>，Bundle 安全），
   进程重建后缩略图按需重解。

3. **缩略图必须安全解码**：一律走 `SafeBitmapDecoder.decodeForPreview(context, uri, THUMB_MAX_PIXELS)`
   （先 `ImageSizeProbe` 探尺寸再算 inSampleSize），预算 240x240 像素，最长边再压到 240px；
   `THUMB_MAX_PIXELS = 240L * 240L`。整个 `photo/` 目录内没有任何 `BitmapFactory` 调用。

4. **缓存按字节数封顶而不是条数**：`LruCache<String, Bitmap>` 覆盖 `sizeOf = bitmap.byteCount`，
   上限 `maxMemory/8` 夹在 4MB–32MB 之间（100 张 240px 缩略图约 23MB）。
   用 `totalHeapBytes()` 而非 `availableHeapBytes()`：可用堆会抖动，上限跟着抖会让缩略图反复淘汰重解。
   淘汰时**不 recycle**（Compose 可能正在绘制，会抛 "trying to use a recycled bitmap"）；只有 `createScaledBitmap`
   产生的中间原图才在交出去之前立即 `recycle()` 压峰值。

5. **缓存释放时机放在宿主层**：`DisposableEffect(Unit)` 的 onDispose 里 `galleryState.trim()`。
   放在图库页会导致"切去修图再切回来全部重解 100 张"，放在宿主层则只要还在图片模式就保留、切走模式立刻释放。

6. **修图 tab 不改 photoeditor 一行逻辑也能传初始图**：`PhotoEditor` 内部是 `viewModel()` 取 `PhotoViewModel`，
   宿主在同一 ViewModelStoreOwner 下用 `viewModel<PhotoViewModel>()` 拿到**同一实例**，
   `LaunchedEffect(incomingUri)` 里调 `onPicked(context, listOf(uri))` 再回调清空 `selectedUri`。
   这样既满足"能传初始 Uri 就传"，也没有改 `PhotoEditor(bottomInnerPadding, modifier)` 的签名。

7. **换皮的"外层 Surface"落在宿主而不是冻结区**：
   grep 确认 `photoeditor/ui/*.kt` **本来就没有任何硬编码 `Color(0xFF...)`**，颜色全部已走
   `MaterialTheme.colorScheme`（`PhotoPanels.kt:53` surfaceVariant、`:60` primary），所以换皮只剩背景兜底。
   兜底写成 `Surface(color = MaterialTheme.colorScheme.surface) { PhotoEditor(...) }` 放在 `PhotoModeHost.kt` 的
   `PhotoEditTab` 里——效果与在冻结文件里加 Surface 完全一致，但不用碰 photoeditor 的结构与花括号配对，
   风险最低；`PhotoEditor.kt` 里只补了一段说明这条约定的注释。

8. **批量 tab 占位**：`ModePlaceholder(titleRes = env.spec.title, modifier = Modifier.padding(env.innerPadding), hintRes = R.string.photo_batch_hint)`，
   文件里留了 `// H3 接入 BatchScreen`。

## 验收证据（静态）

- `PhotoModeHost.kt` 141 行 / `GalleryScreen.kt` 290 行 / `GalleryState.kt` 157 行；花括号、圆括号全配对（脚本计数）。
- 三个新文件 `grep 'Color(0x'` 均 0 命中，颜色只走 `MaterialTheme.colorScheme`。
- `grep -rn 'BitmapFactory'` 在 `app/src/main/java/com/saki/videocut/photo/` 下 0 命中（唯一使用点仍在 `photoeditor/decode/SafeBitmapDecoder.kt`，属解码基建）。
- Kotlin 源码里没有中文界面字符串，中文只出现在注释；8 条文案 × 4 语言 = 32 条，键名完全一致。
- 调用到的外部 API 均按实际签名核对：`ModePlaceholder(titleRes, modifier, hintRes)`、
  `ModeEnv(innerPadding, spec.iconOutline, vm.setModeTab)`、`AppMode.PHOTO.id == "photo"`、
  `SafeBitmapDecoder.decodeForPreview(context, uri, maxPixels: Long): DecodeResult`、
  `PhotoEditor(bottomInnerPadding: Dp, modifier: Modifier)`、`PhotoViewModel.onPicked(context, uris)`（非 suspend）。

## 遗留风险 / 未完成项

1. **没有编译**：Kotlin 语法、Compose 编译器检查、资源合并全部未验证，第一次 CI 可能要修编译错。
   最可能出问题的三处：`itemsIndexed` 具名参数、`rememberSaveable(saver = GalleryStateSaver)` 的类型推断、
   `produceState(ThumbLoad.Loading, state, uri)` 的三参重载。
2. **photoeditor 内联中文未抽取**：`PhotoEditor.kt` 约 25 处、`PhotoPanels.kt` 约 30 处硬编码中文
   （"选图"/"撤销"/"裁剪"/"保存到相册"等）。`photoeditor/` 是冻结 vendor 区、且任务要求"只改颜色不改布局与逻辑"，
   本轮未动。四语言用户会在修图页看到中文——建议 v1.9.0 专门开一个 vendor 文案抽取任务。
3. **选中语义是"网格即已选"**：图库网格只显示已选图片，所以每格都带序号角标，没有"未选中"态。
   若要改成"展示设备全部照片 + 多选"，需要新增 MediaStore 查询与权限处理（`READ_MEDIA_IMAGES` / `READ_EXTERNAL_STORAGE`），
   本轮不做（Photo Picker 免权限）。
4. **单点即跳转**：点缩略图立刻切到修图 tab，所以不能靠点格子累积多选；多选只发生在系统选择器那一步。
   清空是唯一反选手段（符合本任务"已选列表可清空"的要求）。若 H3 批量需要一个"去掉某一张"的手势，再补长按删除。
5. **`picking` 重入锁只是内存态**：进程在系统选择器期间被杀，回来时 `picking` 复位（remember 不持久化），无副作用。
6. **平板列数**：`GridCells.Adaptive(110.dp)` 在 360dp 下算 2 列、600dp 下 5 列，未做超大屏的额外边距收紧。
7. **`photo/gallery/` 是新增目录**，`photo/model/` 是别的任务并行新增的，两者无交叉引用。
