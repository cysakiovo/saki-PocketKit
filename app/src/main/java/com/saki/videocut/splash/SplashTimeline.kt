package com.saki.videocut.splash

/**
 * K1：开屏动画时间轴（v1.9.0）。
 *
 * 全流程只由一个时钟驱动：调用方把真实帧时间换算成「已过毫秒」传进来，
 * 这里的所有函数都是纯函数 [0, TOTAL_MS] -> 进度值，便于 JVM 单测，
 * 不依赖 Compose、不依赖 Android、不做任何 IO。
 *
 * 叙事顺序（对应封面那只装四件工具的袋子）：
 *   1. 四件工具从左往右依次以扇形亮起；
 *   2. 袋子浮现；
 *   3. 四件工具依次落进袋子；
 *   4. 袋子正面以书写方式出现 Saki 字标；
 *   5. 整页淡出。
 * 开屏短句从第 1 步开始就在袋子下方常驻，跟着整页一起淡出。
 */
internal object SplashTimeline {

    /** 动画总长。v1.9.0 原为 2.8s；2026-12-09 用户反馈冷启动加上系统开屏太长，去掉 300ms 空档并压缩到 1.96s；同日又要求「写完之后停一下让人看清短句」，加 700ms 尾帧停留，见 DECISIONS.md D-53。 */
    const val TOTAL_MS = 2660L

    /** 系统开屏按时间放行的时长：只做最短覆盖，第一帧仍由系统自己等到能画才放行。 */
    const val SYSTEM_HANDOFF_MS = 90L

    /** 到这一刻就通知 Activity 进主界面，比 [TOTAL_MS] 早 120ms，避免末尾黑帧。 */
    const val FINISH_AT_MS = 2630L

    /** 工具件数：录像 / 文件 / 直播 / 图片。 */
    const val TOOL_COUNT = 4

    // 第 1 步：四件工具依次淡入
    internal const val TOOLS_START_MS = 0L
    internal const val TOOL_STAGGER_MS = 130L
    internal const val TOOL_FADE_MS = 200L

    // 第 2 步：袋子浮现
    internal const val POCKET_START_MS = 590L
    internal const val POCKET_MS = 240L

    // 第 3 步：四件工具依次落袋
    internal const val DROP_START_MS = 830L
    internal const val DROP_STAGGER_MS = 100L
    internal const val DROP_MS = 175L

    // 第 4 步：Saki 字标书写
    internal const val WRITE_START_MS = 1305L
    internal const val WRITE_MS = 490L

    // 第 5 步：整页淡出
    // 注意：淡出必须在 FINISH_AT_MS 之前走完，否则摘掉开屏那一下会看到半透明跳变
    // 写完字之后先停一停：用户要求尾帧停留 0.5~1s，好把口袋下方那行短句看清（2026-12-09）
    internal const val HOLD_MS = 700L

    // 整页淡出
    internal const val FADE_START_MS = 1795L + HOLD_MS
    internal const val FADE_MS = 135L

    // 短句气质
    internal const val GREETING_START_MS = 40L
    internal const val GREETING_MS = 240L

    /**
     * 第 [index] 件工具在扇形里亮起的进度，0 = 还没出现，1 = 完全就位。
     * index 从 0 开始，按「从左往右」的顺序依次启动，所以左边的先亮。
     */
    fun toolIn(elapsedMs: Long, index: Int): Float {
        val start = TOOLS_START_MS + index * TOOL_STAGGER_MS
        return easeOutCubic(progress(elapsedMs - start, TOOL_FADE_MS))
    }

    /**
     * 第 [index] 件工具落袋的进度，0 = 还在扇形位置，1 = 已经进袋子（此时应完全透明）。
     * 用二次加速模拟自由落体。
     */
    fun toolDrop(elapsedMs: Long, index: Int): Float {
        val start = DROP_START_MS + index * DROP_STAGGER_MS
        val t = progress(elapsedMs - start, DROP_MS)
        return t * t
    }

    /** 这件工具此刻是否还在画面里（落袋完成后就不画了，省一次绘制）。 */
    fun toolVisible(elapsedMs: Long, index: Int): Boolean =
        elapsedMs >= TOOLS_START_MS + index * TOOL_STAGGER_MS &&
            toolDrop(elapsedMs, index) < 1f

    /** 袋子浮现进度：0 = 在下方 24dp 且透明，1 = 就位。 */
    fun pocketIn(elapsedMs: Long): Float =
        easeOutCubic(progress(elapsedMs - POCKET_START_MS, POCKET_MS))

    /** 袋子浮现时的垂直位移比例，配合 [pocketIn] 用。 */
    fun pocketOffset(t: Float): Float = (1f - t) * 24f

    /** Saki 字标书写进度，0 = 一笔没写，1 = 四笔写完。 */
    fun writeT(elapsedMs: Long): Float =
        easeInOutQuad(progress(elapsedMs - WRITE_START_MS, WRITE_MS))

    /** 整页不透明度。 */
    fun pageAlpha(elapsedMs: Long): Float {
        val t = progress(elapsedMs - FADE_START_MS, FADE_MS)
        return 1f - t
    }

    /** 开屏短句的不透明度；它比工具晚一点点出现，一直留到整页淡出。 */
    fun greetingAlpha(elapsedMs: Long): Float =
        easeOutCubic(progress(elapsedMs - GREETING_START_MS, GREETING_MS)) * pageAlpha(elapsedMs)

    /** 是否已经跑完，调用方据此收动画。 */
    fun isDone(elapsedMs: Long): Boolean = elapsedMs >= FINISH_AT_MS

    /** 把 (elapsed - start) / duration 夹到 [0, 1]。 */
    private fun progress(elapsedMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L) return 1f
        val raw = elapsedMs / durationMs.toFloat()
        return raw.coerceIn(0f, 1f)
    }

    private fun easeOutCubic(t: Float): Float {
        val inv = 1f - t
        return 1f - inv * inv * inv
    }

    private fun easeInOutQuad(t: Float): Float =
        if (t < 0.5f) 2f * t * t else 1f - 2f * (1f - t) * (1f - t)
}
