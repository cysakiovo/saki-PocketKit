package com.saki.videocut.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 后台任务悬浮小方块：外圈进度环 + 中间显示任务类型，可拖拽，松手后按设置吸附左右边缘。 */
private val FloatSize = 56.dp
private val EdgeMargin = 12.dp

private fun clampToBounds(p: Offset, w: Float, h: Float, size: Float, margin: Float): Offset {
    val maxX = (w - size - margin).coerceAtLeast(margin)
    val maxY = (h - size - margin).coerceAtLeast(margin)
    return Offset(p.x.coerceIn(margin, maxX), p.y.coerceIn(margin, maxY))
}

/**
 * 放在根 Box 的最上层（自身不拦截触摸，只拦截小方块上的手势）。
 *
 * @param kindLabel 正在运行的任务类型（已本地化的短词，如「下载」「补帧」）
 * @param fraction 进度 0..1；小于 0 表示不确定进度（转圈）
 * @param snapToEdge 松手后是否自动吸附到最近的左右边缘
 * @param onExpand 点击小方块：回到任务所在页面
 * @param onCancel 长按小方块：取消任务（null 表示不可取消）
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TaskFloat(
    kindLabel: String,
    fraction: Float,
    snapToEdge: Boolean,
    onExpand: () -> Unit,
    onCancel: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val sizePx = with(density) { FloatSize.toPx() }
        val marginPx = with(density) { EdgeMargin.toPx() }
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val scope = rememberCoroutineScope()
        val pos = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
        var placed by remember { mutableStateOf(false) }

        LaunchedEffect(w, h) {
            if (w <= 0f || h <= 0f) return@LaunchedEffect
            if (!placed) {
                placed = true
                pos.snapTo(Offset((w - sizePx - marginPx).coerceAtLeast(marginPx), h * 0.6f))
            } else {
                pos.snapTo(clampToBounds(pos.value, w, h, sizePx, marginPx))
            }
        }

        val hint = LocalHintColor.current
        val known = fraction >= 0f
        val spin by rememberInfiniteTransition().animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing))
        )

        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 6.dp,
            modifier = Modifier
                .offset { IntOffset(pos.value.x.roundToInt(), pos.value.y.roundToInt()) }
                .size(FloatSize)
                .pointerInput(w, h, snapToEdge) {
                    detectDragGestures(
                        onDrag = { change, amount ->
                            change.consume()
                            val next = clampToBounds(pos.value + amount, w, h, sizePx, marginPx)
                            scope.launch { pos.snapTo(next) }
                        },
                        onDragEnd = {
                            val cur = pos.value
                            val target = if (snapToEdge) {
                                val left = marginPx
                                val right = (w - sizePx - marginPx).coerceAtLeast(marginPx)
                                if (cur.x + sizePx / 2f < w / 2f) Offset(left, cur.y) else Offset(right, cur.y)
                            } else {
                                cur
                            }
                            scope.launch {
                                pos.animateTo(
                                    target,
                                    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
                                )
                            }
                        }
                    )
                }
                .combinedClickable(
                    onClick = onExpand,
                    onLongClick = onCancel
                )
                .semantics { contentDescription = kindLabel }
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val stroke = 4.dp.toPx()
                    val inset = stroke / 2f
                    val arcSize = Size(size.width - stroke, size.height - stroke)
                    drawArc(
                        color = hint.copy(alpha = 0.22f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round)
                    )
                    val sweep = if (known) 360f * fraction.coerceIn(0f, 1f) else 90f
                    if (sweep > 0.5f) {
                        drawArc(
                            color = hint,
                            startAngle = if (known) -90f else spin,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = stroke, cap = StrokeCap.Round)
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = kindLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    if (known) {
                        Text(
                            text = "${(fraction.coerceIn(0f, 1f) * 100).roundToInt()}%",
                            fontSize = 10.sp,
                            color = hint,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
