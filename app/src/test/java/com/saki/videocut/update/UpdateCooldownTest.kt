package com.saki.videocut.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 纯 JVM 单测：UpdateCooldown.remainingMs 的冷却判定（不依赖 Context） */
class UpdateCooldownTest {

    private val hour = 60L * 60 * 1000
    private val now = 1_700_000_000_000L

    @Test
    fun notRecorded_returnsZero() {
        assertEquals(0L, UpdateCooldown.remainingMs(0, 0L, 12, now))
        assertEquals(0L, UpdateCooldown.remainingMs(12, 0L, 12, now))
    }

    @Test
    fun sameVersionJustChecked_returnsFullCooldown() {
        assertEquals(UpdateCooldown.COOLDOWN_MS, UpdateCooldown.remainingMs(12, now, 12, now))
        assertEquals(UpdateCooldown.COOLDOWN_MS - hour, UpdateCooldown.remainingMs(12, now, 12, now + hour))
        assertEquals(UpdateCooldown.COOLDOWN_MS - 1L, UpdateCooldown.remainingMs(12, now, 12, now + 1L))
    }

    @Test
    fun sameVersionAfterCooldown_returnsZero() {
        assertEquals(0L, UpdateCooldown.remainingMs(12, now, 12, now + UpdateCooldown.COOLDOWN_MS))
        assertEquals(0L, UpdateCooldown.remainingMs(12, now, 12, now + UpdateCooldown.COOLDOWN_MS + hour))
    }

    @Test
    fun versionChanged_returnsZero() {
        assertEquals(0L, UpdateCooldown.remainingMs(12, now, 13, now))
        assertEquals(0L, UpdateCooldown.remainingMs(12, now, 11, now))
    }

    @Test
    fun abnormalInput_doesNotCrashAndNeverNegative() {
        // 负数 / 极端时间戳 / 时钟回拨都不崩，且一律按未冷却处理
        assertEquals(0L, UpdateCooldown.remainingMs(12, -1L, 12, now))
        assertEquals(0L, UpdateCooldown.remainingMs(12, Long.MIN_VALUE, 12, now))
        assertEquals(0L, UpdateCooldown.remainingMs(12, Long.MAX_VALUE, 12, now))
        assertEquals(0L, UpdateCooldown.remainingMs(12, now, 12, -1L))
        assertEquals(0L, UpdateCooldown.remainingMs(12, now, 12, Long.MIN_VALUE))
        assertTrue(UpdateCooldown.remainingMs(12, now, 12, now + 1L) >= 0L)
    }

    @Test
    fun cooldownConstant_isTwelveHours() {
        assertEquals(12L * 60 * 60 * 1000, UpdateCooldown.COOLDOWN_MS)
        assertEquals(12 * hour, UpdateCooldown.COOLDOWN_MS)
    }
}
