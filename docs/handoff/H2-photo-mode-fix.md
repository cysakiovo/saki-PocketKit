# H2 图片模式 P0 修复记录（2026-12-09，提交 4e56446）

## 用户报告

> 图片功能区功能和 ui 排版都有大问题，选图后修图区检测不到，修图顶栏重复，导致整个图片功能区完全用不了。

三条症状对应三个独立问题，其中前两条是「完全用不了」的直接原因。

## 根因

### 1. 选图后修图区检测不到

`app/src/main/java/com/saki/videocut/photo/gallery/GalleryScreen.kt` 的 Photo Picker 回调原来只有：

    if (uris.isNotEmpty()) {
        state.setPicks(uris)
    }

只更新图库列表，**从不调用 `onPick`**。于是：

- 选完图界面上确实出现了缩略图，用户以为已经进编辑器；
- 但仍在 GALLERY tab，宿主的 `pendingUris` 是空；
- 用户再手动点底栏「修图」，`PhotoEditTab` 收到空的 incoming，`PhotoEditor` 显示空态「点选图添加照片」——表现就是「检测不到图」。

缩略图单击是唯一能进编辑器的路径（`PhotoGrid` → `ThumbCell(onClick = { onPick(uri) })`），而用户习惯是「选完直接进编辑器」，不会再去点缩略图。

### 2. 修图顶栏重复

`app/src/main/java/com/saki/videocut/photoeditor/ui/PhotoEditor.kt` 自己画了一行 Row 工具栏：

    TextButton 选图 / 撤销 / 重做 / 重置

它叠在外壳的 `ModeTopBar`（「图片」标题 + 四个模式图标）与底栏「修图」页签下面，视觉上是两层标题栏；而且四个按钮文案是硬编码中文，非中文系统下不翻译。

### 3. 整区不可用

前两条叠加：选图不等于载入、手动进编辑器是空白、顶部还有一排看不懂的按钮。用户视角就是「整个图片功能区完全用不了」。批量页的「批量重命名」闪退是另一个独立问题，见 `docs/handoff/H3-rename-crash.md`。

## 改动

### `photo/gallery/GalleryScreen.kt`

- `onPick: (Uri) -> Unit` 改为 `onPick: (List<Uri>) -> Unit`，Picker 一次最多返回 100 张，逐张回调没有意义。
- Picker 回调里补上 `onPick(uris)`，并加注释说明原 bug，避免以后又被人删掉。
- 缩略图单击改为 `onPick(listOf(uri))`，保持单张语义。

### `photo/PhotoModeHost.kt`

- `selectedUri: String?` 换成 `pendingUris: String`：一批 Uri 用换行拼接后存进 `rememberSaveable`。原因：`Uri` 不是 Bundle 原生类型，`List<Uri>` 在进程被系统回收重建后会丢；换行拼接的 String 可以安全保存。
- `val pendingList: List<Uri> = remember(pendingUris) { ... }` 只在字符串变化时重新解析。
- `PhotoEditTab` 签名改为 `(env, incoming: List<Uri>, onHandled: () -> Unit)`。
- `LaunchedEffect(incomingKey)` 的 key 用「条数 + 首个 Uri」拼成（`incomingKey`）。直接用 `incoming` 不行：`List` 每次重组都是新实例，会让 effect 无限重启、反复重新加载图片、把用户已有的编辑清掉。
- 效果：图库选完 → 立刻切到 EDIT tab → `onPicked(context, incoming)` 把整批图塞进 `PhotoViewModel` → `onHandled()` 清空 pending。

### `photoeditor/ui/PhotoEditor.kt`

- 删掉顶部那行 Row（选图 / 撤销 / 重做 / 重置）。
- 图片预览 Box 下面新增一行操作条，同样是选图 / 撤销 / 重做 / 重置，但位置在内容区，不再和外壳顶栏打架。
- 空态从一行 `Text("点「选图」添加照片")` 改成「说明文字 + 选图按钮」，没有图的时候不用先找工具栏。
- 全部按钮与提示改走 `stringResource`：上一张 / 下一张 / 知道了 / 裁剪 / 旋转翻转 / 调整尺寸 / 格式压缩 / 保存到相册 / 另存为 / 分享 / 取消 / 完成 / 源与结果尺寸行 / 导出详情行 / 降采样后缀。
- 四个语言新增 21 个 `photo_editor_*` 键，`values`、`values-en`、`values-ja`、`values-zh-rTW` 各 21 个，四份键集完全一致（各 28 个键，XML 均通过解析）。

## 静态校验（本机）

- 四语言 `strings_photo.xml` 用 Python `xml.etree` 全部解析通过，键集差集为空。
- `PhotoEditor.kt` 引用的 21 个 `R.string.photo_editor_*` 在四语言中均存在，缺 0。
- `GalleryScreen(` 全仓只有 `PhotoModeHost.kt` 一处调用，签名已同步。
- 三个文件里硬编码中文残留 0 处（正则扫 `"[^"]*[\u4e00-\u9fa5][^"]*"`）。
- 编译结果以 CI 为准（本机 7G 内存，禁止本地 gradle 全量编译）：提交 `4e56446`。

## 必须真机复测的点（未验证，不得写成已验证）

1. 点「选图」多选 3~5 张 → 应直接跳到修图页并显示第一张，且「1 / N」正确。
2. 从修图页点操作条「选图」重新选一批 → 应替换当前队列，不叠加。
3. 撤销 / 重做 / 重置在选完图后可用状态正确（没图时禁用）。
4. 图片下方操作条在窄屏（360dp）与横屏下不换行挤成一团。
5. 英文 / 日文系统下，图片模式看不到任何中文按钮。
6. 进程被系统回收后重进应用：`pendingUris` 不崩（String 可恢复），图片可能需要重新选，属预期。

## 遗留风险

- `incomingKey` 取「条数 + 首个 Uri」：同一批图（同样张数、同样的第一张）连续选两次，第二次不会重新载入。实际影响很小（图已在编辑器里），但如果用户「重新选同一张想丢弃改动」，点操作条的「重置」才是正确路径。
- `PhotoEditor` 的 `panel` 状态仍是页面局部 `remember`，切模式再回来会回到无面板状态（编辑结果本身在 ViewModel 里，不丢）。
- 图片模式没有任何单元测试覆盖这条链路，本机也没法跑 Compose UI 测试；这条链路目前靠静态推理 + 真机验证。

## 第二轮（2026-12-09 晚）

用户追加反馈：图片模式排版仍然挤。本轮两处：

1. 五个面板入口（裁剪 / 旋转翻转 / 调整尺寸 / 格式压缩 / EXIF）原本是两行固定 Row，360dp 窄屏下第二行会挤压预览区。改为单行 horizontalScroll：窄屏可横向滑动，预览区高度不再随入口数量变化。
2. 裁剪面板残留硬编码中文（CropEditor 标题「裁剪」、比例标签「自由」）改走 stringResource；新增 photo_editor_ratio_free、photo_editor_exif 两键，四语言齐全。比例数字 1:1 / 16:9 / 3:2 保留原样（数字本身无需翻译）。

静态校验：PhotoEditor.kt 引用 23 个 R.string，四语言缺失 0；文件括号配平 0；硬编码中文扫描 0 处。

仍待真机复核：横向滚动 chip 与列表手势是否冲突（预览区本身不支持拖拽，预期无冲突）；CropEditor 顶栏「取消 / 裁剪 / 完成」在 360dp 下是否仍能一行放下。

