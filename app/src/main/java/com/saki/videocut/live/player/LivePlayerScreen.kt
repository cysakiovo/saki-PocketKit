@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.saki.videocut.live.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.saki.videocut.R
import com.saki.videocut.live.LiveException
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.LiveRoom
import com.saki.videocut.live.LiveSession
import com.saki.videocut.live.LiveStream
import com.saki.videocut.live.noteRes
import com.saki.videocut.live.reasonRes
import com.saki.videocut.live.info.LiveInfoPanel
import com.saki.videocut.media.buildPlayer
import com.saki.videocut.media.rememberPlayerLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 直播播放页（全屏覆盖）。
 *
 * 关键点：
 * 1. 用 Dialog(usePlatformDefaultWidth = false) 覆盖整屏，而不是改 AppShell/TabScaffold —— 播放页属于模式内部状态，
 *    走路由会和视频播放页（Screen.Player）抢同一套骨架，改动面太大。
 * 2. 系统栏：进入时隐藏、退出时复位，行为和 ui/PlayerScreen.kt 里的 applySystemBars 一致
 *    （那个函数是 private，且 ui/ 不在本任务写入范围，所以这里写了一份等价的私有实现并注释镜像关系）。
 * 3. 全屏比例交给 PlayerView 的 resizeMode，不自己算宽高。
 * 4. 线路失败自动切下一条；全部失败才给错误提示，不 crash。
 *
 * @param startIndex 起播线路，调用方一般传 LiveSession.autoStartIndex()
 * @param noteRes 没有线路时的可读原因（例如斗鱼需要平台签名），用 stringResource 展示
 * @param onPlayed 真正开始加载一条线路时回调，宿主用它写播放历史
 */
@Composable
fun LivePlayerScreen(
    room: LiveRoom,
    streams: List<LiveStream>,
    startIndex: Int = 0,
    noteRes: Int? = null,
    onClose: () -> Unit,
    onPlayed: (LiveStream) -> Unit = {},
    onReload: (suspend () -> LiveSession?)? = null
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findHostActivity() }
    val scope = rememberCoroutineScope()
    val initialMaxIndex = (streams.size - 1).coerceAtLeast(0)
    var currentRoom by remember(room.sourceUrl) { mutableStateOf(room) }
    var currentStreams by remember(streams) { mutableStateOf(streams) }
    var currentNoteRes by remember(noteRes) { mutableStateOf(noteRes) }
    var index by remember(room.sourceUrl) { mutableIntStateOf(startIndex.coerceIn(0, initialMaxIndex)) }
    var retryToken by remember { mutableIntStateOf(0) }
    var reloadToken by remember { mutableIntStateOf(0) }
    var reloading by remember { mutableStateOf(false) }
    var autoReloaded by remember { mutableStateOf(false) }
    var windowRecoveries by remember { mutableIntStateOf(0) }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    var buffering by remember { mutableStateOf(true) }
    // 播放按钮状态提升到这里：生命周期自动暂停 / 恢复时也要同步图标（旧实现藏在子 Composable 里无法同步）
    var playing by remember { mutableStateOf(true) }

    // 竖屏才显示下半部信息区；横屏 / 全屏时保持原来的整屏播放器
    val configuration = LocalConfiguration.current
    val portrait = configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    // 全屏按钮：竖屏 → 锁横屏；横屏 → 解除方向限制（由系统决定回竖屏还是保持）
    val toggleFullscreen: () -> Unit = {
        activity?.requestedOrientation = if (portrait) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // 退出播放页时必须解开方向限制，否则退出去整个 App 还卡在横屏
    DisposableEffect(activity) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    val exoPlayer = remember { buildPlayer(context) }
    // 切后台自动暂停、回前台仅恢复「自动暂停」；自动暂停/恢复时同步 playing，用户手动暂停不会被恢复
    val lifecycleGate = rememberPlayerLifecycle(exoPlayer) { playing = it }

    // 用户手动播放/暂停：同步按钮状态并通知生命周期策略，避免手动暂停后被 ON_START 自动恢复
    val onTogglePlay: () -> Unit = {
        val next = !playing
        playing = next
        exoPlayer.playWhenReady = next
        lifecycleGate.onUserPlayWhenReady(next)
    }

    BackHandler(enabled = true) { onClose() }

    // 系统栏 + 常亮：进页面隐藏、退页面复位；播放器实例在这里统一释放
    DisposableEffect(activity, exoPlayer) {
        applySystemBars(activity, hide = true)
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            applySystemBars(activity, hide = false)
            exoPlayer.release()
        }
    }

    // 重新解析房间并取新地址：重试 / 刷新 / 全部线路失败都会走这里
    val reload: () -> Unit = {
        val action = onReload
        if (action == null) {
            errorRes = null
            buffering = true
            retryToken += 1
        } else if (!reloading) {
            reloading = true
            val old = currentStreams.getOrNull(index)
            scope.launch {
                try {
                    val loaded = action()
                    if (loaded != null) {
                        currentRoom = loaded.room
                        currentStreams = loaded.streams
                        currentNoteRes = loaded.noteRes
                        if (loaded.streams.isEmpty()) {
                            errorRes = loaded.noteRes ?: R.string.live_error_empty
                            buffering = false
                        } else {
                            index = liveReloadIndex(loaded.room.platform, old, loaded.streams)
                            errorRes = null
                            buffering = true
                            retryToken += 1
                            windowRecoveries = 0
                        }
                    } else {
                        errorRes = R.string.live_error_empty
                        buffering = false
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LiveException) {
                    errorRes = e.reasonRes
                    buffering = false
                } catch (e: Exception) {
                    errorRes = R.string.live_error_network
                    buffering = false
                } finally {
                    reloading = false
                }
            }
        }
    }

    // 用户主动重试 / 刷新时重置自动重解析标记；自动重解析本身只允许一次，避免死循环
    val manualReload: () -> Unit = {
        autoReloaded = false
        windowRecoveries = 0
        reload()
    }

    // 线路全部失败时自动重新解析一次（只自动一次，直到真正播起来或用户手动重试）
    LaunchedEffect(reloadToken) {
        if (reloadToken > 0) reload()
    }

    // 出错自动换线路；全部线路失败后尝试重新解析房间
    DisposableEffect(exoPlayer, currentStreams) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    errorRes = null
                    autoReloaded = false
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // 同步真实播放意图：生命周期自动暂停、耳机拔出 / 音频焦点丢失等 ExoPlayer 自行暂停时，
                // 自绘的播放/暂停按钮图标也能跟着变（仍在播时 playing 保持 true）
                playing = playWhenReady
            }

            override fun onPlayerError(e: PlaybackException) {
                buffering = false
                // 直播窗口过期：回到直播点后重新 prepare，不切换线路、不算线路失败
                if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && windowRecoveries < 2) {
                    windowRecoveries += 1
                    exoPlayer.seekToDefaultPosition()
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = true
                    return
                }
                val next = index + 1
                if (next < currentStreams.size) {
                    index = next
                } else if (!autoReloaded && onReload != null) {
                    autoReloaded = true
                    reloadToken += 1
                } else {
                    errorRes = R.string.live_player_error
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose { exoPlayer.removeListener(listener) }
    }

    // 媒体源准备：等一帧再 prepare，避开进页面的转场卡顿（和 ui/PlayerScreen 的做法一致）
    LaunchedEffect(index, retryToken, currentStreams) {
        val stream = currentStreams.getOrNull(index) ?: return@LaunchedEffect
        errorRes = null
        windowRecoveries = 0
        val started = runCatching {
            withFrameNanos { }
            exoPlayer.setMediaSource(buildMediaSource(context, stream))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
            playing = true
        }.isSuccess
        if (!started) {
            errorRes = R.string.live_player_error
        } else {
            onPlayed(stream)
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim)
        ) {
            if (currentStreams.isEmpty()) {
                EmptyStreamHint(noteRes = currentNoteRes, onClose = onClose, modifier = Modifier.align(Alignment.Center))
            } else if (portrait) {
                // 竖屏：播放器定高在上（16:9 容器内按平台原始比例 FIT），信息区在下方独立滚动，不挤压画面
                Column(modifier = Modifier.fillMaxSize()) {
                    LivePlayerSurface(
                        exoPlayer = exoPlayer,
                        room = currentRoom,
                        streams = currentStreams,
                        selectedIndex = index,
                        playing = playing,
                        onTogglePlay = onTogglePlay,
                        buffering = buffering,
                        errorRes = errorRes,
                        onRetry = manualReload,
                        onSelect = { target ->
                            if (target != index) {
                                buffering = true
                                index = target
                            }
                        },
                        onClose = onClose,
                        // 竖屏：清晰度 chip 已挪到下方信息区，画面上不再叠一排按钮
                        showQualityOverlay = false,
                        isFullscreen = false,
                        onToggleFullscreen = toggleFullscreen,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                    )
                    LiveInfoPanel(
                        room = currentRoom,
                        streams = currentStreams,
                        selectedIndex = index,
                        onSelectStream = { target ->
                            if (target != index) {
                                buffering = true
                                index = target
                            }
                        },
                        onRefreshRequested = manualReload,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                }
            } else {
                // 横屏 / 全屏：保持原来的整屏播放器，信息区不显示（顶栏底栏仍由系统栏隐藏兜住）
                LivePlayerSurface(
                    exoPlayer = exoPlayer,
                    room = currentRoom,
                    streams = currentStreams,
                    selectedIndex = index,
                    playing = playing,
                    onTogglePlay = onTogglePlay,
                    buffering = buffering,
                    errorRes = errorRes,
                    onRetry = manualReload,
                    onSelect = { target ->
                        if (target != index) {
                            buffering = true
                            index = target
                        }
                    },
                    onClose = onClose,
                    isFullscreen = true,
                    onToggleFullscreen = toggleFullscreen,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

/**
 * 播放器层：PlayerView + 顶部返回条 + 缓冲圈 + 错误重试 + 线路切换。
 * 抽成独立 Composable 是为了竖屏（定高在上）和横屏（整屏）复用同一套逻辑，行为与改造前一致。
 */
@Composable
private fun LivePlayerSurface(
    exoPlayer: ExoPlayer,
    room: LiveRoom,
    streams: List<LiveStream>,
    selectedIndex: Int,
    playing: Boolean,
    onTogglePlay: () -> Unit,
    buffering: Boolean,
    errorRes: Int?,
    onRetry: () -> Unit,
    onSelect: (Int) -> Unit,
    onClose: () -> Unit,
    showQualityOverlay: Boolean = true,
    isFullscreen: Boolean = false,
    onToggleFullscreen: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    // 横屏（独占全屏）默认不显示顶栏/清晰度/控制条：点一下画面才出现，2.6 秒后自动收起
    var chromeVisible by remember { mutableStateOf(true) }
    val interactionSource = remember { MutableInteractionSource() }
    LaunchedEffect(isFullscreen, chromeVisible) {
        if (isFullscreen && chromeVisible) {
            delay(2600)
            chromeVisible = false
        }
    }
    // 竖屏始终显示；横屏跟随点击状态
    val showChrome = chromeVisible || !isFullscreen
    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    // 关掉 media3 自带控制条：它的进度条会横在画面底部，直播场景没有 seek 意义
                    // 播放/暂停与全屏改用自绘的 PlayerControlBar（右下角）
                    useController = false
                    // 画面比例交给 PlayerView，不自己算宽高
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    player = exoPlayer
                }
            },
            update = { view -> view.player = exoPlayer }
        )

        // 横屏时加一层透明点击区切换控制条显隐；控件在它之后绘制，点击仍由控件优先处理
        if (isFullscreen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null
                    ) { chromeVisible = !chromeVisible }
            )
        }

        val fallbackTitle = stringResource(R.string.live_player_title_fallback)
        if (showChrome) {
            TopOverlay(
                title = if (room.title.isBlank()) fallbackTitle else room.title,
                onClose = onClose,
                onToggleFullscreen = onToggleFullscreen,
                isFullscreen = isFullscreen,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }

        if (buffering && errorRes == null) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(40.dp),
                color = MaterialTheme.colorScheme.primary
            )
        }

        errorRes?.let { res ->
            PlaybackErrorOverlay(
                messageRes = res,
                onRetry = onRetry,
                onClose = onClose,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        if (showChrome) {
            PlayerControlBar(
                playing = playing,
                isFullscreen = isFullscreen,
                onTogglePlay = onTogglePlay,
                onToggleFullscreen = onToggleFullscreen,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 8.dp, bottom = 8.dp)
            )
        }

        if (streams.size > 1 && showQualityOverlay && showChrome) {
            QualitySwitcher(
                streams = streams,
                selected = selectedIndex,
                onSelect = onSelect,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp)
            )
        }
    }
}

@Composable
private fun TopOverlay(
    title: String,
    onClose: () -> Unit,
    onToggleFullscreen: () -> Unit,
    isFullscreen: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            // 渐变遮罩：只压暗顶部一条，不再用整块不透明条盖住画面
            .background(
                Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.42f), Color.Transparent)
                )
            )
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onClose) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.live_player_back),
                tint = Color.White
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 4.dp)
        )
        // 用户明确要求「给播放器加个横屏按钮」，顶栏右侧固定放一个，任何屏幕方向都在原位
        IconButton(onClick = onToggleFullscreen) {
            Icon(
                imageVector = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                contentDescription = stringResource(
                    if (isFullscreen) R.string.live_player_exit_fullscreen else R.string.live_player_fullscreen
                ),
                tint = Color.White
            )
        }
    }
}

@Composable
private fun PlayerControlBar(
    playing: Boolean,
    isFullscreen: Boolean,
    onTogglePlay: () -> Unit,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color.Black.copy(alpha = 0.42f))
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onTogglePlay, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = stringResource(
                    if (playing) R.string.live_player_pause else R.string.live_action_play
                ),
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }
        IconButton(onClick = onToggleFullscreen, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                contentDescription = stringResource(
                    if (isFullscreen) R.string.live_player_exit_fullscreen else R.string.live_player_fullscreen
                ),
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun QualitySwitcher(
    streams: List<LiveStream>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val autoLabel = stringResource(R.string.live_quality_auto)
        streams.forEachIndexed { i, stream ->
            FilterChip(
                selected = i == selected,
                onClick = { onSelect(i) },
                label = {
                    Text(
                        text = if (stream.quality.isBlank()) autoLabel else stream.quality,
                        maxLines = 1
                    )
                }
            )
        }
    }
}

@Composable
private fun PlaybackErrorOverlay(
    messageRes: Int,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(messageRes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.size(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onRetry) { Text(stringResource(R.string.live_action_play)) }
            TextButton(onClick = onClose) { Text(stringResource(R.string.live_player_back)) }
        }
    }
}

@Composable
private fun EmptyStreamHint(noteRes: Int?, onClose: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(noteRes ?: R.string.live_error_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.size(8.dp))
        TextButton(onClick = onClose) { Text(stringResource(R.string.live_player_back)) }
    }
}

/**
 * 重新解析后尽量保持原来的清晰度；没有同档时按平台偏好挑起播线路（虎牙 FLV，其它 HLS）。
 * 纯函数，便于单测。
 */
internal fun liveReloadIndex(platform: String, old: LiveStream?, list: List<LiveStream>): Int {
    if (list.isEmpty()) return 0
    old?.let { prev ->
        val sameQuality = list.indexOfFirst { it.quality == prev.quality }
        if (sameQuality >= 0) return sameQuality
    }
    val target = if (platform == LiveHttp.PLATFORM_HUYA) {
        list.indexOfFirst { it.isFlv }
    } else {
        list.indexOfFirst { it.isHls }
    }
    return if (target >= 0) target else 0
}

/**
 * 按容器类型挑媒体源。
 *
 * HLS：HlsMediaSource，走平台原生的分片清单，最稳。
 * FLV：ProgressiveMediaSource + DefaultExtractorsFactory（内置 FlvExtractor）做「伪直播」式拉流。
 *      【风险提示】FLV 这条路**未经真机验证**：Media3 1.5.x 的 FlvExtractor 对国内 CDN 的 flv
 *      拉流（长连接 + 不定时长 + 偶发丢包）并不保证能持续播放，也不支持 seek 之外的直播语义。
 *      如果实测不工作，v1 的结论是「只保 HLS」，把虎牙也降级为提示不支持播放（详见 docs/handoff/H5.md）。
 *      这里的 runCatching 只是兜底，不让它 crash 整个直播模式。
 */
private fun buildMediaSource(context: Context, stream: LiveStream): MediaSource {
    val httpFactory = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        // 平台防盗链：B 站要 Referer、虎牙要 iPhone UA、斗鱼要 Referer，缺一个就 403
        .setDefaultRequestProperties(stream.headers)
    val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
    val item = MediaItem.fromUri(stream.url)
    return if (stream.isHls) {
        HlsMediaSource.Factory(dataSourceFactory).createMediaSource(item)
    } else {
        ProgressiveMediaSource.Factory(dataSourceFactory, DefaultExtractorsFactory())
            .createMediaSource(item)
    }
}

/**
 * 镜像 ui/PlayerScreen.kt 的私有 applySystemBars：那边是 private 且 ui/ 不在本次写入范围，
 * 所以这里复制一份等价实现，行为保持一致（隐藏系统栏 + 允许滑动临时唤出）。
 */
private fun applySystemBars(activity: Activity?, hide: Boolean) {
    val act = activity ?: return
    val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
    if (hide) {
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    } else {
        controller.show(WindowInsetsCompat.Type.systemBars())
    }
}

private fun Context.findHostActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
