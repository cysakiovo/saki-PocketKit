package com.saki.videocut.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.ErrorInfo
import com.saki.videocut.FEEDBACK_QQ
import com.saki.videocut.R
import com.saki.videocut.egg.EggLines
import com.saki.videocut.UiState
import com.saki.videocut.util.DiagnosticsShare
import com.saki.videocut.util.ErrorCatalog
import com.saki.videocut.util.ErrorRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 复制 / 下载诊断信息两个动作（采集在 IO 线程，完成后给 Toast）。 */
class DiagnosticsActions(val copy: () -> Unit, val download: () -> Unit)

/** 按给定错误记录构造诊断动作。 */
@Composable
fun rememberDiagnosticsActions(records: List<ErrorRecord>): DiagnosticsActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val copied = stringResource(R.string.error_toast_copied)
    val copyFailed = stringResource(R.string.error_toast_copy_failed)
    val saved = stringResource(R.string.error_toast_saved)
    val saveFailed = stringResource(R.string.error_toast_save_failed)
    return remember(records, context, copied, copyFailed, saved, saveFailed) {
        DiagnosticsActions(
            copy = {
                scope.launch {
                    val text = DiagnosticsShare.collectDiagnostics(context, records)
                    val ok = DiagnosticsShare.copyToClipboard(context, text)
                    Toast.makeText(context, if (ok) copied else copyFailed, Toast.LENGTH_SHORT).show()
                }
            },
            download = {
                scope.launch {
                    val text = DiagnosticsShare.collectDiagnostics(context, records)
                    val result = withContext(Dispatchers.IO) { DiagnosticsShare.saveToFile(context, text) }
                    val msg = if (result.ok) saved.format(result.displayPath) else saveFailed
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }
        )
    }
}

/** 单条错误 + 额外记录。 */
@Composable
fun rememberDiagnosticsActions(
    info: ErrorInfo,
    source: String = info.source,
    extraRecords: List<ErrorRecord> = emptyList()
): DiagnosticsActions {
    val records = remember(info, source, extraRecords) {
        val src = if (source.isBlank()) ErrorCatalog.SOURCE_PARSE else source
        listOf(DiagnosticsShare.toRecord(src, info)) + extraRecords
    }
    return rememberDiagnosticsActions(records)
}

/** 当前状态里的全部错误（解析 + 补帧 / 增强）。 */
@Composable
fun rememberDiagnosticsActions(state: UiState): DiagnosticsActions =
    rememberDiagnosticsActions(DiagnosticsShare.records(state))

private fun stripNumber(line: String): String {
    val idx = line.indexOf('.')
    if (idx in 1..2 && line.substring(0, idx).all { ch -> ch.isDigit() }) {
        return line.substring(idx + 1).trim()
    }
    return line
}

private fun stepsOf(info: ErrorInfo): List<String> =
    if (info.steps.isNotEmpty()) info.steps
    else info.advice.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.map { stripNumber(it) }

/**
 * 统一报错排版：① 人话结论 → ② 可能原因 → ③ 带序号建议 → ④ 默认收起的等宽技术细节 → ⑤ 按钮行。
 * ErrorDialog、补帧 / 增强错误卡片共用这一套。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ErrorPanel(
    info: ErrorInfo,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    retryText: String? = null,
    retryEnabled: Boolean = true,
    onDismiss: (() -> Unit)? = null,
    dismissText: String? = null,
    showFeedback: Boolean = true,
    onCopyGroup: (() -> Unit)? = null,
    /** C-egg: 彩蛋行（只给解析失败弹窗用）。非空时与真实原因拼在同一条「可能原因」里，不另起一段。 */
    eggLine: String? = null,
    extraRecords: List<ErrorRecord> = emptyList(),
    actions: DiagnosticsActions = rememberDiagnosticsActions(info, extraRecords = extraRecords)
) {
    val context = LocalContext.current
    var expanded by remember(info) { mutableStateOf(false) }
    val caption = remember(info) {
        val src = ErrorCatalog.sourceLabel(context, info.source)
        val stg = info.stage
        when {
            src.isNotBlank() && stg.isNotBlank() && src != stg -> src + " · " + stg
            src.isNotBlank() -> src
            else -> stg
        }
    }
    val steps = remember(info) { stepsOf(info) }
    val copiedGroup = stringResource(R.string.error_feedback_copied)

    Column(modifier = modifier.fillMaxWidth()) {
        if (caption.isNotBlank()) {
            Text(
                text = caption,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
        }

        Text(
            text = info.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )

        if (info.reason.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.error_section_reason),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(2.dp))
            Text(
                // C-egg: 有彩蛋行时按「梗 + 真实原因」两行显示，真实原因不能被梗盖掉
                text = if (eggLine.isNullOrBlank()) info.reason
                else EggLines.withReason(eggLine, info.reason),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        if (steps.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.error_section_steps),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(2.dp))
            steps.forEachIndexed { i, step ->
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(
                        text = (i + 1).toString() + ".",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.width(22.dp)
                    )
                    Text(
                        text = step,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        if (info.detail.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.error_section_detail),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (expanded) stringResource(R.string.error_detail_collapse)
                    else stringResource(R.string.error_detail_expand),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (expanded) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = info.detail,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                        .padding(8.dp)
                        .horizontalScroll(rememberScrollState())
                )
            }
        }

        if (showFeedback) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.error_feedback, FEEDBACK_QQ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = {
                if (onCopyGroup != null) {
                    onCopyGroup()
                } else {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(FEEDBACK_QQ, FEEDBACK_QQ))
                    Toast.makeText(context, copiedGroup, Toast.LENGTH_SHORT).show()
                }
            }) {
                Text(text = stringResource(R.string.error_feedback_copy_group))
            }
        }

        Spacer(Modifier.height(8.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (onRetry != null) {
                Button(onClick = onRetry, enabled = retryEnabled) {
                    Text(text = retryText ?: stringResource(R.string.error_action_retry))
                }
            }
            OutlinedButton(onClick = actions.copy) {
                Text(text = stringResource(R.string.error_action_copy_diagnostics))
            }
            OutlinedButton(onClick = actions.download) {
                Text(text = stringResource(R.string.error_action_download_diagnostics))
            }
            if (onDismiss != null) {
                TextButton(onClick = onDismiss) {
                    Text(text = dismissText ?: stringResource(R.string.error_action_close))
                }
            }
        }
    }
}

/** 紧凑错误条：结论 + 一行原因 + 复制 / 下载诊断（首页 SESSDATA 提示等用）。 */
@Composable
fun ErrorBar(
    info: ErrorInfo,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    extraRecords: List<ErrorRecord> = emptyList()
) {
    val actions = rememberDiagnosticsActions(info, extraRecords = extraRecords)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(8.dp))
            .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(12.dp)
    ) {
        Text(
            text = info.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
        if (info.reason.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = info.reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TextButton(onClick = actions.copy) {
                Text(
                    text = stringResource(R.string.error_action_copy_diagnostics),
                    style = MaterialTheme.typography.labelLarge
                )
            }
            TextButton(onClick = actions.download) {
                Text(
                    text = stringResource(R.string.error_action_download_diagnostics),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}
