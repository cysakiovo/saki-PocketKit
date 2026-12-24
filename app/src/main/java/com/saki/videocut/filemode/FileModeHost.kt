package com.saki.videocut.filemode

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import com.saki.videocut.egg.EggLines
import com.saki.videocut.egg.EggScene
import com.saki.videocut.filemode.download.DownloadQueue
import com.saki.videocut.filemode.download.DownloadRecord
import com.saki.videocut.filemode.download.DownloadState
import com.saki.videocut.filemode.download.DownloadStore
import com.saki.videocut.filemode.download.DownloadTask
import com.saki.videocut.filemode.download.ErrorMapper
import com.saki.videocut.mode.ModeEnv
import com.saki.videocut.ui.ErrorPanel
import com.saki.videocut.ui.LabeledSlider
import com.saki.videocut.ui.SectionCard
import com.saki.videocut.ui.formatBytes
import com.saki.videocut.ui.formatDateTime
import com.saki.videocut.util.ErrorCatalog
import com.saki.videocut.ui.textPlateBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

/**
 * H6: 文件模式（FileGet）宿主，签名由 S0 契约固定。
 *
 * 三个 tab 按 env.tab.id 分发：
 * - extract  : 粘贴文本 -> 正则抽 http/https 直链 -> HEAD 探测文件名/大小/类型 -> 批量入队
 * - download : 队列列表，进度 / 暂停 / 继续 / 取消 / 重试 + 并发数调节
 * - history  : 完成记录，可重新下载 / 打开 / 删除
 *
 * 角标：运行中任务数变化时调 env.onBadge(n)，离开模式时清 0。
 */
@Composable
fun FileModeHost(env: ModeEnv) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        DownloadQueue.init(context)
    }
    val tasks by DownloadQueue.tasks.collectAsState()
    val activeCount = tasks.count { it.isActive }
    LaunchedEffect(activeCount) { env.onBadge(activeCount) }
    DisposableEffect(Unit) {
        onDispose { env.onBadge(0) }
    }

    Box(modifier = Modifier.fillMaxSize().padding(env.innerPadding)) {
        when (env.tab.id) {
            TAB_DOWNLOAD -> DownloadTab(tasks)
            TAB_HISTORY -> HistoryTab()
            else -> ExtractTab()
        }
    }
}

private const val TAB_DOWNLOAD = "download"
private const val TAB_HISTORY = "history"

// ---------------------------------------------------------------- 提取

private enum class PreviewStatus { LOADING, READY, FAILED }

private data class UrlPreview(
    val url: String,
    val status: PreviewStatus,
    val fileName: String = "",
    val mimeType: String = "",
    val totalBytes: Long = -1L,
    val message: String = ""
)

private val URL_PATTERN =
    Regex("https?://[^\\s\u3000\"'<>()\\[\\]{}]+", RegexOption.IGNORE_CASE)

private fun extractUrls(raw: String): List<String> =
    URL_PATTERN.findAll(raw)
        .map { match ->
            match.value.trimEnd('，', '。', ',', '.', ';', '；', '、', ')', '）', ']', '】', '"', '\\')
        }
        .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
        .filter { it.length > 10 }
        .distinct()
        .toList()

@Composable
private fun ExtractTab() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var raw by rememberSaveable { mutableStateOf("") }
    var previews by remember { mutableStateOf<List<UrlPreview>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }

    val readyCount = previews.count { it.status == PreviewStatus.READY }
    val unknownType = stringResource(R.string.filemode_extract_unknown_type)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            SectionCard(title = stringResource(R.string.filemode_extract_title)) {
                Text(
                    text = stringResource(R.string.filemode_extract_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = raw,
                    onValueChange = { raw = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 3,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    shape = RoundedCornerShape(12.dp),
                    placeholder = { Text(stringResource(R.string.filemode_extract_hint)) }
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        val pasted = clipboard.getText()?.text
                        if (!pasted.isNullOrBlank()) {
                            raw = if (raw.isBlank()) pasted else raw + "\n" + pasted
                        }
                    }) {
                        Text(stringResource(R.string.filemode_extract_paste))
                    }
                    TextButton(onClick = {
                        raw = ""
                        previews = emptyList()
                    }) {
                        Text(stringResource(R.string.filemode_extract_clear))
                    }
                    Button(
                        onClick = {
                            val urls = extractUrls(raw)
                            if (urls.isEmpty()) {
                                toast(context, context.getString(R.string.filemode_extract_no_url))
                            } else {
                                scanning = true
                                previews = urls.map { UrlPreview(it, PreviewStatus.LOADING) }
                                scope.launch {
                                    val results = coroutineScope {
                                        urls.map { url ->
                                            async(Dispatchers.IO) { runCatching { DownloadQueue.probe(url) } }
                                        }.awaitAll()
                                    }
                                    previews = urls.zip(results) { url, result ->
                                        result.fold(
                                            onSuccess = { probed ->
                                                UrlPreview(
                                                    url = url,
                                                    status = PreviewStatus.READY,
                                                    fileName = probed.fileName,
                                                    mimeType = probed.mimeType,
                                                    totalBytes = probed.totalBytes
                                                )
                                            },
                                            onFailure = { error ->
                                                UrlPreview(
                                                    url = url,
                                                    status = PreviewStatus.FAILED,
                                                    message = error.message ?: ""
                                                )
                                            }
                                        )
                                    }
                                    scanning = false
                                }
                            }
                        }
                    ) {
                        Text(stringResource(R.string.filemode_extract_scan))
                    }
                }
            }
        }

        if (scanning) {
            item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
        }

        if (previews.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.filemode_extract_found, previews.size),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        enabled = readyCount > 0,
                        onClick = {
                            val ready = previews.filter { it.status == PreviewStatus.READY }
                            ready.forEach { preview ->
                                DownloadQueue.enqueue(
                                    context = context,
                                    url = preview.url,
                                    fileName = preview.fileName,
                                    mimeType = preview.mimeType,
                                    totalBytes = preview.totalBytes
                                )
                            }
                            toast(
                                context,
                                context.getString(R.string.filemode_extract_added, ready.size)
                            )
                        }
                    ) {
                        Text(stringResource(R.string.filemode_extract_add_all, readyCount))
                    }
                }
            }
            items(previews, key = { it.url }) { preview ->
                PreviewRow(
                    preview = preview,
                    unknownType = unknownType,
                    onRemove = {
                        previews = previews.filterNot { it.url == preview.url }
                    }
                )
            }
        } else if (!scanning) {
            item { EmptyHint(stringResource(R.string.filemode_extract_empty)) }
        }
    }
}

@Composable
private fun PreviewRow(preview: UrlPreview, unknownType: String, onRemove: () -> Unit) {
    val title = when (preview.status) {
        PreviewStatus.LOADING -> stringResource(R.string.filemode_extract_scanning)
        PreviewStatus.FAILED -> stringResource(R.string.filemode_extract_failed)
        PreviewStatus.READY -> preview.fileName.ifBlank { unknownType }
    }
    val detail = when (preview.status) {
        PreviewStatus.LOADING -> preview.url
        PreviewStatus.FAILED -> preview.message.ifBlank { preview.url }
        PreviewStatus.READY -> if (preview.totalBytes > 0L) {
            formatBytes(preview.totalBytes) + " · " + preview.mimeType.ifBlank { unknownType }
        } else {
            preview.mimeType.ifBlank { unknownType }
        }
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(onClick = onRemove) {
                Text(stringResource(R.string.filemode_extract_remove))
            }
        }
    }
}

// ---------------------------------------------------------------- 队列

@Composable
private fun DownloadTab(tasks: List<DownloadTask>) {
    var concurrency by remember { mutableStateOf(DownloadQueue.concurrency()) }
    var expandedId by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            SectionCard(title = stringResource(R.string.filemode_download_title)) {
                LabeledSlider(
                    label = stringResource(R.string.filemode_download_concurrency),
                    value = concurrency.toFloat(),
                    range = DownloadQueue.MIN_CONCURRENCY.toFloat()..DownloadQueue.MAX_CONCURRENCY.toFloat(),
                    valueText = concurrency.toString(),
                    steps = DownloadQueue.MAX_CONCURRENCY - DownloadQueue.MIN_CONCURRENCY - 1,
                    onChange = { concurrency = DownloadQueue.setConcurrency(it.roundToInt()) }
                )
            }
        }

        if (tasks.isEmpty()) {
            item { EmptyHint(stringResource(R.string.filemode_download_empty)) }
        } else {
            items(tasks, key = { it.id }) { task ->
                TaskCard(
                    task = task,
                    expanded = expandedId == task.id,
                    onToggleReason = { expandedId = if (expandedId == task.id) "" else task.id },
                    onPause = { DownloadQueue.pause(task.id) },
                    onResume = { DownloadQueue.retry(task.id) },
                    onCancel = { DownloadQueue.cancel(task.id) }
                )
            }
            if (tasks.any { it.state == DownloadState.DONE }) {
                item {
                    TextButton(onClick = { DownloadQueue.clearFinished() }) {
                        Text(stringResource(R.string.filemode_download_clear_done))
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskCard(
    task: DownloadTask,
    expanded: Boolean,
    onToggleReason: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val sizeText = if (task.totalBytes > 0L) {
        stringResource(
            R.string.filemode_download_progress,
            formatBytes(task.downloadedBytes),
            formatBytes(task.totalBytes),
            (task.progress * 100f).roundToInt()
        )
    } else {
        stringResource(R.string.filemode_download_progress_unknown, formatBytes(task.downloadedBytes))
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = task.fileName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            if (task.isIndeterminate) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(
                    progress = { task.progress },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stateLabel(task.state),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = sizeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (task.state == DownloadState.RUNNING && task.speedBytesPerSec > 0L) {
                Text(
                    text = stringResource(R.string.filemode_download_speed, formatBytes(task.speedBytesPerSec)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (task.state) {
                    DownloadState.RUNNING, DownloadState.PENDING -> {
                        TextButton(onClick = onPause) {
                            Text(stringResource(R.string.filemode_download_pause))
                        }
                    }
                    DownloadState.PAUSED -> {
                        TextButton(onClick = onResume) {
                            Text(stringResource(R.string.filemode_download_resume))
                        }
                    }
                    DownloadState.FAILED -> {
                        TextButton(onClick = onResume) {
                            Text(stringResource(R.string.filemode_download_retry))
                        }
                        TextButton(onClick = onToggleReason) {
                            Text(
                                stringResource(
                                    if (expanded) {
                                        R.string.filemode_download_hide_reason
                                    } else {
                                        R.string.filemode_download_reason
                                    }
                                )
                            )
                        }
                    }
                    DownloadState.DONE -> Unit
                }
                TextButton(onClick = onCancel) {
                    Text(stringResource(R.string.filemode_download_cancel))
                }
            }
            if (expanded && task.state == DownloadState.FAILED) {
                ErrorPanel(
                    info = ErrorCatalog.fromKind(
                        context = context,
                        kind = ErrorMapper.fromName(task.errorKind),
                        raw = task.errorKind ?: "",
                        code = task.errorCode
                    ),
                    onRetry = onResume,
                    retryText = stringResource(R.string.filemode_download_retry)
                )
            }
        }
    }
}

@Composable
private fun stateLabel(state: DownloadState): String = when (state) {
    DownloadState.PENDING -> stringResource(R.string.filemode_state_pending)
    DownloadState.RUNNING -> stringResource(R.string.filemode_state_running)
    DownloadState.PAUSED -> stringResource(R.string.filemode_state_paused)
    DownloadState.DONE -> stringResource(R.string.filemode_state_done)
    DownloadState.FAILED -> stringResource(R.string.filemode_state_failed)
}

// ---------------------------------------------------------------- 历史

@Composable
private fun HistoryTab() {
    val context = LocalContext.current
    var records by remember { mutableStateOf(DownloadStore.history(context)) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.filemode_history_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    enabled = records.isNotEmpty(),
                    onClick = {
                        DownloadStore.clearHistory(context)
                        records = emptyList()
                        toast(context, context.getString(R.string.filemode_toast_cleared))
                    }
                ) {
                    Text(stringResource(R.string.filemode_history_clear))
                }
            }
        }

        if (records.isEmpty()) {
            item { EmptyHint(stringResource(R.string.filemode_history_empty)) }
        } else {
            items(records, key = { it.id }) { record ->
                HistoryRow(
                    record = record,
                    onRedownload = {
                        DownloadQueue.enqueue(
                            context = context,
                            url = record.url,
                            fileName = record.fileName,
                            mimeType = record.mimeType,
                            totalBytes = record.sizeBytes
                        )
                        toast(context, context.getString(R.string.filemode_extract_added, 1))
                    },
                    onOpen = {
                        // C-egg: EggScene.VIDEO_NOT_FOUND —— 梗 + 真实原因；原因用 EggLines.withReason 拼在后面，不被梗盖掉
                        if (!openRecord(context, record)) {
                            toast(
                                context,
                                EggLines.withReason(
                                    context.getString(EggLines.textRes(EggScene.VIDEO_NOT_FOUND)),
                                    context.getString(R.string.filemode_toast_open_failed)
                                )
                            )
                        }
                    },
                    onDelete = {
                        records = DownloadStore.removeRecord(context, record.id)
                    }
                )
            }
        }
    }
}

@Composable
private fun HistoryRow(
    record: DownloadRecord,
    onRedownload: () -> Unit,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    val meta = stringResource(
        R.string.filemode_history_meta,
        formatBytes(record.sizeBytes),
        formatDateTime(record.finishedAt)
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = record.fileName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onRedownload) {
                    Text(stringResource(R.string.filemode_history_redownload))
                }
                TextButton(onClick = onOpen) {
                    Text(stringResource(R.string.filemode_history_open))
                }
                TextButton(onClick = onDelete) {
                    Text(stringResource(R.string.filemode_history_delete))
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 公共

@Composable
private fun EmptyHint(text: String) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            modifier = Modifier.textPlateBackground(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

private fun toast(context: Context, text: String) {
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

/**
 * 打开历史文件。
 *
 * MediaStore 落盘的有 content uri，直接 ACTION_VIEW。
 * 回退到 app 私有目录时走 FileProvider（res/xml/file_paths.xml 的 filemode_downloads 已登记
 * external-files-path Download/），拿不到 uri 再退回提示用户去文件管理器打开。
 */
private fun openRecord(context: Context, record: DownloadRecord): Boolean {
    val uri = record.localUri
    if (!uri.isNullOrBlank()) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uri), record.mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            false
        }
    }
    val path = record.localPath
    if (!path.isNullOrBlank()) {
        val file = File(path)
        if (!file.exists()) return false
        val opened = try {
            val fileUri = FileProvider.getUriForFile(
                context,
                context.packageName + ".fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(fileUri, record.mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            false
        }
        if (opened) return true
        toast(context, context.getString(R.string.filemode_toast_open_downloads, path))
        return true
    }
    return false
}
