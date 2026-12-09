package com.saki.videocut.filemode.download

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/**
 * H6: 通用 HTTP 下载器（与 B 站分片专用的 bili/FileDownloader.kt 无关，不要混用）。
 *
 * 能力：
 * - HEAD 之外的 GET，支持 Range 断点续传
 * - 206 追加写 .part / 200 清空重写 / 416 删 .part 从头再来（只重试一次）
 * - 取消（协程取消）后 .part 保留，长度即已下载字节数
 * - 每 200ms 回调一次进度，避免高频刷 UI
 * - 结束后校验落盘字节数与 Content-Length 一致，不一致抛 SizeMismatchException
 */
class HttpDownloader(private val client: OkHttpClient) {

    class HttpStatusException(val code: Int) : IOException("HTTP " + code)

    class SizeMismatchException(val expected: Long, val actual: Long) :
        IOException("size mismatch: expected " + expected + " but got " + actual)

    /** bytesWritten 是 .part 的最终长度；totalBytes 为 -1 表示服务端未给长度 */
    data class Result(val bytesWritten: Long, val totalBytes: Long, val resumed: Boolean)

    /**
     * 把 url 下到 part 里（part 是临时 .part 文件，不是最终文件名）。
     * 调用方负责暂停时保留 part、取消时删除 part。
     */
    suspend fun download(
        url: String,
        part: File,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        var existing = if (part.isFile) part.length() else 0L
        var restarted = false
        var result: Result? = null
        while (result == null) {
            val response = client.newCall(buildRequest(url, existing)).execute()
            val code = response.code
            if (code == 416) {
                // 服务端认为 Range 越界：.part 失效（源文件变小或已变），删掉从头来
                response.close()
                part.delete()
                if (restarted) throw HttpStatusException(416)
                restarted = true
                existing = 0L
                continue
            }
            try {
                if (code != 200 && code != 206) throw HttpStatusException(code)
                val body = response.body ?: throw IOException("empty response body")
                val append = code == 206 && existing > 0L
                val total = if (code == 206) {
                    parseTotalFromContentRange(response.header("Content-Range")) ?: (existing + body.contentLength())
                } else {
                    body.contentLength()
                }
                part.parentFile?.mkdirs()
                if (!append && part.exists() && !part.delete()) {
                    throw IOException("cannot reset part file: " + part.absolutePath)
                }
                copyBody(body, part, if (append) existing else 0L, total, onProgress, ctx)
                val finalLength = part.length()
                if (finalLength <= 0L) throw IOException("downloaded file is empty")
                if (total > 0L && finalLength != total) throw SizeMismatchException(total, finalLength)
                result = Result(finalLength, total, append)
            } finally {
                response.close()
            }
        }
        result ?: Result(0L, -1L, false)
    }

    private fun buildRequest(url: String, existing: Long): Request {
        val builder = Request.Builder()
            .url(url)
            // 关掉 gzip：压缩后 Content-Length 与实际落盘字节数不一致，校验会误报
            .header("Accept-Encoding", "identity")
        if (existing > 0L) builder.header("Range", "bytes=" + existing + "-")
        return builder.build()
    }

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val match = CONTENT_RANGE_TOTAL.find(header) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    private fun copyBody(
        body: ResponseBody,
        part: File,
        offset: Long,
        total: Long,
        onProgress: (Long, Long) -> Unit,
        ctx: CoroutineContext
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        var downloaded = offset
        var lastReportAt = SystemClock.elapsedRealtime()
        onProgress(downloaded, total)
        FileOutputStream(part, offset > 0L).use { out ->
            body.byteStream().use { input ->
                while (true) {
                    ctx.ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    out.write(buffer, 0, read)
                    downloaded += read
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastReportAt >= PROGRESS_INTERVAL_MS) {
                        out.flush()
                        onProgress(downloaded, total)
                        lastReportAt = now
                    }
                }
                out.flush()
            }
        }
        onProgress(downloaded, total)
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val PROGRESS_INTERVAL_MS = 200L
        val CONTENT_RANGE_TOTAL = Regex("/\\s*(\\d+)")
    }
}
