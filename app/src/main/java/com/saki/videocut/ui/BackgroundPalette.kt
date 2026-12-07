package com.saki.videocut.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import com.saki.videocut.Appearance
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 自定义背景图片的取色结果。
 *
 * @param dominant 占比最高的有彩色；灰阶图会得到饱和度很低的结果
 * @param saturation dominant 的 HSV 饱和度 0..1
 * @param luminance 计入遮罩 dim 之后的平均亮度 0..1
 * @param dark 背景偏暗，文字与图标要用浅色
 * @param ready 图片已加载并分析完成
 */
data class BgPalette(
    val dominant: Color = Color(0xFF8A8F99),
    val saturation: Float = 0f,
    val luminance: Float = 0.9f,
    val dark: Boolean = false,
    val ready: Boolean = false,
    val dim: Float = 0f
)

/** HSV 三元组：h 0..360，s 与 v 0..1 */
data class Hsv(val h: Float, val s: Float, val v: Float)

fun rgbToHsv(r: Float, g: Float, b: Float): Hsv {
    val mx = max(r, max(g, b))
    val mn = min(r, min(g, b))
    val d = mx - mn
    val h = when {
        d == 0f -> 0f
        mx == r -> 60f * (((g - b) / d) % 6f)
        mx == g -> 60f * (((b - r) / d) + 2f)
        else -> 60f * (((r - g) / d) + 4f)
    }
    val hh = if (h < 0f) h + 360f else h
    val s = if (mx == 0f) 0f else d / mx
    return Hsv(hh, s, mx)
}

/** 相对亮度 0..1 */
fun luminanceOf(c: Color): Float = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue

fun saturationOf(c: Color): Float = rgbToHsv(c.red, c.green, c.blue).s

/**
 * 背景取色：把图片缩到 48x48，按色相分 24 桶统计占比，
 * 有彩色按「占比 x（0.35 + 饱和度）」加权，取权重最大的桶的平均色作为主色。
 */
object BackgroundAnalyzer {
    private const val N = 48
    private const val HUE_BINS = 24
    private const val MIN_SAT = 0.18f
    private const val MIN_V = 0.15f
    private const val MAX_V = 0.97f

    fun analyze(src: Bitmap, dim: Float): BgPalette {
        val small = Bitmap.createScaledBitmap(src, N, N, true)
        val px = IntArray(N * N)
        small.getPixels(px, 0, N, 0, 0, N, N)
        if (small !== src) small.recycle()
        return analyzePixels(px, dim)
    }

    /** 纯函数：pixels 是 ARGB_8888 像素数组，dim 是黑色遮罩不透明度 0..0.85 */
    fun analyzePixels(pixels: IntArray, dim: Float): BgPalette {
        if (pixels.isEmpty()) return BgPalette()
        val cnt = IntArray(HUE_BINS)
        val sr = FloatArray(HUE_BINS)
        val sg = FloatArray(HUE_BINS)
        val sb = FloatArray(HUE_BINS)
        val score = FloatArray(HUE_BINS)
        var lumSum = 0f
        var n = 0
        var gr = 0f
        var gg = 0f
        var gb = 0f
        for (p in pixels) {
            val a = (p ushr 24) and 0xFF
            if (a < 128) continue
            val r = ((p ushr 16) and 0xFF) / 255f
            val g = ((p ushr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            lumSum += 0.2126f * r + 0.7152f * g + 0.0722f * b
            gr += r
            gg += g
            gb += b
            n++
            val hsv = rgbToHsv(r, g, b)
            // 近白像素（v 很高且几乎无饱和）不计入；高饱和高亮的颜色（如樱花粉 v=0.98）仍算有彩色
            if (hsv.s >= MIN_SAT && hsv.v >= MIN_V && !(hsv.v > MAX_V && hsv.s < 0.3f)) {
                val bin = ((hsv.h / 360f) * HUE_BINS).toInt().coerceIn(0, HUE_BINS - 1)
                cnt[bin]++
                sr[bin] += r
                sg[bin] += g
                sb[bin] += b
                score[bin] += 0.35f + hsv.s
            }
        }
        if (n == 0) return BgPalette()
        var best = -1
        for (i in 0 until HUE_BINS) {
            if (cnt[i] > 0 && (best < 0 || score[i] > score[best])) best = i
        }
        val dom: Color
        val sat: Float
        if (best >= 0) {
            val c = cnt[best].toFloat()
            dom = Color(sr[best] / c, sg[best] / c, sb[best] / c)
            sat = saturationOf(dom)
        } else {
            dom = Color(gr / n, gg / n, gb / n)
            sat = 0f
        }
        val dimmed = (lumSum / n) * (1f - dim.coerceIn(0f, 0.85f))
        return BgPalette(dom, sat, dimmed, dimmed < 0.5f, true, dim.coerceIn(0f, 0.85f))
    }
}

/** 背景层的平均亮度 0..1（渐变与图片都计入遮罩） */
fun backgroundLuminance(a: Appearance, palette: BgPalette): Float {
    val dimK = 1f - a.dim.coerceIn(0f, 0.85f)
    return when (a.bgMode) {
        1 -> {
            val colors = GradientPresets[a.gradientIndex.coerceIn(0, GradientPresets.lastIndex)].second
            var sum = 0f
            for (c in colors) sum += luminanceOf(c)
            (sum / colors.size) * dimK
        }
        2 -> if (palette.ready) {
            // palette.luminance 已经按它自己的 dim 压过一次；这里换算成当前外观的 dim，避免取色结果过期时条色不跟着变
            val raw = palette.luminance / (1f - palette.dim).coerceAtLeast(0.15f)
            (raw * dimK).coerceIn(0f, 1f)
        } else if (a.dark) 0.06f else 0.94f
        else -> solidColorOf(a)?.let { luminanceOf(it) } ?: if (a.dark) 0.06f else 0.94f
    }
}

/** 渐变预设里更鲜艳的一端；两端都是灰阶时返回 null */
fun gradientHint(a: Appearance): Color? {
    val colors = GradientPresets[a.gradientIndex.coerceIn(0, GradientPresets.lastIndex)].second
    val best = colors.maxByOrNull { saturationOf(it) } ?: return null
    return if (saturationOf(best) >= 0.2f) best else null
}

/**
 * 把颜色推到与背景亮度至少差 minGap：背景暗就提亮，背景亮就压暗；
 * 同时把饱和度抬到 0.45 以上，避免灰蒙蒙的提示色。
 */
fun ensureContrast(base: Color, bgLum: Float, minGap: Float = 0.28f): Color {
    var c = base
    var hsv = rgbToHsv(base.red, base.green, base.blue)
    var guard = 0
    while (abs(luminanceOf(c) - bgLum) < minGap && guard < 8) {
        hsv = if (bgLum < 0.5f) {
            hsv.copy(v = min(1f, hsv.v + 0.12f), s = max(hsv.s, 0.45f))
        } else {
            hsv.copy(v = max(0f, hsv.v - 0.12f), s = max(hsv.s, 0.45f))
        }
        c = Color.hsv(hsv.h, hsv.s, hsv.v)
        guard++
    }
    return c
}

/**
 * 提示色：默认跟随背景（图片主色 / 渐变里更鲜艳的一端），
 * 背景取不到有彩色、或外观里勾了「固定用主题色」时用主题色；最后保证与背景的对比。
 */
fun hintColorOf(a: Appearance, palette: BgPalette): Color {
    val accent = accentColorOf(a)
    // 用户手动锁定主题色时原样返回，不做对比度修正
    if (a.hintLockAccent) return accent
    val base = when (a.bgMode) {
        1 -> gradientHint(a) ?: accent
        2 -> if (palette.ready && palette.saturation >= 0.2f) palette.dominant else accent
        else -> accent
    }
    return ensureContrast(base, backgroundLuminance(a, palette))
}

/** 导航条 / 工具条底色：与页面内容明显区分，背景暗用深色条，背景亮用浅色条 */
fun barColorOf(a: Appearance, palette: BgPalette): Color =
    if (backgroundLuminance(a, palette) < 0.5f) Color(0xFF14161A) else Color(0xFFFFFFFF)

/** 导航条 / 工具条上的文字与图标颜色 */
fun onBarColorOf(a: Appearance, palette: BgPalette): Color =
    if (backgroundLuminance(a, palette) < 0.5f) Color(0xFFF2F3F5) else Color(0xFF18191C)
