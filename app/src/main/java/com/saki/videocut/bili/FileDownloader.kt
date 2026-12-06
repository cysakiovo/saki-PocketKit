package com.saki.videocut.bili

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext

object FileDownloader {

    private const val BUFFER_SIZE = 64 * 1024

    /**
     * 把 url 流式下载到 dest；失败时依次尝试 backupUrls；dest 已存在且长度 > 0 时用 Range 断点续传。
     * onProgress(已下载字节, 总字节)，总字节未知时传 -1。可被协程取消。失败抛 IOException。
     */
    suspend fun download(
        url: String,
        backupUrls: List<String> = emptyList(),
        dest: File,
        headers: Map<String, String> = BiliHttp.cdnHeaders(),
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ) {
        val candidates = (listOf(url) + backupUrls).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (candidates.isEmpty()) throw IOException("没有可用的下载地址")
        val parent = dest.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        var lastError: IOException? = null
        for (candidate in candidates) {
            coroutineContext.ensureActive()
            try {
                downloadOnce(candidate, dest, headers, onProgress)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                lastError = if (e is IOException) e else IOException("下载失败：" + e.message, e)
            }
        }
        throw lastError ?: IOException("下载失败：$url")
    }

    private suspend fun downloadOnce(
        url: String,
        dest: File,
        headers: Map<String, String>,
        onProgress: (Long, Long) -> Unit
    ) {
        withContext(Dispatchers.IO) {
            val existing = if (dest.exists() && dest.length() > 0) dest.length() else 0L
            val builder = Request.Builder().url(url)
            headers.forEach { (k, v) -> builder.header(k, v) }
            if (existing > 0) builder.header("Range", "bytes=$existing-")
            val call = BiliHttp.client.newCall(builder.build())
            val response = call.await()
            response.use { resp ->
                if (resp.code == 416 && existing > 0) {
                    onProgress(existing, existing)
                    return@withContext
                }
                if (!resp.isSuccessful) throw IOException("HTTP " + resp.code + " " + resp.message)
                val body = resp.body ?: throw IOException("响应体为空")
                var resumeFrom = existing
                if (existing > 0) {
                    if (resp.code != 206) {
                        resumeFrom = 0L
                    } else {
                        val start = parseRangeStart(resp.header("Content-Range"))
                        if (start != null && start != existing) resumeFrom = 0L
                    }
                }
                val contentLength = body.contentLength()
                val total = when {
                    contentLength > 0 && resumeFrom > 0 -> resumeFrom + contentLength
                    contentLength > 0 -> contentLength
                    else -> parseRangeTotal(resp.header("Content-Range")) ?: -1L
                }
                var downloaded = resumeFrom
                onProgress(downloaded, total)
                RandomAccessFile(dest, "rw").use { raf ->
                    if (resumeFrom > 0) raf.seek(resumeFrom) else raf.setLength(0L)
                    val buffer = ByteArray(BUFFER_SIZE)
                    body.byteStream().use { input ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            raf.write(buffer, 0, read)
                            downloaded += read
                            onProgress(downloaded, total)
                        }
                    }
                }
                if (total > 0 && downloaded < total) {
                    throw IOException("下载不完整：$downloaded / $total")
                }
            }
        }
    }

    private val CONTENT_RANGE_REGEX = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)")

    private fun parseRangeStart(header: String?): Long? {
        val match = CONTENT_RANGE_REGEX.find(header ?: return null) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    private fun parseRangeTotal(header: String?): Long? {
        val match = CONTENT_RANGE_REGEX.find(header ?: return null) ?: return null
        return match.groupValues[3].toLongOrNull()
    }
}
