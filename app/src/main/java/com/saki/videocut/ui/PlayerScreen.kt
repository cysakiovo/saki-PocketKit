@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.saki.videocut.ui

import android.app.Activity
import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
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
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.saki.videocut.AppViewModel
import com.saki.videocut.ErrorInfo
import com.saki.videocut.R
import com.saki.videocut.util.ErrorCatalog
import com.saki.videocut.util.ErrorKind
import com.saki.videocut.PlaySource
import com.saki.videocut.UiState
import com.saki.videocut.media.LocalFileInfo
import com.saki.videocut.media.LocalMediaInfo
import com.saki.videocut.media.LocalVideoInfo
import com.saki.videocut.media.buildPlayer
import com.saki.videocut.media.rememberPlayerLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun PlayerScreen(source: PlaySource, state: UiState, vm: AppViewModel) {
    val context = LocalContext.current
    val activity = context as? Activity
    val configuration = LocalConfiguration.current
    // 横屏：左播放器 + 右信息栏；竖屏：上播放器 + 下信息
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    var error by remember(source) { mutableStateOf<ErrorInfo?>(null) }
    var fullscreen by remember(source) { mutableStateOf(false) }

    val player = remember(source) {
        // 统一走 PlayerSupport：音频属性（媒体/电影）+ 音频焦点 + 耳机拔出自动暂停
        buildPlayer(context).apply {
            addListener(object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) {
                    error = ErrorCatalog.fromThrowable(
                        context,
                        e,
                        ErrorCatalog.SOURCE_PLAYER,
                        ErrorCatalog.stageLabel(context, R.string.error_stage_playback)
                    )
                }
            })
        }
    }

    // 切后台自动暂停、回前台仅恢复「自动暂停」；用户手动暂停不自动恢复
    rememberPlayerLifecycle(player)

    // 媒体源构建 + prepare 挪到首帧之后：原来写在 composition 的 remember 里同步跑，
    // 进入播放页的第一帧要等它做完才出，转场会明显卡一下。
    LaunchedEffect(player) {
        withFrameNanos { }
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(source.headers)
        // DefaultHttpDataSource 只认 http/https，file:// 一定会失败；
        // 包一层 DefaultDataSource 才能播「本地」页里下载好的文件。
        val dataFactory = DefaultDataSource.Factory(context, http)
        val factory = ProgressiveMediaSource.Factory(dataFactory)
        val hlsFactory = HlsMediaSource.Factory(http)
        val local = source.localFile
        val video = source.videoUrl
        val audio = source.audioUrl
        val direct = source.directUrl
        val isHls = { u: String ->
            source.container == "m3u8" || u.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
        }
        val one = { u: String ->
            if (isHls(u)) hlsFactory.createMediaSource(MediaItem.fromUri(u))
            else factory.createMediaSource(MediaItem.fromUri(u))
        }
        val mediaSource: MediaSource? = when {
            local != null -> factory.createMediaSource(MediaItem.fromUri(Uri.fromFile(local)))
            video != null && audio != null -> MergingMediaSource(one(video), one(audio))
            direct != null -> one(direct)
            video != null -> one(video)
            audio != null -> one(audio)
            else -> null
        }
        if (mediaSource != null) {
            player.setMediaSource(mediaSource)
            player.prepare()
            player.playWhenReady = true
        } else {
            error = ErrorCatalog.fromKind(
                context,
                ErrorKind.NO_PLAYABLE_URL,
                ErrorCatalog.SOURCE_PLAYER,
                ErrorCatalog.stageLabel(context, R.string.error_stage_playback)
            )
        }
    }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    // 全屏时隐藏系统栏；退出全屏或离开页面时恢复成应用自身的沉浸式设置
    DisposableEffect(fullscreen) {
        applySystemBars(activity, hide = fullscreen || state.appearance.immersive)
        onDispose { applySystemBars(activity, hide = state.appearance.immersive) }
    }

    // 返回键先退出全屏，再交给外层的返回首页
    BackHandler(enabled = fullscreen) { fullscreen = false }

    if (fullscreen) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            PlayerArea(
                player = player,
                error = error,
                fullscreen = true,
                onToggleFullscreen = { fullscreen = false },
                modifier = Modifier.fillMaxSize()
            )
        }
    } else {
        Scaffold(
            // 让自定义背景层透出来，信息区文字才能按背景亮度取色
            containerColor = Color.Transparent,
            topBar = {
                Column {
                    TopAppBar(
                        title = { Text(source.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        navigationIcon = {
                            IconButton(onClick = { vm.goHome() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.player_back))
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = barSurfaceColor(1f),
                            titleContentColor = LocalOnBar.current,
                            navigationIconContentColor = LocalOnBar.current,
                            actionIconContentColor = LocalOnBar.current
                        )
                    )
                }
            }
        ) { pad ->
            if (landscape) {
                // 横屏两栏：左播放器占满高度（不强制 16:9，竖屏视频按原比例 fit），右信息栏可上下滑动
                Row(
                    modifier = Modifier
                        .padding(pad)
                        .fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    PlayerArea(
                        player = player,
                        error = error,
                        fullscreen = false,
                        onToggleFullscreen = { fullscreen = true },
                        modifier = Modifier
                            .weight(1.5f)
                            .fillMaxHeight()
                    )
                    val infoScrollState = rememberScrollState()
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(infoScrollState)
                        ) {
                            PageSwitchCard(source, state, vm)
                            PlayerInfo(source, state)
                            LocalFileInfoCard(source, state)
                        }
                        VerticalScrollHint(infoScrollState, Modifier.align(Alignment.CenterEnd))
                    }
                }
            } else {
                val pageScrollState = rememberScrollState()
                Box(
                    modifier = Modifier
                        .padding(pad)
                        .fillMaxSize()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(pageScrollState)
                    ) {
                        PlayerArea(
                            player = player,
                            error = error,
                            fullscreen = false,
                            onToggleFullscreen = { fullscreen = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                        )
                        PageSwitchCard(source, state, vm)
                        PlayerInfo(source, state)
                        LocalFileInfoCard(source, state)
                    }
                    VerticalScrollHint(pageScrollState, Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }
}

/** 播放器区域：视频按原始比例 fit（竖屏视频不拉伸），右下角浮一个全屏切换按钮 */
/** 分P切换条：在线预览时重新取该分P的播放地址，本地播放时直接换成同帖的另一个文件 */
@Composable
private fun PageSwitchCard(source: PlaySource, state: UiState, vm: AppViewModel) {
    if (source.pageLabels.size < 2) return
    val online = source.localFile == null
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                MaterialTheme.colorScheme.surface.copy(
                    alpha = state.appearance.playerInfoAlpha.coerceIn(0f, 1f)
                )
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.player_parts),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.width(8.dp))
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(source.pageLabels) { i, label ->
                    FilterChip(
                        selected = i == source.pageIndex,
                        onClick = {
                            if (online) vm.previewPage(i) else vm.playLocalSibling(i)
                        },
                        label = {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    )
                }
            }
            if (online && state.task != null) {
                Spacer(modifier = Modifier.width(8.dp))
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
private fun PlayerArea(
    player: ExoPlayer,
    error: ErrorInfo?,
    fullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier
) {
    Box(modifier = modifier.background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = true
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    this.player = player
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        val err = error
        if (err != null) {
            ErrorBar(
                info = err,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(16.dp)
            )
        }
        IconButton(
            onClick = onToggleFullscreen,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .background(Color(0x66000000), CircleShape)
        ) {
            Icon(
                imageVector = if (fullscreen) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                contentDescription = if (fullscreen) stringResource(R.string.player_exit_fullscreen) else stringResource(R.string.player_fullscreen),
                tint = Color.White
            )
        }
    }
}

/** 标题 / 统计 / 简介等信息栏，横竖屏共用 */
@Composable
private fun PlayerInfo(source: PlaySource, state: UiState) {
    val info = state.info
    // 信息区垫一层纯色卡片（不透明度可在「个性化」里调），文字改用卡片上的 onSurface，
    // 不再直接印在背景图上，避免自定义背景太花时看不清
    val onBg = MaterialTheme.colorScheme.onSurface
    val onBgDim = onBg.copy(alpha = 0.7f)
    val cardModifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 6.dp)
        .clip(RoundedCornerShape(16.dp))
        .background(
            MaterialTheme.colorScheme.surface.copy(
                alpha = state.appearance.playerInfoAlpha.coerceIn(0f, 1f)
            )
        )
        .padding(16.dp)
    if (source.localFile != null || info == null) {
        Column(
            modifier = cardModifier,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                source.title,
                style = MaterialTheme.typography.titleMedium,
                color = onBg
            )
            Text(
                stringResource(R.string.player_local_file),
                style = MaterialTheme.typography.bodySmall,
                color = onBgDim
            )
        }
    } else {
        Column(
            modifier = cardModifier,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(info.title, style = MaterialTheme.typography.titleLarge, color = onBg)

            val platformName = info.platform.displayName()
            val meta = buildString {
                append(platformName)
                if (info.ownerName.isNotBlank()) append(" · ").append(info.ownerName)
                if (info.durationSec > 0) append(" · ").append(formatDuration(info.durationSec * 1000L))
                if (info.pages.size > 1) {
                    append(" · P").append(state.pageIndex + 1).append("/").append(info.pages.size)
                }
            }
            Text(
                meta,
                style = MaterialTheme.typography.bodyMedium,
                color = onBgDim
            )

            val pub = formatDateTime(info.pubTime)
            if (pub.isNotEmpty()) {
                Text(
                    stringResource(R.string.player_publish_time, pub),
                    style = MaterialTheme.typography.bodyMedium,
                    color = onBgDim
                )
            }

            val stats = info.stats
            if (!stats.isEmpty) {
                val items = listOf(
                    stringResource(R.string.player_stat_views) to stats.views,
                    stringResource(R.string.player_stat_danmaku) to stats.danmaku,
                    stringResource(R.string.player_stat_likes) to stats.likes,
                    stringResource(R.string.player_stat_coins) to stats.coins,
                    stringResource(R.string.player_stat_favorites) to stats.favorites,
                    stringResource(R.string.player_stat_replies) to stats.replies,
                    stringResource(R.string.player_stat_shares) to stats.shares
                ).filter { it.second > 0L }
                if (items.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        items.forEach { (label, value) -> StatItem(label, value) }
                    }
                }
            }

            val stream = state.play?.streamFor(state.selectedQn)
            val quality = stream?.label.orEmpty()
            if (quality.isNotBlank()) {
                Text(
                    stringResource(R.string.player_current_quality, quality),
                    style = MaterialTheme.typography.bodyMedium,
                    color = onBgDim
                )
            }

            if (info.desc.isNotBlank()) {
                var expanded by remember(info.title, info.desc) { mutableStateOf(false) }
                Text(
                    text = info.desc,
                    style = MaterialTheme.typography.bodyMedium,
                    color = onBg,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis
                )
                if (info.desc.length > 60) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) stringResource(R.string.player_collapse) else stringResource(R.string.player_expand_all))
                    }
                }
            } else {
                Text(
                    stringResource(R.string.player_no_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = onBgDim
                )
            }
        }
    }
}

/** 隐藏 / 恢复系统栏；activity 为空（预览等）时什么都不做 */
private fun applySystemBars(activity: Activity?, hide: Boolean) {
    val act = activity ?: return
    val ctl = WindowCompat.getInsetsController(act.window, act.window.decorView)
    if (hide) {
        ctl.hide(WindowInsetsCompat.Type.systemBars())
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    } else {
        ctl.show(WindowInsetsCompat.Type.systemBars())
    }
}

/** 本地文件信息块：跟在信息栏下方的空白处，只在本地文件来源时出现，不挡视频与控制条 */
@Composable
private fun LocalFileInfoCard(source: PlaySource, state: UiState) {
    val file = source.localFile ?: return
    var fileInfo by remember(file) { mutableStateOf<LocalFileInfo?>(null) }
    var mediaInfo by remember(file) { mutableStateOf<LocalMediaInfo?>(null) }
    var fileLoaded by remember(file) { mutableStateOf(false) }
    LaunchedEffect(file) {
        // 文件层面信息先出；媒体元数据慢一步再补，不挡首屏
        val info = withContext(Dispatchers.IO) { LocalVideoInfo.readFile(file) }
        fileInfo = info
        fileLoaded = true
        if (info != null) {
            mediaInfo = withContext(Dispatchers.IO) { LocalVideoInfo.readMedia(file) }
        }
    }
    // 与上面的信息栏同一套卡片样式：垫一层纯色，文字用卡片上的 onSurface
    val onBg = MaterialTheme.colorScheme.onSurface
    val onBgDim = onBg.copy(alpha = 0.7f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                MaterialTheme.colorScheme.surface.copy(
                    alpha = state.appearance.playerInfoAlpha.coerceIn(0f, 1f)
                )
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = stringResource(R.string.player_local_file_info),
            style = MaterialTheme.typography.labelLarge,
            color = onBg
        )
        val info = fileInfo
        if (info == null) {
            // 读不到（文件被删 / 无权限）只显示这句，不崩
            Text(
                text = if (fileLoaded) LocalVideoInfo.UNREADABLE else stringResource(R.string.player_reading),
                style = MaterialTheme.typography.bodySmall,
                color = onBgDim
            )
        } else {
            LocalInfoRow(stringResource(R.string.player_info_location), info.path)
            LocalInfoRow(stringResource(R.string.player_info_file_size), LocalVideoInfo.formatSize(info.sizeBytes))
            LocalInfoRow(stringResource(R.string.player_info_last_modified), LocalVideoInfo.formatLastModified(info.lastModifiedMs))
            val media = mediaInfo
            if (media != null) {
                // 媒体元数据拿不到就不显示这几行
                if (media.durationMs > 0L) {
                    LocalInfoRow(stringResource(R.string.player_info_duration), formatDuration(media.durationMs))
                }
                if (media.width > 0 && media.height > 0) {
                    LocalInfoRow(stringResource(R.string.player_info_resolution), LocalVideoInfo.formatResolution(media.width, media.height))
                }
                if (media.mimeType.isNotBlank()) {
                    LocalInfoRow(stringResource(R.string.player_info_codec), LocalVideoInfo.formatCodec(media.mimeType))
                }
            }
        }
    }
}

/** 信息块里的一行：左边小字标签，右边可换行的值（路径很长时自己折行） */
@Composable
private fun LocalInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            modifier = Modifier.width(72.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun StatItem(label: String, value: Long) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(
            formatCount(value),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = LocalHintColor.current
        )
    }
}
