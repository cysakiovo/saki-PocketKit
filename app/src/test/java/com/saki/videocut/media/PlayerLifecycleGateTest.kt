package com.saki.videocut.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放器生命周期自动暂停 / 恢复策略的纯逻辑单测（不依赖 Android / Compose）。
 */
class PlayerLifecycleGateTest {

    @Test
    fun stopWhilePlayingPausesAndStartResumesOnce() {
        val gate = PlayerLifecycleGate()
        // 正在播（或准备播）时切后台：请求暂停，并记下自动暂停
        assertTrue(gate.onStop(playWhenReady = true))
        // 回到前台：自动恢复一次
        assertTrue(gate.onStart())
        // 之后没有新的自动暂停，再收到 ON_START 不应重复恢复
        assertFalse(gate.onStart())
    }

    @Test
    fun manualPauseIsNotResumed() {
        val gate = PlayerLifecycleGate()
        // 用户已手动暂停：ON_STOP 不再记自动暂停，ON_START 不恢复
        assertFalse(gate.onStop(playWhenReady = false))
        assertFalse(gate.onStart())
    }

    @Test
    fun repeatedStopDoesNotClearAutoPause() {
        val gate = PlayerLifecycleGate()
        assertTrue(gate.onStop(playWhenReady = true))
        // 生命周期抖动 / 多窗口可能再收到一次 ON_STOP：不能把自动暂停标记清掉
        assertFalse(gate.onStop(playWhenReady = false))
        assertTrue(gate.onStart())
    }

    @Test
    fun userPlayWhenReadyDuringStopCancelsAutoResume() {
        val gate = PlayerLifecycleGate()
        assertTrue(gate.onStop(playWhenReady = true))
        // 用户在后台期间（如通知栏）手动暂停：取消自动恢复
        gate.onUserPlayWhenReady(false)
        assertFalse(gate.onStart())
    }

    @Test
    fun startWithoutStopDoesNothing() {
        val gate = PlayerLifecycleGate()
        // 首次注册生活周期观察者时可能先收到 ON_START，此时不能自动播放
        assertFalse(gate.onStart())
    }

    @Test
    fun manualToggleInForegroundThenStopDoesNotResume() {
        val gate = PlayerLifecycleGate()
        gate.onUserPlayWhenReady(true)
        // 用户正在播时切后台 -> 自动暂停
        assertTrue(gate.onStop(playWhenReady = true))
        // 用户手动播放/暂停会清掉自动恢复标记
        gate.onUserPlayWhenReady(false)
        assertFalse(gate.onStart())
    }
}
