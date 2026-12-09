// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 cysakiovo
// H3
package com.saki.videocut.photo.batch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import com.saki.videocut.egg.EggLines
import com.saki.videocut.egg.EggScene
import com.saki.videocut.photo.core.ImgSize
import com.saki.videocut.photo.core.OverlayMath
import com.saki.videocut.photoeditor.decode.MemoryBudget
import com.saki.videocut.photoeditor.decode.SafeBitmapDecoder
import com.saki.videocut.photoeditor.exif.ExifTools
import com.saki.videocut.photoeditor.ops.BitmapOps
import com.saki.videocut.photoeditor.ops.OutputFormat
import com.saki.videocut.photoeditor.ui.PhotoChip
import com.saki.videocut.photoeditor.ui.PhotoProgressBar
import com.saki.videocut.ui.textPlateBackground
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * H3 图片批量处理入口。
 *
 * 流程：选图（最多 [BatchEngine.MAX_ITEMS] 张）-> 选操作 -> 预览（以第一张为基准）
 * -> 执行 -> 汇总。所有输出都另存副本，原图只读。
 *
 * @param innerPadding 由宿主传入的窗口内边距（env.innerPadding），与 photoeditor 的
 * bottomInnerPadding 语义一致，只不过这里用 PaddingValues 一次给全边距
 */
@Composable
fun BatchScreen(innerPadding: PaddingValues, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // ---- 可保活状态（旋转/进程重建后仍可用） ----
    var opName by rememberSaveable { mutableStateOf(BatchOpKind.Compress.name) }
    var quality by rememberSaveable { mutableStateOf(80) }
    var formatName by rememberSaveable { mutableStateOf(OutputFormat.JPEG.name) }
    var longEdgeText by rememberSaveable { mutableStateOf("0") }
    var watermarkText by rememberSaveable { mutableStateOf("") }
    var anchor by rememberSaveable { mutableStateOf(OverlayMath.ANCHOR_BOTTOM_RIGHT) }
    var widthRatio by rememberSaveable { mutableStateOf(0.25f) }
    var opacity by rememberSaveable { mutableStateOf(1f) }
    var stickerUri by rememberSaveable { mutableStateOf("") }
    var renamePattern by rememberSaveable { mutableStateOf("{name}_{n}") }
    var uris by rememberSaveable { mutableStateOf(ArrayList<String>()) }
    var successCount by rememberSaveable { mutableStateOf(-1) }
    var failureLines by rememberSaveable { mutableStateOf(ArrayList<String>()) }

    // ---- 运行期状态（不保活，避免恢复出一个假进度） ----
    var running by remember { mutableStateOf(false) }
    var cancelRequested by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var doneCount by remember { mutableStateOf(0) }
    var totalCount by remember { mutableStateOf(0) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var previewFailed by remember { mutableStateOf(false) }
    var aspectPlan by remember { mutableStateOf<BatchAspectPlan?>(null) }

    val op = BatchOpKind.fromName(opName)
    val format = remember(formatName) {
        runCatching { OutputFormat.valueOf(formatName) }.getOrDefault(OutputFormat.JPEG)
    }
    val params = BatchParams(
        op = op,
        quality = quality,
        format = format,
        resizeLongEdge = longEdgeText.toIntOrNull() ?: 0,
        watermarkText = watermarkText,
        anchor = anchor,
        overlayWidthRatio = widthRatio,
        overlayOpacity = opacity,
        stickerUri = stickerUri,
        renamePattern = renamePattern,
    )

    val toastUnavailable = stringResource(R.string.batch_pick_unavailable)
    val issueNoSelection = stringResource(R.string.batch_issue_no_selection)
    val issueWatermark = stringResource(R.string.batch_issue_watermark)
    val issueSticker = stringResource(R.string.batch_issue_sticker)
    val issuePattern = stringResource(R.string.batch_issue_pattern)
    val exportEmpty = stringResource(R.string.batch_export_empty)
    val failGeneric = stringResource(R.string.batch_fail_generic)

    // ---- 选择器 ----
    val pickImages = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(BatchEngine.MAX_ITEMS)
    ) { picked ->
        if (!picked.isNullOrEmpty()) {
            val merged = LinkedHashSet<String>()
            uris.forEach { merged.add(it) }
            picked.forEach { merged.add(it.toString()) }
            uris = ArrayList(merged.take(BatchEngine.MAX_ITEMS))
            successCount = -1
            failureLines = ArrayList()
        }
    }
    val pickSticker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { picked -> if (picked != null) stickerUri = picked.toString() }

    fun message(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    /** 协程统一兜底：任何未预期异常都不许穿透到 Compose/主线程（会把进程直接带走）。 */
    fun guardedLaunch(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                running = false
                cancelRequested = false
                message(failGeneric)
            }
        }
    }

    // 重命名示例名：displayName 要走 ContentResolver 跨进程查询，
    // 不能在 composition 里同步调用，改到协程 + IO 线程，并按兜底名降级。
    val sampleFallback = "IMG_0001.jpg"
    var renameSample by remember { mutableStateOf(sampleFallback) }
    val sampleSource = if (op == BatchOpKind.Rename) uris.firstOrNull() else null
    LaunchedEffect(sampleSource, renamePattern) {
        if (op != BatchOpKind.Rename) {
            renameSample = sampleFallback
            return@LaunchedEffect
        }
        renameSample = withContext(Dispatchers.IO) {
            runCatching {
                val original = sampleSource?.let { raw ->
                    BatchRunner.displayName(context, Uri.parse(raw))
                } ?: sampleFallback
                BatchEngine.renamedName(
                    originalName = original,
                    index = 0,
                    startAt = BatchEngine.RENAME_START_AT,
                    pattern = renamePattern,
                    dateYmd = BatchRunner.today(),
                )
            }.getOrDefault(sampleFallback)
        }
    }

    // ---- 预览：只依赖第一张 + 参数，切换选中项不会让预览跳变 ----
    val previewKey = listOf(
        uris.firstOrNull() ?: "",
        opName,
        quality.toString(),
        formatName,
        longEdgeText,
        watermarkText,
        anchor,
        widthRatio.toString(),
        opacity.toString(),
        stickerUri,
        running.toString(),
    ).joinToString("|")
    LaunchedEffect(previewKey) {
        val first = uris.firstOrNull()
        if (running) return@LaunchedEffect
        if (first.isNullOrBlank()) {
            previewBitmap?.let { if (!it.isRecycled) it.recycle() }
            previewBitmap = null
            previewFailed = false
            return@LaunchedEffect
        }
        val built = withContext(Dispatchers.IO) { buildPreview(context, Uri.parse(first), params) }
        previewBitmap?.let { if (!it.isRecycled) it.recycle() }
        previewBitmap = built
        previewFailed = built == null
    }
    DisposableEffect(Unit) {
        onDispose {
            previewBitmap?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    // ---- 执行 ----
    val launchRun: (List<String>) -> Unit = { targets ->
        if (targets.isNotEmpty()) {
            running = true
            cancelRequested = false
            progress = 0f
            doneCount = 0
            totalCount = targets.size
            successCount = -1
            failureLines = ArrayList()
            val snapshot = params
            guardedLaunch {
                val items = withContext(Dispatchers.IO) {
                    targets.map { raw ->
                        val uri = Uri.parse(raw)
                        BatchItem(uri, BatchRunner.displayName(context, uri))
                    }
                }
                val names = withContext(Dispatchers.IO) {
                    BatchRunner.planNames(context, items, snapshot, BatchRunner.today())
                }
                val outcome = BatchRunner.run(
                    context = context,
                    items = items,
                    names = names,
                    params = snapshot,
                    shouldCancel = { cancelRequested },
                ) { done, total ->
                    doneCount = done
                    totalCount = total
                    progress = BatchEngine.progress(done, total)
                }
                successCount = outcome.saved.size
                failureLines = ArrayList(outcome.failures.map { it.name + "|" + it.reason })
                running = false
                cancelRequested = false
            }
        }
    }

    val requestStart: () -> Unit = {
        val issue = BatchEngine.validate(params, uris.size)
        if (issue != null) {
            message(
                when (issue) {
                    BatchIssue.NoSelection -> issueNoSelection
                    BatchIssue.MissingWatermarkText -> issueWatermark
                    BatchIssue.MissingSticker -> issueSticker
                    BatchIssue.EmptyPattern -> issuePattern
                }
            )
        } else {
            guardedLaunch {
                val sizes = withContext(Dispatchers.IO) {
                    uris.map { raw ->
                        ExifTools.effectiveSize(context, Uri.parse(raw)) ?: ImgSize(0, 0)
                    }
                }
                val plan = BatchEngine.aspectPlan(sizes)
                if (plan.mixed && plan.similarIndices.isNotEmpty()) {
                    aspectPlan = plan
                } else {
                    launchRun(uris)
                }
            }
        }
    }

    val exportFailures: () -> Unit = {
        if (failureLines.isEmpty()) {
            message(exportEmpty)
        } else {
            val failures = failureLines.mapIndexed { index, line ->
                val parts = line.split('|', limit = 2)
                BatchFailure(index, parts.firstOrNull().orEmpty(), parts.getOrElse(1) { "" })
            }
            guardedLaunch {
                val path = withContext(Dispatchers.IO) {
                    val file = File(context.cacheDir, "batch_failures_" + System.currentTimeMillis() + ".txt")
                    file.writeText(BatchEngine.failureReport(failures))
                    file.absolutePath
                }
                message(context.getString(R.string.batch_export_done, path))
            }
        }
    }

    // ---- UI ----
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                text = stringResource(R.string.batch_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(R.string.batch_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))

            if (running) {
                // C-egg: EggScene.COMPRESS_PROGRESS / EggScene.BATCH_RUNNING —— 同一槽位二选一：压缩任务用压缩梗，其余用批处理梗
                Text(
                    text = stringResource(
                        EggLines.textRes(
                            if (op == BatchOpKind.Compress) EggScene.COMPRESS_PROGRESS else EggScene.BATCH_RUNNING
                        )
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                )
                Spacer(Modifier.height(6.dp))
                PhotoProgressBar(
                    progress = progress,
                    label = stringResource(R.string.batch_running, doneCount, totalCount),
                    onCancel = { cancelRequested = true },
                )
                Spacer(Modifier.height(8.dp))
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    pickImages.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                }.onFailure { message(toastUnavailable) }
                            },
                            enabled = !running,
                        ) {
                            Text(
                                stringResource(
                                    if (uris.isEmpty()) R.string.batch_pick else R.string.batch_pick_again
                                )
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.batch_selected_count, uris.size, BatchEngine.MAX_ITEMS),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (uris.isNotEmpty() && !running) {
                            Spacer(Modifier.width(6.dp))
                            TextButton(
                                onClick = {
                                    uris = ArrayList()
                                    successCount = -1
                                    failureLines = ArrayList()
                                }
                            ) { Text(stringResource(R.string.batch_clear)) }
                        }
                    }
                }

                item {
                    SectionTitle(stringResource(R.string.batch_section_op))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(BatchOpKind.entries.toList()) { kind ->
                            PhotoChip(
                                text = stringResource(kind.labelRes),
                                selected = kind == op,
                                onClick = { if (!running) opName = kind.name },
                            )
                        }
                    }
                }

                item {
                    SectionTitle(stringResource(R.string.batch_section_params))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (op) {
                            BatchOpKind.Compress -> QualityRow(
                                label = stringResource(R.string.batch_param_quality, quality),
                                value = quality,
                                onChange = { quality = it },
                            )

                            BatchOpKind.Convert -> {
                                Text(
                                    text = stringResource(R.string.batch_param_format),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(OutputFormat.entries.toList()) { candidate ->
                                        PhotoChip(
                                            text = candidate.name,
                                            selected = candidate == format,
                                            onClick = { if (!running) formatName = candidate.name },
                                        )
                                    }
                                }
                            }

                            BatchOpKind.Resize -> OutlinedTextField(
                                value = longEdgeText,
                                onValueChange = { raw ->
                                    if (raw.length <= 5 && raw.all { it.isDigit() }) longEdgeText = raw
                                },
                                label = { Text(stringResource(R.string.batch_param_long_edge)) },
                                placeholder = { Text(stringResource(R.string.batch_param_long_edge_hint)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            BatchOpKind.Watermark -> {
                                OutlinedTextField(
                                    value = watermarkText,
                                    onValueChange = { watermarkText = it },
                                    label = { Text(stringResource(R.string.batch_param_watermark)) },
                                    placeholder = { Text(stringResource(R.string.batch_param_watermark_hint)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                AnchorRow(anchor = anchor, onAnchor = { anchor = it })
                                RatioRow(
                                    label = stringResource(
                                        R.string.batch_param_width,
                                        (widthRatio * 100f).toInt()
                                    ),
                                    value = widthRatio,
                                    range = 0.05f..0.9f,
                                    onChange = { widthRatio = it },
                                )
                                RatioRow(
                                    label = stringResource(
                                        R.string.batch_param_opacity,
                                        (opacity * 100f).toInt()
                                    ),
                                    value = opacity,
                                    range = 0.1f..1f,
                                    onChange = { opacity = it },
                                )
                            }

                            BatchOpKind.Sticker -> {
                                Text(
                                    text = stringResource(R.string.batch_param_sticker),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                pickSticker.launch(
                                                    PickVisualMediaRequest(
                                                        ActivityResultContracts.PickVisualMedia.ImageOnly
                                                    )
                                                )
                                            }.onFailure { message(toastUnavailable) }
                                        },
                                        enabled = !running,
                                    ) { Text(stringResource(R.string.batch_param_sticker_pick)) }
                                    Spacer(Modifier.width(10.dp))
                                    val stickerLabel = if (stickerUri.isBlank()) {
                                        stringResource(R.string.batch_param_sticker_empty)
                                    } else {
                                        stickerUri.substringAfterLast('/')
                                    }
                                    Text(
                                        text = stickerLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                AnchorRow(anchor = anchor, onAnchor = { anchor = it })
                                RatioRow(
                                    label = stringResource(
                                        R.string.batch_param_width,
                                        (widthRatio * 100f).toInt()
                                    ),
                                    value = widthRatio,
                                    range = 0.05f..0.9f,
                                    onChange = { widthRatio = it },
                                )
                                RatioRow(
                                    label = stringResource(
                                        R.string.batch_param_opacity,
                                        (opacity * 100f).toInt()
                                    ),
                                    value = opacity,
                                    range = 0.1f..1f,
                                    onChange = { opacity = it },
                                )
                            }

                            BatchOpKind.Rename -> {
                                OutlinedTextField(
                                    value = renamePattern,
                                    onValueChange = { renamePattern = it },
                                    label = { Text(stringResource(R.string.batch_param_pattern)) },
                                    placeholder = { Text(stringResource(R.string.batch_param_pattern_hint)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    text = stringResource(R.string.batch_param_pattern_preview, renameSample),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            BatchOpKind.StripExif -> Text(
                                text = stringResource(R.string.batch_strip_exif_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                item {
                    SectionTitle(stringResource(R.string.batch_section_preview))
                    Text(
                        text = stringResource(R.string.batch_preview_base),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 260.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                    ) {
                        val bitmap = previewBitmap
                        when {
                            bitmap != null && !bitmap.isRecycled -> Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 260.dp),
                                contentScale = ContentScale.Fit,
                            )

                            previewFailed -> Text(
                                text = stringResource(R.string.batch_preview_failed),
                                modifier = Modifier.padding(16.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            else -> Text(
                                text = stringResource(R.string.batch_preview_empty),
                                modifier = Modifier.padding(16.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (successCount >= 0) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer
                            ),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = stringResource(R.string.batch_result_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.batch_result_ok, successCount),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                if (failureLines.isNotEmpty()) {
                                    Text(
                                        text = stringResource(
                                            R.string.batch_result_fail,
                                            failureLines.size
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    TextButton(onClick = exportFailures) {
                                        Text(stringResource(R.string.batch_export_failures))
                                    }
                                    failureLines.take(3).forEach { line ->
                                        Text(
                                            text = line.replace('|', ' '),
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Button(
                onClick = requestStart,
                enabled = !running && uris.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.batch_start))
            }
        }
    }

    val plan = aspectPlan
    if (plan != null) {
        AlertDialog(
            onDismissRequest = { aspectPlan = null },
            title = { Text(stringResource(R.string.batch_aspect_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.batch_aspect_message))
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = {
                            val subset = plan.similarIndices.mapNotNull { index -> uris.getOrNull(index) }
                            aspectPlan = null
                            launchRun(subset)
                        }
                    ) { Text(stringResource(R.string.batch_aspect_similar)) }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        aspectPlan = null
                        launchRun(uris)
                    }
                ) { Text(stringResource(R.string.batch_aspect_all)) }
            },
            dismissButton = {
                TextButton(onClick = { aspectPlan = null }) {
                    Text(stringResource(R.string.batch_cancel))
                }
            },
        )
    }
}

/** 小节标题。 */
@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        modifier = Modifier.textPlateBackground(),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onBackground,
    )
}

/** 锚点选择行：九个锚点里挑常用的七个，够用又不挤。 */
@Composable
private fun AnchorRow(anchor: String, onAnchor: (String) -> Unit) {
    val options = listOf(
        OverlayMath.ANCHOR_TOP_LEFT to stringResource(R.string.batch_anchor_top_left),
        OverlayMath.ANCHOR_TOP_CENTER to stringResource(R.string.batch_anchor_top_center),
        OverlayMath.ANCHOR_TOP_RIGHT to stringResource(R.string.batch_anchor_top_right),
        OverlayMath.ANCHOR_CENTER to stringResource(R.string.batch_anchor_center),
        OverlayMath.ANCHOR_BOTTOM_LEFT to stringResource(R.string.batch_anchor_bottom_left),
        OverlayMath.ANCHOR_BOTTOM_CENTER to stringResource(R.string.batch_anchor_bottom_center),
        OverlayMath.ANCHOR_BOTTOM_RIGHT to stringResource(R.string.batch_anchor_bottom_right),
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.batch_param_anchor),
            modifier = Modifier.textPlateBackground(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(options) { option ->
                PhotoChip(
                    text = option.second,
                    selected = option.first == anchor,
                    onClick = { onAnchor(option.first) },
                )
            }
        }
    }
}

/** 比例滑杆（宽度占比 / 不透明度共用）。 */
@Composable
private fun RatioRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

/** 画质滑杆（1..100 整数）。 */
@Composable
private fun QualityRow(label: String, value: Int, onChange: (Int) -> Unit) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.toInt().coerceIn(1, 100)) },
            valueRange = 10f..100f,
        )
    }
}

/**
 * 预览位图：解码第一张 -> EXIF 转正 -> 缩放 -> 叠加水印/贴纸。
 *
 * 中间位图逐个回收，只把最终结果交给 UI；任何异常都返回 null（UI 显示占位文案）。
 */
private suspend fun buildPreview(context: Context, uri: Uri, params: BatchParams): Bitmap? =
    runCatching {
        var work = SafeBitmapDecoder.decodeForPreview(context, uri).bitmap
        val degrees = BatchEngine.rotationDegrees(ExifTools.orientation(context, uri))
        if (degrees != 0) {
            val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
            val rotated = Bitmap.createBitmap(work, 0, 0, work.width, work.height, matrix, true)
            if (rotated !== work) {
                work.recycle()
                work = rotated
            }
        }
        if (params.op == BatchOpKind.Resize) {
            val target = BatchEngine.targetSize(ImgSize(work.width, work.height), params.resizeLongEdge)
            if (target.isValid && (target.width != work.width || target.height != work.height)) {
                val resized = BitmapOps.resize(work, target.width, target.height)
                if (resized !== work) {
                    work.recycle()
                    work = resized
                }
            }
        }
        if (params.op.isOverlay) {
            val sticker = if (params.op == BatchOpKind.Sticker) {
                loadSticker(context, params.stickerUri)
            } else {
                null
            }
            val drawn = BatchRenderer.draw(work, params, sticker)
            if (drawn !== work) {
                work.recycle()
                work = drawn
            }
            sticker?.let { if (!it.isRecycled) it.recycle() }
        }
        work
    }.getOrNull()

/** 预览用贴纸解码。 */
private suspend fun loadSticker(context: Context, raw: String): Bitmap? {
    if (raw.isBlank()) return null
    val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
    return runCatching {
        SafeBitmapDecoder.decode(context, uri, MemoryBudget.PREVIEW_MAX_PIXELS).bitmap
    }.getOrNull()
}
