package com.saki.videocut.media

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer

/**
 * 三个播放器（点播播放页 / 直播播放页 / 编辑器）统一的 ExoPlayer 创建入口。
 *
 * - 音频属性固定为「媒体 / 电影」，并交给 ExoPlayer 管理音频焦点（setAudioAttributes 的第二参 true）；
 *   这样未持有音频焦点时不会与音乐 / 其他播放器抢着出声。
 * - setHandleAudioBecomingNoisy(true)：耳机拔出等 noisy 事件自动暂停。
 * - 不启用后台播放：切后台由 [rememberPlayerLifecycle] 暂停，不申请前台服务。
 */
fun buildPlayer(context: Context): ExoPlayer =
    ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

/**
 * 把页面的 Lifecycle 接到播放器上：
 * - ON_STOP：如果此刻在播（playWhenReady=true），暂停并记下「自动暂停」；
 * - ON_START：只有自动暂停过才恢复；用户手动暂停不会自动恢复；
 * - 离开页面时由调用方沿用原有的 DisposableEffect 释放播放器，本函数不负责 release。
 *
 * 核心判断在纯 Kotlin 的 [PlayerLifecycleGate] 里，已有单测。
 *
 * @param onPlayWhenReadyChanged 自动暂停 / 恢复发生时回调（false / true），直播页用来同步播放按钮状态。
 * 用户手动操作由调用方直接设置 `player.playWhenReady` 并调用 `gate.onUserPlayWhenReady(...)`。
 * @return 生命周期策略对象，供调用方在用户手动播放 / 暂停时清除自动恢复标记。
 */
@Composable
fun rememberPlayerLifecycle(
    player: ExoPlayer,
    onPlayWhenReadyChanged: ((Boolean) -> Unit)? = null
): PlayerLifecycleGate {
    val gate = remember(player) { PlayerLifecycleGate() }
    val lifecycleOwner = LocalLifecycleOwner.current
    // 回调可能每次重组都变（捕获最新状态），用 rememberUpdatedState 防止 observer 持有旧 lambda
    val latestCallback = rememberUpdatedState(onPlayWhenReadyChanged)
    DisposableEffect(player, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    if (gate.onStop(player.playWhenReady)) {
                        player.pause()
                        latestCallback.value?.invoke(false)
                    }
                }
                Lifecycle.Event.ON_START -> {
                    if (gate.onStart()) {
                        player.playWhenReady = true
                        latestCallback.value?.invoke(true)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return gate
}
