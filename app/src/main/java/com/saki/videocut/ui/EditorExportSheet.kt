package com.saki.videocut.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import com.saki.videocut.media.EditSpec

/**
 * 导出参数面板：显示导出模式（转封装 / 重编码）、选区与拼接摘要、输出分辨率。
 * 只做 UI 层参数；帧率与码率需要改动 Media3 Transformer 链路，本面板不涉及。
 */
@Composable
fun EditorExportSheet(
    spec: EditSpec,
    concatCount: Int,
    rangeText: String,
    busy: Boolean,
    onTargetHeight: (Int) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val accent = LocalHintColor.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            EditorBrandBadge()
            Text(
                text = stringResource(R.string.editor_export_settings),
                style = MaterialTheme.typography.titleMedium
            )
        }
        Text(
            text = stringResource(
                if (spec.isPassthrough) R.string.editor_export_mode_fast
                else R.string.editor_export_mode_encode
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = if (spec.isPassthrough) accent else MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stringResource(R.string.editor_export_summary, rangeText, concatCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(R.string.editor_output_resolution),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val heights = listOf(
                0 to stringResource(R.string.editor_original),
                1080 to "1080p",
                720 to "720p",
                480 to "480p"
            )
            heights.forEach { (height, label) ->
                ExportPill(label, selected = spec.targetHeight == height) { onTargetHeight(height) }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TextButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.editor_cancel))
            }
            Button(
                onClick = onConfirm,
                enabled = !busy,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = onAccentColor(accent)
                )
            ) {
                Text(stringResource(R.string.editor_export_video))
            }
        }
    }
}

@Composable
private fun ExportPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val accent = LocalHintColor.current
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = if (selected) onAccentColor(accent) else MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) accent
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    )
}
