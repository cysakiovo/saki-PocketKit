package com.saki.videocut.live

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.saki.videocut.R

/**
 * 「粘贴直链」的次要入口弹窗 —— 通用 m3u8 / flv 直播流用。
 *
 * 广场卡片走的是平台 resolver；这里是给平台解决不了的直链留的后门，
 * 和卡片共用 [LiveRegistry.load] 与同一套错误 Toast，播放/全屏沿用既有播放器。
 *
 * @param onDismiss 关闭弹窗
 * @param onStart 开始解析，回调已经 trim 过的非空 URL
 */
@Composable
internal fun PasteLinkDialog(
    onDismiss: () -> Unit,
    onStart: (String) -> Unit
) {
    val context = LocalContext.current
    var input by rememberSaveable { mutableStateOf("") }

    fun readClipboard() {
        val text = runCatching {
            val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = manager?.primaryClip
            val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
            item?.coerceToText(context)?.toString()
        }.getOrNull()?.trim().orEmpty()

        if (text.isBlank()) {
            Toast.makeText(
                context,
                context.getString(R.string.live_plaza_paste_clipboard_empty),
                Toast.LENGTH_SHORT
            ).show()
        } else {
            input = text
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.live_plaza_paste_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(text = stringResource(R.string.live_input_hint)) },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.live_plaza_paste_hint),
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    textStyle = MaterialTheme.typography.bodyMedium
                )
                TextButton(onClick = { readClipboard() }) {
                    Text(text = stringResource(R.string.live_plaza_paste_clipboard))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onStart(input.trim()) },
                enabled = input.isNotBlank()
            ) {
                Text(text = stringResource(R.string.live_action_parse))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.live_plaza_cancel))
            }
        }
    )
}
