package com.saki.videocut.filemode.download

import com.saki.videocut.util.ErrorKind
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * H6: 通用 HTTP 下载任务的状态机。
 *
 * 状态迁移：
 * - PENDING -> RUNNING（被 worker 取到）
 * - RUNNING -> PAUSED（用户暂停，撤销协程，保留 .part）
 * - RUNNING -> DONE（校验通过并落盘）
 * - RUNNING -> FAILED（网络 / 磁盘 / 校验失败，保留 .part 供重试续传）
 * - PAUSED / FAILED -> PENDING（继续 / 重试，从 .part 续）
 * - 任意状态 -> 被取消（任务从队列移除，.part 删除）
 *
 * 纯数据，不含 Android 依赖；state 与 downloadedBytes 会随快照一起 Gson 序列化，
 * 用于进程被杀后恢复「暂停中的任务」。
 */
enum class DownloadState {
    PENDING,
    RUNNING,
    PAUSED,
    DONE,
    FAILED
}

data class DownloadTask(
    val id: String,
    val url: String,
    val fileName: String,
    val mimeType: String = "",
    /** 服务端 Content-Length；-1 表示未知（分块传输或未探测） */
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val state: DownloadState = DownloadState.PENDING,
    /** Accept-Ranges: bytes 或探测阶段拿到过 206 */
    val supportsResume: Boolean = true,
    /** 失败时存 ErrorKind 的 name，UI 用它复用 ErrorPanel */
    val errorKind: String? = null,
    val errorCode: Int = 0,
    val savedUri: String? = null,
    val savedPath: String? = null,
    val createdAt: Long = System.currentTimeMillis()
) {

    /** 0f..1f；总长未知且未完成时返回 0，交给 UI 显示不确定进度条 */
    val progress: Float
        get() = when {
            state == DownloadState.DONE -> 1f
            totalBytes > 0L -> (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }

    val isIndeterminate: Boolean
        get() = state != DownloadState.DONE && totalBytes <= 0L

    /** 占角标的「运行中」任务（PENDING 也算，它在队列里等着占并发位） */
    val isActive: Boolean
        get() = state == DownloadState.PENDING || state == DownloadState.RUNNING
}

/** 把异常 / HTTP 状态码翻译成 ErrorKind，UI 直接交给 ErrorCatalog 生成三段文案。 */
object ErrorMapper {

    fun kindOf(t: Throwable): ErrorKind = when (t) {
        is HttpDownloader.HttpStatusException -> kindOfCode(t.code)
        is HttpDownloader.SizeMismatchException -> ErrorKind.FILE_CORRUPT
        is UnknownHostException -> ErrorKind.DNS
        is SocketTimeoutException -> ErrorKind.TIMEOUT
        is ConnectException -> ErrorKind.CONN_REFUSED
        is FileNotFoundException -> ErrorKind.FILE_NOT_FOUND
        is IOException -> if (t.message?.contains("ENOSPC", ignoreCase = true) == true) {
            ErrorKind.DISK_FULL
        } else {
            ErrorKind.IO_ERROR
        }
        else -> ErrorKind.IO_ERROR
    }

    fun kindOfCode(code: Int): ErrorKind = when {
        code == 403 -> ErrorKind.HTTP_403
        code == 404 -> ErrorKind.HTTP_404
        code == 429 -> ErrorKind.HTTP_429
        code >= 500 -> ErrorKind.HTTP_5XX
        code > 0 -> ErrorKind.BAD_RESPONSE
        else -> ErrorKind.IO_ERROR
    }

    /** 反向：快照里存的是 name，恢复时容错解析 */
    fun fromName(name: String?): ErrorKind =
        if (name.isNullOrBlank()) {
            ErrorKind.IO_ERROR
        } else {
            ErrorKind.entries.firstOrNull { it.name == name } ?: ErrorKind.IO_ERROR
        }
}

/**
 * 文件名小工具（只做纯字符串处理）。
 *
 * 备注：与 S4 的 photo/core/BatchRename.sanitize 分工不同——那边负责清洗非法字符与截断，
 * 这里只补扩展名与重名后缀；重名判定最终仍以真实目录 / MediaStore 查询为准。
 */
internal object FileNames {

    fun extensionFor(mimeType: String): String = when {
        mimeType.contains("mp4", true) -> ".mp4"
        mimeType.contains("matroska", true) -> ".mkv"
        mimeType.contains("webm", true) -> ".webm"
        mimeType.contains("mpeg", true) && mimeType.startsWith("audio", true) -> ".mp3"
        mimeType.contains("mp3", true) -> ".mp3"
        mimeType.contains("m4a", true) -> ".m4a"
        mimeType.contains("flac", true) -> ".flac"
        mimeType.contains("wav", true) -> ".wav"
        mimeType.contains("jpeg", true) -> ".jpg"
        mimeType.contains("png", true) -> ".png"
        mimeType.contains("webp", true) -> ".webp"
        mimeType.contains("gif", true) -> ".gif"
        mimeType.contains("pdf", true) -> ".pdf"
        mimeType.contains("zip", true) -> ".zip"
        mimeType.contains("7z", true) -> ".7z"
        mimeType.contains("rar", true) -> ".rar"
        mimeType.contains("apk", true) -> ".apk"
        mimeType.contains("json", true) -> ".json"
        mimeType.contains("text/plain", true) -> ".txt"
        else -> ""
    }

    fun hasExtension(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        return dot > 0 && dot < name.length - 1 && name.length - dot <= 12
    }

    /** 没有扩展名时按 MIME 补一个，避免落盘后系统认不出来 */
    fun ensureExtension(name: String, mimeType: String): String {
        if (hasExtension(name)) return name
        val ext = extensionFor(mimeType)
        return if (ext.isEmpty()) name else name + ext
    }

    /** a.mp4 + 2 -> a-2.mp4；后缀插在扩展名前 */
    fun withIndex(name: String, index: Int): String {
        if (index <= 0) return name
        val dot = name.lastIndexOf('.')
        return if (dot > 0) {
            name.substring(0, dot) + "-" + index + name.substring(dot)
        } else {
            name + "-" + index
        }
    }

    /** 在给定的「已被占用」集合里找一个不冲突的名字（集合内小写比较） */
    fun unique(name: String, taken: Set<String>): String {
        if (!taken.contains(name.lowercase())) return name
        var i = 1
        while (i <= 999) {
            val candidate = withIndex(name, i)
            if (!taken.contains(candidate.lowercase())) return candidate
            i++
        }
        return withIndex(name, System.currentTimeMillis().toInt())
    }
}
