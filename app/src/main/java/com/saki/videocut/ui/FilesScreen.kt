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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.FileKind
import com.saki.videocut.LocalFile
import com.saki.videocut.R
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
            title = { Text(stringResource(R.string.files_delete_title)) },
            text = { Text(stringResource(R.string.files_delete_confirm, target.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteFile(target)
                        pendingDelete = null
                    }
                ) {
                    Text(stringResource(R.string.files_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.files_cancel)) }
            }
        )
    }

    val enhanceTarget = pendingEnhance
    if (enhanceTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingEnhance = null },
            title = { Text(stringResource(R.string.files_enhance_title)) },
            text = {
                Text(stringResource(R.string.files_enhance_warning))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.openEnhance(enhanceTarget.file)
                        pendingEnhance = null
                    }
                ) {
                    Text(stringResource(R.string.files_enhance_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingEnhance = null }) { Text(stringResource(R.string.files_cancel)) }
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
                    text = stringResource(R.string.files_local_files),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.files_header_summary, count.toString(), formatBytes(totalBytes)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.files_refresh))
            }
            Spacer(modifier = Modifier.width(4.dp))
            Button(onClick = onImport) { Text(stringResource(R.string.files_import)) }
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
                label = { Text(stringResource(R.string.files_filter_all)) }
            )
            FilterChip(
                selected = selected == FileKind.VIDEO,
                onClick = { onSelect(FileKind.VIDEO) },
                label = { Text(stringResource(R.string.files_filter_video)) }
            )
            FilterChip(
                selected = selected == FileKind.AUDIO,
                onClick = { onSelect(FileKind.AUDIO) },
                label = { Text(stringResource(R.string.files_filter_audio)) }
            )
            FilterChip(
                selected = selected == FileKind.IMAGE,
                onClick = { onSelect(FileKind.IMAGE) },
                label = { Text(stringResource(R.string.files_filter_image)) }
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
                    contentDescription = stringResource(R.string.files_incomplete),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.files_incomplete_hint),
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
                ActionButton(text = stringResource(R.string.files_play), onClick = onPlay)
            }
            if (file.kind == FileKind.VIDEO) {
                ActionButton(text = stringResource(R.string.files_edit), onClick = onEdit)
            }
            ActionButton(text = stringResource(R.string.files_save_album), onClick = onSave)
            Spacer(modifier = Modifier.weight(1f))
            TextButton(
                onClick = onDelete,
                contentPadding = PaddingValues(horizontal = 10.dp),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text(stringResource(R.string.files_delete), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
        // 补帧 / 增强入口单独占一行：原操作行在窄屏上已接近满宽，不挤占现有按钮
        if (file.kind == FileKind.VIDEO) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ActionButton(text = stringResource(R.string.files_enhance_entry), onClick = onEnhance)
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
        null -> stringResource(R.string.files_empty_none)
        FileKind.VIDEO -> stringResource(R.string.files_empty_video)
        FileKind.AUDIO -> stringResource(R.string.files_empty_audio)
        FileKind.IMAGE -> stringResource(R.string.files_empty_image)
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
            modifier = Modifier.textPlateBackground(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}
