# C-egg：彩蛋文案接线交接

- 日期：2026-12-09
- 分支：feat/v1.8.0（本地工作区改动，未 commit / 未 push，未跑 gradle）
- 任务：把已交付的 12 个 EggScene 接到真实 UI（EggScene.kt / EggLines.kt / EasterEggs.kt / strings_egg.xml 未做任何改动）

## 结论

| # | EggScene | 状态 | 接线位置 |
|---|----------|------|----------|
| 1 | COMPRESS_PROGRESS | ✅ 已接 | photo/batch/BatchScreen.kt:299-309 |
| 2 | LOADING | ✅ 已接 | ui/HomeScreen.kt:196-201 + 267-273 |
| 3 | FRAME_RATE_SETTING | ⛔ 未接（需 lead） | 见「未接线场景与原因」 |
| 4 | PARSE_FAIL_A | ⛔ 未接（需 lead） | 见「未接线场景与原因」 |
| 5 | PARSE_FAIL_B | ⛔ 未接（需 lead） | 见「未接线场景与原因」 |
| 6 | PASTE_EMPTY | ✅ 已接 | ui/HomeScreen.kt:188-194、281-288 |
| 7 | LINK_TOO_LONG | ✅ 已接 | ui/HomeScreen.kt:156、196-201、242、267-273 |
| 8 | BATCH_RUNNING | ✅ 已接 | photo/batch/BatchScreen.kt:299-309 |
| 9 | FAVORITES_EMPTY | ✅ 已接 | live/LiveModeHost.kt:471、696-714 |
| 10 | VIDEO_LIST_EMPTY | ✅ 已接 | ui/HistoryScreen.kt:213、386-414 |
| 11 | VIDEO_NOT_FOUND | ✅ 已接 | filemode/FileModeHost.kt:531-541 |
| 12 | LIVE_MODE_ENTER | ✅ 已接 | live/LiveModeHost.kt:71、82-86、113-121 |

已接 9 / 12，未接 3（FRAME_RATE_SETTING、PARSE_FAIL_A、PARSE_FAIL_B，均因接线点在写作用域之外）。

## 改动文件清单

| 文件 | 改动性质 |
|------|----------|
| app/src/main/java/com/saki/videocut/ui/HomeScreen.kt | 新增 import（egg 两条 + kotlinx.coroutines.delay）、常量 EggLinkMaxLength / EggPasteHintMs、ParseCard 内一次性提示状态、蛋文案渲染槽位、粘贴按钮空剪贴板分支、输入框 isError |
| app/src/main/java/com/saki/videocut/ui/HistoryScreen.kt | 新增 import（egg 两条）、EmptyHint 增加可选参数 eggScene、空态调用点传参 |
| app/src/main/java/com/saki/videocut/live/LiveModeHost.kt | 新增 import（egg 两条 + LaunchedEffect）、常量 EGG_ENTER_HINT_MS、进入直播模式一次性提示、EmptyState 增加可选参数 eggScene、收藏空态传参 |
| app/src/main/java/com/saki/videocut/filemode/FileModeHost.kt | 新增 import（egg 两条）、打开历史文件失败时用 withReason 拼真实原因 |
| app/src/main/java/com/saki/videocut/photo/batch/BatchScreen.kt | 新增 import（egg 两条）、运行中进度条上方的蛋文案槽位 |

未改：AppShell.kt、AppState.kt、AppViewModel.kt、MainActivity.kt（git status 已确认无改动）。
新增字符串资源：**无**。本次全部复用 values/strings_egg.xml 里已有的 egg_* 资源（四语言目录各 13 条，含本次 12 个场景 + egg_hidden_seven_taps），因此没有新建 app/src/main/res/values*/strings_egg_ui.xml —— 没有新增 UI 专属文案，建空文件或重复 key 只会增加维护成本。

## 接线明细（含触发条件）

### 1. COMPRESS_PROGRESS / 8. BATCH_RUNNING —— photo/batch/BatchScreen.kt:299-310
- 位置：`if (running) { ... }` 块内，PhotoProgressBar 之前（BatchScreen.kt:311 是进度条）。
- 触发：批量任务运行中（running == true）；同一槽位二选一——
  - op == BatchOpKind.Compress → EggScene.COMPRESS_PROGRESS
  - 其他操作（Convert / Resize / Watermark / Sticker / Rename / StripExif）→ EggScene.BATCH_RUNNING
- 进度条本身仍显示 stringResource(R.string.batch_running, doneCount, totalCount) 的直白进度，梗只作为上方一行小字，不替换真实进度。
- 注释：// C-egg: EggScene.COMPRESS_PROGRESS / EggScene.BATCH_RUNNING

### 2. LOADING —— ui/HomeScreen.kt:196-201（判定）+ 267-273（渲染）
- 触发：首页解析卡里 state.task != null（busy，解析/补帧等任务进行中）。
- 这是 ParseCard 内唯一的蛋文案槽位（同一屏最多一条梗），优先级：LINK_TOO_LONG > PASTE_EMPTY > LOADING。
- 注释：// C-egg: EggScene.LOADING / PASTE_EMPTY / LINK_TOO_LONG

### 6. PASTE_EMPTY —— ui/HomeScreen.kt:188-194、281-288
- 触发：点「粘贴」按钮时剪贴板没有文本（clipboard.getText()?.text?.trim() 为空）→ pasteEmptyHint = true，显示 3 秒后自动消失（EggPasteHintMs = 3_000L，HomeScreen.kt:159）。
- 有内容时正常粘贴并清掉提示，不出梗。
- 刻意没有接成「输入框为空就显示」：输入框空态本来就有 ParseHints 的占位文案（home_parse_hint_1..6，本身已带俏皮口吻），两者同屏会变成两条梗，违反「同一屏不要同时出现两条梗」。

### 7. LINK_TOO_LONG —— ui/HomeScreen.kt:156、196-201、242、267-273
- 触发：state.input.length > EggLinkMaxLength（2048，HomeScreen.kt:156）。
- 仅 UI 侧提示，不拦截解析（AppViewModel.setInput 没有长度上限，也不改它）。
- 同时给 OutlinedTextField 加 isError = eggScene == EggScene.LINK_TOO_LONG（HomeScreen.kt:242），让出梗时输入框边框一起变红。

### 9. FAVORITES_EMPTY —— live/LiveModeHost.kt:471 + 696-714
- 触发：直播模式「收藏」tab 且 LiveStore.favorites() 为空（items.isEmpty()）。
- 原有主文案 R.string.live_empty_favorite 保留在梗上方，梗只是空态里的第二行。
- EmptyState 增加可选参数 eggScene: EggScene? = null（LiveModeHost.kt:696），历史 tab 的空态调用（LiveModeHost.kt:548）不传，保持原样。

### 10. VIDEO_LIST_EMPTY —— ui/HistoryScreen.kt:213 + 386-414
- 触发：历史列表为空且 state.history.isEmpty()（即真的没有任何记录）。
- 筛选无结果（history_no_match）时不加梗，只显示原提示——筛选是用户自己的操作结果，不适合出「这里还空着」。
- EmptyHint 增加可选参数 eggScene: EggScene? = null（HistoryScreen.kt:386）。

### 11. VIDEO_NOT_FOUND —— filemode/FileModeHost.kt:531-541
- 触发：文件模式「历史」tab 点开某条记录时 openRecord(context, record) 返回 false（本地文件不存在 / 无可用打开方式）。
- 文案：EggLines.withReason(蛋文案, context.getString(R.string.filemode_toast_open_failed)) —— 梗在前、真实原因换行在后，原因不被梗盖掉。
- 没有接在 PlayerScreen：播放页的错误条（ui/ErrorPanel.kt:289 ErrorBar）已经把 info.title + info.reason 完整显示，同块再叠一条梗属于重复。

### 12. LIVE_MODE_ENTER —— live/LiveModeHost.kt:71、82-86、113-121
- 触发：进入直播模式时显示一次，4 秒后自动消失（EGG_ENTER_HINT_MS = 4_000L）。
- 位置：LiveModeHost 顶层 Box 的 BottomCenter。
- 仅当 env.tab.id != "favorite" 时显示：收藏 tab 的空态已经有 FAVORITES_EMPTY，两者同时出现就是同屏两条梗。

## 未接线场景与原因

### 3. FRAME_RATE_SETTING
- 原因：帧率设置的真实 UI 只在 UI 层的增强页，不在本次写作用域。
- 证据：
  - app/src/main/res/values/strings_player.xml:76 → enhance_label_fps「帧率」；:89 → enhance_label_target_fps「目标帧率」
  - grep -rl "enhance_label_fps|enhance_label_target_fps|targetFps" app/src/main/java → enhance/EnhanceTypes.kt、enhance/EnhancePipelineImpl.kt、ui/EnhanceScreen.kt
  - grep -c "fps|Fps|frameRate" app/src/main/java/com/saki/videocut/ui/SettingsScreen.kt → 0（设置页确实没有帧率项，SettingsScreen 里只有 settings_threads / settings_fp16）

### 4. PARSE_FAIL_A / 5. PARSE_FAIL_B
- 原因：解析失败没有页面内的错误块，只走全局 state.error → ui/AppShell.kt:297 调 UI 层全局 ErrorDialog（定义在 ui/AppDialogs.kt:263），这两个文件不在写作用域。
- 这两个场景是 hasReason 场景，必须在真实原因旁拼接（EggLines.withReason），一旦接在别处（比如把 message 塞进 snackbar）反而会丢掉 ErrorCatalog 给的结构化原因，所以宁可等 lead 在正确位置接。

## 需 lead 处理

1. FRAME_RATE_SETTING → ui/EnhanceScreen.kt（帧率控件处，可由 lead 或负责增强页的人接）：
   ```kotlin
   // C-egg: EggScene.FRAME_RATE_SETTING
   Text(
       text = stringResource(EggLines.textRes(EggScene.FRAME_RATE_SETTING)),
       style = MaterialTheme.typography.bodySmall,
       color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
   )
   ```
   注意：补帧 / 画质增强的**进度**文案保持直白，不要加梗；只有帧率设置项的说明处可以加这一条。
2. PARSE_FAIL_A / PARSE_FAIL_B → ui/AppDialogs.kt 的 ErrorDialog（或 AppShell.kt:297 调用点）：
   - 需要按 info.code / info.kind / stage 区分 A 类与 B 类，再：
   ```kotlin
   // C-egg: EggScene.PARSE_FAIL_A / PARSE_FAIL_B（按错误类型二选一）
   Text(EggLines.withReason(stringResource(EggLines.textRes(scene)), info.reason))
   ```
   - 分类依据（当前 ErrorCatalog 里可用于区分的字段）：ErrorInfo.code、ErrorInfo.kind、ErrorInfo.stage。建议 lead 定「网络/超时/403 等 → A 类；链接无效/不支持/解析失败 → B 类」的映射后落在这个弹窗里。
   - 关键要求：必须用 EggLines.withReason 拼真实原因（info.reason），不能让梗替代原因。
3. 无 ViewModel 改动需求：本次所有接线都是 UI 侧判定（state.input.length、busy、state.history.isEmpty()、items.isEmpty()、openRecord 返回值、BatchOpKind），不需要改 AppState.kt / AppViewModel.kt。LINK_TOO_LONG 阈值目前是 UI 常量（HomeScreen.kt:156），如果以后要在 VM 侧拦截超长链接，再把常量提上去即可。

## 验收证据

```
$ git status --porcelain
 M app/src/main/java/com/saki/videocut/filemode/FileModeHost.kt
 M app/src/main/java/com/saki/videocut/live/LiveModeHost.kt
 M app/src/main/java/com/saki/videocut/photo/batch/BatchScreen.kt
 M app/src/main/java/com/saki/videocut/ui/HistoryScreen.kt
 M app/src/main/java/com/saki/videocut/ui/HomeScreen.kt
（uidocs/handoff/C-egg.md 为本文件；AppShell.kt / AppState.kt / AppViewModel.kt / MainActivity.kt 未出现在列表里）

$ grep -rn "C-egg" app/src/main/java | wc -l
15

$ grep -rn "EggScene.|EggLines." app/src/main/java --include=*.kt | grep -v "/egg/"
filemode/FileModeHost.kt:537  EggLines.withReason(
filemode/FileModeHost.kt:538  context.getString(EggLines.textRes(EggScene.VIDEO_NOT_FOUND)),
photo/batch/BatchScreen.kt:303  EggLines.textRes(
photo/batch/BatchScreen.kt:304  if (op == BatchOpKind.Compress) EggScene.COMPRESS_PROGRESS else EggScene.BATCH_RUNNING
live/LiveModeHost.kt:116  text = stringResource(EggLines.textRes(EggScene.LIVE_MODE_ENTER)),
live/LiveModeHost.kt:471  EmptyState(textRes = R.string.live_empty_favorite, eggScene = EggScene.FAVORITES_EMPTY)
live/LiveModeHost.kt:711  text = stringResource(EggLines.textRes(eggScene)),
ui/HistoryScreen.kt:213  eggScene = if (state.history.isEmpty()) EggScene.VIDEO_LIST_EMPTY else null
ui/HistoryScreen.kt:409  text = stringResource(EggLines.textRes(eggScene)),
ui/HomeScreen.kt:197  state.input.length > EggLinkMaxLength -> EggScene.LINK_TOO_LONG
ui/HomeScreen.kt:198  pasteEmptyHint -> EggScene.PASTE_EMPTY
ui/HomeScreen.kt:199  busy -> EggScene.LOADING
ui/HomeScreen.kt:242  isError = eggScene == EggScene.LINK_TOO_LONG,
ui/HomeScreen.kt:268  text = stringResource(EggLines.textRes(eggScene)),
```

- 括号平衡校验（字符串/注释感知的小脚本）对 5 个改动文件逐一检查：`{ } ( )` 全部 0 差，无未闭合块。
- 未跑 gradle（按规则），因此没有编译产物级证据；改动均为新增可选参数 / 新增槽位，未改动任何既有函数签名。
- Kotlin 侧没有新增中文字面量（只有注释里带中文，沿用文件里既有注释风格）；所有 UI 文案都经 stringResource(EggLines.textRes(...)) / EggLines.withReason 取得，没有任何硬编码中文进 UI。
- 同一屏两条梗的防护：HomeScreen 单槽互斥（LINK_TOO_LONG > PASTE_EMPTY > LOADING）、BatchScreen 二选一、LiveModeHost 收藏 tab 让位、HistoryScreen 只在真空态出梗。

## 教训（给后续接线的人）

- bash heredoc 里在结束标记后追加 && 命令会破坏 python 解析（SyntaxError: invalid syntax），要先把脚本写到 /tmp 再执行。
- 按行号插入容易踩缩进/括号错位（LiveModeHost 第一次改就把 Box 的关闭 } 吃掉了，靠花括号平衡脚本才抓出来）；改成「整段代码文本替换 + 断言仅命中一次」更稳。
- HomeScreen 的 import 段本来就不完全按字母序（第 40 行的 androidx.compose.runtime.mutableStateListOf 夹在 material3 里），本次只在文件末尾补了 kotlinx.coroutines.delay，没有重排既有 import。
