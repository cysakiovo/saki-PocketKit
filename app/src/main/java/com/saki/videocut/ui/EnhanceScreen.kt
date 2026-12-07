package com.saki.videocut.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.R
import com.saki.videocut.ErrorInfo
import com.saki.videocut.FEEDBACK_QQ
import com.saki.videocut.LocalFile
import com.saki.videocut.TaskProgress
import com.saki.videocut.UiState
import com.saki.videocut.data.LocalStore
import com.saki.videocut.enhance.EnhanceJob
import com.saki.videocut.enhance.EnhanceMath
import com.saki.videocut.enhance.EnhanceNative
import com.saki.videocut.enhance.EnhanceTuning
import java.io.File
import kotlin.math.roundToInt

/** 自定义帧率在 fpsChoice 里的哨兵值 */
private const val CUSTOM_FPS = -1

/** 目标帧率预设；不高于源帧率的会被置灰 */
private val FPS_PRESETS = listOf(60, 90, 120)

/** 超分倍率：0 表示关闭 */
private val UPSCALE_OPTIONS = listOf(0f to "关闭", 1.5f to "1.5x", 2.0f to "2.0x")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EnhanceScreen(file: File, state: UiState, vm: AppViewModel) {
    val context = LocalContext.current
    val info = state.enhanceInfo
    val bench = state.enhanceBenchmark
    val busy = state.task != null
    val srcFps = info?.fps ?: 0f

    // 参数状态：换文件即重置
    // fpsChoice：0 = 关闭补帧，60/90/120 = 预设，CUSTOM_FPS = 自定义
    var fpsChoice by remember(file) { mutableStateOf(0) }
    var customFps by remember(file) { mutableStateOf(60f) }
    var upscale by remember(file) { mutableStateOf(0f) }
    var denoise by remember(file) { mutableStateOf(false) }
    var preview by remember(file) { mutableStateOf(false) }
    var autoPicked by remember(file) { mutableStateOf(false) }

    // 探测完成后自动选最小的可用预设；之后若当前选择变得不合法则退回关闭
    LaunchedEffect(srcFps) {
        if (srcFps <= 0f) return@LaunchedEffect
        if (!autoPicked) {
            autoPicked = true
            fpsChoice = FPS_PRESETS.firstOrNull { it > srcFps + 0.01f } ?: 0
            return@LaunchedEffect
        }
        val cur = fpsChoice
        if (cur > 0) {
            val curFps = if (cur == CUSTOM_FPS) customFps else cur.toFloat()
            if (curFps <= srcFps + 0.01f) fpsChoice = 0
        }
    }

    val pickedFps = when (fpsChoice) {
        0 -> 0f
        CUSTOM_FPS -> customFps
        else -> fpsChoice.toFloat()
    }
    // 目标帧率不高于源帧率时不补帧
    val targetFps = if (pickedFps > srcFps + 0.01f) pickedFps else 0f
    val job = EnhanceJob(
        input = file,
        targetFps = targetFps,
        upscaleFactor = upscale,
        denoise = denoise && upscale > 0f,
        previewSeconds = if (preview) 5 else 0
    )
    val estimate = info?.let {
        EnhanceMath.estimate(it, job, bench?.msPerFrame ?: 0f, it.videoBitrate)
    }
    val nothingToDo = targetFps <= 0f && upscale <= 0f

    // Android 13+ 需要运行时通知权限；无论是否授权都继续，区别只是有没有通知
    val notifyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        vm.startEnhance(job)
    }
    val onStart = {
        val needPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        if (needPermission) {
            notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.startEnhance(job)
        }
    }

    Scaffold(
        // 页面底色透明，让根部的自定义背景透出
        containerColor = Color.Transparent,
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.enhance_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = { vm.goHome() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.enhance_back))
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
                // 顶栏与页面内容之间的提示色分隔线
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(LocalHintColor.current)
                )
            }
        },
        bottomBar = {
            // 底栏用不透明工具条底色
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LocalBarColor.current)
            ) {
                // 底栏上方的提示色分隔线
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(LocalHintColor.current)
                )
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    TaskBar(task = state.task, onCancel = { vm.cancelEnhance() })
                    // 失败态：进度条停在最后一次的阶段与百分比，下方给红色错误卡片（不消失、不走全局 Snackbar）
                    val enhanceError = state.enhanceError
                    if (enhanceError != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        EnhanceFailurePanel(
                            error = enhanceError,
                            frozen = state.enhanceFailedTask,
                            onRestart = {
                                vm.clearEnhanceError()
                                onStart()
                            },
                            onClear = { vm.clearEnhanceError() }
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(
                            onClick = onStart,
                            enabled = info != null && !busy && !nothingToDo,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (state.enhanceRunning) stringResource(R.string.enhance_processing) else stringResource(R.string.enhance_start))
                        }
                        OutlinedButton(
                            onClick = { vm.cancelEnhance() },
                            enabled = busy || state.enhanceRunning,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.enhance_cancel))
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    HintText(stringResource(R.string.enhance_hint_output_new_file))
                    if (state.enhanceBackgroundRisk) {
                        Spacer(modifier = Modifier.height(2.dp))
                        HintText(stringResource(R.string.enhance_hint_keep_foreground))
                    }
                }
            }
        }
    ) { pad ->
        val enhanceScrollState = rememberScrollState()
        Box(
            modifier = Modifier
                .padding(pad)
                .fillMaxSize()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(enhanceScrollState)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // ---- 源信息 ----
                SectionCard(title = stringResource(R.string.enhance_section_source)) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    if (info == null) {
                        HintText(if (state.enhanceProbing) stringResource(R.string.enhance_probing) else stringResource(R.string.enhance_probe_failed))
                    } else {
                        InfoRow(stringResource(R.string.enhance_label_resolution), info.width.toString() + " x " + info.height)
                        InfoRow(stringResource(R.string.enhance_label_fps), formatFloat(info.fps) + " fps")
                        if (info.isVfr) {
                            HintText(stringResource(R.string.enhance_hint_vfr))
                        }
                        InfoRow(stringResource(R.string.enhance_label_duration), formatDuration(info.durationMs))
                        InfoRow(
                            stringResource(R.string.enhance_label_bitrate),
                            if (info.videoBitrate > 0L) (info.videoBitrate / 1000L).toString() + " kbps" else stringResource(R.string.enhance_unknown)
                        )
                        val codecNameText = info.codecName.ifBlank { stringResource(R.string.enhance_unknown) }
                        InfoRow(
                            stringResource(R.string.enhance_label_codec),
                            stringResource(
                                if (info.hasAudio) R.string.enhance_codec_with_audio else R.string.enhance_codec_no_audio,
                                codecNameText
                            )
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(
                        onClick = { vm.refreshEnhanceInfo() },
                        enabled = !state.enhanceProbing
                    ) {
                        Text(if (state.enhanceProbing) stringResource(R.string.enhance_detecting) else stringResource(R.string.enhance_reprobe))
                    }
                }

                // ---- 补帧 ----
                SectionCard(title = stringResource(R.string.enhance_section_interpolation)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = fpsChoice == 0,
                            onClick = { fpsChoice = 0 },
                            enabled = !busy,
                            label = { Text(stringResource(R.string.enhance_off)) },
                            // 选中态用提示色做底，文字取提示色上的可读色
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = LocalHintColor.current,
                                selectedLabelColor = onAccentColor(LocalHintColor.current)
                            )
                        )
                        FPS_PRESETS.forEach { preset ->
                            // 不高于源帧率的预设不可选
                            val usable = info == null || preset > srcFps + 0.01f
                            FilterChip(
                                selected = fpsChoice == preset,
                                onClick = { fpsChoice = preset },
                                enabled = usable && !busy,
                                label = { Text(preset.toString()) },
                                // 选中态用提示色做底，文字取提示色上的可读色
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = LocalHintColor.current,
                                    selectedLabelColor = onAccentColor(LocalHintColor.current)
                                )
                            )
                        }
                        FilterChip(
                            selected = fpsChoice == CUSTOM_FPS,
                            onClick = { fpsChoice = CUSTOM_FPS },
                            enabled = !busy,
                            label = { Text(stringResource(R.string.enhance_custom)) },
                            // 选中态用提示色做底，文字取提示色上的可读色
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = LocalHintColor.current,
                                selectedLabelColor = onAccentColor(LocalHintColor.current)
                            )
                        )
                    }
                    if (fpsChoice == CUSTOM_FPS) {
                        Spacer(modifier = Modifier.height(8.dp))
                        LabeledSlider(
                            label = stringResource(R.string.enhance_label_target_fps),
                            value = customFps,
                            range = 24f..120f,
                            valueText = customFps.roundToInt().toString() + " fps",
                            steps = 95,
                            onChange = { customFps = it.roundToInt().toFloat() }
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    if (info == null) {
                        HintText(stringResource(R.string.enhance_hint_need_info_for_fps))
                    } else if (targetFps > 0f) {
                        InfoRow(stringResource(R.string.enhance_label_ratio), formatFloat(targetFps / srcFps) + " x")
                        InfoRow(
                            stringResource(R.string.enhance_label_synthetic_per_second),
                            EnhanceMath.syntheticPerSecond(srcFps, targetFps).toString() + " " + stringResource(R.string.enhance_unit_frames)
                        )
                    } else {
                        HintText(if (fpsChoice == 0) stringResource(R.string.enhance_hint_interp_off) else stringResource(R.string.enhance_hint_target_too_low))
                    }
                }

                // ---- 画质增强 ----
                SectionCard(title = stringResource(R.string.enhance_section_upscale)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        UPSCALE_OPTIONS.forEach { option ->
                            val factor = option.first
                            FilterChip(
                                selected = upscale == factor,
                                onClick = {
                                    upscale = factor
                                    if (factor <= 0f) denoise = false
                                },
                                enabled = !busy,
                                label = { Text(option.second) },
                                // 选中态用提示色做底，文字取提示色上的可读色
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = LocalHintColor.current,
                                    selectedLabelColor = onAccentColor(LocalHintColor.current)
                                )
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    HintText(stringResource(R.string.enhance_hint_slow_use_preview))
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.enhance_denoise), style = MaterialTheme.typography.bodyMedium)
                            HintText(stringResource(R.string.enhance_hint_denoise_upscale_only))
                        }
                        Switch(
                            checked = denoise && upscale > 0f,
                            onCheckedChange = { denoise = it },
                            enabled = upscale > 0f && !busy
                        )
                    }
                }

                // ---- 预览 ----
                // ---- 高级（C3：CPU 推理调优）----
                SectionCard(title = stringResource(R.string.enhance_section_advanced)) {
                    Text(stringResource(R.string.enhance_threads), style = MaterialTheme.typography.bodyMedium)
                    HintText(stringResource(R.string.enhance_hint_threads_auto))
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = state.enhanceThreads == EnhanceTuning.THREADS_AUTO,
                            onClick = { vm.setEnhanceThreads(EnhanceTuning.THREADS_AUTO) },
                            enabled = !busy,
                            label = { Text(EnhanceTuning.threadChoiceLabel(EnhanceTuning.THREADS_AUTO)) },
                            // 选中态用提示色做底，文字取提示色上的可读色
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = LocalHintColor.current,
                                selectedLabelColor = onAccentColor(LocalHintColor.current)
                            )
                        )
                        EnhanceTuning.threadOptions(state.enhanceDetectedCores).forEach { n ->
                            FilterChip(
                                selected = state.enhanceThreads == n,
                                onClick = { vm.setEnhanceThreads(n) },
                                enabled = !busy,
                                label = { Text(n.toString()) },
                                // 选中态用提示色做底，文字取提示色上的可读色
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = LocalHintColor.current,
                                    selectedLabelColor = onAccentColor(LocalHintColor.current)
                                )
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.enhance_fp16_title), style = MaterialTheme.typography.bodyMedium)
                            HintText(stringResource(R.string.enhance_hint_fp16))
                        }
                        Switch(
                            checked = state.enhanceFp16,
                            onCheckedChange = { vm.setEnhanceFp16(it) },
                            enabled = !busy && state.enhanceFp16Supported
                        )
                    }
                    if (!state.enhanceFp16Supported) {
                        HintText(stringResource(R.string.enhance_hint_fp16_unsupported))
                    }
                    val fp16Notice = state.enhanceFp16Notice
                    if (fp16Notice != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        HintText(fp16Notice)
                        TextButton(onClick = { vm.dismissEnhanceFp16Notice() }) {
                            Text(stringResource(R.string.enhance_got_it))
                        }
                    }
                }

                SectionCard(title = stringResource(R.string.enhance_section_preview)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.enhance_preview_first_5s), style = MaterialTheme.typography.bodyMedium)
                            HintText(stringResource(R.string.enhance_hint_preview))
                        }
                        Switch(
                            checked = preview,
                            onCheckedChange = { preview = it },
                            enabled = !busy
                        )
                    }
                }

                // ---- 预估 ----
                SectionCard(title = stringResource(R.string.enhance_section_estimate)) {
                    OutlinedButton(
                        onClick = { vm.runEnhanceBenchmark(job) },
                        enabled = info != null && !busy
                    ) {
                        Text(if (state.enhanceBenchmarking) stringResource(R.string.enhance_benchmarking) else stringResource(R.string.enhance_run_benchmark))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    if (bench == null) {
                        HintText(stringResource(R.string.enhance_hint_no_benchmark))
                    } else if (bench.ok) {
                        InfoRow(stringResource(R.string.enhance_label_ms_per_frame), formatFloat(bench.msPerFrame) + " ms")
                        InfoRow(stringResource(R.string.enhance_label_backend), backendName(bench.backend))
                    } else {
                        HintText(stringResource(R.string.enhance_benchmark_failed, bench.message))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    if (estimate == null) {
                        HintText(stringResource(R.string.enhance_hint_need_info_for_estimate))
                    } else {
                        if (bench != null && bench.ok) {
                            InfoRow(stringResource(R.string.enhance_label_estimated_time), formatDuration((estimate.seconds * 1000f).toLong()))
                        } else {
                            HintText(stringResource(R.string.enhance_hint_run_benchmark_first))
                        }
                        InfoRow(stringResource(R.string.enhance_label_output_resolution), estimate.outWidth.toString() + " x " + estimate.outHeight)
                        InfoRow(stringResource(R.string.enhance_label_output_frames), formatCount(estimate.totalOutFrames.toLong()))
                        InfoRow(stringResource(R.string.enhance_label_estimated_size), formatBytes(estimate.estBytes))
                        HintText(stringResource(R.string.enhance_hint_estimate_rough))
                    }
                }

                // ---- 完成 ----
                val out = state.enhanceOutput
                if (out != null) {
                    SectionCard(title = stringResource(R.string.enhance_section_done)) {
                        Text(
                            text = out.name,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        HintText(out.absolutePath)
                        HintText(stringResource(R.string.enhance_hint_new_file_untouched))
                        Spacer(modifier = Modifier.height(8.dp))
                        val local = LocalFile(out, LocalStore.kindOf(out), out.length(), out.lastModified())
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Button(onClick = { vm.saveToGallery(local) }) { Text(stringResource(R.string.enhance_save_to_gallery)) }
                            OutlinedButton(onClick = { vm.editFile(local) }) { Text(stringResource(R.string.enhance_go_edit)) }
                            TextButton(onClick = { vm.goHome() }) { Text(stringResource(R.string.enhance_back)) }
                        }
                    }
                }
            }
            VerticalScrollHint(enhanceScrollState, Modifier.align(Alignment.CenterEnd))
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.End
        )
    }
}

@Composable
private fun HintText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private fun backendName(backend: Int): String = when (backend) {
    EnhanceNative.BACKEND_VULKAN -> "Vulkan"
    EnhanceNative.BACKEND_CPU -> "CPU"
    else -> "不可用"
}

/**
 * 补帧 / 增强失败面板：失败态进度条（保留最后一次的阶段与百分比）+ 红色错误卡片。
 * 卡片含标题 / 原因 / 报错原文 / 复制群号 / 进群提示，以及「重新开始」「清除错误」。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EnhanceFailurePanel(
    error: ErrorInfo,
    frozen: TaskProgress?,
    onRestart: () -> Unit,
    onClear: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val red = MaterialTheme.colorScheme.error
    val onRed = MaterialTheme.colorScheme.onErrorContainer
    Column(modifier = Modifier.fillMaxWidth()) {
        // 失败态进度条：不再瞬间消失，停在最后一次的阶段与百分比
        if (frozen != null) {
            val percent = if (frozen.fraction >= 0f) {
                (frozen.fraction * 100f).roundToInt().coerceIn(0, 100)
            } else {
                -1
            }
            Text(
                text = frozen.label + " · " + stringResource(R.string.enhance_failed_suffix) +
                    if (percent >= 0) stringResource(R.string.enhance_failed_stopped_at, percent) else stringResource(R.string.enhance_failed_not_started),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalOnBar.current,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { if (percent >= 0) percent / 100f else 0f },
                modifier = Modifier.fillMaxWidth(),
                color = red
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
        // 红色错误卡片：标题 + 原因 + 报错原文 + 复制群号 + 进群提示
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 240.dp)
                .verticalScroll(rememberScrollState())
                .border(1.dp, red, RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(12.dp))
                .padding(12.dp)
        ) {
            Text(
                text = error.title,
                style = MaterialTheme.typography.titleMedium,
                color = onRed
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = error.reason,
                style = MaterialTheme.typography.bodyMedium,
                color = onRed
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.enhance_error_detail, error.detail),
                style = MaterialTheme.typography.bodySmall,
                color = onRed
            )
            if (error.advice.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = error.advice,
                    style = MaterialTheme.typography.bodySmall,
                    color = onRed
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.enhance_feedback_qq, FEEDBACK_QQ),
                style = MaterialTheme.typography.bodySmall,
                color = onRed
            )
            Text(
                text = stringResource(R.string.enhance_feedback_join_hint),
                style = MaterialTheme.typography.bodySmall,
                color = onRed
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(FEEDBACK_QQ))
                        copied = true
                    }
                ) {
                    Text(if (copied) stringResource(R.string.enhance_copied) else stringResource(R.string.enhance_copy_qq))
                }
                Button(onClick = onRestart) { Text(stringResource(R.string.enhance_restart)) }
                TextButton(onClick = onClear) { Text(stringResource(R.string.enhance_clear_error)) }
            }
        }
    }
}
