@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.saki.videocut.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.saki.videocut.AppViewModel
import com.saki.videocut.R
import com.saki.videocut.FileKind
import com.saki.videocut.UiState
import com.saki.videocut.media.EditSpec
import com.saki.videocut.media.FrameGrabber
import com.saki.videocut.media.buildPlayer
import com.saki.videocut.media.rememberPlayerLifecycle
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.max
import kotlin.math.min
import androidx.compose.ui.platform.LocalConfiguration


private const val FRAME_STEP_MS = 33L

// 撤销栈上限：超过后丢弃最早的快照
private const val UNDO_LIMIT = 20

// 一次编辑的快照：参数 + 拼接列表
private data class EditorSnapshot(val spec: EditSpec, val concat: List<File>)

// 连续拖动同一条滑杆只记一步：比较新旧参数，返回发生变化的字段名
private fun diffKey(old: EditSpec, new: EditSpec): String {
    val parts = mutableListOf<String>()
    if (old.startMs != new.startMs) parts += "start"
    if (old.endMs != new.endMs) parts += "end"
    if (old.cropAspect != new.cropAspect) parts += "aspect"
    if (old.rotateDegrees != new.rotateDegrees) parts += "rotate"
    if (old.flipHorizontal != new.flipHorizontal) parts += "flip"
    if (old.targetHeight != new.targetHeight) parts += "height"
    if (old.brightness != new.brightness) parts += "brightness"
    if (old.contrast != new.contrast) parts += "contrast"
    if (old.saturation != new.saturation) parts += "saturation"
    if (old.speed != new.speed) parts += "speed"
    if (old.volume != new.volume) parts += "volume"
    if (old.mute != new.mute) parts += "mute"
    if (old.watermarkText != new.watermarkText) parts += "watermark"
    return parts.joinToString("+")
}

@Composable
fun EditorScreen(file: File, state: UiState, vm: AppViewModel) {
    val context = LocalContext.current
    var spec by remember { mutableStateOf(EditSpec()) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var concat by remember { mutableStateOf(emptyList<File>()) }
    var tool by remember { mutableStateOf<EditorTool?>(null) }
    var clipBarOpen by remember { mutableStateOf(false) }
    var clipSelected by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var panelOpen by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var exportSheetOpen by remember { mutableStateOf(false) }

    // 撤销/重做快照栈：只存参数与拼接列表，不动播放器与导出链路
    val undoStack = remember { mutableStateListOf<EditorSnapshot>() }
    val redoStack = remember { mutableStateListOf<EditorSnapshot>() }
    var lastEditKey by remember { mutableStateOf<String?>(null) }

    // 所有参数写入统一走这里：记录撤销快照、清空重做栈
    val applyEdit: (EditSpec, List<File>) -> Unit = { newSpec, newConcat ->
        if (newSpec != spec || newConcat != concat) {
            val key = diffKey(spec, newSpec) + if (newConcat != concat) "+concat" else ""
            if (key != lastEditKey) {
                undoStack.add(EditorSnapshot(spec, concat))
                if (undoStack.size > UNDO_LIMIT) undoStack.removeAt(0)
            }
            redoStack.clear()
            lastEditKey = key
            spec = newSpec
            concat = newConcat
        }
    }
    val undo: () -> Unit = {
        if (undoStack.isNotEmpty()) {
            val snap = undoStack.removeAt(undoStack.lastIndex)
            redoStack.add(EditorSnapshot(spec, concat))
            spec = snap.spec
            concat = snap.concat
            lastEditKey = null
        }
    }
    val redo: () -> Unit = {
        if (redoStack.isNotEmpty()) {
            val snap = redoStack.removeAt(redoStack.lastIndex)
            undoStack.add(EditorSnapshot(spec, concat))
            spec = snap.spec
            concat = snap.concat
            lastEditKey = null
        }
    }

    val player = remember(file) {
        // 统一走 PlayerSupport：音频属性（媒体/电影）+ 音频焦点 + 耳机拔出自动暂停
        buildPlayer(context).apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            playWhenReady = false
        }
    }
    // 编辑器默认暂停起播：没在播时切后台不记自动暂停，回前台也不会自己播起来
    rememberPlayerLifecycle(player)
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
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

    val maxMs = max(durationMs, 1L)
    val startMs = spec.startMs.coerceIn(0L, maxMs)
    val endMs = if (spec.endMs < 0L) maxMs else spec.endMs.coerceIn(0L, maxMs)
    val rangeStartMs = min(startMs, endMs)
    val rangeEndMs = max(startMs, endMs)
    val candidates = state.files.filter {
        it.kind == FileKind.VIDEO && it.file.absolutePath != file.absolutePath
    }
    val busy = state.task != null
  val modifiedTools = remember(spec, concat) {
    EditorTool.values().filter { it.isModified(spec, concat.size) }.toSet()
  }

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
                    IconButton(onClick = undo, enabled = undoStack.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = stringResource(R.string.editor_undo))
                    }
                    IconButton(onClick = redo, enabled = redoStack.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = stringResource(R.string.editor_redo))
                    }
                    Button(
                        onClick = { exportSheetOpen = true },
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
                                    applyEdit(EditSpec(), emptyList())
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
        // 骨架：预览（限高）→ 播放控制 → 工作区（时间轴常驻 + 参数面板按需，可滚动）→ 分隔线 → 工具栏（一级/二级）
        val screenH = LocalConfiguration.current.screenHeightDp
        val shortScreen = screenH < 480
        // 横屏（矮屏）给工作区让位：预览限高更小，保证时间轴轨道完整可见
        val previewMaxH = if (shortScreen) {
            (screenH * 0.24f).dp.coerceIn(84.dp, 160.dp)
        } else {
            (screenH * 0.36f).dp.coerceIn(180.dp, 320.dp)
        }

        // 1. 预览区：手势（单击播放/暂停、双击全屏、横滑 seek）+ 缓冲指示
        EditorPreview(
            player = player,
            positionMs = positionMs,
            durationMs = durationMs,
            isPlaying = isPlaying,
            buffering = buffering,
            fullscreen = fullscreen,
            onFullscreenChange = { fullscreen = it },
            onTogglePlay = { if (isPlaying) player.pause() else player.play() },
            volume = if (spec.mute) 0f else spec.volume,
            onVolumeChange = { v -> applyEdit(spec.copy(volume = v, mute = false), concat) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (shortScreen) 84.dp else 140.dp, max = previewMaxH)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )

        // 2. 播放控制行：时间码 + 上一帧/播放/下一帧 + 全屏
        EditorTransportBar(
            positionMs = positionMs,
            durationMs = durationMs,
            isPlaying = isPlaying,
            onPrevFrame = {
                player.pause()
                player.seekTo((positionMs - FRAME_STEP_MS).coerceAtLeast(0L))
            },
            onTogglePlay = { if (isPlaying) player.pause() else player.play() },
            onNextFrame = {
                player.pause()
                player.seekTo((positionMs + FRAME_STEP_MS).coerceAtMost(maxMs))
            },
            onFullscreen = { fullscreen = true },
            compact = shortScreen,
            modifier = Modifier.fillMaxWidth()
        )

        // 3+4. 工作区：时间轴常驻 + 参数面板按需展开；整体可滚动，横屏或长面板不再溢出
        val workScrollState = rememberScrollState()
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(workScrollState)
            ) {
                // 时间轴：片段点选后才出现两端拖柄
                FrameTimelineTrack(
                    file = file,
                    durationMs = durationMs,
                    positionMs = positionMs,
                    isPlaying = isPlaying,
                    rangeStartMs = rangeStartMs,
                    rangeEndMs = rangeEndMs,
                    selected = clipSelected,
                    onSelectedChange = { clipSelected = it },
                    onSeekPreview = { ms -> player.seekTo(ms.coerceIn(0L, maxMs)) },
                    onSeekCommit = { ms -> player.seekTo(ms.coerceIn(0L, maxMs)) },
                    onRangeChange = { s, e ->
                        applyEdit(
                            spec.copy(
                                startMs = if (s <= 0L) -1L else s,
                                endMs = if (e >= maxMs) -1L else e
                            ),
                            concat
                        )
                    },
                    showHint = !shortScreen,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                )

                // 参数面板：按需展开，不遮挡预览
                val currentTool = tool
                if (panelOpen && currentTool != null) {
                    EditorToolPanel(
                        tool = currentTool,
                        spec = spec,
                        maxMs = maxMs,
                        positionMs = positionMs,
                        candidates = candidates,
                        concat = concat,
                        onSpecChange = { applyEdit(it, concat) },
                        onConcatChange = { applyEdit(spec, it) },
                        onCollapse = { panelOpen = false }
                    )
                }
            }
            VerticalScrollHint(workScrollState, Modifier.align(Alignment.CenterEnd))
        }

        // 工具条上方的提示色分隔线，让工具条与页面内容区分开
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(LocalHintColor.current)
        )

        // 5. 工具栏：剪辑进入二级栏，其余分组直接展开面板；再点一次收起
        if (tool == EditorTool.CLIP && clipBarOpen && !panelOpen) {
            EditorClipBar(
                hasRange = spec.startMs >= 0L || spec.endMs >= 0L,
                onSetStart = {
                    applyEdit(spec.copy(startMs = positionMs), concat)
                    clipSelected = true
                },
                onSetEnd = {
                    applyEdit(spec.copy(endMs = positionMs), concat)
                    clipSelected = true
                },
                onResetRange = {
                    applyEdit(spec.copy(startMs = -1L, endMs = -1L), concat)
                    clipSelected = false
                },
                onFineTune = { panelOpen = true },
                onBack = {
                    clipBarOpen = false
                    tool = null
                    clipSelected = false
                },
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            EditorToolBar(
                selected = if (panelOpen || clipBarOpen) tool else null,
                modified = modifiedTools,
                onSelect = { t ->
                    if (t == tool && (panelOpen || clipBarOpen)) {
                        panelOpen = false
                        clipBarOpen = false
                        tool = null
                    } else {
                        tool = t
                        if (t == EditorTool.CLIP) {
                            clipBarOpen = true
                            panelOpen = false
                            clipSelected = true
                        } else {
                            clipBarOpen = false
                            panelOpen = true
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
        }
    }

    // 导出参数面板：底部弹出，只调分辨率与确认导出
    if (exportSheetOpen) {
        ModalBottomSheet(onDismissRequest = { exportSheetOpen = false }) {
            EditorExportSheet(
                spec = spec,
                concatCount = concat.size,
                rangeText = formatDuration(rangeEndMs - rangeStartMs),
                busy = busy,
                onTargetHeight = { h -> applyEdit(spec.copy(targetHeight = h), concat) },
                onConfirm = {
                    exportSheetOpen = false
                    vm.exportEdited(file, spec, concat)
                },
                onCancel = { exportSheetOpen = false }
            )
        }
    }
}
