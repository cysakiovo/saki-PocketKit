package com.saki.videocut.media

import androidx.annotation.StringRes
import com.saki.videocut.R

import android.media.MediaMetadataRetriever
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 播放页「本地文件」信息块用到的纯逻辑：读文件层面信息 + 格式化。
 *
 * 读取与格式化都放在这里（不碰 Compose / 上下文），方便 JVM 单测；
 * 媒体层面信息（时长 / 分辨率 / 编码）用工程里已有的 MediaMetadataRetriever 一次读完，
 * 只解析容器头不解码，拿不到就返回 null，不抛异常。
 */

/** 文件层面信息：绝对路径 / 字节数 / 最后修改时间（毫秒） */
data class LocalFileInfo(
    val path: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

/** 媒体层面信息；宽高已按 rotation 换算成显示方向 */
data class LocalMediaInfo(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val mimeType: String
)

object LocalVideoInfo {

    /** 读不到时界面统一显示这句 */
    const val UNREADABLE = "无法读取"

    /** [UNREADABLE] 对应的字符串资源 id，供 UI 层按当前语言展示。 */
    @StringRes
    val UNREADABLE_RES: Int = R.string.vm_unreadable

    private const val TIME_PATTERN = "yyyy-MM-dd HH:mm"

    private val CODEC_LABELS = mapOf(
        "avc" to "H.264",
        "hevc" to "H.265",
        "av1" to "AV1",
        "vp9" to "VP9",
        "vp8" to "VP8",
        "mpeg4" to "MPEG-4"
    )

    /** 读文件层面信息；文件不存在 / 不是普通文件 / 读不到时返回 null，界面显示「无法读取」 */
    fun readFile(file: File): LocalFileInfo? = try {
        if (!file.isFile) {
            null
        } else {
            LocalFileInfo(file.absolutePath, file.length(), file.lastModified())
        }
    } catch (_: Exception) {
        null
    }

    /** 一次 setDataSource 读时长 / 分辨率 / 编码；不是视频、读不到都返回 null */
    fun readMedia(file: File): LocalMediaInfo? {
        if (!file.isFile) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            var width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            var height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            // 竖拍视频的宽高是躺着的，换算成显示方向
            if (rotation == 90 || rotation == 270) {
                val swap = width
                width = height
                height = swap
            }
            val mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
            if (duration <= 0L && width <= 0 && height <= 0 && mime.isBlank()) {
                null
            } else {
                LocalMediaInfo(duration, width, height, mime)
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** 字节数 -> 人类可读大小（与 ui.formatBytes 同一套写法）；负数表示读不到 */
    fun formatSize(bytes: Long): String {
        if (bytes < 0L) return UNREADABLE
        if (bytes < 1024L) return bytes.toString() + " B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    /** 毫秒时间戳 -> "yyyy-MM-dd HH:mm"；0 / 负数表示读不到 */
    fun formatLastModified(ms: Long): String =
        if (ms <= 0L) UNREADABLE
        else SimpleDateFormat(TIME_PATTERN, Locale.getDefault()).format(Date(ms))

    /** 宽高 -> "1920×1080"；任一维度读不到就是「无法读取」 */
    fun formatResolution(width: Int, height: Int): String =
        if (width <= 0 || height <= 0) UNREADABLE else "$width×$height"

    /** "video/hevc" -> "H.265"；认不出的编码直接大写子类型，空串是「无法读取」 */
    fun formatCodec(mimeType: String): String {
        val sub = mimeType.substringAfterLast('/').trim().lowercase(Locale.US)
        if (sub.isEmpty()) return UNREADABLE
        return CODEC_LABELS[sub] ?: sub.uppercase(Locale.US)
    }
}
