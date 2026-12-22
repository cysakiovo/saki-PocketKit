package com.saki.videocut.filemode.download

import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 调度核心单测（纯 JVM，无 Android）：
 * - 并发上限 1..5 切换不抛异常、不取消运行中任务；
 * - 暂停/取消 5 轮后调度不归零（原 P0：常驻 worker 被 cancelAndJoin 误杀）；
 * - 排队中暂停后绝不启动；只取消目标任务自己的 Job；
 * - 暂停/恢复/取消/完成交错时不卡死、不重复并发跑同一任务。
 */
class DownloadSchedulerTest {

    /** 手动可控的任务启动器：返回未完成的 CompletableJob，由测试 complete()/cancel() 驱动 */
    private class ManualLauncher(limit: Int = 2) {
        val started = mutableListOf<String>()
        val jobs = mutableMapOf<String, CompletableJob>()
        val scheduler = DownloadScheduler(initialLimit = limit) { id ->
            started.add(id)
            Job().also { jobs[id] = it }
        }

        fun complete(id: String) {
            jobs.getValue(id).complete()
        }
    }

    @Test
    fun limitStartsOnlyUpToConfiguredConcurrency() {
        val h = ManualLauncher(limit = 2)
        (1..5).forEach { h.scheduler.submit("t$it") }
        assertEquals(2, h.scheduler.runningCount())
        assertEquals(3, h.scheduler.pendingCount())
        assertEquals(listOf("t1", "t2"), h.started)

        h.complete("t1")
        assertEquals(2, h.scheduler.runningCount())
        assertEquals(listOf("t1", "t2", "t3"), h.started)
        h.complete("t2")
        h.complete("t3")
        assertEquals(listOf("t1", "t2", "t3", "t4", "t5"), h.started)
        h.complete("t4")
        h.complete("t5")
        assertEquals(0, h.scheduler.runningCount())
        assertEquals(0, h.scheduler.pendingCount())
    }

    @Test
    fun repeatedPauseOrCancelDoesNotStallScheduler() {
        val h = ManualLauncher(limit = 2)
        (1..5).forEach { round ->
            val id = "task-$round"
            assertTrue(h.scheduler.submit(id))
            assertTrue("round $round 应启动", h.scheduler.isRunning(id))
            assertEquals(1, h.scheduler.runningCount())

            // 暂停/取消：只取消目标任务自己的 Job（原实现会把常驻 worker 一起 cancelAndJoin 掉）
            h.scheduler.cancel(id)
            assertFalse(h.scheduler.isRunning(id))
            assertEquals(0, h.scheduler.runningCount())
            assertEquals(id, h.started.last())
        }
        // 连续 5 次暂停/取消后，新任务仍能正常启动
        assertTrue(h.scheduler.submit("after"))
        assertTrue(h.scheduler.isRunning("after"))
        assertEquals("after", h.started.last())
        assertEquals(6, h.started.size)
    }

    @Test
    fun cancelOnlyCancelsItsOwnJob() {
        val h = ManualLauncher(limit = 2)
        h.scheduler.submit("a")
        h.scheduler.submit("b")
        h.scheduler.submit("c")
        assertEquals(listOf("a", "b"), h.started)

        val jobA = h.scheduler.jobOf("a")
        assertTrue(jobA != null)
        h.scheduler.cancel("a")

        assertTrue(jobA!!.isCancelled)
        assertTrue("取消 a 不能影响 b", h.scheduler.isRunning("b"))
        assertFalse(h.jobs.getValue("b").isCancelled)
        // a 的槽位回收后，排队中的 c 正常启动
        assertEquals(listOf("a", "b", "c"), h.started)
        assertEquals(2, h.scheduler.runningCount())
        assertFalse(h.scheduler.isPending("c"))
    }

    @Test
    fun pauseQueuedTaskNeverStarts() {
        val h = ManualLauncher(limit = 2)
        h.scheduler.submit("a")
        h.scheduler.submit("b")
        h.scheduler.submit("c")
        assertEquals(listOf("a", "b"), h.started)

        // 排队中暂停：直接从待跑队列移除
        h.scheduler.cancel("c")
        assertFalse(h.scheduler.isPending("c"))
        assertEquals(0, h.scheduler.pendingCount())

        h.complete("a")
        h.complete("b")
        assertFalse("排队中暂停的任务不能再被拉起", h.started.contains("c"))
        assertEquals(listOf("a", "b"), h.started)
        assertEquals(0, h.scheduler.runningCount())
        assertEquals(0, h.scheduler.pendingCount())
    }

    @Test
    fun concurrencySwitchingOneToFiveNeverThrowsOrCancelsRunning() {
        val h = ManualLauncher(limit = 1)
        (1..15).forEach { assertTrue(h.scheduler.submit("t$it")) }
        assertEquals(1, h.scheduler.runningCount())

        // 并发从 1 调到 5：只按空位补启动，不抛 Semaphore 越界异常
        for (limit in 2..5) {
            h.scheduler.setLimit(limit)
            assertEquals(limit, h.scheduler.limit())
            assertEquals(limit, h.scheduler.runningCount())
            assertTrue("调大并发不应取消运行中任务", h.jobs.values.none { it.isCancelled })
        }

        // 并发从 5 调回 1：不杀运行中任务（运行数暂时超过上限是允许的）
        for (limit in 4 downTo 1) {
            h.scheduler.setLimit(limit)
            assertEquals(limit, h.scheduler.limit())
            assertEquals(5, h.scheduler.runningCount())
            assertTrue("调小并发不应取消运行中任务", h.jobs.values.none { it.isCancelled })
        }

        // 越界值自动夹紧
        h.scheduler.setLimit(0)
        assertEquals(1, h.scheduler.limit())
        h.scheduler.setLimit(99)
        assertEquals(5, h.scheduler.limit())

        // 最初 5 个完成后，按上限 5 补跑后续任务；完成槽位时始终不超过 5
        val initial = h.jobs.keys.toList()
        initial.forEach { h.complete(it) }
        assertEquals(5, h.scheduler.runningCount())
        assertEquals(10, h.started.size)

        var guard = 0
        while (h.scheduler.runningCount() > 0 && guard < 50) {
            val next = h.jobs.entries.firstOrNull { !it.value.isCompleted && it.value.isActive }?.key
                ?: break
            h.complete(next)
            assertTrue(h.scheduler.runningCount() <= 5)
            guard++
        }
        assertEquals(15, h.started.size)
        assertEquals(0, h.scheduler.runningCount())
        assertEquals(0, h.scheduler.pendingCount())
    }

    @Test
    fun resubmitWhileOldJobIsFinishingRunsAfterOldJob() {
        val h = ManualLauncher(limit = 1)
        h.scheduler.submit("a")
        assertTrue(h.scheduler.isRunning("a"))

        // 模拟 pauseAll 置 PAUSED 后用户立刻恢复：旧 Job 还在收尾时再次提交同一 id
        assertTrue(h.scheduler.submit("a"))
        assertEquals("旧 Job 未退出前不能并发启动第二个", listOf("a"), h.started)
        assertEquals(1, h.scheduler.runningCount())
        assertFalse(h.scheduler.isPending("a"))

        // 旧 Job 结束 → 自动补跑
        h.complete("a")
        assertEquals(listOf("a", "a"), h.started)
        assertEquals(1, h.scheduler.runningCount())

        h.complete("a")
        assertEquals(0, h.scheduler.runningCount())
        assertEquals(0, h.scheduler.pendingCount())
    }

    @Test
    fun cancelDropsPendingRestartRequest() {
        val h = ManualLauncher(limit = 1)
        h.scheduler.submit("a")
        h.scheduler.submit("a") // 旧 Job 结束后准备补跑
        h.scheduler.cancel("a") // 用户取消：撤销补跑
        assertEquals(listOf("a"), h.started)
        assertEquals(0, h.scheduler.runningCount())
        assertEquals(0, h.scheduler.pendingCount())

        // 取消不应影响后续其他任务
        assertTrue(h.scheduler.submit("b"))
        assertTrue(h.scheduler.isRunning("b"))
        assertEquals("b", h.started.last())
    }

    @Test
    fun pauseResumeCancelFinishInterleavingsDoNotStall() {
        val h = ManualLauncher(limit = 2)
        h.scheduler.submit("a")
        h.scheduler.submit("b")
        h.scheduler.submit("c")

        // 暂停 a（取消其 Job）→ 空位给 c
        h.scheduler.cancel("a")
        assertFalse(h.scheduler.isRunning("a"))
        assertTrue(h.scheduler.isRunning("b"))
        assertEquals(listOf("a", "b", "c"), h.started)

        // 恢复 a（重新提交）→ 排队；此时 b、c 占满并发
        assertTrue(h.scheduler.submit("a"))
        assertTrue(h.scheduler.isPending("a"))

        // 取消 b → a 启动
        h.scheduler.cancel("b")
        assertTrue(h.scheduler.isRunning("a"))
        assertTrue(h.scheduler.isRunning("c"))

        // 完成 c、a 后队列清空
        h.complete("c")
        h.complete("a")
        assertEquals(0, h.scheduler.runningCount())
        assertEquals(0, h.scheduler.pendingCount())

        // 调度仍可继续使用
        assertTrue(h.scheduler.submit("d"))
        assertTrue(h.scheduler.isRunning("d"))
        assertNull(h.scheduler.jobOf("missing"))
        assertEquals("d", h.started.last())
    }
}
