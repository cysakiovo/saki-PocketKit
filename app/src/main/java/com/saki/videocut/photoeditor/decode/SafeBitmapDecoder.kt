// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** 一次安全解码的结果：位图 + 原始尺寸 + 是否被降采样。 */
data class DecodeResult(
    val bitmap: Bitmap,
    val sourceSize: ImageSize,
    val requestedMaxPixels: Long,
    val downsampled: Boolean
) {
    val pixels: Long get() = bitmap.width.toLong() * bitmap.height.toLong()
}

/**
 * 统一解码入口。
 *
 * 1. 先用 [ImageSizeProbe] 探测尺寸（inJustDecodeBounds，不分配像素）；
 * 2. 再按像素预算算 inSampleSize（2 的幂），绝不整图进内存；
 * 3. 固定 ARGB_8888、禁用 HARDWARE 位图（后续要 Canvas/Matrix 处理）。
 *
 * 已知限制：BitmapFactory.decodeStream 本身不可中断，只在步骤之间检查取消。
 */
object SafeBitmapDecoder {

    private const val MAX_DIMENSION = 16384
    private const val MAX_SAMPLE = 64

    suspend fun decodeForPreview(
        context: Context,
        uri: Uri,
        maxPixels: Long = MemoryBudget.PREVIEW_MAX_PIXELS
    ): DecodeResult = decode(context, uri, maxPixels)

    suspend fun decodeForExportDetailed(context: Context, uri: Uri): DecodeResult =
        decode(context, uri, exportMaxPixels())

    /** 供 vendored cropper（com.saki.videocut.photo.crop）调用的导出解码入口。 */
    suspend fun decodeForExport(context: Context, uri: Uri?): Bitmap? {
        if (uri == null) return null
        return runCatching { decode(context, uri, exportMaxPixels()).bitmap }.getOrNull()
    }

    /** 导出像素上限：ADR 硬上限 48 MP 与运行时堆预算取小。 */
    fun exportMaxPixels(): Long = minOf(
        MemoryBudget.EXPORT_MAX_PIXELS,
        MemoryBudget.exportBudgetBytes() / MemoryBudget.BYTES_PER_PIXEL
    )

    suspend fun decode(context: Context, uri: Uri, maxPixels: Long): DecodeResult {
        coroutineContext.ensureActive()
        val size = ImageSizeProbe.probe(context, uri) ?: throw IOException("无法读取图片尺寸")
        val sample = computeSampleSize(size, maxPixels)
        yield()
        val bitmap = decodeSampled(context, uri, sample) ?: throw IOException("图片解码失败")
        return DecodeResult(bitmap, size, maxPixels, sample > 1)
    }

    /** 返回能让解码结果落在 [maxPixels] 与 [MAX_DIMENSION] 之内的最小 2 的幂采样倍数。 */
    fun computeSampleSize(size: ImageSize, maxPixels: Long): Int {
        var sample = 1
        while (sample < MAX_SAMPLE) {
            val width = size.width / sample
            val height = size.height / sample
            if (width <= 0 || height <= 0) break
            val pixels = width.toLong() * height.toLong()
            if (pixels <= maxPixels && maxOf(width, height) <= MAX_DIMENSION) break
            sample *= 2
        }
        return sample
    }

    private suspend fun decodeSampled(context: Context, uri: Uri, sample: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = false
            inJustDecodeBounds = false
        }
        val stream = ImageSizeProbe.openStream(context, uri) ?: return null
        coroutineContext.ensureActive()
        return stream.use { BitmapFactory.decodeStream(it, null, options) }
    }
}
