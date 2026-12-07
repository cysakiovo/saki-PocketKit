package com.saki.videocut.enhance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 可控时钟：单测里手动推进时间，不依赖真实耗时 */
private class FakeClock(var nowMs: Long = 1_000_000L) {
    fun advance(ms: Long) {
        nowMs += ms
    }
}

/** 记录每次平台调用的假 WakeLock；failAcquireAtCall 指定第几次 acquire（从 1 起）抛异常 */
private class RecordingWakeLock(
    private val clock: FakeClock,
    private val failAcquireAtCall: Int = 0
) : WakeLockHandle {
    val acquireTimeouts = mutableListOf<Long>()
    val expiries = mutableListOf<Long>()
    var releaseCount = 0
        private set
    var held = false
        private set

    override fun acquire(timeoutMs: Long) {
        if (acquireTimeouts.size + 1 == failAcquireAtCall) {
            throw IllegalStateException("系统服务异常")
        }
        acquireTimeouts += timeoutMs
        expiries += clock.nowMs + timeoutMs
        held = true
    }

    override fun release() {
        releaseCount++
        held = false
    }
}

/** WakeLock 续期租约：首次 acquire、续期、节流、释放、异常路径 */
class EnhanceWakeLockTest {

    private fun lease(
        clock: FakeClock,
        handle: WakeLockHandle?,
        minRenewIntervalMs: Long = EnhanceWakeLock.MIN_RENEW_INTERVAL_MS
    ) = EnhanceWakeLock(handle, { clock.nowMs }, EnhanceWakeLock.LEASE_MS, minRenewIntervalMs)

    @Test
    fun firstAcquireTakesTenMinuteLease() {
        // 旧语义（源视频时长 + 30 分钟）已作废：租约固定 10 分钟，时长不再参与换算
        assertEquals(10L * 60L * 1000L, EnhanceWakeLock.LEASE_MS)
        assertEquals(60L * 1000L, EnhanceWakeLock.MIN_RENEW_INTERVAL_MS)

        val clock = FakeClock()
        val handle = RecordingWakeLock(clock)
        val lock = lease(clock, handle)

        assertTrue(lock.acquire())
        assertTrue(lock.isHeld())
        assertEquals(listOf(EnhanceWakeLock.LEASE_MS), handle.acquireTimeouts)
        assertEquals(listOf(clock.nowMs + EnhanceWakeLock.LEASE_MS), handle.expiries)
        assertEquals(0, handle.releaseCount)
    }

    @Test
    fun renewExtendsLease() {
        val clock = FakeClock()
        val handle = RecordingWakeLock(clock)
        val lock = lease(clock, handle)

        assertTrue(lock.acquire())
        clock.advance(EnhanceWakeLock.MIN_RENEW_INTERVAL_MS + 1L)
        assertTrue(lock.renew())

        assertEquals(2, handle.acquireTimeouts.size)
        assertEquals(EnhanceWakeLock.LEASE_MS, handle.acquireTimeouts[1])
        assertTrue(handle.expiries[1] > handle.expiries[0])
        assertEquals(0, handle.releaseCount)
    }

    @Test
    fun renewNeverShortensLease() {
        // 关掉节流（间隔取负），单独验证「只延长不缩短」
        val clock = FakeClock()
        val handle = RecordingWakeLock(clock)
        val lock = lease(clock, handle, minRenewIntervalMs = -1L)

        assertTrue(lock.acquire())
        val firstExpiry = handle.expiries[0]

        // 同一时刻再续：新有效期不会更长，不该再 acquire
        assertFalse(lock.renew())
        // 时钟回拨：新有效期只会更短，同样不 acquire
        clock.advance(-5L * 60L * 1000L)
        assertFalse(lock.renew())

        assertEquals(1, handle.acquireTimeouts.size)
        assertEquals(firstExpiry, handle.expiries[0])
    }

    @Test
    fun renewIsThrottledWithinOneMinute() {
        val clock = FakeClock()
        val handle = RecordingWakeLock(clock)
        val lock = lease(clock, handle)

        assertTrue(lock.acquire())

        // 进度回调逐帧触发：不足 1 分钟一律不真正续
        clock.advance(1_000L)
        assertFalse(lock.renew())
        clock.advance(30_000L)
        assertFalse(lock.renew())
        // 恰好 1 分钟也还不续（要求「超过」1 分钟）
        clock.advance(EnhanceWakeLock.MIN_RENEW_INTERVAL_MS - 31_000L)
        assertFalse(lock.renew())
        assertEquals(1, handle.acquireTimeouts.size)

        // 再过 1 毫秒才真正续期
        clock.advance(1L)
        assertTrue(lock.renew())
        assertEquals(2, handle.acquireTimeouts.size)
    }

    @Test
    fun renewBeforeAcquireDoesNothing() {
        val clock = FakeClock()
        val handle = RecordingWakeLock(clock)
        val lock = lease(clock, handle)

        clock.advance(EnhanceWakeLock.MIN_RENEW_INTERVAL_MS + 1L)
        assertFalse(lock.renew())
        assertTrue(handle.acquireTimeouts.isEmpty())
        assertFalse(lock.isHeld())
    }

    @Test
    fun renewAfterReleaseIsIgnored() {
        val clock = FakeClock()
        val handle = RecordingWakeLock(clock)
        val lock = lease(clock, handle)

        assertTrue(lock.acquire())
        lock.release()

        clock.advance(EnhanceWakeLock.MIN_RENEW_INTERVAL_MS + 1L)
        assertFalse(lock.renew())
        assertFalse(lock.acquire())
        assertFalse(lock.isHeld())
        assertEquals(1, handle.acquireTimeouts.size)
        assertEquals(1, handle.releaseCount)
    }

    @Test
    fun releaseIsIdempotent() {
        val clock = FakeClock()
        val handle = RecordingWakeLock(clock)
        val lock = lease(clock, handle)

        assertTrue(lock.acquire())
        lock.release()
        lock.release()
        lock.release()

        assertEquals(1, handle.releaseCount)
        assertFalse(handle.held)
        assertFalse(lock.isHeld())
    }

    @Test
    fun releaseWithoutAcquireTouchesNothing() {
        val clock = FakeClock()
        val handle = RecordingWakeLock(clock)
        val lock = lease(clock, handle)

        lock.release()
        lock.release()

        assertEquals(0, handle.releaseCount)
        assertTrue(handle.acquireTimeouts.isEmpty())
    }

    @Test
    fun acquireFailureReleasesAndStopsRenewing() {
        val clock = FakeClock()
        val handle = RecordingWakeLock(clock, failAcquireAtCall = 1)
        val lock = lease(clock, handle)

        assertFalse(lock.acquire())
        assertFalse(lock.isHeld())
        assertEquals(1, handle.releaseCount)

        clock.advance(EnhanceWakeLock.MIN_RENEW_INTERVAL_MS + 1L)
        assertFalse(lock.renew())
        assertTrue(handle.acquireTimeouts.isEmpty())
        assertEquals(1, handle.releaseCount)
    }

    @Test
    fun renewFailureReleasesAndStopsRenewing() {
        val clock = FakeClock()
        val handle = RecordingWakeLock(clock, failAcquireAtCall = 2)
        val lock = lease(clock, handle)

        assertTrue(lock.acquire())
        clock.advance(EnhanceWakeLock.MIN_RENEW_INTERVAL_MS + 1L)
        assertFalse(lock.renew())
        assertFalse(lock.isHeld())
        assertEquals(1, handle.releaseCount)

        // 失败后不再持有，后续 renew / release 都不再碰平台锁
        clock.advance(EnhanceWakeLock.MIN_RENEW_INTERVAL_MS + 1L)
        assertFalse(lock.renew())
        lock.release()
        assertEquals(1, handle.releaseCount)
        assertEquals(1, handle.acquireTimeouts.size)
    }

    @Test
    fun missingHandleIsSafe() {
        val clock = FakeClock()
        val lock = lease(clock, null)

        assertFalse(lock.acquire())
        assertFalse(lock.isHeld())
        clock.advance(EnhanceWakeLock.MIN_RENEW_INTERVAL_MS + 1L)
        assertFalse(lock.renew())
        lock.release()
        lock.release()
        assertFalse(lock.isHeld())
    }
}
