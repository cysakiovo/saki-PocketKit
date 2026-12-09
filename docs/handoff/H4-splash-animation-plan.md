# H4 · 开屏完整动画 · 实施方案（待确认）

> 状态：方案稿，**未动代码**。等确认后开工。
> 目标版本：v1.9.0 / versionCode 21。计划验收线：总时长 2.4s，系统开屏与自有开屏无缝衔接。

## 1. 现状基线（代码事实，2026-12-09 核对）

| 项 | 现状 | 位置 |
| --- | --- | --- |
| 系统开屏放行 | 只按时间，`SPLASH_KEEP_MS = 300L` | `MainActivity.kt:81-83` |
| 自有开屏停留 | `SplashTiming.DURATION_MS = 720L` | `splash/SplashGate.kt` |
| 开屏画面 | 底色 + 104dp 图标 + 20dp 间距 + 一行短句，**全静态** | `SplashGate.kt` 的 `SplashPage` |
| 首帧诊断 | `FIRST_FRAME_FALLBACK_MS = 260L`，只做诊断不参与放行 | 同上 |
| 动画关闭判定 | `animationsDisabled()` 读 `ANIMATOR_DURATION_SCALE == 0` | 同上 |
| 底色 | 浅色 `#FFFDF1F3` / 夜间 `#FF1A1618` | `values/colors.xml:7` |
| 前景色 | 浅色 `#FF2E2629` / 夜间 `#FFF3EDEF` | `values/colors.xml:9` |
| 图标 | `ic_splash_icon` 108dp，圆形底 `#FFFB7299` + 白色播放三角 | `drawable/ic_splash_icon.xml` |
| 短句池 | 7 个数组 51 条，四语言，按时段挑 | `splash/SplashLinePicker.kt` |

**关键约束（不能碰）**：放行条件绝不能改回「等自有开屏首帧回调」。`docs/handoff/C-splash-hang.md` 记着死锁根因 —— 系统开屏靠 `OnPreDrawListener` 返回 false 拦绘制，自有开屏首帧回调要等绘制，互相等死。**只按时间放行。**

**图标资源的坑**：现有 `ic_mode_video/file/live/photo` 是 24dp **白色描边**（`strokeColor #FFFFFFFF`），直接放在浅底 `#FFFDF1F3` 上等于隐形。必须 `ColorFilter.tint(splash_foreground)` 着色后才能用。

## 2. 目标时间轴（总 2400ms）

| 相位 | 区间 (ms) | 画面 |
| --- | --- | --- |
| P0 系统开屏 | 0–300 | 系统画的 `ic_splash_icon`，底色 `splash_background`，不动 |
| P1 交接 | 300–480 | 系统图标 alpha 1→0（180ms）退场；自有开屏同底色同图标顶上来，无跳色 |
| P2 四图标聚开 | 480–1060 | 四枚模式图标（录像/文件/直播/图片）自中心向外弹到四个方位：每枚 200ms，依次延迟 110ms，scale 0.60→1.00 + alpha 0→1 + 轻微 overshoot |
| P3 收拢 | 1060–1480 | 四枚向中心汇聚并缩到 0（420ms）；短句淡入（220ms，自下 8dp 上移） |
| P4 字标揭幕 | 1480–2060 | `saki-PocketKit` 从左到右 clip 擦出（480ms），短句留在下方 |
| P5 淡出 | 2060–2400 | 整页 alpha 1→0（340ms）；**2280ms 触发 `onFinish`**，主界面提前 120ms 就位，避免黑帧 |

三条硬指标：
1. 全程**只有一个动画时钟**，不用 `delay` 串联（掉帧会累积错位）。
2. 每个相位的值都是**纯函数** `f(elapsedMs)`，可 JVM 单测，不靠真机。
3. `TOTAL_MS` 与 `SPLASH_KEEP_MS` 的关系保持 `300 < 2400`，交接余量充足。

## 3. 代码结构（三个文件，职责单一）

### 新建 `app/src/main/java/com/saki/videocut/splash/SplashTimeline.kt`
纯 Kotlin，无 Compose 依赖，全部纯函数：

```kotlin
object SplashTimeline {
    const val TOTAL_MS = 2400L
    const val SYSTEM_HANDOFF_MS = 300L
    const val FINISH_AT_MS = 2280L
    const val FADE_OUT_MS = 340L
    fun phaseAt(elapsedMs: Long): SplashPhase
    fun iconScale(elapsedMs: Long, index: Int): Float
    fun iconAlpha(elapsedMs: Long, index: Int): Float
    fun convergeT(elapsedMs: Long): Float   // 0..1
    fun wordmarkT(elapsedMs: Long): Float   // 0..1，clip 宽度
    fun pageAlpha(elapsedMs: Long): Float
}
enum class SplashPhase { SYSTEM, GATHER, CONVERGE, WORDMARK, FADE_OUT, DONE }
```

### 改 `splash/SplashGate.kt`
- `SplashPage()` 拆成 `SplashStage(elapsedMs: Long, line: String)`，所有视觉由 `SplashTimeline` 的返回值驱动。
- 时钟：`LaunchedEffect(Unit) { val start = withFrameNanos { it }; while (true) { val ms = (withFrameNanos { it } - start) / 1_000_000; if (ms >= FINISH_AT_MS) break; elapsed = ms } }`。
- 保留 `visible` 状态、`animationsDisabled` 短路、首帧诊断回调，行为不变。
- `DURATION_MS` 由 720 改成 `SplashTimeline.TOTAL_MS`，旧的 720 常量删掉。

### 改 `MainActivity.kt`
- 加 `splashScreen.setOnExitAnimationListener { provider -> provider.view.animate().alpha(0f).setDuration(180L).withEndAction { provider.remove() }.start() }`。
- `setKeepOnScreenCondition` 一行都不动。
- `SPLASH_KEEP_MS` 保持 300L，注释补一句「必须远小于 TOTAL_MS」。

### 新建 `app/src/test/java/com/saki/videocut/splash/SplashTimelineTest.kt`
覆盖边界：0 / 299 / 300 / 479 / 480 / 1060 / 1480 / 2060 / 2280 / 2400 / 2401，断言相邻相位单调、每个值域在 0..1、`phaseAt(2401)` 返回 `DONE`。

## 4. 异常路径

| 场景 | 处理 |
| --- | --- |
| 系统关掉动画 | `animationsDisabled()` 为真 → 直接 `onFinish()`，不进时间轴 |
| 设置里关掉开屏 | `showSplash = false` → `SplashGate` 直接渲染 content，不进时间轴 |
| 配置变更 / 返回后台再回来 | `showSplash` 只在冷启动算一次，重建不重播 |
| 非冷启动（`ACTION_SEND` / `ACTION_VIEW` 带 intent） | 沿用现有判断，跳过 |
| 低端机丢帧 | 时钟用真实帧时间戳而非累加，落后就跳到正确相位，不会「慢放」 |

## 5. 风险

1. **2.4s 每次冷启动都要等**，用户可能烦。建议设置里给三档（完整 2.4s / 精简 1.2s / 关闭），默认值要你定。
2. **API 24–30 的 `setOnExitAnimationListener`** 是 core-splashscreen 兼容实现，不是框架原生，个别机型可能残留系统图标一瞬。本机无 adb，只能静态判断 + CI 编译，需一台低版本真机验一次。
3. **P4 字标揭幕**要中文字体度量正确，`clipRect` 擦出不会改排版，比打字机安全。

## 6. 需要你拍板 4 件事

1. **总时长**：固定 2.4s？还是做三档设置、默认哪一档？（我倾向：做三档，默认「完整 2.4s」，设置里能改成精简/关闭）
2. **四枚图标**：复用现有 `ic_mode_*` 白色描边 + 着色成前景色，还是照封面（磁带/文件夹/电视/照片）新画四张彩色 vector？（复用省事但视觉普通，新画贴合封面但要加 4 个 drawable + 夜间适配）
3. **字标**：`saki-PocketKit` 用从左到右 clip 擦出（推荐），还是打字机逐字出现？
4. **短句**：保留并放在 P3 收拢时淡入（推荐），还是删掉只留字标？
