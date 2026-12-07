package com.saki.videocut.enhance

/**
 * 平台 WakeLock 的最小抽象：PowerManager 通过这个接口注入，逻辑本身不依赖 Android，
 * 可在 JVM 单测里直接跑。
 */
interface WakeLockHandle {
    /** 以超时方式持有锁（超时只是忘记释放时的兜底） */
    fun acquire(timeoutMs: Long)

    /** 释放锁 */
    fun release()
}

/**
 * 补帧 / 增强任务持有 PARTIAL_WAKE_LOCK 的续期租约（纯逻辑，无 Android 依赖）。
 *
 * 纯 CPU 推理可能远慢于按源视频时长估出来的时间，一次性 acquire(预计时长 + 30 分钟)
 * 会在任务还没跑完时就过期，所以改成短租约续期：
 * 首次 acquire(10 分钟)，进度回调里调 renew() 再 acquire(10 分钟)；
 * 距上次 acquire 不足 1 分钟不真正续（节流，避免逐帧调用平台接口）。
 * 任务完成、取消、失败、异常路径都要 release()，release() 之后 acquire / renew 都不再生效。
 */
class EnhanceWakeLock(
    private val handle: WakeLockHandle?,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val leaseMs: Long = LEASE_MS,
    private val minRenewIntervalMs: Long = MIN_RENEW_INTERVAL_MS
) {
    private var held = false
    private var released = false
    private var lastAcquireAtMs = 0L
    private var heldUntilMs = 0L

    /**
     * 首次持有。成功返回 true；拿不到锁（handle 为 null 或平台抛异常）返回 false，
     * 异常路径会把可能已经持有的锁放掉，不留泄漏。
     */
    @Synchronized
    fun acquire(): Boolean {
        if (released) return false
        val h = handle ?: return false
        val now = clock()
        return try {
            h.acquire(leaseMs)
            held = true
            lastAcquireAtMs = now
            heldUntilMs = now + leaseMs
            true
        } catch (_: Throwable) {
            // 系统服务异常等：把可能已经拿到的锁放掉，之后不再续期
            released = true
            held = false
            safeRelease(h)
            false
        }
    }

    /**
     * 续期。距上次 acquire 超过节流间隔、且新租约确实更长时才再 acquire(leaseMs)；
     * 只延长不缩短。返回本次是否真正续了期。
     */
    @Synchronized
    fun renew(): Boolean {
        if (released || !held) return false
        val h = handle ?: return false
        val now = clock()
        if (now - lastAcquireAtMs <= minRenewIntervalMs) return false
        if (now + leaseMs <= heldUntilMs) return false
        return try {
            h.acquire(leaseMs)
            lastAcquireAtMs = now
            heldUntilMs = now + leaseMs
            true
        } catch (_: Throwable) {
            released = true
            held = false
            safeRelease(h)
            false
        }
    }

    /** 释放。重复调用幂等；release 之后 acquire / renew 都不再生效 */
    @Synchronized
    fun release() {
        if (released) return
        released = true
        if (!held) return
        held = false
        val h = handle ?: return
        safeRelease(h)
    }

    /** 当前是否仍持有（单测与诊断用） */
    @Synchronized
    fun isHeld(): Boolean = held

    private fun safeRelease(h: WakeLockHandle) {
        try {
            h.release()
        } catch (_: Throwable) {
            // 已经超时释放或被系统回收，忽略
        }
    }

    companion object {
        /** 单次租约：10 分钟 */
        const val LEASE_MS = 10L * 60L * 1000L

        /** 两次 acquire 之间的最小间隔：1 分钟（距上次 acquire 超过 1 分钟才真正续） */
        const val MIN_RENEW_INTERVAL_MS = 60L * 1000L
    }
}
