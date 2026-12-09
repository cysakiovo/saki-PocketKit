# C · 开屏卡死修复（H4 回归）

## 现象

475892b 的 debug 包在真机（Android 14，720x1612）上冷启动停在开屏页不动：粉色底 + 居中图标，
没有短句文字，状态栏时间不动。等多久都不进主界面。

## 根因

`MainActivity.onCreate` 里：

```kotlin
splashScreen.setKeepOnScreenCondition { showSplash && !splashFirstFrameDrawn }
```

`splashFirstFrameDrawn` 由 `SplashGate` 里 `Modifier.drawWithContent` 的回调置位。

而 core-splashscreen（以及 Android 12+ 框架实现）保住系统开屏的方式，是在 window 上装一个
`ViewTreeObserver.OnPreDrawListener`，条件为真时返回 false **取消本次绘制**。也就是说：

- 系统开屏为了「等首帧」而拦住绘制；
- 自有开屏的首帧回调只有在绘制发生时才触发；
- 于是永远等不到 → 死锁，屏幕停在系统开屏。

这条通路无论 API 24 还是 31+ 都一样，所以不是机型差异，是设计错误。

## 修法

1. `MainActivity`：放行条件只保留时间项
   `showSplash && SystemClock.uptimeMillis() - splashKeepStartUptime < SPLASH_KEEP_MS`，
   `SPLASH_KEEP_MS = 300L`（必须小于 `SplashTiming.DURATION_MS = 720L`，自有开屏的短句才看得见）。
2. `splashFirstFrameDrawn` 保留但只做诊断，不再参与放行判断（注释写明原因，防止再被改回去）。
3. `SplashGate`：`LaunchedEffect` 里加一个兜底协程，`FIRST_FRAME_FALLBACK_MS = 260L` 后强制上报一次首帧
   （`AtomicBoolean` 保证不重复），避免别的机型上诊断值永远是 false。

## 时间线（修复后预期）

| 时刻 | 画面 |
| --- | --- |
| 0ms | 系统开屏（系统画的图标，底色 @color/splash_background） |
| ~20ms | Compose 开始组合，自有开屏页在下面准备好，720ms 计时开始 |
| 300ms | 系统开屏放行，露出自有开屏页（同底色同图标，无跳色） |
| ~740ms | 自有开屏撤掉，进主界面 |

## 没做的事

- 没在真机上验证（本机无设备、无 adb）。上面时间线是按代码推算的预期值。
- 没改 `SplashTiming.DURATION_MS`，也没碰 v1.9.0 的完整动画。

## 需要真机验证的点

1. 冷启动能进主界面（不同机型至少两台）。
2. 系统开屏切自有开屏时没有跳色 / 白闪。
3. 自有开屏页能看到那行短句（说明 300ms < 720ms 的余量够）。
4. 设置里关掉「显示开屏」后冷启动直接进主界面。
