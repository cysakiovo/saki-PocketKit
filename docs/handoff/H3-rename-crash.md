# H3 批量重命名闪退：定位与修复

> **未验证：无 logcat，以下为静态推断。**
> 现象：CI 构建的 debug APK，图片模式 → 批量 → 点「批量重命名」卡片，立刻闪退。
> 现场无 crash 日志、无复现视频，只能从源码反推。若真机复测仍崩，需要第一行
> `FATAL EXCEPTION` 的异常类名 + 消息再做二次定位（见第 6 节）。
> 分支 feat/v1.8.0，基线 HEAD=b4683fe。约束：未跑 gradle 全量编译，未 git add/commit/push。

## 1. 入口确认：点的是哪一块

点的是参数区的操作类型卡片（chip），不是底部「开始」按钮。

- `app/src/main/java/com/saki/videocut/photo/batch/BatchScreen.kt:364-375`

```kotlin
items(BatchOpKind.entries.toList()) { kind ->
    PhotoChip(
        text = stringResource(kind.labelRes),
        selected = kind == op,
        onClick = { if (!running) opName = kind.name },
    )
}
```

- `PhotoChip` 定义：`app/src/main/java/com/saki/videocut/photoeditor/ui/PhotoPanels.kt:68`
- `BatchOpKind.Rename.labelRes = R.string.batch_op_rename`（`photo/batch/BatchOp.kt:16-23`），
  `app/src/main/res/values/strings_batch.xml:30` → 「批量重命名」。

`onClick` 本身只写一个 String 状态。所以「同一帧会跑重活」的地方只有 Rename 分支里那次
ContentResolver 查询——这正是「点一下立刻」崩、而不是选中后等一会儿的原因。

## 2. 最可能根因（主嫌疑）

### 2.1 现场（修改前，旧行号 505-521）

`app/src/main/java/com/saki/videocut/photo/batch/BatchScreen.kt:505-521`

```kotlin
BatchOpKind.Rename -> {
    // ... OutlinedTextField(renamePattern) ...
    val sample = BatchEngine.renamedName(
        originalName = uris.firstOrNull()?.let { raw ->
            BatchRunner.displayName(context, Uri.parse(raw))   // 主线程跨进程 query
        } ?: "IMG_0001.jpg",
        index = 0,
        startAt = BatchEngine.RENAME_START_AT,
        pattern = renamePattern,
        dateYmd = BatchRunner.today(),
    )
    Text(text = stringResource(R.string.batch_param_pattern_preview, sample))
}
```

### 2.2 为什么致命

1. 这是**组合（composition）函数体**，不是事件回调。点 chip → `opName` 变 → 重组 →
   Rename 分支重新执行 → 每次重组都同步调用一次 `BatchRunner.displayName`。打字改模板时，
   每个按键都再查一次。
2. `BatchRunner.displayName`（`app/src/main/java/com/saki/videocut/photo/batch/BatchRunner.kt:264-278`）
   内部是 `contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), ...)`，
   即**主线程上一次跨进程 Binder 调用**。相册 provider（MediaStore / 云盘 / 第三方
   provider）在冷启动、provider 进程被回收、权限态异常时可能阻塞数百 ms 甚至更久。
3. 它虽然把 query 包在 `runCatching` 里，但这恰恰最坏：**主线程阻塞不会被 runCatching 救**。
   同步 IO 超时后由系统看门狗直接杀进程——用户看到「点一下闪退」，往往还拿不到 Java 栈。
   CI 出的 debug 包没有做任何主线程 IO 拦截，命中概率不低。
4. 其余部分不崩：`uris.firstOrNull()` 为 null 时走 `?: "IMG_0001.jpg"`；
   `Uri.parse` 对普通字符串不抛；`renamedName` 是纯字符串运算。

### 2.3 次嫌疑（同样致命，已一并收口）

两个作用域协程**完全没有 try/catch**，任一处抛异常都会直抛到 `AndroidExceptionPreHandler`
→ 进程退出：

- `BatchScreen.kt:204-229`（旧）`launchRun`：`scope.launch { ... }`，内部依次跑
  `BatchRunner.displayName`（每张一次查询）、`BatchRunner.planNames`
  （**自身没有 runCatching**，`BatchRunner.kt:60-70`）、`BatchRunner.run`（落盘/编码）。
- `BatchScreen.kt:245-257`（旧）`requestStart`：`scope.launch { ... }`，内部跑
  `ExifTools.effectiveSize`（真解码，BitmapFactory 异常面很大）、`BatchEngine.aspectPlan`。

只要其中一个抛 `IllegalArgumentException`（非法 Uri）、`SecurityException`（provider 拒绝）、
`OutOfMemoryError`（大图解码），协程带异常死掉、外层无人捕获 → 闪退。
这也是「点开始也闪退」的同源问题。

## 3. 已做的修复（最小面，不重构、不动布局）

只改一个文件：`app/src/main/java/com/saki/videocut/photo/batch/BatchScreen.kt`
（`+46 / -13`，`git diff --stat` 已核对；**没有** git add/commit/push）。

### 3.1 示例名从 composition 挪到协程 + IO（对应 2.1）

新增（现 `BatchScreen.kt:176-198`）：

```kotlin
val sampleFallback = "IMG_0001.jpg"
var renameSample by remember { mutableStateOf(sampleFallback) }
val sampleSource = if (op == BatchOpKind.Rename) uris.firstOrNull() else null
LaunchedEffect(sampleSource, renamePattern) {
    if (op != BatchOpKind.Rename) { renameSample = sampleFallback; return@LaunchedEffect }
    renameSample = withContext(Dispatchers.IO) {
        runCatching {
            val original = sampleSource?.let { raw ->
                BatchRunner.displayName(context, Uri.parse(raw))
            } ?: sampleFallback
            BatchEngine.renamedName(
                originalName = original,
                index = 0,
                startAt = BatchEngine.RENAME_START_AT,
                pattern = renamePattern,
                dateYmd = BatchRunner.today(),
            )
        }.getOrDefault(sampleFallback)
    }
}
```

Rename 分支改动后只读状态（现 `BatchScreen.kt:541-552`）：

```kotlin
BatchOpKind.Rename -> {
    // ...
    Text(text = stringResource(R.string.batch_param_pattern_preview, renameSample))
}
```

- key 用 `sampleSource` 而不是 `op`：切走时两者同时变 null → 重置为兜底名；
  切回来或换图（uris 首项变化）都会重算，覆盖两种情况。
- 降级名 `IMG_0001.jpg`：查询失败/未选图时示例仍有内容，不出现空白。
- 现在 composition 里**不再有任何 ContentResolver 调用**，点 chip 只改字符串状态。
- 最后一次查询的结果在 IO 线程写 `renameSample`，`mutableStateOf` 的写入跨线程安全，
  重组由 Compose 自己调度。

### 3.2 协程统一兜底（对应 2.3）

新增（现 `BatchScreen.kt:161-172`）：

```kotlin
/** 协程统一兜底：任何未预期异常都不许穿透到 Compose/主线程（会把进程直接带走）。 */
fun guardedLaunch(block: suspend () -> Unit) {
    scope.launch {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            running = false
            cancelRequested = false
            message(failGeneric)
        }
    }
}
```

- `CancellationException` 原样重抛：取消是正常控制流，不能当成错误，否则点「取消」会弹
  「处理失败」。
- 接 `Throwable` 而非 `Exception`：`OutOfMemoryError` 也兜住（解码大图真会遇到）。
- 失败时复位 `running`/`cancelRequested`，避免界面卡在进度条、按钮永久禁用。

三处调用点改成 `guardedLaunch { ... }`，函数体与缩进不变，diff 只有调用行：
`BatchScreen.kt:246`（launchRun）、`:287`（requestStart）、`:311`（导出失败清单）。

新增 `BatchScreen.kt:137`：`val failGeneric = stringResource(R.string.batch_fail_generic)`，
复用既有资源（值「处理失败」），**没有改 res 文件**。

## 4. 已排除的方向与证据（免得下次重复走弯路）

| 方向 | 结论 | 证据 |
|---|---|---|
| `stringResource` 缺参数 / 类型不匹配 | 排除 | batch 包用到的 R.string 与 `values/strings_batch.xml` 定义各 64 个，差集为空；`batch_param_pattern_preview` 四套 locale（values / en / ja / zh-rTW）各恰好 1 个 `%1$s` |
| `null!!` / `check()` / `require()` / `error()` / `first()` | 排除 | `photo/batch` 全部 .kt 对这些模式 grep 零命中 |
| restore 时 `BatchOpKind.valueOf` 抛 IllegalArgumentException | 排除 | `BatchOp.kt:35-36` `fromName` 用 `entries.firstOrNull { it.name == raw } ?: Compress`；`OutputFormat.valueOf` 在 `BatchScreen.kt:115-117` 有 runCatching |
| StrictMode penaltyDeath | 排除 | 全仓库 app/src grep `StrictMode` 零命中 |
| 文件名生成链路抛异常 | 排除 | `BatchEngine.renamedName`（`BatchEngine.kt:201-210`）、`BatchRename.apply/sanitize` 纯字符串，无 `String.format` |
| 预览图 `buildPreview` 崩 | 排除 | 在 `LaunchedEffect` + `Dispatchers.IO` 里，整体 runCatching |

注：`displayName` 自身有 `runCatching`，「抛异常」那条路其实已被吞。主嫌疑成立的关键是
**主线程阻塞被看门狗杀掉**这条路，runCatching 对此无效。

## 5. 次生风险点（只列，本次不改）

1. **`BatchRunner.planNames`（`BatchRunner.kt:60-70`）是公开入口却没有 runCatching**，
   目前只靠调用方的 `guardedLaunch` 兜底。将来若在别处直接调用（Service/测试）同样会崩。
2. **`BatchRunner.run` 的进度回调**：内部 `withContext(Dispatchers.Main)` 调 `onProgress`；
   scope 取消时以 CancellationException 结束，依赖 `guardedLaunch` 的重抛行为正确。
3. **`previewBitmap` 回收窗口**：`DisposableEffect` 在 `onDispose` 回收，但 `Image` 可能
   仍在下一帧绘制；`LazyColumn` 把预览卡滚出屏幕时最危险（已 recycle 的 Bitmap 仍被画）。
4. **`failureLines` 拼接协议脆弱**：`name + "|" + reason`，导出时再 `split('|', limit = 2)`；
   文件名本身含 `|` 时字段错位。
5. **`rememberSaveable` 存 `ArrayList<String>`**：依赖 Bundle 序列化，进程重建时 100 个
   content:// URI 的 Bundle 体积可观。
6. **Rename 分支不重编码**：`copyBytes` 后按 `extensionOf(outputName)` 推断 MIME；
   模板若把扩展名改掉（如 `{name}_{n}.png`），MIME 与实际字节不符，相册可能不显示。
7. **`requestStart` 对每张图跑 `ExifTools.effectiveSize`（真解码）**：100 张时静默耗时很长、
   无进度提示，用户容易以为卡死。
8. 未验证：本次全部为静态推断，无 logcat、无真机复现。

## 6. 复测步骤与失败时怎么查

复测三条：

1. 图片模式 → 批量 → 点「批量重命名」：**不再崩**；示例名正常更新（未选图时显示 `IMG_0001.jpg`）。
2. 选 3 张图 → 点「开始」→ 重命名成功；运行中点「取消」应正常停下，不弹「处理失败」。
3. 旋转屏幕 / 切后台再回来，Rename 卡片选中态保持。

若仍崩，请提供：

- `adb logcat -d | grep -n "FATAL EXCEPTION" -A 40`（第一行异常类名 + 消息最关键）；
- 崩前选图来源（相册 / 文件管理 / 第三方 provider）；
- 设备型号与 Android 版本。

拿到类名即可区分：ANR / 看门狗（本次主嫌疑）、`IllegalArgumentException: Unknown URI`
（Uri 解析）、`SecurityException`（provider 权限）、`OutOfMemoryError`（大图解码）。

## 7. 变更清单

- 改：`app/src/main/java/com/saki/videocut/photo/batch/BatchScreen.kt`（+46 / -13，6 处）
  - 新增 `failGeneric`（L137）、`guardedLaunch`（L161-172）
  - Rename 示例名改异步：`sampleFallback` / `renameSample` / `LaunchedEffect`（L176-198）
  - 三处 `scope.launch` → `guardedLaunch`（L246 / L287 / L311）
  - Rename 分支只读状态（L541-552）
- 未改：`BatchRunner.kt`、`BatchEngine.kt`、`BatchRename.kt`、任何 res 文件、任何布局。
- 校验：`git diff --stat` 仅上述一个文件；未 git add/commit/push；未跑 gradle。

