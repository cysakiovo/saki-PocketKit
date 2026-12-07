package com.saki.videocut.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** HSV（色相 0..360、饱和度 0..1、明度 0..1）转 Compose Color，纯 Kotlin 实现，不依赖 android.graphics。 */
fun hsvToColor(hue: Float, sat: Float, value: Float): Color {
    val h = ((hue % 360f) + 360f) % 360f
    val c = value * sat
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = value - c
    val r: Float
    val g: Float
    val b: Float
    when {
        h < 60f -> { r = c; g = x; b = 0f }
        h < 120f -> { r = x; g = c; b = 0f }
        h < 180f -> { r = 0f; g = c; b = x }
        h < 240f -> { r = 0f; g = x; b = c }
        h < 300f -> { r = x; g = 0f; b = c }
        else -> { r = c; g = 0f; b = x }
    }
    return Color(r + m, g + m, b + m, 1f)
}

/** Compose Color 转 HSV 数组 [色相 0..360, 饱和度 0..1, 明度 0..1]。 */
fun colorToHsv(c: Color): FloatArray {
    val r = c.red
    val g = c.green
    val b = c.blue
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val d = max - min
    val h = when {
        d == 0f -> 0f
        max == r -> 60f * (((g - b) / d) % 6f)
        max == g -> 60f * (((b - r) / d) + 2f)
        else -> 60f * (((r - g) / d) + 4f)
    }
    val hue = if (h < 0f) h + 360f else h
    val sat = if (max == 0f) 0f else d / max
    return floatArrayOf(hue, sat, max)
}

/** 十六进制文本（#RRGGBB 或 #AARRGGBB）转 Color，非法返回 null。 */
fun parseHexColor(raw: String): Color? {
    val t = raw.trim().removePrefix("#")
    if (t.length != 6 && t.length != 8) return null
    if (!t.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
    val v = t.toLongOrNull(16) ?: return null
    return if (t.length == 6) Color(0xFF000000L or v) else Color(v)
}

fun colorToHex(c: Color): String = String.format("#%06X", c.toArgb() and 0xFFFFFF)

private val QuickSwatches: List<Color> = listOf(
    Color(0xFFFB7299), Color(0xFF00A1D6), Color(0xFF2CB67D), Color(0xFF7C5CFF), Color(0xFFFF8A3D),
    Color(0xFFE53935), Color(0xFFFFC107), Color(0xFF43A047), Color(0xFF00897B), Color(0xFF1E88E5),
    Color(0xFF5E35B1), Color(0xFFD81B60), Color(0xFF6D4C41), Color(0xFF546E7A), Color(0xFF18191C)
)

/**
 * 调色盘：饱和度-明度方块 + 色相条 + 十六进制输入 + 快捷色块。
 * initial 只在首次组合时读取，之后内部状态自管，避免与外部回写互相抖动。
 */
@Composable
fun ColorPalettePicker(
    initial: Color,
    onColor: (Color) -> Unit,
    modifier: Modifier = Modifier
) {
    val start = remember { colorToHsv(initial) }
    var hue by remember { mutableStateOf(start[0]) }
    var sat by remember { mutableStateOf(start[1]) }
    var value by remember { mutableStateOf(start[2]) }
    var hex by remember { mutableStateOf(colorToHex(initial)) }
    var svSize by remember { mutableStateOf(IntSize.Zero) }
    var hueSize by remember { mutableStateOf(IntSize.Zero) }
    val emitColor by rememberUpdatedState(onColor)

    Column(modifier = modifier.fillMaxWidth()) {
        // 饱和度-明度方块：横向白→当前色相，纵向透明→黑
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp)
                .clip(RoundedCornerShape(12.dp))
                .onSizeChanged { svSize = it }
                .pointerInput(Unit) {
                    detectTapGestures { pos ->
                        if (svSize.width > 0 && svSize.height > 0) {
                            sat = (pos.x / svSize.width).coerceIn(0f, 1f)
                            value = (1f - pos.y / svSize.height).coerceIn(0f, 1f)
                            val c = hsvToColor(hue, sat, value)
                            hex = colorToHex(c)
                            emitColor(c)
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        if (svSize.width > 0 && svSize.height > 0) {
                            sat = (change.position.x / svSize.width).coerceIn(0f, 1f)
                            value = (1f - change.position.y / svSize.height).coerceIn(0f, 1f)
                            val c = hsvToColor(hue, sat, value)
                            hex = colorToHex(c)
                            emitColor(c)
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(Brush.horizontalGradient(listOf(Color.White, hsvToColor(hue, 1f, 1f))))
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                val center = Offset(sat * size.width, (1f - value) * size.height)
                drawCircle(
                    color = Color.Black.copy(alpha = 0.35f),
                    radius = 10.5.dp.toPx(),
                    center = center,
                    style = Stroke(width = 1.dp.toPx())
                )
                drawCircle(
                    color = Color.White,
                    radius = 9.dp.toPx(),
                    center = center,
                    style = Stroke(width = 3.dp.toPx())
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 色相条
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .onSizeChanged { hueSize = it }
                .pointerInput(Unit) {
                    detectTapGestures { pos ->
                        if (hueSize.width > 0) {
                            hue = (pos.x / hueSize.width * 360f).coerceIn(0f, 360f)
                            val c = hsvToColor(hue, sat, value)
                            hex = colorToHex(c)
                            emitColor(c)
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        if (hueSize.width > 0) {
                            hue = (change.position.x / hueSize.width * 360f).coerceIn(0f, 360f)
                            val c = hsvToColor(hue, sat, value)
                            hex = colorToHex(c)
                            emitColor(c)
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(Brush.horizontalGradient(List(7) { i -> hsvToColor(i * 60f, 1f, 1f) }))
                val x = (hue / 360f) * size.width
                drawLine(
                    color = Color.White,
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = 3.dp.toPx()
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 当前色预览 + 十六进制输入
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(hsvToColor(hue, sat, value))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
            )
            Spacer(modifier = Modifier.width(10.dp))
            OutlinedTextField(
                value = hex,
                onValueChange = { text ->
                    hex = text
                    val c = parseHexColor(text)
                    if (c != null) {
                        val hsv = colorToHsv(c)
                        hue = hsv[0]
                        sat = hsv[1]
                        value = hsv[2]
                        emitColor(c)
                    }
                },
                label = { Text(stringResource(R.string.app_color_hex)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 快捷色块
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QuickSwatches.forEach { c ->
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(c)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                        .clickable {
                            val hsv = colorToHsv(c)
                            hue = hsv[0]
                            sat = hsv[1]
                            value = hsv[2]
                            hex = colorToHex(c)
                            emitColor(c)
                        }
                )
            }
        }
    }
}
