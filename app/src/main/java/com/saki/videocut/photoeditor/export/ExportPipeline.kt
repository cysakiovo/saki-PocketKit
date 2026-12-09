// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.export

import android.content.Context
import android.net.Uri
import com.saki.videocut.photoeditor.decode.DecodeResult
import com.saki.videocut.photoeditor.decode.SafeBitmapDecoder
import com.saki.videocut.photoeditor.exif.ExifPolicy
import com.saki.videocut.photoeditor.exif.ExifTools
import com.saki.videocut.photoeditor.ops.BitmapOps
import com.saki.videocut.photoeditor.ops.FormatEncoder
import com.saki.videocut.photoeditor.ops.OutputFormat
import com.saki.videocut.photoeditor.save.MediaSaver
import com.saki.videocut.photoeditor.session.PhotoOp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class ExportRequest(
    val sourceUri: Uri,
    val ops: List<PhotoOp>,
    val format: OutputFormat,
    val quality: Int,
    val targetBytes: Long?,
    val exifPolicy: ExifPolicy,
    val exifOverrides: Map<String, String?>,
    val baseName: String
)

data class ExportResult(
    val file: File,
    val width: Int,
    val height: Int,
    val bytes: Long,
    val qualityUsed: Int,
    val downsampled: Boolean,
    val exifCopied: Int,
    val exifError: String?
)

/**
 * 导出管线：安全解码 -> 重放 op 日志 -> 编码（可选二分求质量）-> EXIF 策略 -> 私有目录临时文件。
 *
 * 取消：解码步骤不可中断，其余步骤在分块之间检查协程取消；
 * 任何异常（含取消）都会删除临时文件。
 */
object ExportPipeline {

    suspend fun export(
        context: Context,
        request: ExportRequest,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): ExportResult = withContext(Dispatchers.Default) {
        onProgress(0.02f, "解码")
        val decoded: DecodeResult = SafeBitmapDecoder.decodeForExportDetailed(context, request.sourceUri)
        val target = MediaSaver.tempFile(
            context,
            MediaSaver.defaultName(request.baseName, request.format.extension)
        )
        try {
            onProgress(0.15f, "处理")
            val result = BitmapOps.applyAll(decoded.bitmap, request.ops, { p ->
                onProgress(0.15f + p * 0.45f, "处理")
            })
            val width = result.width
            val height = result.height
            val quality = request.targetBytes?.takeIf { it > 0 }?.let { bytes ->
                FormatEncoder.findQualityForTarget(result, request.format, bytes) { p ->
                    onProgress(0.6f + p * 0.25f, "压缩")
                }
            } ?: request.quality
            onProgress(0.88f, "编码")
            target.outputStream().buffered().use { out ->
                FormatEncoder.encode(result, request.format, quality, out)
            }
            if (result !== decoded.bitmap) result.recycle()
            decoded.bitmap.recycle()

            var exifCopied = 0
            var exifError: String? = null
            onProgress(0.93f, "EXIF")
            if (request.exifPolicy != ExifPolicy.StripAll || request.exifOverrides.isNotEmpty()) {
                ExifTools.applyToFile(
                    context,
                    request.sourceUri,
                    target,
                    request.exifPolicy,
                    request.exifOverrides
                ).onSuccess { exifCopied = it }
                    .onFailure { exifError = it.message ?: "EXIF 写入失败" }
            }
            onProgress(1f, "完成")
            ExportResult(
                file = target,
                width = width,
                height = height,
                bytes = target.length(),
                qualityUsed = quality,
                downsampled = decoded.downsampled,
                exifCopied = exifCopied,
                exifError = exifError
            )
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
    }
}
