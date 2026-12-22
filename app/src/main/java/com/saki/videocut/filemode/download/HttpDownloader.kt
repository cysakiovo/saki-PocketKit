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
 * - GET 下载，支持严格断点续传（规则集中在 [ResumePolicy]，纯逻辑可单测）：
 *   · 续传前必须存在可用校验器（强 ETag 或 Last-Modified）且 URL 一致，否则不发 Range、从头下；
 *   · 续传请求带 `Range: bytes=<已有长度>-`，并有校验器时带 `If-Range`（强 ETag 优先）；
 *   · 只信任 206 且 Content-Range 起始偏移 == 已有长度、总长合理、响应校验器与保存一致的响应；
 *   · 200 / 缺 Content-Range / 起始偏移不符 / 总长不合理 / 校验器变化 → 整段重下（重置 .part 与元数据）；
 *   · 416 按原策略：删 .part + 元数据后从头重来，只重试一次。
 * - 校验器元数据随响应头立即写入 .part 旁 `.meta.json`（只存 URL / 强 ETag / Last-Modified / 总长，不存请求头）；
 *   取消（暂停）或失败时保留 .part + 元数据供下次严格续传；成功与重置后删除元数据。
 * - 取消（协程取消）后 .part 保留，长度即已下载字节数。
 * - 每 200ms 回调一次进度，避免高频刷 UI。
 * - 结束后校验落盘字节数与总长一致，不一致抛 SizeMismatchException。
 */
class HttpDownloader(private val client: OkHttpClient) {

    class HttpStatusException(val code: Int) : IOException("HTTP " + code)

    class SizeMismatchException(val expected: Long, val actual: Long) :
        IOException("size mismatch: expected " + expected + " but got " + actual)

    /** bytesWritten 是 .part 的最终长度；totalBytes 为 -1 表示服务端未给长度 */
    data class Result(val bytesWritten: Long, val totalBytes: Long, val resumed: Boolean)

    /**
     * 把 url 下到 part 里（part 是临时 .part 文件，不是最终文件名）。
     * 调用方负责暂停时保留 part、取消时删除 part 与元数据。
     */
    suspend fun download(
        url: String,
        part: File,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        val metaFile = ResumePolicy.metaFileFor(part)
        var forceFull = false
        var fullRetryUsed = false
        var result: Result? = null
        while (result == null) {
            ctx.ensureActive()
            val existing = if (part.isFile) part.length() else 0L
            val savedMeta = if (forceFull) null else ResumePolicy.loadMeta(metaFile)
            val canResume = !forceFull && ResumePolicy.canResume(url, existing, savedMeta)
            val headers: Map<String, String> =
                if (canResume) ResumePolicy.resumeHeaders(existing, savedMeta) else emptyMap()
            val response = client.newCall(buildRequest(url, headers)).execute()
            try {
                val code = response.code
                if (code == 416) {
                    // 416 按原策略：.part 失效（源文件变小或已变），删掉 .part 与元数据后从头来，只重试一次
                    if (fullRetryUsed) throw HttpStatusException(416)
                    part.delete()
                    ResumePolicy.deleteMeta(metaFile)
                    forceFull = true
                    fullRetryUsed = true
                    continue
                }
                if (code != 200 && code != 206) throw HttpStatusException(code)
                val body = response.body ?: throw IOException("empty response body")
                val etag = response.header("ETag")
                val lastModified = response.header("Last-Modified")
                val plan = ResumePolicy.planResponse(
                    url = url,
                    existingBytes = existing,
                    sentRange = canResume,
                    code = code,
                    etag = etag,
                    lastModified = lastModified,
                    contentRange = response.header("Content-Range"),
                    contentLength = body.contentLength(),
                    savedMeta = if (canResume) savedMeta else null
                )
                if (!plan.useResponseBody) {
                    // 206 不可信 / 缺 Content-Range / 校验器变化：丢弃这段响应，删 .part + 元数据后整段重下（只重试一次）
                    if (fullRetryUsed) throw IOException("untrusted resume response: " + plan.reason)
                    part.delete()
                    ResumePolicy.deleteMeta(metaFile)
                    forceFull = true
                    fullRetryUsed = true
                    continue
                }
                part.parentFile?.mkdirs()
                if (!plan.append && part.exists() && !part.delete()) {
                    throw IOException("cannot reset part file: " + part.absolutePath)
                }
                // 响应头通过校验后立刻保存元数据：之后无论被暂停取消还是断网，下次按同一校验器严格续传
                ResumePolicy.saveMetaFrom(metaFile, url, etag, lastModified, plan.totalBytes)
                val offset = if (plan.append) existing else 0L
                copyBody(body, part, offset, plan.totalBytes, onProgress, ctx)
                val finalLength = part.length()
                if (finalLength <= 0L) throw IOException("downloaded file is empty")
                if (plan.totalBytes > 0L && finalLength != plan.totalBytes) {
                    throw SizeMismatchException(plan.totalBytes, finalLength)
                }
                // 下载成功：元数据不再需要（.part 交给 DownloadSink 保存；取消时由队列清理元数据）
                ResumePolicy.deleteMeta(metaFile)
                result = Result(finalLength, plan.totalBytes, plan.append)
            } finally {
                response.close()
            }
        }
        result ?: Result(0L, -1L, false)
    }

    private fun buildRequest(url: String, extraHeaders: Map<String, String>): Request {
        val builder = Request.Builder()
            .url(url)
            // 关掉 gzip：压缩后 Content-Length 与实际落盘字节数不一致，校验会误报
            .header("Accept-Encoding", "identity")
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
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
                    if (read == 0) continue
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
    }
}
