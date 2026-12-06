package com.saki.videocut.enhance

import kotlin.math.max
import kotlin.math.min

/**
 * 纯 Kotlin 的尺寸 / 原生内存预算守卫。
 *
 * 没有任何 Android 依赖，可以在 app/src/test 下的 JVM 单测里直接调用。
 *
 * 估算模型（按「每个输入像素」摊销的峰值字节数）：
 *
 * 超分（realesr-general-x4v3，模型固定 4x，再双线性缩到目标倍率）：
 *  - 原生侧 upscale() 无条件分配 4x 的 u8 中间缓冲 big = (w*4) * (h*4) * 3 字节 = 48 B/px；
 *  - Kotlin 侧 SourceFrames 同时持有 2 个 src 帧（3 B/px × 2 = 6 B/px）；
 *  - Kotlin 侧 2 个 up 帧 + 2 个 work 帧，各 (w*s)*(h*s)*3 字节 = 3*s^2 B/px，共 12*s^2 B/px；
 *  - ncnn 的 blob 按 tile（默认 256 + overlap 16）分配，与整图尺寸无关，计入固定预留。
 *
 * 补帧（rife-v4.6，整帧推理，不分块）：
 *  - 原生侧 rifeRun() 的 pa / pb / outm 三个 u8 缓冲 = 9 B/px；
 *  - ncnn 输入 2 帧 float32 RGB + 输出 float32 RGB ≈ 36 B/px；
 *  - Kotlin 侧 2 个 src 帧 + 2 个 work 帧 = 12 B/px。
 *
 * 这些数字是「按代码推出来的上界」，不是实测值；真机 OOM 阈值只能靠真机验证，
 * 所以管线里超预算时直接抛中文异常拒绝执行，而不是硬跑。
 */
internal const val ENHANCE_DEFAULT_BUDGET_BYTES: Long = 384L * 1024L * 1024L

/** 4x u8 中间缓冲：4 * 4 * 3 字节/输入像素。 */
internal const val UPSCALE_NATIVE_BIG_BYTES_PER_PIXEL: Long = 48L

/** Kotlin 侧 2 个 src 帧：3 * 2。 */
internal const val KOTLIN_SRC_BYTES_PER_PIXEL: Long = 6L

/** Kotlin 侧 2 个 up 帧 + 2 个 work 帧：3 * 2 * 2 * s^2。 */
internal const val KOTLIN_UPWORK_BYTES_PER_PIXEL: Long = 12L

/** 补帧原生 u8 三缓冲：3 * 3。 */
internal const val INTERPOLATE_NATIVE_BYTES_PER_PIXEL: Long = 9L

/** 补帧 ncnn float32 输入 2 帧 + 输出 1 帧：12 * 3。 */
internal const val INTERPOLATE_NCNN_BYTES_PER_PIXEL: Long = 36L

/** 补帧 Kotlin 侧 2 src + 2 work：3 * 4。 */
internal const val INTERPOLATE_KOTLIN_BYTES_PER_PIXEL: Long = 12L

/** 固定预留：ncnn 单 tile blob + 模型权重工作集 + 解码/编码器缓冲，按 32 MiB 计。 */
internal const val ENHANCE_RESERVE_BYTES: Long = 32L * 1024L * 1024L

/** 默认 tile 边长（与原生 g_tile 默认值一致）。 */
internal const val ENHANCE_DEFAULT_TILE: Int = 256

/** 原生 tile 重叠像素（与原生 kTileOverlap 一致）。 */
internal const val ENHANCE_TILE_OVERLAP: Int = 16

/** 超分时每个输入像素的峰值字节数。scale <= 1 时按 1 算。 */
internal fun upscaleBytesPerInputPixel(scale: Float): Long {
    val s = if (scale > 1f) scale.toDouble() else 1.0
    val upwork = (KOTLIN_UPWORK_BYTES_PER_PIXEL.toDouble() * s * s).toLong()
    return UPSCALE_NATIVE_BIG_BYTES_PER_PIXEL + KOTLIN_SRC_BYTES_PER_PIXEL + upwork
}

/** 补帧时每个输入像素的峰值字节数。 */
internal fun interpolateBytesPerInputPixel(): Long =
    INTERPOLATE_NATIVE_BYTES_PER_PIXEL + INTERPOLATE_NCNN_BYTES_PER_PIXEL + INTERPOLATE_KOTLIN_BYTES_PER_PIXEL

/**
 * 给定内存预算，返回超分允许的最大「输入像素数」。
 * 预算 <= 0 或扣掉固定预留后不足一个像素时返回 0（表示一个像素都不允许）。
 */
internal fun maxSafeInputPixels(scale: Float, budgetBytes: Long): Long {
    if (budgetBytes <= 0L) return 0L
    val usable = budgetBytes - ENHANCE_RESERVE_BYTES
    if (usable <= 0L) return 0L
    val perPixel = upscaleBytesPerInputPixel(scale)
    if (perPixel <= 0L) return 0L
    return usable / perPixel
}

/** 补帧允许的最大「输入像素数」。 */
internal fun maxSafeInterpolatePixels(budgetBytes: Long): Long {
    if (budgetBytes <= 0L) return 0L
    val usable = budgetBytes - ENHANCE_RESERVE_BYTES
    if (usable <= 0L) return 0L
    val perPixel = interpolateBytesPerInputPixel()
    if (perPixel <= 0L) return 0L
    return usable / perPixel
}

/** 超分整帧峰值字节数（含固定预留），用于错误提示。 */
internal fun upscalePeakBytes(width: Int, height: Int, scale: Float): Long {
    if (width <= 0 || height <= 0) return 0L
    return (width.toLong() * height.toLong()) * upscaleBytesPerInputPixel(scale) + ENHANCE_RESERVE_BYTES
}

/** 补帧整帧峰值字节数（含固定预留），用于错误提示。 */
internal fun interpolatePeakBytes(width: Int, height: Int): Long {
    if (width <= 0 || height <= 0) return 0L
    return (width.toLong() * height.toLong()) * interpolateBytesPerInputPixel() + ENHANCE_RESERVE_BYTES
}

internal fun fitsUpscaleBudget(width: Int, height: Int, scale: Float, budgetBytes: Long): Boolean {
    if (width <= 0 || height <= 0) return false
    return width.toLong() * height.toLong() <= maxSafeInputPixels(scale, budgetBytes)
}

internal fun fitsInterpolateBudget(width: Int, height: Int, budgetBytes: Long): Boolean {
    if (width <= 0 || height <= 0) return false
    return width.toLong() * height.toLong() <= maxSafeInterpolatePixels(budgetBytes)
}

/** 编码器要求偶数宽高：<= 2 归 2，奇数减 1（向下取偶，不放大画面）。 */
internal fun evenAlign(v: Int): Int {
    if (v <= 2) return 2
    return if ((v and 1) != 0) v - 1 else v
}

/** 把宽高一起对齐到偶数。 */
internal fun alignEvenSize(width: Int, height: Int): Pair<Int, Int> =
    Pair(evenAlign(width), evenAlign(height))

/** tile 划分结果：单块边长不超过 maxTile，且必须完整覆盖整图。 */
internal data class TilePlan(
    val tileW: Int,
    val tileH: Int,
    val cols: Int,
    val rows: Int
) {
    val count: Int get() = cols * rows
}

/**
 * 按 maxTile 划分整图。maxTile <= 0 表示不分块（整图一块）。
 * 单块边长 = min(maxTile, 边长)，块数向上取整，保证 cols*tileW >= width。
 */
internal fun planTiles(width: Int, height: Int, maxTile: Int = ENHANCE_DEFAULT_TILE): TilePlan {
    val w = max(width, 1)
    val h = max(height, 1)
    if (maxTile <= 0) return TilePlan(w, h, 1, 1)
    val tileW = min(maxTile, w)
    val tileH = min(maxTile, h)
    val cols = (w + tileW - 1) / tileW
    val rows = (h + tileH - 1) / tileH
    return TilePlan(tileW, tileH, cols, rows)
}

/**
 * 在预算内为超分挑选 tile 边长：tile 越小，ncnn 单块 blob 越小，但块数变多、更慢。
 * 预算已被整图峰值吃满时退回默认 256；返回值永远 <= ENHANCE_DEFAULT_TILE。
 */
internal fun suggestTileSize(width: Int, height: Int, scale: Float, budgetBytes: Long): Int {
    if (width <= 0 || height <= 0) return ENHANCE_DEFAULT_TILE
    val spare = budgetBytes - upscalePeakBytes(width, height, scale)
    if (spare <= 0L) return ENHANCE_DEFAULT_TILE
    // ncnn 单块输出 blob ≈ (tile + 2*overlap)^2 * 4x * 3 通道 * 4 字节 = 48 B / tile 像素
    val perTilePixel = 48L
    val side = Math.sqrt((spare / perTilePixel).toDouble()).toInt() - 2 * ENHANCE_TILE_OVERLAP
    if (side <= 0) return ENHANCE_DEFAULT_TILE
    return min(side, ENHANCE_DEFAULT_TILE)
}
