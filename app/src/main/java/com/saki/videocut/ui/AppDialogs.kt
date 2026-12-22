package com.saki.videocut.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.saki.videocut.AppViewModel
import com.saki.videocut.ErrorInfo
import com.saki.videocut.FEEDBACK_QQ
import com.saki.videocut.BuildConfig
import com.saki.videocut.TaskConflict
import com.saki.videocut.UiState
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R
import com.saki.videocut.egg.EggLines
import com.saki.videocut.egg.EggScene
import com.saki.videocut.util.ErrorCatalog
import com.saki.videocut.util.ErrorKind


/** 隐私协议地址（GitHub 仓库内的 PRIVACY.md） */
private const val PRIVACY_URL = "https://github.com/cysakiovo/saki-PocketKit/blob/main/PRIVACY.md"




@Composable
fun SecurityDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val noBrowserMsg = stringResource(R.string.dialog_no_browser)
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = true, dismissOnBackPress = true),
        title = { Text(stringResource(R.string.dialog_security_title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.dialog_security_body), style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = stringResource(R.string.dialog_privacy_link),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 12.dp)
                        .clickable {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_URL))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }.onFailure {
                                Toast.makeText(
                                    context,
                                    noBrowserMsg,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        .padding(vertical = 4.dp)
                )
                Text(
                    text = stringResource(R.string.dialog_privacy_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_got_it)) }
        }
    )
}

@Composable
fun NoticeDialog(onDismiss: () -> Unit, onConfirm: (Boolean) -> Unit) {
    var muteToday by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = true, dismissOnBackPress = true),
        title = { Text(stringResource(R.string.dialog_notice_title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.dialog_notice_body), style = MaterialTheme.typography.bodyMedium)
            }
        },
        // 勾选项放在按钮行：正文再长也不需要滑动就能看到并勾选
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = muteToday, onCheckedChange = { muteToday = it })
                    Text(
                        text = stringResource(R.string.dialog_mute_today),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.clickable { muteToday = !muteToday }
                    )
                }
                TextButton(onClick = { onConfirm(muteToday) }) { Text(stringResource(R.string.dialog_got_it)) }
            }
        }
    )
}

/** 应用内更新弹窗：版本号、更新说明、下载进度条；下载完自动拉起系统安装 */
@Composable
fun UpdateDialog(state: UiState, vm: AppViewModel) {
    val u = state.update
    val info = u.info ?: return
    val locked = u.downloading
    val autoSourceLabel = stringResource(R.string.dialog_update_source_auto)
    val noChangelog = stringResource(R.string.dialog_update_no_changelog)
    AlertDialog(
        onDismissRequest = { if (!locked) vm.dismissUpdate() },
        properties = DialogProperties(dismissOnClickOutside = !locked, dismissOnBackPress = !locked),
        title = { Text(stringResource(R.string.dialog_update_new_version, info.versionName)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(
                        R.string.dialog_update_version_compare,
                        BuildConfig.VERSION_NAME,
                        BuildConfig.VERSION_CODE,
                        info.versionName,
                        info.versionCode
                    ),
                    style = MaterialTheme.typography.labelMedium
                )
                if (info.size > 0) {
                    Text(stringResource(R.string.dialog_update_apk_size, formatBytes(info.size)), style = MaterialTheme.typography.labelMedium)
                }
                Text(
                    stringResource(R.string.dialog_update_source, u.usedSource?.label ?: autoSourceLabel),
                    style = MaterialTheme.typography.labelMedium
                )
                if (u.resumedFrom > 0) {
                    Text(
                        stringResource(R.string.dialog_update_resumed, formatBytes(u.resumedFrom)),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                Text(
                    stringResource(R.string.dialog_update_changelog_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 10.dp)
                )
                Text(
                    info.changelog.ifBlank { noChangelog },
                    style = MaterialTheme.typography.bodyMedium
                )
                if (u.downloading) {
                    val fraction = if (u.total > 0) (u.downloaded.toFloat() / u.total).coerceIn(0f, 1f) else -1f
                    if (fraction >= 0f) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                    }
                    Text(
                        stringResource(R.string.dialog_update_downloaded, formatBytes(u.downloaded), formatBytes(u.total)),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (u.needPermission) {
                    Text(
                        stringResource(R.string.dialog_update_need_permission),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }
                val err = u.error
                if (!err.isNullOrBlank()) {
                    Text(
                        stringResource(R.string.dialog_update_failed, err),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }
            }
        },
        confirmButton = {
            when {
                u.downloading -> TextButton(onClick = { vm.cancelUpdateDownload() }) { Text(stringResource(R.string.dialog_cancel_download)) }
                u.needPermission -> {
                    TextButton(onClick = { vm.openUnknownSourceSettings() }) { Text(stringResource(R.string.dialog_go_settings)) }
                    TextButton(onClick = { vm.installUpdate() }) { Text(stringResource(R.string.dialog_retry_after_enabled)) }
                }
                u.apk != null -> TextButton(onClick = { vm.installUpdate() }) { Text(stringResource(R.string.dialog_install)) }
                else -> TextButton(onClick = { vm.startUpdateDownload() }) { Text(stringResource(R.string.dialog_update_now)) }
            }
        },
        dismissButton = {
            if (!u.downloading && u.apk == null && !u.needPermission) {
                TextButton(onClick = { vm.dismissUpdate() }) { Text(stringResource(R.string.dialog_later)) }
            }
        }
    )
}


/** 置灰（需登录）清晰度被点击时的引导：去「我的」填 SESSDATA + 隔行教程 + 隐私简述 + 进群提示 */

@Composable
fun SessdataGuideDialog(onDismiss: () -> Unit, onGoFill: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = true),
        title = { Text(stringResource(R.string.dialog_sessdata_guide_title)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(stringResource(R.string.dialog_sessdata_guide_body), style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = stringResource(R.string.dialog_sessdata_guide_privacy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp)
                )
                Text(
                    text = stringResource(R.string.dialog_sessdata_guide_group),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        },
        confirmButton = { TextButton(onClick = onGoFill) { Text(stringResource(R.string.dialog_go_fill)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_got_it)) } }
    )
}

/** 解析失败弹窗：统一报错排版（结论 / 原因 / 建议 / 技术细节）+ 复制 / 下载诊断；点弹窗外空白也能关 */
@Composable
fun ErrorDialog(
    info: ErrorInfo,
    onDismiss: () -> Unit,
    onCopyGroup: () -> Unit,
    onKernelRetry: (() -> Unit)? = null,
    kernelRetryBusy: Boolean = false
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = true),
        confirmButton = {},
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // C-egg: 解析失败分两类——网络 / 服务端问题走 A，链接本身的问题走 B
                val eggScene = parseEggScene(info)
                ErrorPanel(
                    info = info,
                    eggLine = eggScene?.let { stringResource(EggLines.textRes(it)) },
                    onDismiss = onDismiss,
                    onCopyGroup = onCopyGroup,
                    onRetry = onKernelRetry,
                    retryText = if (kernelRetryBusy) stringResource(R.string.settings_kernel_updating)
                    else stringResource(R.string.settings_kernel_retry),
                    retryEnabled = !kernelRetryBusy
                )
            }
        }
    )
}

/**
 * C-egg: 解析失败彩蛋分类。
 *
 * 只对解析阶段的报错生效（[ErrorInfo.source] 为空或 "parse"）：
 * 网络 / 服务端类 → [EggScene.PARSE_FAIL_A]；链接无效 / 不支持 / 解析不出内容 → [EggScene.PARSE_FAIL_B]。
 * OOM、磁盘满、权限等真正要用户动手的错误不出梗，免得用玩笑盖住该处理的问题。
 */
private fun parseEggScene(info: ErrorInfo): EggScene? {
    if (info.source.isNotBlank() && info.source != ErrorCatalog.SOURCE_PARSE) return null
    return when (info.kind) {
        ErrorKind.OFFLINE, ErrorKind.DNS, ErrorKind.TIMEOUT, ErrorKind.CONN_REFUSED,
        ErrorKind.HTTP_403, ErrorKind.HTTP_404, ErrorKind.HTTP_429, ErrorKind.HTTP_5XX,
        ErrorKind.BILI_412, ErrorKind.BILI_352, ErrorKind.BILI_509, ErrorKind.BILI_799,
        ErrorKind.BAD_RESPONSE, ErrorKind.IO_ERROR -> EggScene.PARSE_FAIL_A

        ErrorKind.LINK_UNRECOGNIZED, ErrorKind.UNSUPPORTED_PLATFORM, ErrorKind.PARSE_FAILED,
        ErrorKind.NO_VIDEO_INFO, ErrorKind.NO_PLAYABLE_URL -> EggScene.PARSE_FAIL_B

        else -> null
    }
}


/** 新任务与当前下载冲突：确认后才会取消下载，取消则保留下载 */
@Composable
fun TaskConflictDialog(conflict: TaskConflict, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.task_conflict_title)) },
        text = { Text(stringResource(R.string.task_conflict_message, conflict.currentLabel, conflict.newLabel)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.task_conflict_continue)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.task_conflict_keep_download)) } }
    )
}
