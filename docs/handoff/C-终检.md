# C 包终检（本机只读核查）

- 仓库：/root/app开发/saki-videocut，分支 feat/v1.8.0，HEAD 5f0abcc
- 核查方式：只读 grep / sed 静态取证，未运行 gradle、未在设备或模拟器上运行，未修改任何已有文件
- 判定口径：**满足** = 代码里能找到明确实现且与验收描述一致；**不满足** = 实现与验收描述不一致或有明确缺失；**本机无法判定** = 需要真机、构建产物或运行期行为才能定性
- 依据：/root/.dsh/mobile-inbox/2026-12-09/C-assembly-2.md §5（结构 / 功能 / 合规）、§6（必须真机验证）

## ① §5 逐条判定表

### A. 结构（8 条）

| # | 条目 | 结论 | 证据（文件:行号） |
|---|---|---|---|
| S1 | 顶栏顺序 标题 → 「我的」 → 分隔线 → 四模式卡片；360dp 下标题省略、不换行、不挤压图标 | **满足（代码级）** | `ui/AppShell.kt:351-372`：`Text(..., Modifier.weight(1f), style = titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)`；注释「标题吃掉剩余空间并单行省略：360dp 窄屏下宁可截断，也不缩字号/换行/挤掉右侧图标组」；顺序标题 → `IconButton(Person, "我的", 22.dp)` → `1.dp` 竖线 → `ModeIconGroup(...)`；`ModeTopBarHeight = 56.dp`(:329)，自绘 `Surface + Row`(:331-338)。360dp 实际渲染见 ② |
| S2 | 每模式底栏恰好三项、每项两字、图标 + 文字齐全 | **满足** | `mode/ModeSpec.kt:24-74`：四个 `ModeSpec` 各 3 个 `ModeTab`（VIDEO home/local/history、FILE extract/download/history、LIVE discover/favorite/history、PHOTO gallery/edit/batch）；`res/values/strings_mode.xml` 文案 首页/本地/历史/提取/下载/历史/发现/收藏/历史/图库/修图/批量（均两字）；`ui/AppShell.kt:556-576` `NavigationBarItem(icon = { Icon(...24.dp) }, label = { Text(stringResource(tab.label)) })` |
| S3 | 切模式不重建：滚动位置、子页栈、tab 选中都保留 | **不满足** | tab 选中保留：`AppState.kt:205` `tabIdByMode: Map<String,String>` + `AppViewModel.kt:797-805`（注释「选择按模式分别记在 UiState.tabIdByMode 里，切走再切回来能回到原位置」）满足；**滚动位置不保留**：`ui/HomeScreen.kt:100` `val listState = rememberLazyListState()` 是页面内 remember，未提升到 VM、未 `rememberSaveable`，而 `ModeHosts.kt:14-22` 的 `when(env.spec.mode)` 在切模式时会 dispose 旧分支组合（`ui/AppShell.kt:616` 注释「不用 Pager / 不保留离屏组合」）；**子页栈无实现**：`AppState.kt:178` `val screen: Screen = Screen.Home` 是单字段，没有返回栈 |
| S4 | 杀进程重开回到上次模式与 tab | **满足** | `data/SettingsStore.kt:310 var lastMode`、`:317 var lastModeTab`、`:388 KEY_LAST_MODE="ui.last_mode"`、`:389 KEY_LAST_MODE_TAB="ui.last_mode_tab"`；`AppViewModel.kt:132-157` 启动读 `savedMode = AppMode.fromId(settingsStore.lastMode.ifBlank{null})`、`savedTabId = settingsStore.lastModeTab`，`savedTabOk` 时写入 `tabIdByMode + (savedMode.id to savedTabId)`；`:820-821 persistMode 写回两键 |
| S5 | 侧边栏样式与底栏功能等价 | **见 ③（单列判定）** | `ui/AppShell.kt:150` `val useRail = maxWidth >= 600.dp \|\| landscape \|\| state.appearance.navStyle == 1` |
| S6 | 直播全屏隐藏顶栏底栏、退出复位 | **满足** | 全屏页不在 `TabScaffold` 内：`ui/AppShell.kt:228-241` `Screen.Player/Editor/Enhance` 走 `AnimatedContent` 直接铺满，直播播放即 `Screen.Player`，天然无顶栏/底栏；`ui/PlayerScreen.kt:97` `var fullscreen by remember(source)`；`:164-165` `DisposableEffect(fullscreen) { applySystemBars(activity, hide = fullscreen \|\| state.appearance.immersive) }`；`:170` `BackHandler(enabled = fullscreen) { fullscreen = false }`（返回键退出全屏并复位系统栏）；`:181/182/220/259-260` 全屏切换按钮；`ui/EditorScreen.kt:107` 同类实现 |
| S7 | 文件下载时**顶栏**角标数字正确 | **不满足** | 角标挂在**底栏选中项**而非顶栏：`ui/AppShell.kt:552-554` `if (state.modeBadge > 0 && selected) { BadgedBox(badge = { Badge { Text(state.modeBadge.coerceAtMost(99).toString()) } }) }`，注释(:551)「角标只挂在当前选中项：宿主的 onBadge 是整模式粒度，不细分到具体 tab」；`AppState.kt:207` `modeBadge: Int = 0`；`AppViewModel.kt:829` `setModeBadge`、`:788` 切模式清零；`AppShell.kt:626` `onBadge = vm::setModeBadge`。顶栏（`ModeTopBar` 351-372）内没有任何角标渲染 |
| S8 | 卡片不透明度可在「我的→个性化」调、长按图标有提示、TalkBack 可读 | **满足** | 不透明度：`ui/PersonalizeScreen.kt:511-514` `a.modeIconAlpha` 滑块（`vm.setAppearance(a.copy(modeIconAlpha = it))`），`:468-471` `cardAlpha` 滑块 + `:473 CardAlphaPreview`；卡片实际取用 `ui/AppShell.kt:443` `.copy(alpha = state.appearance.modeIconAlpha)`。长按提示：`ui/AppShell.kt:481-483` `onLongClick = { Toast.makeText(context, context.getString(spec.title), Toast.LENGTH_SHORT).show() }`。TalkBack：`:500-505` `contentDescription = stringResource(spec.contentDescription)`（`ModeSpec.kt:8-11` mode_*_desc）；底栏 `:556-570` `contentDescription = stringResource(tab.label)` |

### B. 功能（8 条）

| # | 条目 | 结论 | 证据（文件:行号） |
|---|---|---|---|
| F1 | 视频模式解析/下载/剪辑/补帧/增强全量回归（10 平台样本 + 真机） | **本机无法判定** | 代码侧入口齐全（`video/VideoModeHost.kt`、`ui/PlayerScreen.kt`、`ui/EditorScreen.kt`、`ui/EnhanceScreen.kt`），但回归结论只能来自运行真机 + 网络解析，静态代码无法证明 |
| F2 | 图片 H2a：图库多选 → 裁剪 → 旋转 → 导出 → 相册可见 | **本机无法判定** | 链路代码存在：`photo/gallery/GalleryScreen.kt:126-241`（多选/清空/选择按钮/空态/缩略图语义）、`photoeditor/ui/PhotoEditor.kt:51` `enum class EditorPanel { Crop, Transform, Resize, Format, Exif }` 与 `:205-223` 五个 chip（裁剪 / 旋转翻转 / 调整尺寸 / 格式压缩 / EXIF）、`photoeditor/ops/BitmapOps.kt:61 crop / :70 rotate / :79 flip`、`photoeditor/export/ExportPipeline.kt`、`photoeditor/save/MediaSaver.kt:35-44 saveToGallery`（MediaStore.insert + RELATIVE_PATH Pictures）；「相册可见」「裁剪对位」需真机 |
| F3 | H2b 12MP 全链路 + 工程保存恢复 | **不适用**（v1.9.0 不验收） | 按 §5 明文不验收 |
| F4 | 批量七项：50 张混合不崩、不覆盖原图、宽高比警告三选项 | **本机无法判定**（代码侧已具备） | 七项：`photo/batch/BatchOp.kt` `enum class BatchOpKind { Compress, Convert, Resize, Watermark, Sticker, Rename, StripExif }`；不覆盖原图：文件头注释「源文件永不被覆盖」+ 导出走 `MediaSaver.saveToGallery`（新 DISPLAY_NAME，不写回源 Uri）；三选项：`photo/batch/BatchScreen.kt:637-665` 对话框 `batch_aspect_title / batch_aspect_message` + `batch_aspect_similar` / `batch_aspect_all` / 取消三键，`BatchEngine.aspectPlan(sizes)`(:251) 产出 `BatchAspectPlan.mixed`(`BatchEngine.kt:24,144`)；「50 张不崩、发热、OOM」属 §6 真机项 |
| F5 | 直播三平台各一可播 | **本机无法判定** | `^` 直播播放依赖 FLV/网络，见 §6；未实测须在 README 写「未实测」 |
| F6 | 文件断点续传（暂停→杀进程→续）、队列并发限制、历史记录 | **本机无法判定** | 并发设置存在：`filemode/FileModeHost.kt:321-337` `DownloadQueue.concurrency()` / `setConcurrency` + `filemode_download_concurrency` 滑块；续传的「杀进程后继续」只能在真机验 |
| F7 | 开屏静态版：无闪白、设置可关、关掉直进首页 | **本机无法判定** | 可关有开关：`ui/SettingsScreen.kt:250-254` `settings_show_splash` + hint；闪白/直进首页属运行期观感，静态不可证 |
| F8 | 开屏动画 | **不适用**（v1.9.0 不验收） | 按 §5 明文不验收 |

### C. 合规（4 条）

| # | 条目 | 结论 | 证据（文件:行号） |
|---|---|---|---|
| C1 | LICENSE = GPL-3.0 全文 + 版权行 | **满足** | `LICENSE` 共 693 行，首行 `GNU GENERAL PUBLIC LICENSE / Version 3, 29 June 2007`，`:680` `Copyright (C) 2026 cysakiovo  <https://github.com/cysakiovo>` |
| C2 | 无源项目名称/logo/截图/角色图（Seal / PureLive / LinkDeck） | **满足（代码与资源文本级）** | 全仓 grep：`Seal` 命中均为 `SecretCipher.kt:56 fun isSealed(...)` 之类无关标识；`LinkDeck` 命中为 `photo/crop/crop/CropAgent.kt:17` 等**移植修改记录注释**（"Modified by saki-LinkDeck, 2026-12-08: 包名 com.t8rin.cropper -> com.saki.videocut.photo.crop"），属来源声明而非产品外观；`PureLive` 无命中；图片资源仅 `res/drawable-nodpi/plat_*.png`（平台图标）。二进制图片的像素级审阅未做，见 ② |
| C3 | 未引入 ML Kit、Firebase 等专有依赖（依据 `./gradlew :app:dependencies`） | **本机无法判定** | `app/build.gradle.kts` 与 `gradle/libs.versions.toml` 中 grep `mlkit/firebase/gms/tensorflow` **零命中**；媒体层为 `androidx.media3:media3-*(1.5.1)`（:196-201），`:158 -opt-in UnstableApi`。但本任务禁止跑 gradle，未能用 `:app:dependencies` 出全树，传递依赖无法枚举 |
| C4 | docs/BORROWED.md、THIRD_PARTY_LICENSES.md、应用内鸣谢、README 鸣谢四处一致 | **本机无法判定** | 四处文本口径一致已抽查：`docs/BORROWED.md:1-6` 声明「与 THIRD_PARTY_LICENSES.md、README 鸣谢表、应用内『关于 → 鸣谢名单』说的是同一套事实」，`README.md:253`、`:276 saki-LinkDeck GPL-3.0-or-later`、`:279 ImageToolbox Apache-2.0 37 文件`，`THIRD_PARTY_LICENSES.md:40/44/48/52` 同口径；但应用内 24 条逐项与应用内清单未逐条比对（需开应用看「信息 → 鸣谢名单」），故整体不能写「已验证」 |

## ② 本机无法判定的项与原因

| 项 | 为什么本机判不了 | 需要什么才算证据 |
|---|---|---|
| 顶栏 360dp 实际不换行 | `weight(1f) + maxLines=1 + Ellipsis` 只是约束声明；字体缩放（最大字号）、locale（en/ja/tw 长标题）、系统显示大小会改变实际测量 | 360dp 设备/模拟器截图（正文与系统字号各一档） |
| S3 的滚动位置与子页栈 | 代码里 `rememberLazyListState` 未提升、`Screen` 单字段，静态已可见其**不保留**；但「切走再切回是否真的丢」属运行期行为 | 真机：滚动 → 切模式 → 切回，看列表位置 |
| 底栏选中指示器动画时长（`AppShell.kt:514` spring） | `spring(NoBouncy, StiffnessMediumLow)` 无固定 `durationMillis`，物理收敛时间取决于帧率与位移，静态推不出是否 ≤200ms；`AppShell.kt:458/467` 的颜色过渡是 `tween(160)`（明确 ≤200ms） | 打开「动画时长」调试或录屏逐帧量 |
| F1/F4/F5/F6/F7 全部运行期结论 | 依赖真机、网络解析、内存压力、系统版本（见 §6） | 真机回归记录 |
| C3 依赖树 | 本任务禁止跑 gradle，静态只能看直接声明 | 允许执行 `./gradlew :app:dependencies` 后人工过树 |
| C4 应用内鸣谢 24 条 | 需要启动应用进入「我的 → 关于 → 鸣谢名单」 | 应用内截图 vs `README.md:251-279` 表逐条比对 |
| C2 图片/图标像素级 | 只能看文件名与代码引用，未逐张看图（per 指令不做视觉审阅） | 人工过 `res/drawable*` 与 `assets/` |

> 以上任一项在得到真机/构建证据前不得写「已验证」。

## ③ 侧栏（sidebar / rail）结论：**保留，但需与 C 包方案对齐一处口径**

### 现状（宽屏到底走哪条路）

- `ui/AppShell.kt:150`：`val useRail = maxWidth >= 600.dp || landscape || state.appearance.navStyle == 1`
- `:152-154`：`if (landscape && useRail && !state.railCollapsed) vm.toggleRail()`（横屏默认收起为 56dp 细条）
- `:206-224`：`Row { if (useRail) SideRail(...) + 1.dp 分隔线; TabScaffold(weight(1f), showBottomBar = !useRail, showTopBar = !landscape) }`
- `:637-639`：`val collapsed = state.railCollapsed`；`val expandedWidth = (availableWidth * 0.30f).coerceIn(150.dp, 260.dp)`；`val width by animateDpAsState(if (collapsed) 56.dp else expandedWidth, label = "railWidth")`
- 开关：`ui/PersonalizeScreen.kt:324-330` 两项（`a.navStyle == 0` / `== 1`）；`AppState.kt:140 val navStyle: Int = 0`；`AppViewModel.kt:838 fun toggleRail()`

### 结论

1. **>=840dp 侧栏仍启用**：阈值实际是 **600dp**（不是 840dp），所以 840dp 宽屏必然 `useRail = true`。同时横屏（`landscape`）和用户选择 `navStyle = 1` 也会启用。
2. **不与「顶栏 + 底栏」双份并存，而是替代关系**：`showBottomBar = !useRail`，侧栏启用时底栏消失。真正的方案偏差在**横屏**：`showTopBar = !landscape`，横屏且 `useRail` 时**顶栏和底栏同时消失**，四模式切换只剩侧栏那一条 —— 这与 C 包「顶栏 + 底栏」的导航形态不一致（功能可用，形态不同）。
3. 建议 **保留**，理由：
   - 它是用户可选项（`navStyle` 默认 0 走底栏），不破坏窄屏方案；平板/横屏下底栏占纵向空间反而更差；
   - 已有折叠态（56dp）与展开态（`availableWidth * 0.30` 夹 150–260dp）两档，且带 `railWidth` 宽度动画与命中区；
   - 删掉要改 4 处分支 + 个性化页一项 + 横屏自动收起逻辑，收益（形态统一）小于回归风险。
   - **但发布前必须确认一件事**：横屏 / >=600dp 下顶栏是否要保留（当前 `showTopBar = !landscape`）。若 C 包要求「顶栏永远在」，应改成 `showTopBar = true`，只让侧栏替代底栏。

## ④ 无任何 kt/xml 引用的 strings 键

扫描口径：对 `app/src/main/res/values*/strings*.xml` 中的每个 `<string name=\"X\">`（只算真正的 `<string>`，`<string-array>`/`<plurals>` 另算），在 `app/src/main` 内查 `R.string.X` / `@string/X`（含 `AndroidManifest.xml` 与 `res/` 下非 strings 的 xml）。`values` 目录自身只算「引用方」（如 `arrays.xml` 里的 `@string/x`）。

- `<string>` 定义去重后 **1028** 个 name；其中 **23 个**在四种语言（`values`、`values-en`、`values-ja`、`values-zh-rTW`）都有定义、且**四语言全部零引用** → 涉及 **92 条定义行**（23 × 4）。
- **`app_name` 不在清单内**：`AndroidManifest.xml:21 android:label="@string/app_name"` 命中，属被引用键，**不能删**。

### 无引用键清单（按定义文件分组；四语言同名同组，只列一次）

| 定义文件（values/ 与 values-en/ values-ja/ values-zh-rTW/ 同结构） | 键 | 中文值 |
|---|---|---|
| `res/values/strings_filemode.xml` | `filemode_toast_delete_failed` | 删除失败 |
| | `filemode_toast_concurrency` | 并发数：%1$d |
| `res/values/strings_home.xml` | `home_sessdata_hint` | B 站更高清晰度需要 SESSDATA…（点这里看获取教程） |
| | `history_sort_time` | 时间 |
| | `history_sort_duration` | 时长 |
| | `history_sort_size` | 视频大小 |
| `res/values/strings_live.xml` | `live_action_clear_history` | 清空历史 |
| | `live_label_quality` | 清晰度 |
| | `live_player_loading` | 加载中… |
| `res/values/strings_misc.xml` | `dialog_error_detail` | 报错信息：%1$s |
| | `dialog_copy_group` | 复制群号 |
| `res/values/strings_mode.xml` | `mode_icon_hint` | 切换模式 |
| `res/values/strings_photo.xml` | `photo_batch_hint` | 批量水印与批量压缩正在开发中，v1.9.0 上线 |
| `res/values/strings_player.xml` | `editor_start_time` | 起点 %1$s |
| | `editor_end_time` | 终点 %1$s |
| | `editor_concat_selected` | 已选 %1$d 个，导出时接在当前视频之后 |
| | `editor_timeline` | 时间轴 |
| | `enhance_error_detail` | 报错原文：%1$s |
| | `enhance_feedback_qq` | 交流群 QQ：%1$s |
| | `enhance_feedback_join_hint` | 进群验证请完整填写应用名称：saki-VideoCut… |
| | `enhance_copied` | 已复制群号 |
| | `enhance_copy_qq` | 复制群号 |
| `res/values/strings_settings.xml` | `settings_update_error` | 更新出错：%1$s |

（共 23 个键 / 92 条定义行；未超过 60 条上限，全量列出，无截断。）

### 建议：分三类处理，不要一刀切删

**A. 直接删（安全，属被替换后的死键）**
- `history_sort_time` / `history_sort_duration` / `history_sort_size`：同义键已被 `vm_history_sort_*` 取代并实际使用 —— `data/HistoryQuery.kt:10-12` `TIME(R.string.vm_history_sort_time), DURATION(R.string.vm_history_sort_duration), SIZE(R.string.vm_history_sort_size)`。删风险最低。
- `filemode_toast_concurrency`：并发提示已改为滑块 + `filemode_download_concurrency` 标签（`filemode/FileModeHost.kt:321-337`）；`filemode_toast_delete_failed` 同类 toast 文案已无调用点。
- `dialog_copy_group` / `enhance_copy_qq` / `enhance_copied`：复制群号类文案已被 `R.string.about_feedback_copy` / `about_feedback_copied` 取代（`ui/ProfileScreen.kt:515-517` 区域），且 `enhance_feedback_qq` / `enhance_feedback_join_hint` / `enhance_error_detail` 在 `ui/EnhanceScreen.kt` 全屏里已被其他键替代（该屏只用 `enhance_title/back/processing/start/cancel/hint_*/section_source/label_*`）。
- `settings_update_error`、`dialog_error_detail`：报错详情键在设置/通用弹窗里已不引用。

**B. 暂留（可能是有意的下一版预留，删了以后要重写译文）**
- `photo_batch_hint`（"…v1.9.0 上线"）：批量七项 `BatchOp.kt` 已实装，这条 hint 已过期，若 v1.9.0 要挂"更多批量功能"提示再复活；留的话建议改文案以免误读。
- `mode_icon_hint`（"切换模式"）：当前长按只弹 `spec.title` Toast（`AppShell.kt:481-483`），这条更像是给 `contentDescription` 备用的候选；`ModeSpec.kt:8-11` 用的是 `mode_*_desc`。留着无成本，但属死键。
- `editor_start_time` / `editor_end_time` / `editor_timeline` / `editor_concat_selected`：剪辑器时间轴/拼接 UI 当前一轮未接（`ui/EditorScreen.kt` 不引用），后续做时间轴会直接用；先留。

**C. 建议删但要先确认功能未接线**
- `home_sessdata_hint`（"B 站更高清晰度需要 SESSDATA…点这里看获取教程"）：如果首页真有入口，说明是入口被拿掉、文案遗留；删之前确认 SESSDATA 引导现在走哪里（`ui/SettingsScreen.kt` 或 `ProfileScreen` 里是否有等价引导）。
- `live_action_clear_history` / `live_label_quality` / `live_player_loading`：直播历史清空、清晰度标签、加载态文案三处都没有引用 —— 需确认直播页这三项功能是否真的实现（若实现了只是文案没接，那问题不在键而在 UI 少文案）。

**风险提示（删前必看）**
1. 只删 `values/` 不删 `values-en/ja/zh-rTW` 会留下多余翻译但不会编译失败；反过来只删某一语言会触发 lint（缺译/多余译）。四语言要同步。
2. 这些键在 `strings*.xml` 里可能被其它 `<string>` 通过 `@string/x` 引用（本次已扫 `values*` 目录内的 `@string/`，无命中），但如果以后改成 `x` 被 `<string-array>` 引用，静态扫描会漏 → 删除前重跑一遍扫描。
3. `app_name` 及 manifest 用键一律不动。
