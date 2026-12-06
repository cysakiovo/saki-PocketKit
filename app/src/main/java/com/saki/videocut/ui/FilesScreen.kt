package com.saki.videocut.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.FileKind
import com.saki.videocut.LocalFile
import com.saki.videocut.UiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun FilesScreen(state: UiState, vm: AppViewModel, pad: PaddingValues) {
    var filter by remember { mutableStateOf<FileKind?>(null) }
    var pendingDelete by remember { mutableStateOf<LocalFile?>(null) }
    var pendingEnhance by remember { mutableStateOf<LocalFile?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importLocal(uri)
    }
    val visible = remember(state.files, filter) {
        val f = filter
        if (f == null) state.files else state.files.filter { it.kind == f }
    }
    val totalBytes = remember(state.files) { state.files.sumOf { it.sizeBytes } }

    val listState = rememberLazyListState()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(pad)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item(key = "header") {
                HeaderCard(
                    count = state.files.size,
                    totalBytes = totalBytes,
                    onRefresh = { vm.refreshFiles() },
                    onImport = { picker.launch(arrayOf("video/*", "audio/*", "image/*")) },
                    modifier = Modifier.animateItem()
                )
            }
            item(key = "filter") {
                FilterRow(
                    selected = filter,
                    onSelect = { filter = it },
                    modifier = Modifier.animateItem()
                )
            }
            if (visible.isEmpty()) {
                item(key = "empty") {
                    EmptyFiles(filter = filter, modifier = Modifier.animateItem())
                }
            }
            items(
                items = visible,
                key = { it.file.absolutePath }
            ) { f ->
                FileRow(
                    file = f,
                    onPlay = { vm.playLocal(f) },
                    onEdit = { vm.editFile(f) },
                    onSave = { vm.saveToGallery(f) },
                    onDelete = { pendingDelete = f },
                    onEnhance = { pendingEnhance = f },
                    modifier = Modifier.animateItem()
                )
            }
        }
        VerticalScrollHint(listState, Modifier.align(Alignment.CenterEnd))
    }

    val target = pendingDelete
    if (target != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除文件") },
            text = { Text("确定删除「" + target.name + "」吗？删除后无法恢复。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteFile(target)
                        pendingDelete = null
                    }
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            }
        )
    }

    val enhanceTarget = pendingEnhance
    if (enhanceTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingEnhance = null },
            title = { Text("补帧 / 增强") },
            text = {
                Text(
                    "此功能对设备性能要求较高：\n\n" +
                        "· 处理时会长时间满负荷运算，手机明显发热、耗电极快\n" +
                        "· 视频较大或时长较久时，会消耗大量流量，强烈建议连接 Wi-Fi\n" +
                        "· 建议接通电源、关闭后台应用后再开始\n\n" +
                        "确定要继续吗？"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.openEnhance(enhanceTarget.file)
                        pendingEnhance = null
                    }
                ) {
                    Text("仍要继续")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingEnhance = null }) { Text("取消") }
            }
        )
    }
}

/* ---------------- 顶部 ---------------- */

@Composable
private fun HeaderCard(
    count: Int,
    totalBytes: Long,
    onRefresh: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier
) {
    SectionCard(title = "", modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "本地文件",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = count.toString() + " 个文件 · 共 " + formatBytes(totalBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "刷新")
            }
            Spacer(modifier = Modifier.width(4.dp))
            Button(onClick = onImport) { Text("导入") }
        }
    }
}

@Composable
private fun FilterRow(
    selected: FileKind?,
    onSelect: (FileKind?) -> Unit,
    modifier: Modifier = Modifier
) {
    SectionCard(title = "", modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = selected == null,
                onClick = { onSelect(null) },
                label = { Text("全部") }
            )
            FilterChip(
                selected = selected == FileKind.VIDEO,
                onClick = { onSelect(FileKind.VIDEO) },
                label = { Text("视频") }
            )
            FilterChip(
                selected = selected == FileKind.AUDIO,
                onClick = { onSelect(FileKind.AUDIO) },
                label = { Text("音频") }
            )
            FilterChip(
                selected = selected == FileKind.IMAGE,
                onClick = { onSelect(FileKind.IMAGE) },
                label = { Text("图片") }
            )
        }
    }
}

/* ---------------- 单条文件 ---------------- */

@Composable
private fun FileRow(
    file: LocalFile,
    onPlay: () -> Unit,
    onEdit: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onEnhance: () -> Unit,
    modifier: Modifier = Modifier
) {
    val formatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    val playable = file.kind == FileKind.VIDEO || file.kind == FileKind.AUDIO
    SectionCard(title = "", modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = kindIcon(file.kind),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = formatBytes(file.sizeBytes) + " · " + formatter.format(Date(file.lastModified)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (file.incomplete) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = "文件不完整",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "文件不完整，播放到缺失片段时会报错，建议重新下载",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (playable) {
                ActionButton(text = "播放", onClick = onPlay)
            }
            if (file.kind == FileKind.VIDEO) {
                ActionButton(text = "编辑", onClick = onEdit)
            }
            ActionButton(text = "保存相册", onClick = onSave)
            Spacer(modifier = Modifier.weight(1f))
            TextButton(
                onClick = onDelete,
                contentPadding = PaddingValues(horizontal = 10.dp),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text("删除", style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
        // 补帧 / 增强入口单独占一行：原操作行在窄屏上已接近满宽，不挤占现有按钮
        if (file.kind == FileKind.VIDEO) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ActionButton(text = "补帧/增强", onClick = onEnhance)
            }
        }
    }
}

@Composable
private fun ActionButton(text: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp)
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

private fun kindIcon(kind: FileKind): ImageVector = when (kind) {
    FileKind.VIDEO -> Icons.Default.Movie
    FileKind.AUDIO -> Icons.Default.MusicNote
    FileKind.IMAGE -> Icons.Default.Image
}

/* ---------------- 空状态 ---------------- */

@Composable
private fun EmptyFiles(filter: FileKind?, modifier: Modifier = Modifier) {
    val text = when (filter) {
        null -> "还没有本地文件，点右上角「导入」添加"
        FileKind.VIDEO -> "没有视频文件"
        FileKind.AUDIO -> "没有音频文件"
        FileKind.IMAGE -> "没有图片文件"
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Outlined.FolderOpen,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(48.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}
