// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saki.videocut.photoeditor.PhotoViewModel
import com.saki.videocut.photoeditor.session.NormalizedRect
import com.saki.videocut.photoeditor.session.PhotoOp
import com.saki.videocut.photoeditor.session.summary
import com.saki.videocut.photo.crop.ImageCropper
import com.saki.videocut.photo.crop.ImageCropperState
import com.saki.videocut.photo.crop.model.AspectRatio
import com.saki.videocut.photo.crop.model.OutlineType
import com.saki.videocut.photo.crop.model.RectCropShape
import com.saki.videocut.photo.crop.model.aspectRatios
import com.saki.videocut.photo.crop.rememberImageCropperState
import com.saki.videocut.photo.crop.settings.CropDefaults
import com.saki.videocut.photo.crop.settings.CropOutlineProperty
import com.saki.videocut.photo.crop.settings.CropType

private enum class EditorPanel { Crop, Transform, Resize, Format, Exif }

/**
 * 修图编辑器入口：选图 -> 预览 -> 工具 -> 导出。
 *
 * H2a（task-6）换皮约定：本文件不自带背景，由调用方（[com.saki.videocut.photo.PhotoModeHost]）
 * 用 Surface(color = MaterialTheme.colorScheme.surface) 兜住，避免透出宿主的深色底。
 * 页面内颜色一律走 MaterialTheme.colorScheme，禁止再写死 Color(0xFF...)；
 * 布局与业务逻辑保持原样，不在本文件内做视觉改造。
 */
@Composable
fun PhotoEditor(bottomInnerPadding: Dp, modifier: Modifier = Modifier) {
    val viewModel: PhotoViewModel = viewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var panel by remember { mutableStateOf<EditorPanel?>(null) }

    val pickLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.onPicked(context, uris)
    }
    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("image/*")
    ) { uri ->
        if (uri != null) viewModel.exportToUri(context, uri)
    }

    val result = state.result
    if (panel == EditorPanel.Crop && result != null) {
        CropEditor(
            image = result,
            onCancel = { panel = null },
            onConfirm = { rect ->
                panel = null
                viewModel.applyOp(context, PhotoOp.Crop(rect))
            }
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(bottom = bottomInnerPadding)
    ) {

        if (state.queue.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { viewModel.select(context, state.index - 1) },
                    enabled = state.index > 0 && !state.busy
                ) { Text(stringResource(R.string.photo_editor_prev)) }
                Text(
                    text = (state.index + 1).toString() + " / " + state.queue.size,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
                TextButton(
                    onClick = { viewModel.select(context, state.index + 1) },
                    enabled = state.index < state.queue.size - 1 && !state.busy
                ) { Text(stringResource(R.string.photo_editor_next)) }
            }
        }

        val message = state.message
        if (message != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { viewModel.clearMessage() }) { Text(stringResource(R.string.photo_editor_ok)) }
            }
        }

        if (state.busy) {
            PhotoProgressBar(
                progress = state.progress,
                label = state.progressLabel,
                onCancel = { viewModel.cancel() }
            )
        }

        Box(
            modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            if (result != null) {
                Image(
                    bitmap = result,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(R.string.photo_editor_empty_hint),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    TextButton(
                        onClick = {
                            pickLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                    ) { Text(stringResource(R.string.photo_editor_pick)) }
                }
            }
        }

        // 1.9：操作条从顶部移到预览下方，避免与外壳顶栏叠成两层标题栏。
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = {
                    pickLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                }
            ) { Text(stringResource(R.string.photo_editor_pick)) }
            TextButton(
                onClick = { viewModel.undo(context) },
                enabled = state.canUndo && !state.busy
            ) { Text(stringResource(R.string.photo_editor_undo)) }
            TextButton(
                onClick = { viewModel.redo(context) },
                enabled = state.canRedo && !state.busy
            ) { Text(stringResource(R.string.photo_editor_redo)) }
            TextButton(
                onClick = { viewModel.resetOps(context) },
                enabled = state.ops.isNotEmpty() && !state.busy
            ) { Text(stringResource(R.string.photo_editor_reset)) }
        }

        val sourceSize = state.sourceSize
        val resultSize = state.resultSize
        if (sourceSize != null && resultSize != null) {
            Text(
                text = stringResource(
                    R.string.photo_editor_size_line,
                    sourceSize.width,
                    sourceSize.height,
                    resultSize.width,
                    resultSize.height
                ) + (if (state.downsampled) stringResource(R.string.photo_editor_downsampled) else ""),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
            )
        }
        if (state.ops.isNotEmpty()) {
            Text(
                text = state.ops.joinToString(separator = " → ") { op -> op.summary() },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
            )
        }

        // 五个面板入口同行横向滚动，窄屏不换行、不挤压上方预览。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PhotoChip(text = stringResource(R.string.photo_editor_crop), selected = panel == EditorPanel.Crop) {
                panel = if (panel == EditorPanel.Crop) null else EditorPanel.Crop
            }
            PhotoChip(text = stringResource(R.string.photo_editor_transform), selected = panel == EditorPanel.Transform) {
                panel = if (panel == EditorPanel.Transform) null else EditorPanel.Transform
            }
            PhotoChip(text = stringResource(R.string.photo_editor_resize), selected = panel == EditorPanel.Resize) {
                panel = if (panel == EditorPanel.Resize) null else EditorPanel.Resize
            }
            PhotoChip(text = stringResource(R.string.photo_editor_format), selected = panel == EditorPanel.Format) {
                panel = if (panel == EditorPanel.Format) null else EditorPanel.Format
            }
            PhotoChip(text = stringResource(R.string.photo_editor_exif), selected = panel == EditorPanel.Exif) {
                panel = if (panel == EditorPanel.Exif) null else EditorPanel.Exif
            }
        }

        val currentPanel = panel
        if (currentPanel != null && currentPanel != EditorPanel.Crop) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (currentPanel == EditorPanel.Transform) {
                    TransformPanel(onApply = { op -> viewModel.applyOp(context, op) })
                }
                if (currentPanel == EditorPanel.Resize) {
                    ResizePanel(
                        width = resultSize?.width ?: 0,
                        height = resultSize?.height ?: 0,
                        onApply = { op -> viewModel.applyOp(context, op) }
                    )
                }
                if (currentPanel == EditorPanel.Format) {
                    FormatPanel(
                        format = state.format,
                        quality = state.quality,
                        targetKb = state.targetKb,
                        onFormat = { value -> viewModel.setFormat(value) },
                        onQuality = { value -> viewModel.setQuality(value) },
                        onTargetKb = { value -> viewModel.setTargetKb(value) }
                    )
                }
                if (currentPanel == EditorPanel.Exif) {
                    ExifPanel(
                        entries = state.exif,
                        hasGps = state.hasGps,
                        policy = state.exifPolicy,
                        overrides = state.exifOverrides,
                        removed = state.exifRemoved,
                        onPolicy = { value -> viewModel.setExifPolicy(value) },
                        onOverride = { tag, value -> viewModel.setExifOverride(tag, value) },
                        onRemove = { tag -> viewModel.markExifRemoved(tag) },
                        onRestore = { tag -> viewModel.restoreExif(tag) }
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PhotoChip(text = stringResource(R.string.photo_editor_save_gallery)) { viewModel.exportToGallery(context) }
            PhotoChip(text = stringResource(R.string.photo_editor_save_as)) { saveLauncher.launch(viewModel.suggestedName(context)) }
            PhotoChip(text = stringResource(R.string.photo_editor_share)) {
                viewModel.share(context) { intent -> context.startActivity(intent) }
            }
        }

        val lastExport = state.lastExport
        if (lastExport != null) {
            Text(
                text = stringResource(
                    R.string.photo_editor_exported,
                    lastExport.width,
                    lastExport.height,
                    lastExport.bytes,
                    lastExport.qualityUsed
                ) + (if (lastExport.downsampled) stringResource(R.string.photo_editor_exported_downsampled) else ""),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
            )
        }
    }
}

/** 全屏裁剪：vendored ImageCropper 只负责交互，确认时读取归一化矩形写入操作日志。 */
@Composable
private fun CropEditor(
    image: ImageBitmap,
    onCancel: () -> Unit,
    onConfirm: (NormalizedRect) -> Unit
) {
    val cropState: ImageCropperState = rememberImageCropperState()
    var free by remember { mutableStateOf(true) }
    var ratioIndex by remember { mutableStateOf(2) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.photo_editor_cancel)) }
            Text(
                text = stringResource(R.string.photo_editor_crop),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = {
                    val rect = cropState.normalizedCropRect()
                    if (rect != null) {
                        onConfirm(NormalizedRect(rect.left, rect.top, rect.right, rect.bottom))
                    }
                }
            ) { Text(stringResource(R.string.photo_editor_done)) }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PhotoChip(text = stringResource(R.string.photo_editor_ratio_free), selected = free) { free = true }
            PhotoChip(text = "1:1", selected = !free && ratioIndex == 3) {
                free = false
                ratioIndex = 3
            }
            PhotoChip(text = "16:9", selected = !free && ratioIndex == 4) {
                free = false
                ratioIndex = 4
            }
            PhotoChip(text = "3:2", selected = !free && ratioIndex == 6) {
                free = false
                ratioIndex = 6
            }
        }
        ImageCropper(
            modifier = Modifier.fillMaxWidth().weight(1f),
            imageBitmap = image,
            cropStyle = CropDefaults.style(),
            cropProperties = CropDefaults.properties(
                cropType = CropType.Dynamic,
                cropOutlineProperty = CropOutlineProperty(
                    outlineType = OutlineType.Rect,
                    cropOutline = RectCropShape(0, "Rect")
                ),
                aspectRatio = if (free) AspectRatio.Original else aspectRatios[ratioIndex].aspectRatio,
                fixedAspectRatio = !free
            ),
            state = cropState,
            crop = false,
            onCropStart = {},
            onZoomChange = {},
            onCropSuccess = {}
        )
    }
}
