package com.saki.videocut.update

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 断点续传决策 resumePlan 的纯逻辑单测（不联网、不碰文件）。
 */
class UpdateResumeTest {

    @Test
    fun partialContent206Appends() {
        val plan = UpdateManager.resumePlan(existing = 1_000L, code = 206, expected = 5_000L)
        assertEquals(UpdateManager.ResumeAction.APPEND, plan.action)
        assertEquals(1_000L, plan.startAt)
    }

    @Test
    fun ok200Truncates() {
        val plan = UpdateManager.resumePlan(existing = 1_000L, code = 200, expected = 5_000L)
        assertEquals(UpdateManager.ResumeAction.TRUNCATE, plan.action)
        assertEquals(0L, plan.startAt)
    }

    @Test
    fun rangeNotSatisfiable416Complete() {
        val plan = UpdateManager.resumePlan(existing = 5_000L, code = 416, expected = 5_000L)
        assertEquals(UpdateManager.ResumeAction.COMPLETE, plan.action)
        assertEquals(5_000L, plan.startAt)
    }

    @Test
    fun rangeNotSatisfiable416RestartsWhenLengthMismatch() {
        val plan = UpdateManager.resumePlan(existing = 1_000L, code = 416, expected = 5_000L)
        assertEquals(UpdateManager.ResumeAction.RESTART, plan.action)
        assertEquals(0L, plan.startAt)
    }

    @Test
    fun rangeNotSatisfiable416RestartsWhenSizeUnknown() {
        val plan = UpdateManager.resumePlan(existing = 5_000L, code = 416, expected = 0L)
        assertEquals(UpdateManager.ResumeAction.RESTART, plan.action)
        assertEquals(0L, plan.startAt)
    }

    @Test
    fun emptyPartAlwaysWritesWholeFile() {
        for (code in listOf(200, 206, 416, 500)) {
            val plan = UpdateManager.resumePlan(existing = 0L, code = code, expected = 5_000L)
            assertEquals("code=" + code, UpdateManager.ResumeAction.TRUNCATE, plan.action)
            assertEquals("code=" + code, 0L, plan.startAt)
        }
    }

    @Test
    fun negativeExistingTreatedAsEmpty() {
        val plan = UpdateManager.resumePlan(existing = -1L, code = 206, expected = 5_000L)
        assertEquals(UpdateManager.ResumeAction.TRUNCATE, plan.action)
        assertEquals(0L, plan.startAt)
    }

    @Test
    fun unknownCodeRestarts() {
        val plan = UpdateManager.resumePlan(existing = 1_000L, code = 500, expected = 5_000L)
        assertEquals(UpdateManager.ResumeAction.RESTART, plan.action)
        assertEquals(0L, plan.startAt)
    }
}
