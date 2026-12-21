package com.saki.videocut.splash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 开屏时间轴的纯函数测试（2.1.1 新字标开屏）。
 *
 * 只验证必须成立的事：
 * 1. 字标三段从左到右依次上浮淡入，下划线 / 副标 / 短句按顺序出现；
 * 2. 每个曲线在自己的起点之前是 0、终点之后是 1，不提前也不拖尾；
 * 3. 所有曲线在整段时间内落在 [0,1] 且方向正确（进度只增，整页只减）；
 * 4. 收尾：淡出开始前内容全部到位，到 FINISH_AT_MS 整页必须完全透明。
 *
 * 探针时刻全部由 [SplashTimeline] 的 internal 常量推导，改时长不用改测试。
 */
class SplashTimelineTest {

    private val eps = 1e-4f

    private fun assertNearly(expected: Float, actual: Float, message: String) {
        assertEquals(message, expected, actual, eps)
    }

    /** 0ms：只有白底，所有内容不可见、尚未位移。 */
    @Test
    fun atZeroOnlyBackground() {
        assertNearly(1f, SplashTimeline.pageAlpha(0), "起步整页必须不透明")
        for (index in 0 until SplashTimeline.WORDMARK_COUNT) {
            assertNearly(0f, SplashTimeline.wordmarkT(0, index), "第 " + index + " 段字标还没开始")
            assertNearly(
                SplashTimeline.WORDMARK_RISE_DP,
                SplashTimeline.wordmarkRiseDp(0, index),
                "第 " + index + " 段字标应在起点下方"
            )
        }
        assertNearly(0f, SplashTimeline.underlineT(0), "下划线还没开始")
        assertNearly(0f, SplashTimeline.taglineT(0), "副标还没开始")
        assertNearly(0f, SplashTimeline.greetingT(0), "短句还没开始")
    }

    /** 字标三段必须按 saki- -> Pocket -> Kit 依次启动，不能同时出现。 */
    @Test
    fun wordmarkAppearsLeftToRight() {
        val start = SplashTimeline.WORDMARK_START_MS
        val stagger = SplashTimeline.WORDMARK_STAGGER_MS

        assertNearly(0f, SplashTimeline.wordmarkT(start, 0), "到点才开始")
        assertTrue(SplashTimeline.wordmarkT(start + 1, 0) > 0f)
        assertNearly(0f, SplashTimeline.wordmarkT(start + stagger / 2, 1), "第二段不能和第一段同时")

        val secondStart = start + stagger
        assertTrue(SplashTimeline.wordmarkT(secondStart + 1, 1) > 0f)
        assertNearly(0f, SplashTimeline.wordmarkT(secondStart + stagger / 2, 2), "第三段最晚")

        val thirdStart = start + 2 * stagger
        assertTrue(SplashTimeline.wordmarkT(thirdStart + 1, 2) > 0f)
        assertTrue(
            "前两段应比第三段先亮",
            SplashTimeline.wordmarkT(thirdStart, 0) > SplashTimeline.wordmarkT(thirdStart, 2)
        )

        val allDone = thirdStart + SplashTimeline.WORDMARK_MS
        for (index in 0 until SplashTimeline.WORDMARK_COUNT) {
            assertNearly(1f, SplashTimeline.wordmarkT(allDone, index), "第 " + index + " 段到点必须满亮")
            assertNearly(0f, SplashTimeline.wordmarkRiseDp(allDone, index), "就位后位移为 0")
        }
        assertNearly(SplashTimeline.WORDMARK_RISE_DP, SplashTimeline.wordmarkRiseDp(start, 0), "起点位移 12dp")
    }

    /** 三色下划线在起点前是 0、到点后满宽，并允许从中间向两侧展开。 */
    @Test
    fun underlineExpandsBetweenItsBounds() {
        val s = SplashTimeline.UNDERLINE_START_MS
        val e = s + SplashTimeline.UNDERLINE_MS
        assertNearly(0f, SplashTimeline.underlineT(s - 1), "到点前必须是 0")
        assertNearly(0f, SplashTimeline.underlineT(s), "到点从 0 开始")
        assertTrue(SplashTimeline.underlineT(s + 1) > 0f)
        assertTrue(SplashTimeline.underlineT(s + SplashTimeline.UNDERLINE_MS / 2) > 0.5f)
        assertNearly(1f, SplashTimeline.underlineT(e), "到点必须满宽")
    }

    /** 副标与随机短句按顺序出现，各自在自己的窗口内从 0 到 1。 */
    @Test
    fun taglineAndGreetingAppearInOrder() {
        assertTrue(SplashTimeline.UNDERLINE_START_MS < SplashTimeline.TAGLINE_START_MS)
        assertTrue(SplashTimeline.TAGLINE_START_MS < SplashTimeline.GREETING_START_MS)
        assertTrue(
            "字标第三段启动后下划线才开始",
            SplashTimeline.WORDMARK_START_MS + 2 * SplashTimeline.WORDMARK_STAGGER_MS <=
                SplashTimeline.UNDERLINE_START_MS
        )

        val ts = SplashTimeline.TAGLINE_START_MS
        assertNearly(0f, SplashTimeline.taglineT(ts - 1), "副标到点前必须是 0")
        assertNearly(0f, SplashTimeline.taglineT(ts), "副标到点从 0 开始")
        assertTrue(SplashTimeline.taglineT(ts + 1) > 0f)
        assertNearly(1f, SplashTimeline.taglineT(ts + SplashTimeline.TAGLINE_MS), "副标到点满亮")
        assertNearly(SplashTimeline.TAGLINE_RISE_DP, SplashTimeline.taglineRiseDp(ts), "副标起点位移 6dp")
        assertNearly(0f, SplashTimeline.taglineRiseDp(ts + SplashTimeline.TAGLINE_MS), "副标就位后位移 0")

        val gs = SplashTimeline.GREETING_START_MS
        assertNearly(0f, SplashTimeline.greetingT(gs - 1), "短句到点前必须是 0")
        assertNearly(0f, SplashTimeline.greetingT(gs), "短句到点从 0 开始")
        assertTrue(SplashTimeline.greetingT(gs + 1) > 0f)
        assertNearly(1f, SplashTimeline.greetingT(gs + SplashTimeline.GREETING_MS), "短句到点满亮")
        assertNearly(SplashTimeline.GREETING_RISE_DP, SplashTimeline.greetingRiseDp(gs), "短句起点位移 8dp")
        assertNearly(0f, SplashTimeline.greetingRiseDp(gs + SplashTimeline.GREETING_MS), "短句就位后位移 0")
    }

    /** 淡出开始前所有内容都必须到位，且短句完成后还要停留 HOLD_MS。 */
    @Test
    fun everythingIsVisibleBeforeFading() {
        assertEquals(
            "淡出起点 = 短句完成 + 停留",
            SplashTimeline.GREETING_START_MS + SplashTimeline.GREETING_MS + SplashTimeline.HOLD_MS,
            SplashTimeline.FADE_START_MS
        )
        for (index in 0 until SplashTimeline.WORDMARK_COUNT) {
            assertNearly(1f, SplashTimeline.wordmarkT(SplashTimeline.FADE_START_MS, index), "淡出前字标必须满亮")
        }
        assertNearly(1f, SplashTimeline.underlineT(SplashTimeline.FADE_START_MS), "淡出前下划线必须满宽")
        assertNearly(1f, SplashTimeline.taglineT(SplashTimeline.FADE_START_MS), "淡出前副标必须满亮")
        assertNearly(1f, SplashTimeline.greetingT(SplashTimeline.FADE_START_MS), "淡出前短句必须满亮")
        assertNearly(1f, SplashTimeline.pageAlpha(SplashTimeline.FADE_START_MS), "淡出开始前整页仍不透明")
    }

    /** 到收尾时刻整页必须已经透明。 */
    @Test
    fun pageFullyTransparentAtFinish() {
        assertNearly(1f, SplashTimeline.pageAlpha(SplashTimeline.FADE_START_MS), "淡出开始前是 1")
        assertNearly(0f, SplashTimeline.pageAlpha(SplashTimeline.FINISH_AT_MS), "进主界面前必须全透明")
        assertTrue(
            "淡出必须整体收在 FINISH_AT_MS 之前",
            SplashTimeline.FADE_START_MS + SplashTimeline.FADE_MS <= SplashTimeline.FINISH_AT_MS
        )
        assertTrue(SplashTimeline.FINISH_AT_MS <= SplashTimeline.TOTAL_MS)
        // 2.1.2 慢放后仍要控制在 2.7s 内，不能拖慢冷启动
        assertTrue("慢放后总时长应控制在 2.7s 内", SplashTimeline.TOTAL_MS <= 2700L)
    }

    /** 只有到收尾时刻才判定结束。 */
    @Test
    fun doneOnlyAtFinish() {
        assertFalse(SplashTimeline.isDone(SplashTimeline.FINISH_AT_MS - 1))
        assertTrue(SplashTimeline.isDone(SplashTimeline.FINISH_AT_MS))
        assertTrue(SplashTimeline.isDone(SplashTimeline.TOTAL_MS))
    }

    /** 非法分段下标不能越界。 */
    @Test
    fun invalidWordmarkIndexIsSafe() {
        assertNearly(0f, SplashTimeline.wordmarkT(300, -1), "负下标按 0 处理")
        assertNearly(0f, SplashTimeline.wordmarkT(300, SplashTimeline.WORDMARK_COUNT), "越界下标按 0 处理")
        assertNearly(SplashTimeline.WORDMARK_RISE_DP, SplashTimeline.wordmarkRiseDp(300, -1), "越界位移保持起点值")
    }

    /** 每个曲线在整段时间里都必须落在 [0,1] 且方向正确，不允许跳变或倒退。 */
    @Test
    fun everyCurveIsBoundedAndMonotonic() {
        var lastPage = 1f
        var lastUnderline = 0f
        var lastTagline = 0f
        var lastGreeting = 0f
        val lastWordmark = FloatArray(SplashTimeline.WORDMARK_COUNT)
        val lastRise = FloatArray(SplashTimeline.WORDMARK_COUNT) { SplashTimeline.WORDMARK_RISE_DP }
        var time = 0L
        while (time <= SplashTimeline.TOTAL_MS) {
            val page = SplashTimeline.pageAlpha(time)
            val underline = SplashTimeline.underlineT(time)
            val tagline = SplashTimeline.taglineT(time)
            val greeting = SplashTimeline.greetingT(time)
            assertTrue("pageAlpha 越界@$time", page in 0f..1f)
            assertTrue("underlineT 越界@$time", underline in 0f..1f)
            assertTrue("taglineT 越界@$time", tagline in 0f..1f)
            assertTrue("greetingT 越界@$time", greeting in 0f..1f)
            assertTrue("pageAlpha 倒退@$time", page <= lastPage + eps)
            assertTrue("underlineT 倒退@$time", underline >= lastUnderline - eps)
            assertTrue("taglineT 倒退@$time", tagline >= lastTagline - eps)
            assertTrue("greetingT 倒退@$time", greeting >= lastGreeting - eps)
            lastPage = page
            lastUnderline = underline
            lastTagline = tagline
            lastGreeting = greeting
            for (index in 0 until SplashTimeline.WORDMARK_COUNT) {
                val wm = SplashTimeline.wordmarkT(time, index)
                val rise = SplashTimeline.wordmarkRiseDp(time, index)
                assertTrue("wordmarkT 越界@$time", wm in 0f..1f)
                assertTrue("wordmarkT 倒退@$time", wm >= lastWordmark[index] - eps)
                assertTrue(
                    "wordmarkRiseDp 越界@$time",
                    rise >= -eps && rise <= SplashTimeline.WORDMARK_RISE_DP + eps
                )
                assertTrue("wordmarkRiseDp 不应该越来越大@$time", rise <= lastRise[index] + eps)
                lastWordmark[index] = wm
                lastRise[index] = rise
            }
            time += 10L
        }
    }
}
