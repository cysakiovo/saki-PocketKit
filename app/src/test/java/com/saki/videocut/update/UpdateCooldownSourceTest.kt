package com.saki.videocut.update

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 纯 JVM 单测：1.0.1 起冷却按源区分。
 * - 仓库路线（镜像 / 直连）不设冷却；
 * - 阿里云 OSS 24 小时冷却；
 * - 没记录过源（1.0.0 及更早）按仓库路线处理。
 */
class UpdateCooldownSourceTest {

    private val hour = 60L * 60 * 1000
    private val now = 1_700_000_000_000L

    @Test
    fun repoSources_haveNoCooldown() {
        assertEquals(0L, UpdateCooldown.cooldownMsOf(UpdateSource.MIRROR))
        assertEquals(0L, UpdateCooldown.cooldownMsOf(UpdateSource.DIRECT))
        assertEquals(0L, UpdateCooldown.cooldownMsOf(null))
        assertEquals(0L, UpdateCooldown.REPO_COOLDOWN_MS)
    }

    @Test
    fun ossSource_has24hCooldown() {
        assertEquals(24L * hour, UpdateCooldown.cooldownMsOf(UpdateSource.OSS))
        assertEquals(24L * hour, UpdateCooldown.OSS_COOLDOWN_MS)
    }

    @Test
    fun repoRoute_neverCooling_evenJustChecked() {
        assertEquals(0L, UpdateCooldown.remainingMsFor(UpdateSource.MIRROR, 12, now, 12, now))
        assertEquals(0L, UpdateCooldown.remainingMsFor(UpdateSource.DIRECT, 12, now, 12, now + hour))
        assertEquals(0L, UpdateCooldown.remainingMsFor(null, 12, now, 12, now))
    }

    @Test
    fun ossRoute_coolingWithin24h() {
        assertEquals(24L * hour, UpdateCooldown.remainingMsFor(UpdateSource.OSS, 12, now, 12, now))
        assertEquals(24L * hour - hour, UpdateCooldown.remainingMsFor(UpdateSource.OSS, 12, now, 12, now + hour))
        assertEquals(0L, UpdateCooldown.remainingMsFor(UpdateSource.OSS, 12, now, 12, now + 24L * hour))
        assertEquals(0L, UpdateCooldown.remainingMsFor(UpdateSource.OSS, 12, now, 12, now + 25L * hour))
    }

    @Test
    fun ossRoute_versionChangedOrClockRollback_resets() {
        assertEquals(0L, UpdateCooldown.remainingMsFor(UpdateSource.OSS, 12, now, 13, now))
        assertEquals(0L, UpdateCooldown.remainingMsFor(UpdateSource.OSS, 12, now, 12, now - hour))
        assertEquals(0L, UpdateCooldown.remainingMsFor(UpdateSource.OSS, 12, 0L, 12, now))
    }

    @Test
    fun legacyDefaultCooldown_still12hForOldCallers() {
        assertEquals(12L * hour, UpdateCooldown.remainingMs(12, now, 12, now))
    }
}