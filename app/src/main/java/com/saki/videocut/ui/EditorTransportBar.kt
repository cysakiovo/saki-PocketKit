package com.saki.videocut.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import java.util.Locale

/**
 * 播放控制行：贴在预览区下方，独立于时间轴。
 * 左：时间码（当前 / 总时长）；中：上一帧 / 播放暂停 / 下一帧；右：全屏。
 */
@Composable
fun EditorTransportBar(
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    onPrevFrame: () -> Unit,
    onTogglePlay: () -> Unit,
    onNextFrame: () -> Unit,
    onFullscreen: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val onBg = LocalOnBackground.current
    val onAccent = onAccentColor(accent)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = if (compact) 0.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 时间码：常显，等宽避免抖动
        Row(
            modifier = Modifier.width(118.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formatTimecode(positionMs),
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                ),
                color = onBg,
                maxLines = 1,
                overflow = TextOverflow.Clip
            )
            Text(
                text = " / " + formatDuration(durationMs),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = onBg.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Clip
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        // 逐帧后退
        IconButton(onClick = onPrevFrame, modifier = Modifier.size(if (compact) 32.dp else 40.dp)) {
            Icon(
                imageVector = Icons.Rounded.ChevronLeft,
                contentDescription = stringResource(R.string.editor_prev_frame),
                tint = onBg,
                modifier = Modifier.size(if (compact) 20.dp else 26.dp)
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        // 播放 / 暂停：主题色圆形主键
        Box(
            modifier = Modifier
                .size(if (compact) 36.dp else 44.dp)
                .clip(CircleShape)
                .background(accent)
                .clickable(onClick = onTogglePlay),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = stringResource(
                    if (isPlaying) R.string.editor_pause else R.string.editor_play
                ),
                tint = onAccent,
                modifier = Modifier.size(if (compact) 20.dp else 24.dp)
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        // 逐帧前进
        IconButton(onClick = onNextFrame, modifier = Modifier.size(if (compact) 32.dp else 40.dp)) {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = stringResource(R.string.editor_next_frame),
                tint = onBg,
                modifier = Modifier.size(if (compact) 20.dp else 26.dp)
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        // 全屏
        IconButton(onClick = onFullscreen, modifier = Modifier.size(if (compact) 32.dp else 40.dp)) {
            Icon(
                imageVector = Icons.Rounded.Fullscreen,
                contentDescription = stringResource(R.string.editor_fullscreen),
                tint = onBg,
                modifier = Modifier.size(if (compact) 20.dp else 24.dp)
            )
        }
    }
}

/** 统一的时间码格式：mm:ss.cc，超过一小时带小时位。 */
internal fun formatTimecode(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalCs = safe / 10L
    val cs = totalCs % 100L
    val totalSec = totalCs / 100L
    val sec = totalSec % 60L
    val totalMin = totalSec / 60L
    val min = totalMin % 60L
    val hour = totalMin / 60L
    return if (hour > 0L) {
        String.format(Locale.US, "%d:%02d:%02d.%02d", hour, min, sec, cs)
    } else {
        String.format(Locale.US, "%02d:%02d.%02d", min, sec, cs)
    }
}
