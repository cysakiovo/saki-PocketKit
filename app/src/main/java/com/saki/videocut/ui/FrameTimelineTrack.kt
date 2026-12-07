package com.saki.videocut.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.saki.videocut.R
import com.saki.videocut.media.FrameGrabber
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val THUMB_POOL = 48
private const val THUMB_MAX_WIDTH = 192
private const val MIN_RANGE_MS = 200L
private const val MODE_PAN = 0
private const val MODE_START = 1
private const val MODE_END = 2
private const val ZOOM_MIN = 1f
private const val ZOOM_MAX = 8f

private val RULER_STEPS_MS = longArrayOf(
    500L, 1000L, 2000L, 5000L, 10000L, 30000L, 60000L, 120000L, 300000L, 600000L
)
private val TRACK_HEIGHT = 68.dp
// 轨道左右内缩：让片段两端拖柄不贴屏幕边缘，避免被系统边缘返回手势拦截
private val TRACK_INSET = 16.dp
private val RULER_HEIGHT = 20.dp
private val TrackBackground = Color(0xFF17181C)
private val TrackPlaceholder = Color(0xFF2B2D35)
private val TrackScrim = Color(0x99000000)

/**
 * 帧缩略图时间轴（对象化版本）。
 *
 * - 播放头固定在视口正中，拖动轨道 = 移动时间线；点按 = seek。
 * - 片段条未选中时只显示遮罩；点按片段条选中后出现白色边框与左右拖柄，拖柄即裁剪起止点。
 * - 点按片段条以外（时间线之外）取消选中。
 * - 刻度尺区域双指捏合缩放，右上角按钮同样可缩放。
 * - 播放键 / 时间码已移到 [EditorTransportBar]，选区操作已移到二级工具栏。
 */
@Composable
fun FrameTimelineTrack(
    file: File,
    durationMs: Long,
    positionMs: Long,
    isPlaying: Boolean,
    rangeStartMs: Long,
    rangeEndMs: Long,
    selected: Boolean,
    onSelectedChange: (Boolean) -> Unit,
    onSeekPreview: (Long) -> Unit,
    onSeekCommit: (Long) -> Unit,
    onRangeChange: (Long, Long) -> Unit,
    showHint: Boolean = true,
    modifier: Modifier = Modifier
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val accent = MaterialTheme.colorScheme.primary
    val onBg = LocalOnBackground.current
    val measurer = rememberTextMeasurer()
    val rulerStyle = TextStyle(fontSize = 10.sp, color = onBg.copy(alpha = 0.7f))

    val safeDuration = durationMs.coerceAtLeast(1L)
    val durationF = safeDuration.toFloat()

    var zoom by remember { mutableFloatStateOf(1f) }
    var playheadMs by remember { mutableFloatStateOf(positionMs.toFloat().coerceIn(0f, durationF)) }
    var dragging by remember { mutableStateOf(false) }

    val livePosition = rememberUpdatedState(positionMs)
    val liveDragging = rememberUpdatedState(dragging)

    // 暂停时跟随播放器位置
    LaunchedEffect(positionMs, safeDuration, isPlaying) {
        if (!isPlaying && !dragging) {
            playheadMs = positionMs.toFloat().coerceIn(0f, durationF)
        }
    }

    // 播放时按帧外推，避免 200ms 轮询造成的顿挫
    LaunchedEffect(isPlaying, safeDuration) {
        if (!isPlaying) return@LaunchedEffect
        var anchorMs = playheadMs
        var anchorNs = 0L
        var lastPosition = livePosition.value
        while (true) {
            withFrameNanos { now ->
                if (anchorNs == 0L || liveDragging.value || livePosition.value != lastPosition) {
                    anchorMs = playheadMs
                    anchorNs = now
                    lastPosition = livePosition.value
                } else {
                    val deltaMs = (now - anchorNs) / 1_000_000f
                    playheadMs = (anchorMs + deltaMs).coerceIn(0f, durationF)
                }
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // 顶部窄条：选区范围 + 缩放
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formatTimecode(rangeStartMs) + " – " + formatTimecode(rangeEndMs),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = onBg.copy(alpha = 0.75f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = { zoom = (zoom / 2f).coerceIn(ZOOM_MIN, ZOOM_MAX) },
                enabled = zoom > ZOOM_MIN + 0.01f,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Remove,
                    contentDescription = stringResource(R.string.editor_zoom_out),
                    tint = if (zoom > ZOOM_MIN + 0.01f) onBg else onBg.copy(alpha = 0.35f),
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = zoomLabel(zoom),
                style = MaterialTheme.typography.labelSmall,
                color = onBg.copy(alpha = 0.8f),
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.width(34.dp)
            )
            IconButton(
                onClick = { zoom = (zoom * 2f).coerceIn(ZOOM_MIN, ZOOM_MAX) },
                enabled = zoom < ZOOM_MAX - 0.01f,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = stringResource(R.string.editor_zoom_in),
                    tint = if (zoom < ZOOM_MAX - 0.01f) onBg else onBg.copy(alpha = 0.35f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val viewportW = with(density) { (maxWidth - TRACK_INSET * 2).toPx() }.coerceAtLeast(1f)
            val contentW = viewportW * zoom
            val pxPerMs = contentW / durationF
            val thumbTarget = with(density) { 56.dp.toPx() }
            val slotsRaw = ceil(contentW / thumbTarget).toInt().coerceIn(1, THUMB_POOL)
            // 量化到 8 的倍数，避免捏合时缩略图池频繁重建
            val slots = (((slotsRaw + 7) / 8) * 8).coerceIn(8, THUMB_POOL)
            val thumbW = contentW / slots
            val wanted = remember(slots) { (0 until slots).map { it * THUMB_POOL / slots } }
            val thumbs = rememberFrameThumbnails(file, durationMs, wanted)

            val liveRange = rememberUpdatedState(rangeStartMs to rangeEndMs)
            val liveOnRange = rememberUpdatedState(onRangeChange)
            val liveOnSeekPreview = rememberUpdatedState(onSeekPreview)
            val liveOnSeekCommit = rememberUpdatedState(onSeekCommit)
            val liveSelected = rememberUpdatedState(selected)
            val liveOnSelected = rememberUpdatedState(onSelectedChange)

            // 内容左边缘偏移：播放头尽量居中，但不超出内容范围。
            // zoom=1 时内容正好铺满视口，播放头在内容上真实移动；zoom>1 时播放头保持居中，内容滚动。
            val offsetPx = (viewportW / 2f - playheadMs * pxPerMs)
                .coerceIn(viewportW / 2f - contentW, 0f)

            fun xOfF(ms: Float): Float = ms * pxPerMs + offsetPx
            fun xOf(ms: Long): Float = xOfF(ms.toFloat())

            // 手势块内读取最新值，避免闭包捕获陈旧的 offset
            val liveOffset = rememberUpdatedState(offsetPx)
            val livePxPerMs = rememberUpdatedState(pxPerMs)
            fun xOfLive(ms: Long): Float = ms * livePxPerMs.value + liveOffset.value

            fun keepInView(ms: Long) {
                val margin = with(density) { 28.dp.toPx() }
                val x = xOf(ms)
                if (x < margin) {
                    playheadMs = (playheadMs - (margin - x) / pxPerMs).coerceIn(0f, durationF)
                } else if (x > viewportW - margin) {
                    playheadMs = (playheadMs + (x - (viewportW - margin)) / pxPerMs).coerceIn(0f, durationF)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = TRACK_INSET)
            ) {
                // 刻度尺：双指捏合缩放
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(RULER_HEIGHT)
                        .systemGestureExclusion()
                        .pointerInput(viewportW, pxPerMs) {
                            detectTransformGestures { _, _, zoomChange, _ ->
                                if (zoomChange != 1f) {
                                    zoom = (zoom * zoomChange).coerceIn(ZOOM_MIN, ZOOM_MAX)
                                }
                            }
                        }
                ) {
                    val rulerColor = onBg.copy(alpha = 0.45f)
                    val minLabelPx = with(density) { 56.dp.toPx() }
                    val stepMs = RULER_STEPS_MS.firstOrNull { it * pxPerMs >= minLabelPx }
                        ?: RULER_STEPS_MS.last()
                    val startX = xOf(0L)
                    val firstIndex = ((0f - startX) / (stepMs * pxPerMs)).toInt() - 1
                    var index = max(0, firstIndex)
                    while (true) {
                        val ms = index * stepMs
                        if (ms > safeDuration) break
                        val x = xOf(ms)
                        if (x > size.width + minLabelPx) break
                        if (x >= -minLabelPx) {
                            drawLine(
                                color = rulerColor,
                                start = Offset(x, size.height - with(density) { 6.dp.toPx() }),
                                end = Offset(x, size.height),
                                strokeWidth = with(density) { 1.dp.toPx() }
                            )
                            val label = measurer.measure(formatDuration(ms), rulerStyle)
                            drawText(
                                textLayoutResult = label,
                                topLeft = Offset(x - label.size.width / 2f, 0f)
                            )
                        }
                        index++
                    }
                }

                // 轨道：缩略图 + 片段条 + 播放头
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(TRACK_HEIGHT)
                        .clip(RoundedCornerShape(10.dp))
                        .background(TrackBackground)
                        .systemGestureExclusion()
                        .pointerInput(viewportW, pxPerMs, safeDuration, selected) {
                            var mode = MODE_PAN
                            var baseStart = 0L
                            var baseEnd = 0L
                            var accumMs = 0f
                            val handleHit = with(density) { 22.dp.toPx() }
                            detectDragGestures(
                                onDragStart = { offset ->
                                    val (s, e) = liveRange.value
                                    // 拖柄会随内容滚出视口：命中区按视口内可见位置计算，
                                    // 这样拖柄贴边（甚至只剩一条边）时依然拖得到。
                                    val sxHit = xOfLive(s).coerceIn(0f, viewportW)
                                    val exHit = xOfLive(e).coerceIn(0f, viewportW)
                                    val dStart = abs(offset.x - sxHit)
                                    val dEnd = abs(offset.x - exHit)
                                    mode = when {
                                        !liveSelected.value -> MODE_PAN
                                        dStart <= handleHit && dStart <= dEnd -> MODE_START
                                        dEnd <= handleHit -> MODE_END
                                        else -> MODE_PAN
                                    }
                                    baseStart = s
                                    baseEnd = e
                                    accumMs = 0f
                                    dragging = true
                                },
                                onDragEnd = {
                                    dragging = false
                                    if (mode == MODE_PAN) {
                                        liveOnSeekCommit.value(playheadMs.toLong())
                                    }
                                },
                                onDragCancel = { dragging = false },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    val deltaMs = dragAmount.x / pxPerMs
                                    when (mode) {
                                        MODE_START -> {
                                            accumMs += deltaMs
                                            val ns = (baseStart + accumMs).toLong()
                                                .coerceIn(0L, max(0L, baseEnd - MIN_RANGE_MS))
                                            liveOnRange.value(ns, baseEnd)
                                            keepInView(ns)
                                        }
                                        MODE_END -> {
                                            accumMs += deltaMs
                                            val ne = (baseEnd + accumMs).toLong()
                                                .coerceIn(min(baseStart + MIN_RANGE_MS, safeDuration), safeDuration)
                                            liveOnRange.value(baseStart, ne)
                                            keepInView(ne)
                                        }
                                        else -> {
                                            playheadMs = (playheadMs - deltaMs).coerceIn(0f, durationF)
                                            liveOnSeekPreview.value(playheadMs.toLong())
                                        }
                                    }
                                }
                            )
                        }
                        .pointerInput(viewportW, pxPerMs, safeDuration, selected) {
                            detectTapGestures(
                                onTap = { offset ->
                                    val ms = ((offset.x - liveOffset.value) / livePxPerMs.value)
                                        .toLong()
                                        .coerceIn(0L, safeDuration)
                                    val (s, e) = liveRange.value
                                    playheadMs = ms.toFloat()
                                    liveOnSeekCommit.value(ms)
                                    val inClip = ms in s..e
                                    if (inClip) {
                                        if (!liveSelected.value) liveOnSelected.value(true)
                                    } else {
                                        if (liveSelected.value) liveOnSelected.value(false)
                                    }
                                }
                            )
                        }
                ) {
                    // 1. 缩略图
                    val originX = xOf(0L)
                    for (i in 0 until slots) {
                        val left = originX + i * thumbW
                        if (left + thumbW < 0f || left > size.width) continue
                        val bmp = thumbs.getOrNull(i)
                        if (bmp == null) {
                            drawRect(
                                color = TrackPlaceholder,
                                topLeft = Offset(left, 0f),
                                size = Size(thumbW - 1f, size.height)
                            )
                        } else {
                            val srcW = bmp.width
                            val srcH = bmp.height
                            val dstRatio = thumbW / size.height
                            val srcRatio = srcW.toFloat() / srcH.toFloat()
                            val (sw, sh) = if (srcRatio > dstRatio) {
                                val w = (srcH * dstRatio).roundToInt().coerceIn(1, srcW)
                                w to srcH
                            } else {
                                val h = (srcW / dstRatio).roundToInt().coerceIn(1, srcH)
                                srcW to h
                            }
                            drawImage(
                                image = bmp,
                                srcOffset = IntOffset((srcW - sw) / 2, (srcH - sh) / 2),
                                srcSize = IntSize(sw, sh),
                                dstOffset = IntOffset(left.roundToInt(), 0),
                                dstSize = IntSize(thumbW.roundToInt().coerceAtLeast(1), size.height.roundToInt())
                            )
                        }
                    }

                    // 2. 选区外遮罩
                    val (rs, re) = liveRange.value
                    val sx = xOf(rs).coerceIn(0f, size.width)
                    val ex = xOf(re).coerceIn(0f, size.width)
                    if (sx > 0f) {
                        drawRect(color = TrackScrim, topLeft = Offset(0f, 0f), size = Size(sx, size.height))
                    }
                    if (ex < size.width) {
                        drawRect(color = TrackScrim, topLeft = Offset(ex, 0f), size = Size(size.width - ex, size.height))
                    }

                    // 3. 片段条边框与拖柄：选中才出现
                    val sel = liveSelected.value
                    val borderColor = if (sel) Color.White else accent.copy(alpha = 0.55f)
                    val strokeW = with(density) { (if (sel) 2.dp else 1.dp).toPx() }
                    drawRoundRect(
                        color = borderColor,
                        topLeft = Offset(sx, strokeW / 2f),
                        size = Size((ex - sx).coerceAtLeast(0f), size.height - strokeW),
                        cornerRadius = CornerRadius(with(density) { 6.dp.toPx() }),
                        style = Stroke(width = strokeW)
                    )
                    if (sel) {
                        val handleW = with(density) { 14.dp.toPx() }
                        val gripH = with(density) { 20.dp.toPx() }
                        val gripW = with(density) { 2.dp.toPx() }
                        listOf(sx, ex - handleW).forEach { hx ->
                            drawRoundRect(
                                color = Color.White,
                                topLeft = Offset(hx, 0f),
                                size = Size(handleW, size.height),
                                cornerRadius = CornerRadius(with(density) { 5.dp.toPx() })
                            )
                            drawRoundRect(
                                color = Color(0xFF6B6F76),
                                topLeft = Offset(hx + (handleW - gripW) / 2f, (size.height - gripH) / 2f),
                                size = Size(gripW, gripH),
                                cornerRadius = CornerRadius(gripW / 2f)
                            )
                        }
                    }

                    // 4. 播放头：位于内容上的真实位置（zoom=1 时随内容移动，zoom>1 时居中）
                    val px = xOfF(playheadMs)
                    val headW = with(density) { 2.dp.toPx() }
                    drawLine(
                        color = Color.White,
                        start = Offset(px, 0f),
                        end = Offset(px, size.height),
                        strokeWidth = headW
                    )
                    drawCircle(
                        color = Color.White,
                        radius = with(density) { 4.dp.toPx() },
                        center = Offset(px, with(density) { 4.dp.toPx() })
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(2.dp))

        // 提示行：未选中提示点按选中，选中后提示可拖两端；横屏等紧凑场景可隐藏
        if (showHint) Text(
            text = stringResource(
                if (selected) R.string.editor_clip_selected else R.string.editor_tap_to_select
            ),
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) accent else onBg.copy(alpha = 0.55f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp)
        )
    }
}

private fun zoomLabel(zoom: Float): String {
    val tenths = (zoom * 10f).roundToInt()
    return if (tenths % 10 == 0) "${tenths / 10}x" else "${tenths / 10}.${tenths % 10}x"
}

@Composable
private fun rememberFrameThumbnails(
    file: File,
    durationMs: Long,
    wanted: List<Int>
): List<ImageBitmap?> {
    val cache = remember(file, durationMs) { mutableStateMapOf<Int, ImageBitmap>() }
    val failed = remember(file, durationMs) { mutableStateOf(setOf<Int>()) }

    LaunchedEffect(file, durationMs, wanted) {
        val order = wanted + (0 until THUMB_POOL).filter { it !in wanted }
        for (index in order) {
            if (cache.containsKey(index) || failed.value.contains(index)) continue
            val at = ((index + 0.5f) / THUMB_POOL * durationMs).toLong()
            val bmp = FrameGrabber.grabBitmap(file, at, THUMB_MAX_WIDTH)
            cache[index] = bmp.asImageBitmap()
        }
    }

    return remember(cache.size, failed.value.size) {
        List(THUMB_POOL) { cache[it] }
    }
}
