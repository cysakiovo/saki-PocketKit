// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.saki.videocut.photoeditor.exif.ExifEntry
import com.saki.videocut.photoeditor.exif.ExifPolicy
import com.saki.videocut.photoeditor.ops.OutputFormat
import com.saki.videocut.photoeditor.session.PhotoOp

/** 自绘进度条（不依赖 material3 的 LinearProgressIndicator）。 */
@Composable
fun PhotoProgressBar(progress: Float, label: String, onCancel: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onCancel) { Text("取消") }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

/** 轻量 chip：文字 + 背景色，不引入新的设计语言。 */
@Composable
fun PhotoChip(text: String, selected: Boolean = false, onClick: () -> Unit) {
    val background = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val foreground = if (selected) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = text,
        color = foreground,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    )
}

/** 旋转 / 翻转面板。 */
@Composable
fun TransformPanel(onApply: (PhotoOp) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("旋转 / 翻转", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PhotoChip(text = "左转 90°") { onApply(PhotoOp.Rotate(-90)) }
            PhotoChip(text = "右转 90°") { onApply(PhotoOp.Rotate(90)) }
            PhotoChip(text = "转 180°") { onApply(PhotoOp.Rotate(180)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PhotoChip(text = "水平翻转") { onApply(PhotoOp.Flip(horizontal = true, vertical = false)) }
            PhotoChip(text = "垂直翻转") { onApply(PhotoOp.Flip(horizontal = false, vertical = true)) }
        }
    }
}

/** 调整尺寸面板。 */
@Composable
fun ResizePanel(width: Int, height: Int, onApply: (PhotoOp) -> Unit) {
    var widthText by remember(width, height) { mutableStateOf(width.toString()) }
    var heightText by remember(width, height) { mutableStateOf(height.toString()) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("调整尺寸", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = widthText,
                onValueChange = { value -> widthText = value.filter(Char::isDigit).take(5) },
                label = { Text("宽") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = heightText,
                onValueChange = { value -> heightText = value.filter(Char::isDigit).take(5) },
                label = { Text("高") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PhotoChip(text = "50%") {
                onApply(
                    PhotoOp.Resize(
                        (width / 2).coerceAtLeast(1),
                        (height / 2).coerceAtLeast(1)
                    )
                )
            }
            PhotoChip(text = "25%") {
                onApply(
                    PhotoOp.Resize(
                        (width / 4).coerceAtLeast(1),
                        (height / 4).coerceAtLeast(1)
                    )
                )
            }
            PhotoChip(text = "应用") {
                val newWidth = widthText.toIntOrNull()?.coerceIn(1, 8192) ?: width.coerceAtLeast(1)
                val newHeight = heightText.toIntOrNull()?.coerceIn(1, 8192) ?: height.coerceAtLeast(1)
                onApply(PhotoOp.Resize(newWidth, newHeight))
            }
        }
    }
}

/** 格式与压缩面板。 */
@Composable
fun FormatPanel(
    format: OutputFormat,
    quality: Int,
    targetKb: Int,
    onFormat: (OutputFormat) -> Unit,
    onQuality: (Int) -> Unit,
    onTargetKb: (Int) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("格式与压缩", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutputFormat.values().forEach { item ->
                PhotoChip(text = item.name, selected = item == format) { onFormat(item) }
            }
        }
        if (format.supportsQuality) {
            Text("质量 " + quality, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PhotoChip(text = "低 60") { onQuality(60) }
                PhotoChip(text = "中 80") { onQuality(80) }
                PhotoChip(text = "高 95") { onQuality(95) }
            }
        } else {
            Text("PNG 无损，不支持质量参数", style = MaterialTheme.typography.bodySmall)
        }
        OutlinedTextField(
            value = targetKb.toString(),
            onValueChange = { value ->
                onTargetKb(value.filter(Char::isDigit).take(6).toIntOrNull() ?: 0)
            },
            label = { Text("目标大小 KB（0 = 不限）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** EXIF 面板：策略 + 逐标签查看 / 改写 / 标记删除。 */
@Composable
fun ExifPanel(
    entries: List<ExifEntry>,
    hasGps: Boolean,
    policy: ExifPolicy,
    overrides: Map<String, String?>,
    removed: Set<String>,
    onPolicy: (ExifPolicy) -> Unit,
    onOverride: (String, String?) -> Unit,
    onRemove: (String) -> Unit,
    onRestore: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("EXIF", style = MaterialTheme.typography.titleSmall)
        if (hasGps) {
            Text("该照片含位置信息", style = MaterialTheme.typography.bodySmall)
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ExifPolicy.values().forEach { item ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    PhotoChip(text = item.label, selected = item == policy) { onPolicy(item) }
                }
            }
        }
        if (entries.isEmpty()) {
            Text("未读取到 EXIF", style = MaterialTheme.typography.bodySmall)
        } else {
            entries.forEach { entry ->
                ExifRow(
                    entry = entry,
                    override = overrides[entry.tag],
                    removed = removed.contains(entry.tag),
                    onOverride = onOverride,
                    onRemove = onRemove,
                    onRestore = onRestore
                )
            }
        }
    }
}

@Composable
private fun ExifRow(
    entry: ExifEntry,
    override: String?,
    removed: Boolean,
    onOverride: (String, String?) -> Unit,
    onRemove: (String) -> Unit,
    onRestore: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = entry.label + "（" + entry.tag + "）",
            style = MaterialTheme.typography.labelMedium
        )
        if (removed) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("导出时删除", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { onRestore(entry.tag) }) { Text("恢复") }
            }
        } else if (entry.editable) {
            OutlinedTextField(
                value = override ?: entry.value,
                onValueChange = { value ->
                    if (value.isBlank()) onRemove(entry.tag) else onOverride(entry.tag, value)
                },
                label = { Text("值（留空 = 导出时删除）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            Text(entry.value, style = MaterialTheme.typography.bodySmall)
        }
    }
}
