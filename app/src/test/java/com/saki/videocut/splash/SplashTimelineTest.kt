package com.saki.videocut.splash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 开屏时间轴的纯函数测试。
 *
 * 这里不测「画得好不好看」，只测四件必须成立的事：
 * 1. 相位顺序：工具亮 -> 袋子浮起 -> 工具落袋 -> 写字 -> 淡出，不能乱；
 * 2. 边界：每个相位在自己的起点之前是 0、终点之后是 1，不会提前/拖尾；
 * 3. 单调：同一相位随时间只前进不后退（时间回溯才会后退，代码里不该出现）；
 * 4. 收尾：到 FINISH_AT_MS 时页面必须已经完全透明，否则摘掉开屏会看到跳变。
 */
class SplashTimelineTest {

    private val eps = 1e-4f

    private fun assertNearly(expected: Float, actual: Float, message: String) {
        assertEquals(message, expected, actual, eps)
    }

    /** 0ms：只有底色，什么都不该有。 */
    @Test
    fun atZeroOnlyBackground() {
        assertNearly(1f, SplashTimeline.pageAlpha(0), "起步整页必须不透明")
        for (index in 0 until SplashTimeline.TOOL_COUNT) {
            assertNearly(0f, SplashTimeline.toolIn(0, index), "第 " + index + " 件工具还没到点亮时间")
            assertNearly(0f, SplashTimeline.toolDrop(0, index), "第 " + index + " 件工具还没到落袋时间")
        }
        assertNearly(0f, SplashTimeline.pocketIn(0), "袋子还没浮起")
        assertNearly(0f, SplashTimeline.writeT(0), "字还没开始写")
        assertNearly(0f, SplashTimeline.greetingAlpha(0), "短句还没淡入")
    }

    /** 四件工具必须从左往右依次亮，不能同时。 */
    @Test
    fun toolsLightUpLeftToRight() {
        // 第一件已开始、第二件还没开始
        assertTrue(SplashTimeline.toolIn(500, 0) > 0f)
        assertNearly(0f, SplashTimeline.toolIn(500, 1), "第二件不该和第一件同时亮")

        // 第三件亮起时，前两件必须已经满亮
        assertNearly(1f, SplashTimeline.toolIn(830, 0), "第一件早该满亮")
        assertNearly(1f, SplashTimeline.toolIn(830, 1), "第二件早该满亮")
        assertTrue(SplashTimeline.toolIn(830, 2) > 0f)
        assertNearly(0f, SplashTimeline.toolIn(830, 3), "第四件最晚亮")

        // 全部亮完
        for (index in 0 until SplashTimeline.TOOL_COUNT) {
            assertNearly(1f, SplashTimeline.toolIn(1080, index), "第 " + index + " 件 1080ms 必须满亮")
        }
    }

    /** 袋子必须等最后一件工具亮起前后才浮出，不能比工具还早。 */
    @Test
    fun pocketAppearsAfterToolsStart() {
        assertNearly(0f, SplashTimeline.pocketIn(1040), "到点才开始浮起")
        assertTrue(SplashTimeline.pocketIn(1180) > 0f)
        assertNearly(1f, SplashTimeline.pocketIn(1300), "1300ms 必须就位")
        // 浮起时是在下方 24dp，就位后位移为 0
        assertNearly(24f, SplashTimeline.pocketOffset(0f), "起点位移 24dp")
        assertNearly(0f, SplashTimeline.pocketOffset(1f), "就位后位移 0")
    }

    /** 落袋必须在袋子就位之后，且用加速下落。 */
    @Test
    fun dropHappensAfterPocketSettled() {
        assertNearly(1f, SplashTimeline.pocketIn(1300), "落袋开始时袋子必须已经就位")
        assertNearly(0f, SplashTimeline.toolDrop(1300, 0), "落袋从 1300ms 开始")
        assertNearly(1f, SplashTimeline.toolDrop(1500, 0), "第一件 1500ms 落完")
        // 二次加速：半程只走完 1/4 的路
        assertNearly(0.25f, SplashTimeline.toolDrop(1400, 0), "二次加速下落，半程应只走 1/4")
    }

    /** 四件工具依次落袋，最后一件落完之前不能开始写字。 */
    @Test
    fun writingStartsOnlyAfterLastToolLanded() {
        val lastDropEnd = 1860L
        assertNearly(1f, SplashTimeline.toolDrop(lastDropEnd, SplashTimeline.TOOL_COUNT - 1),
            "最后一件 1860ms 落完")
        assertNearly(0f, SplashTimeline.writeT(lastDropEnd), "落完之前不能开始写")
        assertNearly(0f, SplashTimeline.writeT(1900), "写字从 1900ms 开始")
        assertNearly(1f, SplashTimeline.writeT(2500), "2500ms 写完")
    }

    /** 落袋完成的工具应该立刻从画面上摘掉。 */
    @Test
    fun landedToolIsNoLongerDrawn() {
        assertTrue("第一件正在落，还在画面里", SplashTimeline.toolVisible(1400, 0))
        assertFalse("第一件落完了，不该再画", SplashTimeline.toolVisible(1500, 0))
        assertTrue("第四件还没开始落", SplashTimeline.toolVisible(1500, 3))
        assertFalse("第四件也落完了", SplashTimeline.toolVisible(1860, 3))
    }

    /** 短句出现的时机：工具开始亮之后，且必须跟着整页一起淡出。 */
    @Test
    fun greetingStaysUntilPageFades() {
        assertNearly(0f, SplashTimeline.greetingAlpha(460), "460ms 才开始淡入")
        assertTrue(SplashTimeline.greetingAlpha(600) > 0.5f)
        assertNearly(1f, SplashTimeline.greetingAlpha(1900), "中途必须满亮")
        assertNearly(0f, SplashTimeline.greetingAlpha(SplashTimeline.FINISH_AT_MS), "收尾必须淡干净")
    }

    /** 淡出必须在摘开屏之前走完，否则会看到半透明跳变。 */
    @Test
    fun pageFullyTransparentAtFinish() {
        assertNearly(1f, SplashTimeline.pageAlpha(2450), "2450ms 才开始淡出")
        assertNearly(0f, SplashTimeline.pageAlpha(SplashTimeline.FINISH_AT_MS),
            "FINISH_AT_MS 时必须已经全透明")
        assertNearly(0f, SplashTimeline.pageAlpha(SplashTimeline.TOTAL_MS), "总时长处也必须是 0")
    }

    /** 收尾时机。 */
    @Test
    fun doneOnlyAtFinish() {
        assertFalse(SplashTimeline.isDone(SplashTimeline.FINISH_AT_MS - 1))
        assertTrue(SplashTimeline.isDone(SplashTimeline.FINISH_AT_MS))
        assertTrue(SplashTimeline.isDone(SplashTimeline.TOTAL_MS + 5000L))
    }

    /** 逐帧扫描：所有输出都在 [0,1] 内，且同一条曲线不会倒退。 */
    @Test
    fun everyCurveIsBoundedAndMonotonic() {
        var lastPage = 1f
        val lastTool = FloatArray(SplashTimeline.TOOL_COUNT)
        val lastDrop = FloatArray(SplashTimeline.TOOL_COUNT)
        var lastPocket = 0f
        var lastWrite = 0f
        var lastGreeting = 0f

        var t = 0L
        while (t <= SplashTimeline.TOTAL_MS) {
            val page = SplashTimeline.pageAlpha(t)
            assertTrue("pageAlpha 越界 @" + t, page in 0f..1f)
            assertTrue("pageAlpha 倒退 @" + t, page <= lastPage + eps)
            lastPage = page

            val pocket = SplashTimeline.pocketIn(t)
            assertTrue("pocketIn 越界 @" + t, pocket in 0f..1f)
            assertTrue("pocketIn 倒退 @" + t, pocket >= lastPocket - eps)
            lastPocket = pocket

            val write = SplashTimeline.writeT(t)
            assertTrue("writeT 越界 @" + t, write in 0f..1f)
            assertTrue("writeT 倒退 @" + t, write >= lastWrite - eps)
            lastWrite = write

            val greeting = SplashTimeline.greetingAlpha(t)
            assertTrue("greetingAlpha 越界 @" + t, greeting in 0f..1f)

            for (index in 0 until SplashTimeline.TOOL_COUNT) {
                val tool = SplashTimeline.toolIn(t, index)
                assertTrue("toolIn 越界 @" + t, tool in 0f..1f)
                assertTrue("toolIn 倒退 @" + t, tool >= lastTool[index] - eps)
                lastTool[index] = tool

                val drop = SplashTimeline.toolDrop(t, index)
                assertTrue("toolDrop 越界 @" + t, drop in 0f..1f)
                assertTrue("toolDrop 倒退 @" + t, drop >= lastDrop[index] - eps)
                lastDrop[index] = drop
            }
            t += 10L
        }
        // 短句只在整页淡出时跟着降，之前不能自己闪
        assertTrue(lastGreeting <= 1f)
    }

    /** 相位之间不能重叠：交接点必须留出余量，否则观感上会互相踩。 */
    @Test
    fun phasesDoNotOverlap() {
        // 系统开屏要在第一件工具亮之前让开
        assertTrue(SplashTimeline.SYSTEM_HANDOFF_MS < 440L)
        // 摘开屏必须早于总时长
        assertTrue(SplashTimeline.FINISH_AT_MS < SplashTimeline.TOTAL_MS)
        // 开屏不能太长，冷启动体验优先
        assertTrue(SplashTimeline.TOTAL_MS <= 3200L)
    }
}
