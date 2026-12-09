package com.saki.videocut.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.saki.videocut.TaskProgress
import java.util.Locale
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp

@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = LocalCardAlpha.current)
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (title.isNotBlank()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(10.dp))
            }
            content()
        }
    }
}

@Composable
fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String = "",
    steps: Int = 0,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
            Text(text = valueText, style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            steps = steps
        )
    }
}

/**
 * 底部任务条。[minimized] 为 true 时任务已收进后台悬浮窗，这里不再显示。
 * [onMinimize] 非空时显示「后台运行」按钮，点击后任务缩成悬浮小方块继续跑。
 */
@Composable
fun TaskBar(
    task: TaskProgress?,
    onCancel: () -> Unit,
    minimized: Boolean = false,
    onMinimize: (() -> Unit)? = null
) {
    if (task == null || minimized) return
    val hint = LocalHintColor.current
    val onBar = LocalOnBar.current
    Column {
        // 工具条与页面内容之间的提示色分隔线
        HorizontalDivider(thickness = 1.dp, color = hint)
        Surface(color = LocalBarColor.current, contentColor = onBar) {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = task.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = onBar,
                        modifier = Modifier.weight(1f)
                    )
                    if (onMinimize != null) {
                        TextButton(
                            onClick = onMinimize,
                            colors = ButtonDefaults.textButtonColors(contentColor = onBar)
                        ) { Text(stringResource(R.string.task_background_run)) }
                    }
                    if (task.cancellable) {
                        TextButton(
                            onClick = onCancel,
                            colors = ButtonDefaults.textButtonColors(contentColor = onBar)
                        ) { Text(stringResource(R.string.common_cancel)) }
                    }
                }
                if (task.fraction >= 0f) {
                    LinearProgressIndicator(
                        progress = { task.fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = hint
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = hint)
                }
            }
        }
    }
}

fun formatDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return bytes.toString() + " B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

fun formatFloat(v: Float): String = String.format(Locale.US, "%.2f", v)

/** 12345 -> "1.2万"（zh / ja）或 "12.3K"（其它语言）；123456789 -> "1.2亿" / "123.5M"。 */
@Composable
fun formatCount(n: Long): String {
    val lang = LocalContext.current.resources.configuration.locales[0].language
    val cjk = lang == "zh" || lang == "ja"
    return when {
        cjk && n >= 100_000_000L -> stringResource(R.string.app_count_yi, n / 100_000_000.0)
        cjk && n >= 10_000L -> stringResource(R.string.app_count_wan, n / 10_000.0)
        n >= 1_000_000_000L -> stringResource(R.string.app_count_b, n / 1_000_000_000.0)
        n >= 1_000_000L -> stringResource(R.string.app_count_m, n / 1_000_000.0)
        n >= 1_000L -> stringResource(R.string.app_count_k, n / 1_000.0)
        else -> n.toString()
    }
}

/** Unix 秒 -> "2026-12-05 14:30"，0 返回空串 */
fun formatDateTime(epochSec: Long): String =
    if (epochSec <= 0L) ""
    else java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        .format(java.util.Date(epochSec * 1000L))

/** 文字底衬统一的圆角：小卡片感，不抢内容视觉。 */
val TextPlateShape: Shape = RoundedCornerShape(8.dp)

/**
 * 给文字垫一层小卡片（用户需求 m04806 第 3 条）。
 *
 * 专治「自定义背景图透上来，文字和背景撞色看不清」：底色取 [textPlateColor]，
 * 不透明度有下限，所以用户把卡片不透明度调到很低时这层仍然保证可读。
 * 只用于**直接叠在页面背景上**的文字；已经在 Card / Surface 里的文字不要再套一层，
 * 否则会多出无谓的黑边与留白。
 */
@Composable
fun TextPlate(
    modifier: Modifier = Modifier,
    shape: Shape = TextPlateShape,
    horizontalPadding: Dp = 8.dp,
    verticalPadding: Dp = 2.dp,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(textPlateColor())
            .padding(horizontal = horizontalPadding, vertical = verticalPadding)
    ) {
        content()
    }
}

/**
 * [TextPlate] 的 Modifier 版：用来给已有的 Text / Row 直接垫底，
 * 省掉一层额外 Box（写法：Text(..., modifier = Modifier.textPlateBackground())）。
 */
@Composable
fun Modifier.textPlateBackground(
    shape: Shape = TextPlateShape,
    horizontalPadding: Dp = 8.dp,
    verticalPadding: Dp = 2.dp
): Modifier = this
    .clip(shape)
    .background(textPlateColor())
    .padding(horizontal = horizontalPadding, vertical = verticalPadding)
