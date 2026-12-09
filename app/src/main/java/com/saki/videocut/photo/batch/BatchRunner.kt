// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 cysakiovo
// H3
package com.saki.videocut.photo.batch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.saki.videocut.R
import com.saki.videocut.photo.core.ImgSize
import com.saki.videocut.photoeditor.decode.MemoryBudget
import com.saki.videocut.photoeditor.decode.SafeBitmapDecoder
import com.saki.videocut.photoeditor.exif.ExifPolicy
import com.saki.videocut.photoeditor.exif.ExifTools
import com.saki.videocut.photoeditor.ops.BitmapOps
import com.saki.videocut.photoeditor.ops.FormatEncoder
import com.saki.videocut.photoeditor.ops.OutputFormat
import com.saki.videocut.photoeditor.save.MediaSaver
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** 一张待处理图片：content uri + 展示用文件名（不含路径）。 */
data class BatchItem(val uri: Uri, val name: String)

/** 整批执行结果；[saved] 为写入相册后的 uri，[failures] 为失败清单。 */
data class BatchOutcome(
    val saved: List<Uri>,
    val failures: List<BatchFailure>,
    val cancelled: Boolean,
)

/**
 * 批量执行管线：解码 -> EXIF 转正 -> 缩放 -> 水印/贴纸 -> 编码 -> 写 EXIF -> 存相册。
 *
 * 逐张处理、单张失败不中断；每张位图都在 finally 里回收。OOM 时降采样重试一次。
 * 输出一律写到 MediaSaver 的缓存目录临时文件，成功后再进相册，绝不覆盖原图。
 */
object BatchRunner {

    private const val TAG_ORIENTATION_VALUE = "1"
    private const val DATE_PATTERN = "yyyyMMdd"
    private const val FALLBACK_STEM = "image"

    /**
     * 生成整批输出文件名。
     *
     * 先把每张的目标名算出来（重命名走模板，其余走 原名_batch.ext），
     * 再并上缓存目录里已存在的名字统一去重（_1、_2……）。
     */
    fun planNames(context: Context, items: List<BatchItem>, params: BatchParams, dateYmd: String): List<String> {
        val requested = items.mapIndexed { index, item ->
            if (params.op == BatchOpKind.Rename) {
                BatchEngine.renamedName(index = index, startAt = BatchEngine.RENAME_START_AT, originalName = item.name, pattern = params.renamePattern, dateYmd = dateYmd)
            } else {
                val ext = BatchEngine.formatFor(params.op, params, item.name).extension
                BatchEngine.outputName(item.name, ext)
            }
        }
        return BatchEngine.reserve(requested, taken = existingNames(context))
    }

    /** 缓存目录里已有的文件名，用于避免覆盖上一轮的输出。 */
    private fun existingNames(context: Context): List<String> =
        runCatching { MediaSaver.exportDir(context).list()?.filterNotNull().orEmpty() }.getOrDefault(emptyList())

    /** 当天日期 yyyyMMdd，供重命名模板 {date} 使用。 */
    fun today(): String = SimpleDateFormat(DATE_PATTERN, Locale.US).format(Date())

    /**
     * 执行整批。
     *
     * @param names 与 [items] 一一对应的输出文件名（[planNames] 的结果）
     * @param shouldCancel 返回 true 时在下一张开始前停下（已完成的项保留）
     * @param onProgress (已完成数, 总数)，回调前会切到主线程
     */
    suspend fun run(
        context: Context,
        items: List<BatchItem>,
        names: List<String>,
        params: BatchParams,
        shouldCancel: () -> Boolean = { false },
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): BatchOutcome = withContext(Dispatchers.IO) {
        val total = items.size
        val saved = ArrayList<Uri>(total)
        val failures = ArrayList<BatchFailure>()
        var cancelled = false
        val sticker = if (params.op == BatchOpKind.Sticker) loadSticker(context, params.stickerUri) else null
        if (params.op == BatchOpKind.Sticker && sticker == null) {
            items.forEachIndexed { index, item ->
                failures.add(BatchFailure(index, item.name, context.getString(R.string.batch_fail_sticker)))
            }
            return@withContext BatchOutcome(saved, failures, false)
        }
        try {
            items.forEachIndexed { index, item ->
                if (!currentCoroutineContext().isActive || shouldCancel()) {
                    cancelled = true
                    return@forEachIndexed
                }
                val name = names.getOrElse(index) {
                    BatchEngine.outputName(item.name, BatchEngine.extensionOf(item.name))
                }
                val error = runCatching { processOne(context, item, name, params, sticker) }.exceptionOrNull()
                if (error == null) {
                    saved.add(item.uri)
                } else {
                    failures.add(BatchFailure(index, item.name, reasonOf(context, error)))
                }
                withContext(Dispatchers.Main) { onProgress(index + 1, total) }
            }
        } finally {
            recycleQuietly(sticker)
        }
        BatchOutcome(saved, failures, cancelled || !currentCoroutineContext().isActive)
    }

    /** 处理单张并写入相册；失败抛异常由上层记录。 */
    private suspend fun processOne(
        context: Context,
        item: BatchItem,
        outputName: String,
        params: BatchParams,
        sticker: Bitmap?,
    ) {
        val owned = ArrayList<Bitmap>(4)
        var temp: File? = null
        try {
            if (params.op == BatchOpKind.Rename) {
                val copied = copyBytes(context, item.uri, outputName)
                temp = copied
                publish(context, copied, outputName, mimeFor(BatchEngine.extensionOf(outputName)))
                return
            }
            var work = decodeWithFallback(context, item.uri)
            owned.add(work)
            val rotated = rotate(work, BatchEngine.rotationDegrees(ExifTools.orientation(context, item.uri)))
            if (rotated != null && rotated !== work) {
                owned.add(rotated)
                work = rotated
            }
            if (params.op == BatchOpKind.Resize) {
                val target = BatchEngine.targetSize(ImgSize(work.width, work.height), params.resizeLongEdge)
                if (target.isValid && (target.width != work.width || target.height != work.height)) {
                    val resized = BitmapOps.resize(work, target.width, target.height)
                    if (resized !== work) {
                        owned.add(resized)
                        work = resized
                    }
                }
            }
            if (params.op.isOverlay) {
                val drawn = BatchRenderer.draw(work, params, sticker)
                if (drawn !== work) {
                    owned.add(drawn)
                    work = drawn
                }
            }
            val format = BatchEngine.formatFor(params.op, params, item.name)
            val file = MediaSaver.tempFile(context, outputName)
            temp = file
            writeEncoded(work, format, params.qualitySafe, file)
            val stripAll = params.op == BatchOpKind.StripExif
            val policy = if (stripAll) ExifPolicy.StripAll else ExifPolicy.Keep
            val overrides = if (stripAll) emptyMap() else mapOf(ExifInterface.TAG_ORIENTATION to TAG_ORIENTATION_VALUE)
            val exif = ExifTools.applyToFile(context, item.uri, file, policy, overrides)
            if (exif.isFailure) throw exif.exceptionOrNull() ?: IllegalStateException()
            publish(context, file, outputName, format.mimeType)
        } finally {
            owned.forEach { recycleQuietly(it) }
            temp?.let { runCatching { if (it.exists()) it.delete() } }
        }
    }

    /** 解码；遇到 OOM 降级为四分之一预算再试一次，仍失败就抛。 */
    private suspend fun decodeWithFallback(context: Context, uri: Uri): Bitmap {
        try {
            return SafeBitmapDecoder.decodeForExportDetailed(context, uri).bitmap
        } catch (oom: OutOfMemoryError) {
            System.gc()
            val relaxed = (MemoryBudget.EXPORT_MAX_PIXELS / 4L).coerceAtLeast(MemoryBudget.PREVIEW_MAX_PIXELS)
            return SafeBitmapDecoder.decode(context, uri, relaxed).bitmap
        }
    }

    /** 按 EXIF 方向旋转；角度为 0 或失败时返回 null（调用方保持原位图）。 */
    private fun rotate(source: Bitmap, degrees: Int): Bitmap? {
        if (degrees == 0) return null
        return runCatching {
            val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }.getOrNull()
    }

    /** 编码到本地临时文件；空文件视为失败。 */
    private suspend fun writeEncoded(bitmap: Bitmap, format: OutputFormat, quality: Int, target: File) {
        FileOutputStream(target).use { stream ->
            FormatEncoder.encode(bitmap, format, quality, stream)
            stream.flush()
        }
        check(target.length() > 0L) { target.name }
    }

    /** 重命名只拷贝原始字节，不重编码，画质零损失。 */
    private fun copyBytes(context: Context, uri: Uri, outputName: String): File {
        val target = MediaSaver.tempFile(context, outputName)
        val input = context.contentResolver.openInputStream(uri) ?: throw IllegalStateException(outputName)
        input.use { source ->
            FileOutputStream(target).use { sink -> source.copyTo(sink) }
        }
        check(target.length() > 0L) { target.name }
        return target
    }

    /** 写进相册（Pictures/LinkDeck）；返回 null 视为保存失败。 */
    private fun publish(context: Context, file: File, outputName: String, mimeType: String) {
        val uri = MediaSaver.saveToGallery(context, file, outputName, mimeType)
        check(uri != null) { outputName }
    }

    /** 扩展名 -> MIME（重命名分支用，避免把 png 写成 jpeg）。 */
    private fun mimeFor(extension: String): String = when (extension.lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "jpg", "jpeg" -> "image/jpeg"
        "heic", "heif" -> "image/heic"
        "gif" -> "image/gif"
        else -> "image/*"
    }

    /** 贴纸位图（预览预算即可）；取不到返回 null。 */
    private suspend fun loadSticker(context: Context, raw: String): Bitmap? {
        if (raw.isBlank()) return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        return runCatching { SafeBitmapDecoder.decode(context, uri, MemoryBudget.PREVIEW_MAX_PIXELS).bitmap }.getOrNull()
    }

    /** 异常 -> 展示用原因文案（全部取自 res）。 */
    private fun reasonOf(context: Context, error: Throwable): String {
        val res = when (error) {
            is OutOfMemoryError -> R.string.batch_fail_oom
            is java.io.IOException -> R.string.batch_fail_io
            else -> R.string.batch_fail_generic
        }
        return runCatching { context.getString(res) }.getOrElse { error.javaClass.simpleName }
    }

    private fun recycleQuietly(bitmap: Bitmap?) {
        if (bitmap == null) return
        runCatching { if (!bitmap.isRecycled) bitmap.recycle() }
    }

    /** 从 content uri 查真实文件名，查不到时退回路径末段。 */
    fun displayName(context: Context, uri: Uri): String {
        val fromProvider = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0) cursor.getString(column) else null
                } else {
                    null
                }
            }
        }.getOrNull()
        val raw = fromProvider ?: uri.lastPathSegment ?: FALLBACK_STEM
        val name = raw.substringAfterLast('/')
        return if (name.isBlank()) FALLBACK_STEM else name
    }
}
