package com.saki.videocut.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * 用 MediaMetadataRetriever 取帧 / 读元数据。
 */
object FrameGrabber {

    private const val JPEG_QUALITY = 92

    /** 取 timeMs 处的帧存成 JPEG（质量 92），maxWidth>0 时等比缩小。返回 out。 */
    suspend fun grab(src: File, timeMs: Long, out: File, maxWidth: Int = 0): File {
        return withContext(Dispatchers.IO) {
            val bitmap = decodeFrame(src, timeMs, maxWidth)
            try {
                out.parentFile?.mkdirs()
                FileOutputStream(out).use { stream ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)) {
                        throw IOException("JPEG 编码失败")
                    }
                    stream.flush()
                }
                out
            } catch (e: Exception) {
                runCatching { out.delete() }
                throw IllegalStateException(
                    "保存截帧失败：${out.name}（${e.message ?: e.javaClass.simpleName}）",
                    e
                )
            } finally {
                bitmap.recycle()
            }
        }
    }

    /** 取 timeMs 处的帧，返回 Bitmap（调用方负责回收）。 */
    suspend fun grabBitmap(src: File, timeMs: Long, maxWidth: Int = 0): Bitmap {
        return withContext(Dispatchers.IO) { decodeFrame(src, timeMs, maxWidth) }
    }

    suspend fun durationMs(src: File): Long {
        return withContext(Dispatchers.IO) {
            withRetriever(src) { retriever ->
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    ?: throw IllegalStateException("无法读取视频时长：${src.name}")
            }
        }
    }

    suspend fun videoSize(src: File): Pair<Int, Int> {
        return withContext(Dispatchers.IO) {
            withRetriever(src) { retriever ->
                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0
                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0
                if (width <= 0 || height <= 0) {
                    throw IllegalStateException("无法读取视频尺寸：${src.name}")
                }
                width to height
            }
        }
    }

    private fun decodeFrame(src: File, timeMs: Long, maxWidth: Int): Bitmap {
        if (timeMs < 0L) throw IllegalArgumentException("截帧时间点不能为负：${timeMs}")
        val bitmap = withRetriever(src) { retriever ->
            val timeUs = timeMs * 1000L
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: throw IllegalStateException("无法在 ${timeMs}ms 处取到画面：${src.name}")
        }
        return scaleIfNeeded(bitmap, maxWidth)
    }

    private fun scaleIfNeeded(bitmap: Bitmap, maxWidth: Int): Bitmap {
        if (maxWidth <= 0 || bitmap.width <= maxWidth) return bitmap
        val height = (bitmap.height.toLong() * maxWidth / bitmap.width).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, maxWidth, height, true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private inline fun <T> withRetriever(src: File, block: (MediaMetadataRetriever) -> T): T {
        if (!src.isFile) throw IllegalArgumentException("视频文件不存在：${src.absolutePath}")
        val retriever = MediaMetadataRetriever()
        try {
            try {
                retriever.setDataSource(src.absolutePath)
            } catch (e: Exception) {
                throw IllegalArgumentException(
                    "无法打开视频文件：${src.name}（${e.message ?: e.javaClass.simpleName}）",
                    e
                )
            }
            return block(retriever)
        } finally {
            runCatching { retriever.release() }
        }
    }
}
