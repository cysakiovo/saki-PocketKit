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

    /** 动画总长。计划原定 2.4s，因为多了一段「落袋」改成 2.8s，见 DECISIONS.md。 */
    const val TOTAL_MS = 2800L

    /** 系统开屏按时间放行的时长，必须远小于 [TOTAL_MS]。 */
    const val SYSTEM_HANDOFF_MS = 300L

    /** 到这一刻就通知 Activity 进主界面，比 [TOTAL_MS] 早 120ms，避免末尾黑帧。 */
    const val FINISH_AT_MS = 2680L

    /** 工具件数：录像 / 文件 / 直播 / 图片。 */
    const val TOOL_COUNT = 4

    // 第 1 步：四件工具依次淡入
    private const val TOOLS_START_MS = 440L
    private const val TOOL_STAGGER_MS = 140L
    private const val TOOL_FADE_MS = 220L

    // 第 2 步：袋子浮现
    private const val POCKET_START_MS = 1040L
    private const val POCKET_MS = 260L

    // 第 3 步：四件工具依次落袋
    private const val DROP_START_MS = 1300L
    private const val DROP_STAGGER_MS = 120L
    private const val DROP_MS = 200L

    // 第 4 步：Saki 字标书写
    private const val WRITE_START_MS = 1900L
    private const val WRITE_MS = 600L

    // 第 5 步：整页淡出
    // 注意：淡出必须在 FINISH_AT_MS 之前走完，否则摘掉开屏那一下会看到半透明跳变
    private const val FADE_START_MS = 2450L
    private const val FADE_MS = 230L

    // 短句气质
    private const val GREETING_START_MS = 460L
    private const val GREETING_MS = 260L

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
