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
import com.saki.videocut.UiState
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R


/** 隐私协议地址（GitHub 仓库内的 PRIVACY.md） */
private const val PRIVACY_URL = "https://github.com/cysakiovo/saki-videocut/blob/main/PRIVACY.md"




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
fun ErrorDialog(info: ErrorInfo, onDismiss: () -> Unit, onCopyGroup: () -> Unit) {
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
                ErrorPanel(
                    info = info,
                    onDismiss = onDismiss,
                    onCopyGroup = onCopyGroup
                )
            }
        }
    )
}
