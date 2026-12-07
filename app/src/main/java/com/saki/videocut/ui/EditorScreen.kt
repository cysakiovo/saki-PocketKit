@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.saki.videocut.ui

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.saki.videocut.AppViewModel
import com.saki.videocut.R
import com.saki.videocut.FileKind
import com.saki.videocut.UiState
import com.saki.videocut.media.EditSpec
import com.saki.videocut.media.FrameGrabber
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.max
import kotlin.math.min
import androidx.compose.ui.platform.LocalConfiguration

private enum class EditorTool(@StringRes val titleRes: Int) {
    CLIP(R.string.editor_section_clip),
    PICTURE(R.string.editor_section_picture),
    COLOR(R.string.editor_section_color),
    SPEED_AUDIO(R.string.editor_section_speed_audio),
    WATERMARK(R.string.editor_section_watermark),
    CONCAT(R.string.editor_section_concat)
}

@Composable
fun EditorScreen(file: File, state: UiState, vm: AppViewModel) {
    val context = LocalContext.current
    var spec by remember { mutableStateOf(EditSpec()) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var concat by remember { mutableStateOf(emptyList<File>()) }
    var tool by remember { mutableStateOf(EditorTool.CLIP) }
    var menuOpen by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubMs by remember { mutableLongStateOf(0L) }
    val snackbar = remember { SnackbarHostState() }

    val player = remember(file) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            playWhenReady = false
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }

    LaunchedEffect(file) {
        durationMs = runCatching { FrameGrabber.durationMs(file) }.getOrDefault(0L)
    }
    LaunchedEffect(player) {
        while (true) {
            positionMs = player.currentPosition.coerceAtLeast(0L)
            isPlaying = player.isPlaying
            delay(200)
        }
    }
    LaunchedEffect(spec.speed) {
        player.setPlaybackSpeed(spec.speed.coerceIn(0.25f, 4f))
    }
    LaunchedEffect(spec.mute, spec.volume) {
        player.volume = if (spec.mute) 0f else spec.volume.coerceIn(0f, 1f)
    }
    LaunchedEffect(state.message) {
        val m = state.message
        if (!m.isNullOrBlank()) {
            snackbar.showSnackbar(m)
            vm.clearMessage()
        }
    }

    val maxMs = max(durationMs, 1L)
    val startMs = spec.startMs.coerceIn(0L, maxMs)
    val endMs = if (spec.endMs < 0L) maxMs else spec.endMs.coerceIn(0L, maxMs)
    val rangeStartMs = min(startMs, endMs)
    val rangeEndMs = max(startMs, endMs)
    val candidates = state.files.filter {
        it.kind == FileKind.VIDEO && it.file.absolutePath != file.absolutePath
    }
    val busy = state.task != null

    Scaffold(
        // 页面底色透明，让根部的自定义背景透出
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = { vm.goHome() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.editor_back))
                    }
                },
                actions = {
                    Button(
                        onClick = { vm.exportEdited(file, spec, concat) },
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        Text(stringResource(R.string.editor_export_video), maxLines = 1, softWrap = false)
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.editor_more))
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_export_concat), maxLines = 1) },
                                enabled = !busy,
                                onClick = {
                                    menuOpen = false
                                    vm.exportEdited(file, spec, concat)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_capture_frame), maxLines = 1) },
                                enabled = !busy,
                                onClick = {
                                    menuOpen = false
                                    vm.grabFrame(file, positionMs)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_extract_audio), maxLines = 1) },
                                enabled = !busy,
                                onClick = {
                                    menuOpen = false
                                    vm.extractAudio(file)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_reset_all), maxLines = 1) },
                                onClick = {
                                    menuOpen = false
                                    spec = EditSpec()
                                    concat = emptyList()
                                }
                            )
                        }
                    }
                },
                // 顶栏用不透明工具条底色，文字与图标用工具条文字色
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = LocalBarColor.current,
                    titleContentColor = LocalOnBar.current,
                    navigationIconContentColor = LocalOnBar.current,
                    actionIconContentColor = LocalOnBar.current
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            // 任务条出现时垫一层不透明工具条底色；没有任务时高度为零
            Column(modifier = Modifier.background(LocalBarColor.current)) {
                TaskBar(
                    task = state.task,
                    onCancel = { vm.cancelTask() },
                    minimized = state.taskMinimized,
                    onMinimize = if (state.taskFloatEnabled) ({ vm.minimizeTask() }) else null
                )
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .padding(pad)
                .fillMaxSize()
        ) {
            // 面板与预览高度按屏幕高度取比例，不写死；矮屏（横屏手机）整体收紧
            val screenH = LocalConfiguration.current.screenHeightDp
            val shortScreen = screenH < 480
            val panelMin = (screenH * 0.24f).dp.coerceIn(130.dp, 220.dp)
            val panelMax = (screenH * 0.42f).dp.coerceIn(170.dp, 360.dp)

            // 1. 预览区：留边 + 圆角 + 黑底，按剩余高度自适应
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .heightIn(min = if (shortScreen) 72.dp else 120.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            this.player = player
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // 2. 时间轴条：播放控制 + 进度 + 剪辑区间 + 三个小按钮
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { if (isPlaying) player.pause() else player.play() }
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) stringResource(R.string.editor_pause) else stringResource(R.string.editor_play),
                            // 图标直接印在背景层上，颜色跟随背景明暗
                            tint = LocalOnBackground.current
                        )
                    }
                    Text(
                        text = formatDuration(positionMs) + " / " + formatDuration(durationMs),
                        style = MaterialTheme.typography.bodySmall,
                        // 文字直接印在背景层上，颜色跟随背景明暗
                        color = LocalOnBackground.current,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    Slider(
                        value = (if (scrubbing) scrubMs else positionMs).coerceIn(0L, maxMs).toFloat(),
                        onValueChange = { v ->
                            scrubbing = true
                            scrubMs = v.toLong()
                        },
                        onValueChangeFinished = {
                            player.seekTo(scrubMs)
                            positionMs = scrubMs
                            scrubbing = false
                        },
                        valueRange = 0f..maxMs.toFloat(),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.editor_start_time, formatDuration(startMs)),
                        style = MaterialTheme.typography.labelSmall,
                        // 文字直接印在背景层上，颜色跟随背景明暗
                        color = LocalOnBackground.current,
                        maxLines = 1
                    )
                    Text(
                        text = stringResource(R.string.editor_end_time, formatDuration(endMs)),
                        style = MaterialTheme.typography.labelSmall,
                        // 文字直接印在背景层上，颜色跟随背景明暗
                        color = LocalOnBackground.current,
                        maxLines = 1
                    )
                }
                RangeSlider(
                    value = rangeStartMs.toFloat()..rangeEndMs.toFloat(),
                    onValueChange = { r ->
                        val s = r.start.toLong()
                        val e = r.endInclusive.toLong()
                        spec = spec.copy(
                            startMs = if (s <= 0L) -1L else s,
                            endMs = if (e >= maxMs) -1L else e
                        )
                    },
                    valueRange = 0f..maxMs.toFloat(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(onClick = { spec = spec.copy(startMs = positionMs) }) {
                        Text(stringResource(R.string.editor_set_start), maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(onClick = { spec = spec.copy(endMs = positionMs) }) {
                        Text(stringResource(R.string.editor_set_end), maxLines = 1, softWrap = false)
                    }
                    TextButton(onClick = { spec = spec.copy(startMs = -1L, endMs = -1L) }) {
                        Text(stringResource(R.string.editor_reset), maxLines = 1, softWrap = false)
                    }
                }
            }

            // 3. 工具面板：只显示当前选中的分组
            val panelScrollState = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = panelMin, max = panelMax)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(panelScrollState)
                ) {
                    when (tool) {
                        EditorTool.CLIP -> SectionCard(stringResource(R.string.editor_section_clip)) {
                            LabeledSlider(
                                label = stringResource(R.string.editor_label_start),
                                value = startMs.toFloat(),
                                range = 0f..maxMs.toFloat(),
                                valueText = formatDuration(startMs),
                                onChange = { v ->
                                    val ms = v.toLong()
                                    spec = spec.copy(startMs = if (ms <= 0L) -1L else ms)
                                }
                            )
                            LabeledSlider(
                                label = stringResource(R.string.editor_label_end),
                                value = endMs.toFloat(),
                                range = 0f..maxMs.toFloat(),
                                valueText = formatDuration(endMs),
                                onChange = { v ->
                                    val ms = v.toLong()
                                    spec = spec.copy(endMs = if (ms >= maxMs) -1L else ms)
                                }
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(onClick = { spec = spec.copy(startMs = positionMs) }) {
                                    Text(stringResource(R.string.editor_set_start), maxLines = 1, softWrap = false)
                                }
                                OutlinedButton(onClick = { spec = spec.copy(endMs = positionMs) }) {
                                    Text(stringResource(R.string.editor_set_end), maxLines = 1, softWrap = false)
                                }
                                TextButton(onClick = { spec = spec.copy(startMs = -1L, endMs = -1L) }) {
                                    Text(stringResource(R.string.editor_reset), maxLines = 1, softWrap = false)
                                }
                            }
                        }

                        EditorTool.PICTURE -> SectionCard(stringResource(R.string.editor_section_picture)) {
                            Text(stringResource(R.string.editor_crop_ratio), style = MaterialTheme.typography.labelMedium)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val ratios = listOf(
                                    0f to stringResource(R.string.editor_original),
                                    16f / 9f to "16:9",
                                    9f / 16f to "9:16",
                                    1f to "1:1",
                                    4f / 3f to "4:3"
                                )
                                ratios.forEach { pair ->
                                    FilterChip(
                                        selected = spec.cropAspect == pair.first,
                                        onClick = { spec = spec.copy(cropAspect = pair.first) },
                                        label = { Text(pair.second, maxLines = 1, softWrap = false) }
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(stringResource(R.string.editor_rotate), style = MaterialTheme.typography.labelMedium)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(0, 90, 180, 270).forEach { deg ->
                                    FilterChip(
                                        selected = spec.rotateDegrees == deg,
                                        onClick = { spec = spec.copy(rotateDegrees = deg) },
                                        label = { Text(deg.toString() + "°", maxLines = 1, softWrap = false) }
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.editor_mirror_horizontal), maxLines = 1, modifier = Modifier.weight(1f))
                                Switch(
                                    checked = spec.flipHorizontal,
                                    onCheckedChange = { spec = spec.copy(flipHorizontal = it) }
                                )
                            }
                            Text(stringResource(R.string.editor_output_resolution), style = MaterialTheme.typography.labelMedium)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val heights = listOf(0 to stringResource(R.string.editor_original), 1080 to "1080p", 720 to "720p", 480 to "480p")
                                heights.forEach { pair ->
                                    FilterChip(
                                        selected = spec.targetHeight == pair.first,
                                        onClick = { spec = spec.copy(targetHeight = pair.first) },
                                        label = { Text(pair.second, maxLines = 1, softWrap = false) }
                                    )
                                }
                            }
                        }

                        EditorTool.COLOR -> SectionCard(stringResource(R.string.editor_section_color)) {
                            LabeledSlider(
                                label = stringResource(R.string.editor_brightness),
                                value = spec.brightness,
                                range = -1f..1f,
                                valueText = formatFloat(spec.brightness),
                                onChange = { spec = spec.copy(brightness = it) }
                            )
                            LabeledSlider(
                                label = stringResource(R.string.editor_contrast),
                                value = spec.contrast,
                                range = 0f..2f,
                                valueText = formatFloat(spec.contrast),
                                onChange = { spec = spec.copy(contrast = it) }
                            )
                            LabeledSlider(
                                label = stringResource(R.string.editor_saturation),
                                value = spec.saturation,
                                range = 0f..2f,
                                valueText = formatFloat(spec.saturation),
                                onChange = { spec = spec.copy(saturation = it) }
                            )
                        }

                        EditorTool.SPEED_AUDIO -> SectionCard(stringResource(R.string.editor_section_speed_audio)) {
                            LabeledSlider(
                                label = stringResource(R.string.editor_playback_speed),
                                value = spec.speed,
                                range = 0.25f..4f,
                                valueText = formatFloat(spec.speed) + "x",
                                onChange = { spec = spec.copy(speed = it) }
                            )
                            LabeledSlider(
                                label = stringResource(R.string.editor_volume),
                                value = spec.volume,
                                range = 0f..2f,
                                valueText = formatFloat(spec.volume),
                                onChange = { spec = spec.copy(volume = it) }
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.editor_mute), maxLines = 1, modifier = Modifier.weight(1f))
                                Switch(
                                    checked = spec.mute,
                                    onCheckedChange = { spec = spec.copy(mute = it) }
                                )
                            }
                        }

                        EditorTool.WATERMARK -> SectionCard(stringResource(R.string.editor_section_watermark)) {
                            OutlinedTextField(
                                value = spec.watermarkText,
                                onValueChange = { spec = spec.copy(watermarkText = it) },
                                label = { Text(stringResource(R.string.editor_watermark_text), maxLines = 1) },
                                placeholder = { Text(stringResource(R.string.editor_watermark_placeholder)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        EditorTool.CONCAT -> SectionCard(stringResource(R.string.editor_section_concat)) {
                            if (candidates.isEmpty()) {
                                Text(stringResource(R.string.editor_no_concat_files), style = MaterialTheme.typography.bodySmall)
                            } else {
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    candidates.forEach { f ->
                                        val selected = concat.any { it.absolutePath == f.file.absolutePath }
                                        FilterChip(
                                            selected = selected,
                                            onClick = {
                                                concat = if (selected) {
                                                    concat.filterNot { it.absolutePath == f.file.absolutePath }
                                                } else {
                                                    concat + f.file
                                                }
                                            },
                                            label = { Text(f.name.take(14), maxLines = 1, softWrap = false) },
                                            // 选中态用提示色做底，文字取提示色上的可读色
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = LocalHintColor.current,
                                                selectedLabelColor = onAccentColor(LocalHintColor.current)
                                            )
                                        )
                                    }
                                }
                            }
                            if (concat.isNotEmpty()) {
                                Text(
                                    text = stringResource(R.string.editor_concat_selected, concat.size),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
                VerticalScrollHint(panelScrollState, Modifier.align(Alignment.CenterEnd))
            }

            // 工具条上方的提示色分隔线，让工具条与页面内容区分开
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(LocalHintColor.current)
            )

            // 4. 工具标签行
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LocalBarColor.current)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EditorTool.values().forEach { t ->
                    FilterChip(
                        selected = tool == t,
                        onClick = { tool = t },
                        label = { Text(stringResource(t.titleRes), maxLines = 1, softWrap = false) },
                        colors = FilterChipDefaults.filterChipColors(
                            // 未选中：透明底 + 工具条文字色；选中：提示色底 + 提示色上的可读色
                            containerColor = Color.Transparent,
                            labelColor = LocalOnBar.current.copy(alpha = 0.6f),
                            selectedContainerColor = LocalHintColor.current,
                            selectedLabelColor = onAccentColor(LocalHintColor.current)
                        )
                    )
                }
            }
        }
    }
}
