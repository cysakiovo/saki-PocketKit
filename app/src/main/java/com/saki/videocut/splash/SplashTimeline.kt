package com.saki.videocut.splash

/**
 * 2.1.1：开屏动画时间轴（新字标 saki-PocketKit）。
 * 2.1.2：按实测反馈把各段整体放慢约 30%（总长约 2.0s → 2.6s），相位顺序不变。
 *
 * 全流程只由一个时钟驱动：调用方把真实帧时间换算成「已过毫秒」传进来，
 * 这里的所有函数都是纯函数 [0, TOTAL_MS] -> 进度值，便于 JVM 单测，
 * 不依赖 Compose、不依赖 Android、不做任何 IO。
 *
 * 叙事顺序：
 *   1. 字标三块（saki- / Pocket / Kit）从左到右依次上浮淡入；
 *   2. 三色下划线从中间向两侧展开（珊瑚→黄→薄荷）；
 *   3. 新副标淡入；
 *   4. 随机开屏短句淡入；
 *   5. 停留 900ms 后整页淡出。
 * 页面底色与系统开屏共用 @color/splash_background 纯白。
 */
internal object SplashTimeline {

    /** 动画总长（约 2.6s；2.1.2 起整体放慢约 30%，仍短于 2.0.x 的 2.66s 阶段）。 */
    const val TOTAL_MS = 2620L

    /** 系统开屏按时间放行的时长（与旧版一致，不等待首帧）。 */
    const val SYSTEM_HANDOFF_MS = 90L

    /** 通知 Activity 进主界面的时刻，早于 TOTAL 留 40ms 余量避免末尾黑帧。 */
    const val FINISH_AT_MS = 2580L

    /** 字标分段数：saki- / Pocket / Kit，对应三张透明 PNG（ic_splash_wordmark_0..2）。 */
    const val WORDMARK_COUNT = 3

    // 第 1 步：字标三段依次上浮淡入
    internal const val WORDMARK_START_MS = 0L
    internal const val WORDMARK_STAGGER_MS = 160L
    internal const val WORDMARK_MS = 360L
    internal const val WORDMARK_RISE_DP = 12f

    // 第 2 步：三色下划线从中间展开
    internal const val UNDERLINE_START_MS = 560L
    internal const val UNDERLINE_MS = 420L

    // 第 3 步：新副标淡入
    internal const val TAGLINE_START_MS = 840L
    internal const val TAGLINE_MS = 340L
    internal const val TAGLINE_RISE_DP = 6f

    // 第 4 步：随机开屏短句淡入
    internal const val GREETING_START_MS = 1100L
    internal const val GREETING_MS = 360L
    internal const val GREETING_RISE_DP = 8f

    // 写完/放完后停留，让人看清短句（2.1.2 起从 700ms 放宽到 900ms）
    internal const val HOLD_MS = 900L

    // 第 5 步：整页淡出。淡出必须在 FINISH_AT_MS 之前走完，否则收尾会看到半透明跳变
    internal const val FADE_START_MS = GREETING_START_MS + GREETING_MS + HOLD_MS
    internal const val FADE_MS = 200L

    /** 第 [index] 段字标的上浮淡入进度（0..1）；非法下标返回 0。 */
    fun wordmarkT(elapsedMs: Long, index: Int): Float {
        if (index !in 0 until WORDMARK_COUNT) return 0f
        val start = WORDMARK_START_MS + index * WORDMARK_STAGGER_MS
        return easeOutCubic(progress(elapsedMs - start, WORDMARK_MS))
    }

    /** 第 [index] 段字标的上浮位移（dp）：起点 +[WORDMARK_RISE_DP]，就位后 0。 */
    fun wordmarkRiseDp(elapsedMs: Long, index: Int): Float =
        (1f - wordmarkT(elapsedMs, index)) * WORDMARK_RISE_DP

    /** 三色下划线的展开进度（0 = 无宽度，1 = 120dp 全宽）。 */
    fun underlineT(elapsedMs: Long): Float =
        easeOutCubic(progress(elapsedMs - UNDERLINE_START_MS, UNDERLINE_MS))

    /** 副标淡入进度。 */
    fun taglineT(elapsedMs: Long): Float =
        easeOutCubic(progress(elapsedMs - TAGLINE_START_MS, TAGLINE_MS))

    /** 副标的上移位移（dp）。 */
    fun taglineRiseDp(elapsedMs: Long): Float =
        (1f - taglineT(elapsedMs)) * TAGLINE_RISE_DP

    /** 随机短句淡入进度。 */
    fun greetingT(elapsedMs: Long): Float =
        easeOutCubic(progress(elapsedMs - GREETING_START_MS, GREETING_MS))

    /** 随机短句的上移位移（dp）。 */
    fun greetingRiseDp(elapsedMs: Long): Float =
        (1f - greetingT(elapsedMs)) * GREETING_RISE_DP

    /** 整页不透明度：淡出开始前为 1，到 FINISH_AT_MS 时为 0。 */
    fun pageAlpha(elapsedMs: Long): Float =
        1f - progress(elapsedMs - FADE_START_MS, FADE_MS)

    /** 是否已经跑完，调用方据此收动画。 */
    fun isDone(elapsedMs: Long): Boolean = elapsedMs >= FINISH_AT_MS

    /** 把 elapsed / duration 夹到 [0, 1]；起点之前为 0，终点之后为 1。 */
    private fun progress(elapsedMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L) return 1f
        return (elapsedMs / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    private fun easeOutCubic(t: Float): Float {
        val inv = 1f - t
        return 1f - inv * inv * inv
    }
}
