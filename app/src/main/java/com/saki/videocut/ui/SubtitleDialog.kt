package com.saki.videocut.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.UiState
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R

/**
 * 字幕提取对话框：字幕轨选择 + 正文预览 + 复制 / 下载 txt。目前仅支持 B 站。
 */
@Composable
fun SubtitleDialog(state: UiState, vm: AppViewModel) {
    if (!state.subtitleOpen) return
    val context = LocalContext.current
    val copiedMsg = stringResource(R.string.subtitle_copied)
    AlertDialog(
        onDismissRequest = { vm.closeSubtitles() },
        title = { Text(stringResource(R.string.subtitle_title)) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (state.subtitleLoading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.subtitle_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
                if (state.subtitleTracks.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        state.subtitleTracks.forEach { track ->
                            FilterChip(
                                selected = track.id == state.subtitleTrackId,
                                onClick = { vm.selectSubtitleTrack(track) },
                                label = {
                                    Text(
                                        text = track.langDoc.ifBlank { track.lang },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                } else if (!state.subtitleLoading) {
                    Text(
                        text = state.subtitleTip ?: stringResource(R.string.subtitle_none),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                // 拉取 / 下载失败的详细原因直接显示在弹窗内：以前走全局 Snackbar，会被弹窗遮住看不到
                val tip = state.subtitleTip
                if (!state.subtitleLoading && state.subtitleTracks.isNotEmpty() && !tip.isNullOrBlank()) {
                    Text(
                        text = tip,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                SelectionContainer {
                    val subtitleScrollState = rememberScrollState()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(subtitleScrollState)
                        ) {
                            if (state.subtitleText.isBlank()) {
                                Text(
                                    text = stringResource(R.string.subtitle_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Text(
                                    text = state.subtitleText,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                        VerticalScrollHint(subtitleScrollState, Modifier.align(Alignment.CenterEnd))
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.subtitle_cue_count, state.subtitleCues.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // 弹窗内提示：复制成功 / 保存结果等，显示在弹窗里而不是被遮住的全局 Snackbar
                val subtitleNotice = state.subtitleNotice
                if (!subtitleNotice.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = subtitleNotice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("subtitle", state.subtitleText))
                        vm.notifySubtitle(copiedMsg)
                    }
                ) {
                    Text(stringResource(R.string.subtitle_copy))
                }
                TextButton(onClick = { vm.saveSubtitleTxt() }) {
                    Text(stringResource(R.string.subtitle_download_txt))
                }
                TextButton(onClick = { vm.closeSubtitles() }) {
                    Text(stringResource(R.string.subtitle_close))
                }
            }
        }
    )
}
