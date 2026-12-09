// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.ops

import android.graphics.Bitmap
import android.os.Build
import kotlinx.coroutines.yield
import java.io.OutputStream

/** 输出格式。 */
enum class OutputFormat(val mimeType: String, val extension: String, val supportsQuality: Boolean) {
    JPEG("image/jpeg", "jpg", true),
    PNG("image/png", "png", false),
    WEBP("image/webp", "webp", true);

    // API 30 以下没有 WEBP_LOSSY，退回 deprecated 的 WEBP（同为有损）
    @Suppress("DEPRECATION")
    val compressFormat: Bitmap.CompressFormat
        get() = when (this) {
            JPEG -> Bitmap.CompressFormat.JPEG
            PNG -> Bitmap.CompressFormat.PNG
            // WEBP_LOSSY 自 API 30 才有；低版本退到废弃的 WEBP（有损，行为等价）
            WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
        }
}

/** 格式转换与压缩：Bitmap.compress + 二分求质量。 */
object FormatEncoder {

    suspend fun encode(bitmap: Bitmap, format: OutputFormat, quality: Int, out: OutputStream) {
        val ok = bitmap.compress(format.compressFormat, quality.coerceIn(1, 100), out)
        yield()
        check(ok) { "编码失败: " + format.name }
    }

    /** 只统计字节数、不落盘，用于二分求质量时不产生大缓冲。 */
    suspend fun measure(bitmap: Bitmap, format: OutputFormat, quality: Int): Long {
        val sink = CountingOutputStream()
        bitmap.compress(format.compressFormat, quality.coerceIn(1, 100), sink)
        yield()
        return sink.count
    }

    /**
     * 二分求质量：返回不超过 [targetBytes] 的最大质量。
     * 若最低质量仍然超标，返回最低质量（由调用方提示实际大小）。
     */
    suspend fun findQualityForTarget(
        bitmap: Bitmap,
        format: OutputFormat,
        targetBytes: Long,
        minQuality: Int = 5,
        maxQuality: Int = 100,
        onProgress: (Float) -> Unit = {}
    ): Int {
        if (!format.supportsQuality) {
            onProgress(1f)
            return maxQuality
        }
        var low = minQuality.coerceIn(1, 100)
        var high = maxQuality.coerceIn(low, 100)
        var best = low
        var iteration = 0
        while (low <= high) {
            val mid = (low + high) / 2
            val size = measure(bitmap, format, mid)
            iteration++
            onProgress((iteration / 7f).coerceAtMost(1f))
            if (size <= targetBytes) {
                best = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
            yield()
        }
        onProgress(1f)
        return best
    }

    private class CountingOutputStream : OutputStream() {
        var count: Long = 0
            private set

        override fun write(b: Int) {
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            count += len
        }
    }
}
