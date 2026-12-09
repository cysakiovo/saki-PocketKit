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
 * 3. 单调：同一相位随时间只前进不后退；
 * 4. 收尾：到 [SplashTimeline.FINISH_AT_MS] 时页面必须已经完全透明，否则摘掉开屏会看到跳变。
 *
 * 探针时刻全部由 [SplashTimeline] 的 internal 常量推导，改相位时长不用改测试。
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
        val secondStart = SplashTimeline.TOOLS_START_MS + SplashTimeline.TOOL_STAGGER_MS
        val midFirst = SplashTimeline.TOOLS_START_MS + SplashTimeline.TOOL_STAGGER_MS / 2
        assertTrue(SplashTimeline.toolIn(midFirst, 0) > 0f)
        assertNearly(0f, SplashTimeline.toolIn(midFirst, 1), "第二件不该和第一件同时亮")

        val thirdStart = SplashTimeline.TOOLS_START_MS + 2 * SplashTimeline.TOOL_STAGGER_MS
        assertTrue(SplashTimeline.toolIn(thirdStart + 1, 2) > 0f)
        assertNearly(0f, SplashTimeline.toolIn(thirdStart, 3), "第四件最晚亮")
        assertTrue(secondStart > SplashTimeline.TOOLS_START_MS)

        // 前两件满亮：用「第三件刚亮」的时刻，此时第二件刚好走完自己的淡入
        val thirdLit = SplashTimeline.TOOLS_START_MS + 3 * SplashTimeline.TOOL_STAGGER_MS
        assertNearly(1f, SplashTimeline.toolIn(thirdLit, 0), "第一件早该满亮")
        assertNearly(1f, SplashTimeline.toolIn(thirdLit, 1), "第二件早该满亮")

        // 全部亮完
        val allLit = SplashTimeline.TOOLS_START_MS +
            3 * SplashTimeline.TOOL_STAGGER_MS + SplashTimeline.TOOL_FADE_MS
        for (index in 0 until SplashTimeline.TOOL_COUNT) {
            assertNearly(1f, SplashTimeline.toolIn(allLit, index), "第 " + index + " 件到点必须满亮")
        }
    }

    /** 袋子必须等最后一件工具亮起前后才浮出，不能比工具还早。 */
    @Test
    fun pocketAppearsAfterToolsStart() {
        val pocketStart = SplashTimeline.POCKET_START_MS
        assertNearly(0f, SplashTimeline.pocketIn(pocketStart), "到点才开始浮起")
        assertTrue(SplashTimeline.pocketIn(pocketStart + SplashTimeline.POCKET_MS / 2) > 0f)
        assertNearly(
            1f,
            SplashTimeline.pocketIn(pocketStart + SplashTimeline.POCKET_MS),
            "袋子必须就位"
        )
        // 浮起时是在下方 24dp，就位后位移为 0
        assertNearly(24f, SplashTimeline.pocketOffset(0f), "起点位移 24dp")
        assertNearly(0f, SplashTimeline.pocketOffset(1f), "就位后位移 0")
    }

    /** 落袋必须在袋子就位之后，且用加速下落。 */
    @Test
    fun dropHappensAfterPocketSettled() {
        val dropStart = SplashTimeline.DROP_START_MS
        assertNearly(
            1f,
            SplashTimeline.pocketIn(dropStart),
            "落袋开始时袋子必须已经就位"
        )
        assertNearly(0f, SplashTimeline.toolDrop(dropStart, 0), "落袋从起点准时开始")
        assertNearly(
            1f,
            SplashTimeline.toolDrop(dropStart + SplashTimeline.DROP_MS, 0),
            "第一件落完"
        )
        // 二次加速：半程只走完 1/4 的路
        val half = SplashTimeline.toolDrop(dropStart + SplashTimeline.DROP_MS / 2, 0)
        assertTrue("二次加速下落，半程应明显落后于一半，实际 " + half, half < 0.35f)
        assertTrue("半程也不能几乎没动，实际 " + half, half > 0.15f)
    }

    /** 四件工具依次落袋，最后一件落完之前不能开始写字。 */
    @Test
    fun writingStartsOnlyAfterLastToolLanded() {
        val lastDropEnd = SplashTimeline.DROP_START_MS +
            (SplashTimeline.TOOL_COUNT - 1) * SplashTimeline.DROP_STAGGER_MS +
            SplashTimeline.DROP_MS
        assertNearly(
            1f,
            SplashTimeline.toolDrop(lastDropEnd, SplashTimeline.TOOL_COUNT - 1),
            "最后一件必须落完"
        )
        assertNearly(0f, SplashTimeline.writeT(lastDropEnd), "落完之前不能开始写字")
        assertTrue(SplashTimeline.writeT(lastDropEnd + 1) > 0f)
        assertNearly(
            1f,
            SplashTimeline.writeT(SplashTimeline.WRITE_START_MS + SplashTimeline.WRITE_MS),
            "写完必须是 1"
        )
    }

    /** 落袋完成后不再绘制这件工具，避免和袋子里的东西重影。 */
    @Test
    fun landedToolIsNoLongerDrawn() {
        for (index in 0 until SplashTimeline.TOOL_COUNT) {
            val start = SplashTimeline.TOOLS_START_MS + index * SplashTimeline.TOOL_STAGGER_MS
            assertTrue(
                "第 " + index + " 件刚亮起时必须在画面里",
                SplashTimeline.toolVisible(start + 1, index)
            )
            val landed = SplashTimeline.DROP_START_MS +
                index * SplashTimeline.DROP_STAGGER_MS + SplashTimeline.DROP_MS
            assertFalse(
                "第 " + index + " 件落完之后不该再画",
                SplashTimeline.toolVisible(landed, index)
            )
        }
    }

    /** 短句一旦淡入就一直常驻，直到整页开始淡出。 */
    @Test
    fun greetingStaysUntilPageFades() {
        assertNearly(
            1f,
            SplashTimeline.greetingAlpha(SplashTimeline.GREETING_START_MS + SplashTimeline.GREETING_MS),
            "短句淡入完成后是 1"
        )
        assertNearly(
            1f,
            SplashTimeline.greetingAlpha(SplashTimeline.FADE_START_MS),
            "整页淡出之前短句不该先消失"
        )
        assertNearly(
            0f,
            SplashTimeline.greetingAlpha(SplashTimeline.FINISH_AT_MS),
            "整页透明时短句也必须一起透明"
        )
    }

    /** 到收尾时刻整页必须已经透明。 */
    @Test
    fun pageFullyTransparentAtFinish() {
        assertNearly(1f, SplashTimeline.pageAlpha(SplashTimeline.FADE_START_MS), "淡出开始前是 1")
        assertNearly(0f, SplashTimeline.pageAlpha(SplashTimeline.FINISH_AT_MS), "通知进主界面时必须全透明")
        assertTrue(
            "淡出必须整体收在 FINISH_AT_MS 之前",
            SplashTimeline.FADE_START_MS + SplashTimeline.FADE_MS <= SplashTimeline.FINISH_AT_MS
        )
        assertTrue(SplashTimeline.FINISH_AT_MS <= SplashTimeline.TOTAL_MS)
    }

    /** 只有到收尾时刻才判定结束。 */
    @Test
    fun doneOnlyAtFinish() {
        assertFalse(SplashTimeline.isDone(SplashTimeline.FINISH_AT_MS - 1))
        assertTrue(SplashTimeline.isDone(SplashTimeline.FINISH_AT_MS))
        assertTrue(SplashTimeline.isDone(SplashTimeline.TOTAL_MS))
    }

    /** 每个曲线在整段时间里都必须落在 [0,1] 且只前进不后退。 */
    @Test
    fun everyCurveIsBoundedAndMonotonic() {
        var lastPage = 1f
        var lastPocket = 0f
        var lastWrite = 0f
        var lastGreeting = 0f
        val lastTools = FloatArray(SplashTimeline.TOOL_COUNT)
        val lastDrops = FloatArray(SplashTimeline.TOOL_COUNT)
        var time = 0L
        while (time <= SplashTimeline.TOTAL_MS) {
            val page = SplashTimeline.pageAlpha(time)
            val pocket = SplashTimeline.pocketIn(time)
            val write = SplashTimeline.writeT(time)
            val greeting = SplashTimeline.greetingAlpha(time)
            assertTrue("pageAlpha 越界@" + time, page in 0f..1f)
            assertTrue("pocketIn 越界@" + time, pocket in 0f..1f)
            assertTrue("writeT 越界@" + time, write in 0f..1f)
            assertTrue("greetingAlpha 越界@" + time, greeting in 0f..1f)
            assertTrue("pageAlpha 倒退@" + time, page <= lastPage + eps)
            assertTrue("pocketIn 倒退@" + time, pocket >= lastPocket - eps)
            assertTrue("writeT 倒退@" + time, write >= lastWrite - eps)
            if (time <= SplashTimeline.FADE_START_MS) {
                assertTrue("短句淡入阶段不许倒退@" + time, greeting >= lastGreeting - eps)
            } else {
                assertTrue("淡出阶段短句不许比上一帧更亮@" + time, greeting <= lastGreeting + eps)
            }
            lastPage = page
            lastPocket = pocket
            lastWrite = write
            lastGreeting = greeting
            for (index in 0 until SplashTimeline.TOOL_COUNT) {
                val tool = SplashTimeline.toolIn(time, index)
                val drop = SplashTimeline.toolDrop(time, index)
                assertTrue("toolIn 越界@" + time, tool in 0f..1f)
                assertTrue("toolDrop 越界@" + time, drop in 0f..1f)
                assertTrue("toolIn 倒退@" + time, tool >= lastTools[index] - eps)
                assertTrue("toolDrop 倒退@" + time, drop >= lastDrops[index] - eps)
                lastTools[index] = tool
                lastDrops[index] = drop
            }
            time += 10L
        }
    }

    /** 相位之间不许互相踩：前一步彻底结束，后一步才开始。 */
    @Test
    fun phasesDoNotOverlap() {
        val toolsDone = SplashTimeline.TOOLS_START_MS +
            (SplashTimeline.TOOL_COUNT - 1) * SplashTimeline.TOOL_STAGGER_MS +
            SplashTimeline.TOOL_FADE_MS
        assertTrue(
            "工具亮完才能起袋子",
            toolsDone <= SplashTimeline.POCKET_START_MS
        )
        assertTrue(
            "袋子就位才能落袋",
            SplashTimeline.POCKET_START_MS + SplashTimeline.POCKET_MS <= SplashTimeline.DROP_START_MS
        )
        val dropDone = SplashTimeline.DROP_START_MS +
            (SplashTimeline.TOOL_COUNT - 1) * SplashTimeline.DROP_STAGGER_MS +
            SplashTimeline.DROP_MS
        assertTrue("落完才能写字", dropDone <= SplashTimeline.WRITE_START_MS)
        assertTrue(
            "写完才能开始淡出",
            SplashTimeline.WRITE_START_MS + SplashTimeline.WRITE_MS <= SplashTimeline.FADE_START_MS
        )
    }
}
