package com.saki.videocut.bili

import com.saki.videocut.filemode.download.ResumePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext

/**
 * B 站分片下载器（m4s / 直链）。
 *
 * 严格续传（与 HttpDownloader 共用 [ResumePolicy] 纯逻辑）：
 * - dest 已存在且长度 > 0 时，只有 dest 旁 `.meta.json` 里有可用校验器（强 ETag / Last-Modified）且 URL 一致，
 *   才带 `Range: bytes=<已有长度>-` 与 `If-Range` 续传；没有校验器时不发 Range、从头下；
 * - 只信任 206 且 Content-Range 起始偏移 == 已有长度、总长合理、响应校验器与保存一致的响应；
 * - ETag / Last-Modified 不一致、缺 Content-Range、200 都整段重下（删 dest 与元数据，必要时重发一次无 Range 请求）；
 * - 416 按原策略：已有内容且服务端认为 Range 越界时视为已下完（清元数据后返回）；
 * - 元数据只存 URL / 强 ETag / Last-Modified / 总长，不存 headers（Referer/UA 等敏感/请求头不入缓存文件）；
 * - 成功、重置、取消后删元数据（取消时校验器已删的失效 dest 一并删除，不留半成品）；失败（IOException）时保留
 *   dest + 元数据，供调用方重试时严格校验后续传。不同候选 URL 不复用旧 URL 的续传数据（URL 不一致 → 从头下），
 *   避免混用旧数据。
 */
object FileDownloader {

    private const val BUFFER_SIZE = 64 * 1024

    /**
     * 把 url 流式下载到 dest；失败时依次尝试 backupUrls；dest 已存在且长度 > 0 时按严格规则断点续传。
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
        val metaFile = ResumePolicy.metaFileFor(dest)
        var lastError: IOException? = null
        try {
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
        } catch (e: CancellationException) {
            // 取消：删除续传元数据；校验器已删的 dest 视为失效半成品，一并删掉，不留残留
            ResumePolicy.deleteMeta(metaFile)
            runCatching { if (dest.exists()) dest.delete() }
            throw e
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
            val metaFile = ResumePolicy.metaFileFor(dest)
            var forceFull = false
            var fullRetryUsed = false
            while (true) {
                coroutineContext.ensureActive()
                val existing = if (dest.exists() && dest.length() > 0L) dest.length() else 0L
                val savedMeta = if (forceFull) null else ResumePolicy.loadMeta(metaFile)
                val canResume = !forceFull && ResumePolicy.canResume(url, existing, savedMeta)
                val builder = Request.Builder().url(url)
                headers.forEach { (k, v) -> builder.header(k, v) }
                if (canResume) {
                    ResumePolicy.resumeHeaders(existing, savedMeta).forEach { (k, v) -> builder.header(k, v) }
                }
                val call = BiliHttp.client.newCall(builder.build())
                val response = call.await()
                try {
                    val code = response.code
                    if (code == 416 && existing > 0L) {
                        // 416 按原策略：已有内容且服务端认为 Range 越界 → 视为已下完；元数据随成功清掉
                        ResumePolicy.deleteMeta(metaFile)
                        onProgress(existing, existing)
                        return@withContext
                    }
                    if (!response.isSuccessful) throw IOException("HTTP " + code + " " + response.message)
                    val body = response.body ?: throw IOException("响应体为空")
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
                        // 206 不可信 / 缺 Content-Range / 校验器变化：丢弃这段响应，删 dest + 元数据后整段重下（只重试一次）
                        if (fullRetryUsed) throw IOException("不可信的续传响应：" + plan.reason)
                        dest.delete()
                        ResumePolicy.deleteMeta(metaFile)
                        forceFull = true
                        fullRetryUsed = true
                        continue
                    }
                    val resumeFrom = if (plan.append) existing else 0L
                    if (!plan.append) {
                        if (dest.exists() && !dest.delete()) throw IOException("无法重置临时文件：" + dest.absolutePath)
                        ResumePolicy.deleteMeta(metaFile)
                    }
                    // 先落元数据再写数据：中断/取消/失败后仍能按同一校验器严格续传
                    ResumePolicy.saveMetaFrom(metaFile, url, etag, lastModified, plan.totalBytes)
                    var downloaded = resumeFrom
                    onProgress(downloaded, plan.totalBytes)
                    RandomAccessFile(dest, "rw").use { raf ->
                        if (resumeFrom > 0L) {
                            // 再核对一次实际文件长度，避免校验后文件被外部改动导致错位拼接
                            if (raf.length() != resumeFrom) {
                                throw IOException("续传文件长度变化：" + raf.length() + " != " + resumeFrom)
                            }
                            raf.seek(resumeFrom)
                        } else {
                            raf.setLength(0L)
                        }
                        val buffer = ByteArray(BUFFER_SIZE)
                        body.byteStream().use { input ->
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                raf.write(buffer, 0, read)
                                downloaded += read
                                onProgress(downloaded, plan.totalBytes)
                            }
                        }
                    }
                    if (plan.totalBytes > 0L && downloaded != plan.totalBytes) {
                        throw IOException("下载不完整：$downloaded / $plan.totalBytes")
                    }
                    // 成功：元数据不再需要
                    ResumePolicy.deleteMeta(metaFile)
                    return@withContext
                } finally {
                    response.close()
                }
            }
        }
    }
}
