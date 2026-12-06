package com.saki.videocut.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private const val MIN_THUMB_DP = 28f

/**
 * 右侧细滚动提示条：内容可上下滚动时显示，提示该页面能滑动；不可滚动时不占位。
 * 放在与列表同一个 Box 里：Box { 列表; VerticalScrollHint(state, Modifier.align(Alignment.CenterEnd)) }
 * 只做提示，不拦截触摸，不占列表宽度。
 */
@Composable
fun VerticalScrollHint(
    state: LazyListState,
    modifier: Modifier = Modifier,
    thickness: Dp = 3.dp,
    color: Color = LocalHintColor.current
) {
    val info by remember(state) { derivedStateOf { state.layoutInfo } }
    val visible = info.visibleItemsInfo
    val total = info.totalItemsCount
    val viewport = info.viewportSize.height
    if (total == 0 || visible.isEmpty() || viewport <= 0) return
    val avg = visible.sumOf { it.size } / visible.size
    val content = total * avg
    val scrollable = content > viewport || state.canScrollForward || state.canScrollBackward
    if (!scrollable) return
    val first = visible.first()
    val scrolled = (state.firstVisibleItemIndex * avg - first.offset).coerceAtLeast(0)
    val range = (content - viewport).coerceAtLeast(1)
    val frac = (viewport.toFloat() / content.toFloat()).coerceIn(0.1f, 1f)
    val pos = (scrolled.toFloat() / range.toFloat()).coerceIn(0f, 1f)
    HintBar(modifier, thickness, color, frac, pos)
}

@Composable
fun VerticalScrollHint(
    state: ScrollState,
    modifier: Modifier = Modifier,
    thickness: Dp = 3.dp,
    color: Color = LocalHintColor.current
) {
    val max = state.maxValue
    val viewport = state.viewportSize
    if (max <= 0 || viewport <= 0) return
    val content = max + viewport
    val frac = (viewport.toFloat() / content.toFloat()).coerceIn(0.1f, 1f)
    val pos = (state.value.toFloat() / max.toFloat()).coerceIn(0f, 1f)
    HintBar(modifier, thickness, color, frac, pos)
}

@Composable
private fun HintBar(modifier: Modifier, thickness: Dp, color: Color, frac: Float, pos: Float) {
    Canvas(modifier.fillMaxHeight().width(thickness + 6.dp).padding(end = 3.dp)) {
        val w = thickness.toPx()
        val h = size.height
        val thumb = (h * frac).coerceAtLeast(MIN_THUMB_DP.dp.toPx()).coerceAtMost(h)
        val y = (h - thumb) * pos
        drawRoundRect(
            color = color.copy(alpha = 0.38f),
            topLeft = Offset(size.width - w, y),
            size = Size(w, thumb),
            cornerRadius = CornerRadius(w / 2f, w / 2f)
        )
    }
}