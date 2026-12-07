@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.saki.videocut.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.saki.videocut.R
import kotlinx.coroutines.delay

/**
 * 预览区：PlayerView + 手势 + 缓冲指示。
 * - 单击：播放 / 暂停（全屏时切换控件显隐）
 * - 双击：进入 / 退出全屏
 * - 横向拖动：按拖动距离 seek，并显示时间码
 * 全屏用 Dialog 覆盖整屏；全屏打开期间不创建普通预览的 PlayerView，避免两个视图抢同一路视频输出。
 */
@Composable
fun EditorPreview(
    player: ExoPlayer,
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    buffering: Boolean,
    fullscreen: Boolean,
    onFullscreenChange: (Boolean) -> Unit,
    onTogglePlay: () -> Unit,
    volume: Float = 1f,
    onVolumeChange: (Float) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var seeking by remember { mutableStateOf(false) }
    var seekTarget by remember { mutableLongStateOf(0L) }
    // 预览画面缩放 / 平移只影响预览，不写入 EditSpec（导出仍按原画面）。
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var volumeHud by remember { mutableStateOf<Float?>(null) }
    val maxMs = durationMs.coerceAtLeast(1L)

    LaunchedEffect(volumeHud) {
        if (volumeHud != null) {
            delay(900L)
            volumeHud = null
        }
    }

    val onTransform: (Float, Offset) -> Unit = { zoom, pan ->
        val next = (scale * zoom).coerceIn(1f, 4f)
        scale = next
        offset = if (next <= 1f) Offset.Zero else Offset(offset.x + pan.x, offset.y + pan.y)
    }

    val gestures = Modifier.previewGestures(
        player = player,
        maxMs = maxMs,
        volume = volume,
        onTap = onTogglePlay,
        onDoubleTap = { onFullscreenChange(true) },
        onSeekStart = { seeking = true },
        onSeek = { seekTarget = it },
        onSeekEnd = { seeking = false },
        onVolumeChange = { onVolumeChange(it); volumeHud = it },
        onTransform = onTransform
    )

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        if (!fullscreen) {
            PlayerSurface(
                player,
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
            )
        }
        Box(modifier = Modifier.fillMaxSize().then(gestures))
        if (buffering) {
            CircularProgressIndicator(
                color = LocalHintColor.current,
                modifier = Modifier.size(32.dp)
            )
        }
        if (seeking) {
            SeekHud(seekTarget, durationMs, Modifier.align(Alignment.TopCenter))
        }
        volumeHud?.let { v -> VolumeHud(v, Modifier.align(Alignment.Center)) }
        if (scale > 1f) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.4f))
                    .clickable {
                        scale = 1f
                        offset = Offset.Zero
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.editor_zoom_reset),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
        EditorBrandWatermark(Modifier.align(Alignment.BottomEnd).padding(8.dp))
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(34.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.4f))
                .clickable { onFullscreenChange(true) },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Fullscreen,
                contentDescription = stringResource(R.string.editor_fullscreen),
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
        }
    }

    if (fullscreen) {
        var controls by remember { mutableStateOf(true) }
        val fsGestures = Modifier.previewGestures(
            player = player,
            maxMs = maxMs,
            volume = volume,
            onTap = { controls = !controls },
            onDoubleTap = { onFullscreenChange(false) },
            onSeekStart = { seeking = true },
            onSeek = { seekTarget = it },
            onSeekEnd = { seeking = false },
            onVolumeChange = { onVolumeChange(it); volumeHud = it },
            onTransform = onTransform
        )
        Dialog(
            onDismissRequest = { onFullscreenChange(false) },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                PlayerSurface(
                    player,
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                )
                Box(modifier = Modifier.fillMaxSize().then(fsGestures))
                if (buffering) {
                    CircularProgressIndicator(
                        color = LocalHintColor.current,
                        modifier = Modifier.align(Alignment.Center).size(40.dp)
                    )
                }
                if (seeking) {
                    SeekHud(seekTarget, durationMs, Modifier.align(Alignment.TopCenter))
                }
                volumeHud?.let { v -> VolumeHud(v, Modifier.align(Alignment.Center)) }
                EditorBrandWatermark(Modifier.align(Alignment.BottomStart).padding(16.dp))
                if (controls) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f))
                            .clickable { onFullscreenChange(false) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FullscreenExit,
                            contentDescription = stringResource(R.string.editor_exit_fullscreen),
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 28.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(
                                if (isPlaying) R.string.editor_pause else R.string.editor_play
                            ),
                            tint = Color.White,
                            modifier = Modifier
                                .size(26.dp)
                                .clickable { onTogglePlay() }
                        )
                        Text(
                            text = formatDuration(positionMs) + " / " + formatDuration(durationMs),
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerSurface(player: ExoPlayer, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                this.player = player
            }
        },
        modifier = modifier
    )
}

@Composable
private fun SeekHud(positionMs: Long, durationMs: Long, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .padding(top = 10.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.6f))
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = formatDuration(positionMs) + " / " + formatDuration(durationMs),
            color = Color.White,
            style = MaterialTheme.typography.labelLarge
        )
    }
}

/** 音量提示：双指上下滑时显示当前音量百分比。 */
@Composable
private fun VolumeHud(volume: Float, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.6f))
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(
            text = stringResource(R.string.editor_volume) + " " + (volume * 100).toInt() + "%",
            color = Color.White,
            style = MaterialTheme.typography.labelLarge
        )
    }
}

/**
 * 预览手势：
 * - 双指捏合：缩放预览画面（不写入 EditSpec）
 * - 双指拖动：平移预览画面
 * - 双指上下滑：调整音量（写入 EditSpec.volume）
 * - 单指横向拖动：按拖动距离 seek
 * - 单击 / 双击：播放暂停 / 全屏
 * 回调用 rememberUpdatedState 固定，避免闭包读到旧值。
 */
@Composable
private fun Modifier.previewGestures(
    player: ExoPlayer,
    maxMs: Long,
    volume: Float,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onSeekStart: () -> Unit,
    onSeek: (Long) -> Unit,
    onSeekEnd: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onTransform: (Float, Offset) -> Unit
): Modifier {
    val tap by rememberUpdatedState(onTap)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    val seekStart by rememberUpdatedState(onSeekStart)
    val seek by rememberUpdatedState(onSeek)
    val seekEnd by rememberUpdatedState(onSeekEnd)
    val volumeState by rememberUpdatedState(volume)
    val volumeChange by rememberUpdatedState(onVolumeChange)
    val transform by rememberUpdatedState(onTransform)
    return this
        .pointerInput(maxMs) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var active = false
                var volumeAcc = 0f
                do {
                    val event = awaitPointerEvent()
                    val pressedCount = event.changes.count { it.pressed }
                    if (pressedCount >= 2) {
                        if (!active) {
                            active = true
                            volumeAcc = volumeState
                        }
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        if (zoom != 1f) transform(zoom, Offset.Zero)
                        if (pan.x != 0f || pan.y != 0f) transform(1f, pan)
                        if (pan.y != 0f) {
                            volumeAcc = (volumeAcc - pan.y / size.height.toFloat() * 2f).coerceIn(0f, 2f)
                            volumeChange(volumeAcc)
                        }
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }
        .pointerInput(maxMs) {
            var startPos = 0L
            var accum = 0f
            detectHorizontalDragGestures(
                onDragStart = {
                    startPos = player.currentPosition.coerceAtLeast(0L)
                    accum = 0f
                    seekStart()
                },
                onDragEnd = { seekEnd() },
                onDragCancel = { seekEnd() },
                onHorizontalDrag = { change, dx ->
                    change.consume()
                    accum += dx
                    val target = (startPos + (accum / size.width * maxMs).toLong())
                        .coerceIn(0L, maxMs)
                    player.seekTo(target)
                    seek(target)
                }
            )
        }
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = { tap() },
                onDoubleTap = { doubleTap() }
            )
        }
}
