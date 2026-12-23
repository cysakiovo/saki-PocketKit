package com.saki.videocut.live

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.R

/**
 * 一个可选的清晰度档位。同一档位的多条线路只保留第一条作为入口，
 * 播放器在失败时会自动按顺序尝试后续线路，所以列表不再重复显示「原画 × N」。
 */
data class LiveQualityOption(
    val label: String,
    val firstIndex: Int
)

/** 把平台返回的扁平行列表按清晰度去重；空白清晰度归入「自动」。纯函数，便于单测。 */
fun liveQualityOptions(streams: List<LiveStream>, autoLabel: String): List<LiveQualityOption> {
    val firstByLabel = LinkedHashMap<String, Int>()
    streams.forEachIndexed { index, stream ->
        val label = stream.quality.trim().ifEmpty { autoLabel }
        if (!firstByLabel.containsKey(label)) firstByLabel[label] = index
    }
    return firstByLabel.map { (label, index) -> LiveQualityOption(label, index) }
}

/**
 * 清晰度选择器：显示当前档位，点开后在列表里选。
 * 与链接提取页 / 直播源选择保持同一套交互，不再用横向滚动的 chip 行。
 */
@Composable
fun LiveQualityMenu(
    streams: List<LiveStream>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null
) {
    val autoLabel = stringResource(R.string.live_quality_auto)
    val options = remember(streams, autoLabel) { liveQualityOptions(streams, autoLabel) }
    val selected = streams.getOrNull(selectedIndex)
    val currentLabel = selected?.quality?.trim()?.ifEmpty { autoLabel } ?: autoLabel
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Surface(
            onClick = { expanded = true },
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!label.isNullOrBlank()) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Text(
                    text = currentLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = option.label,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    trailingIcon = {
                        if (option.label == currentLabel) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = stringResource(R.string.live_source_selected),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(option.firstIndex)
                    }
                )
            }
        }
    }
}
