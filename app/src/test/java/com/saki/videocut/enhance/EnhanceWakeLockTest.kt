package com.saki.videocut.enhance

import org.junit.Assert.assertEquals
import org.junit.Test

/** WakeLock 保底超时换算 */
class EnhanceWakeLockTest {

    @Test
    fun unknownDurationFallsBackToExtra() {
        assertEquals(EnhanceWakeLock.EXTRA_MS, EnhanceWakeLock.timeoutMs(0L))
        assertEquals(EnhanceWakeLock.EXTRA_MS, EnhanceWakeLock.timeoutMs(-1L))
    }

    @Test
    fun durationPlusThirtyMinutes() {
        assertEquals(10L * 60L * 1000L + 30L * 60L * 1000L, EnhanceWakeLock.timeoutMs(10L * 60L * 1000L))
        assertEquals(30L * 60L * 1000L, EnhanceWakeLock.EXTRA_MS)
    }
}
