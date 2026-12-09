package com.saki.videocut.filemode.download

import android.net.Uri
import com.saki.videocut.photo.core.BatchRename
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/**
 * HEAD 探测结果。UI 的「提取」页直接拿它显示文件名 / 大小 / 类型，
 * 下载队列也用它初始化 totalBytes 与 supportsResume。
 */
data class ProbeResult(
    val url: String,
    val fileName: String,
    val mimeType: String,
    /** Content-Length；-1 表示服务端没给（chunked 或压缩传输） */
    val totalBytes: Long,
    val supportsResume: Boolean,
    /** 跟随重定向后的最终 URL，供下载时复用（避免二次跳转拿不到 Range） */
    val finalUrl: String,
    /** true 表示这次探测走了 GET + Range 降级（服务端不支持 HEAD） */
    val usedGetFallback: Boolean = false
)

/**
 * H6: 链接探测。
 *
 * 优先 HEAD 拿 Content-Disposition / Content-Length / Content-Type / Accept-Ranges；
 * HEAD 不被支持（405 / 501 / 403 / 200 但无 Content-Length）时降级为
 * GET + Range: bytes=0-0，只读响应头就立刻关闭 body，不会把整个文件拉下来。
 */
object Probe {

    private const val FALLBACK_NAME = "download"
    private const val MAX_NAME_LENGTH = 120

    /** filename*=UTF-8''%E4%B8%AD.mp4 —— 带 charset 与 language 两段 */
    private val FILENAME_STAR: Regex =
        Regex("filename\\*\\s*=\\s*([^']*)'([^']*)'([^;]+)", RegexOption.IGNORE_CASE)

    /** filename="a.mp4" 或 filename=a.mp4 */
    private val FILENAME_PLAIN: Regex =
        Regex("filename\\s*=\\s*(\"([^\"]*)\"|([^;]+))", RegexOption.IGNORE_CASE)

    /** Content-Range: bytes 0-0/12345 */
    private val CONTENT_RANGE_TOTAL: Regex = Regex("/\\s*(\\d+)")

    suspend fun probe(client: OkHttpClient, url: String): ProbeResult = withContext(Dispatchers.IO) {
        val head = try {
            client.newCall(Request.Builder().url(url).head().build()).execute()
        } catch (e: Exception) {
            throw e
        }
        try {
            if (head.isSuccessful && head.header("Content-Length") != null) {
                val contentType = head.header("Content-Type")
                val name = resolveFileName(url, head.header("Content-Disposition"), contentType)
                val total = head.header("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                val acceptRanges = head.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                return@withContext ProbeResult(
                    url = url,
                    fileName = name,
                    mimeType = mimeOf(contentType),
                    totalBytes = total,
                    supportsResume = acceptRanges,
                    finalUrl = head.request.url.toString(),
                    usedGetFallback = false
                )
            }
        } finally {
            head.close()
        }

        // HEAD 不支持（405 / 501 / 403，或 200 但没给长度）：GET + Range 只读头
        val getResponse = client.newCall(
            Request.Builder()
                .url(url)
                .header("Range", "bytes=0-0")
                .header("Accept-Encoding", "identity")
                .build()
        ).execute()
        try {
            val code = getResponse.code
            val ok = code in 200..299 || code == 416
            if (!ok) throw HttpDownloader.HttpStatusException(code)
            val contentType = getResponse.header("Content-Type")
            val total = parseTotal(code, getResponse.header("Content-Length"), getResponse.header("Content-Range"))
            val acceptRanges = code == 206 || code == 416 ||
                getResponse.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
            ProbeResult(
                url = url,
                fileName = resolveFileName(url, getResponse.header("Content-Disposition"), contentType),
                mimeType = mimeOf(contentType),
                totalBytes = total,
                supportsResume = acceptRanges,
                finalUrl = getResponse.request.url.toString(),
                usedGetFallback = true
            )
        } finally {
            getResponse.close()
        }
    }

    /** Content-Type 只留主类型，去掉 charset 等参数 */
    fun mimeOf(contentType: String?): String {
        if (contentType.isNullOrBlank()) return ""
        return contentType.substringBefore(';').trim()
    }

    fun parseTotal(code: Int, contentLength: String?, contentRange: String?): Long {
        if (code == 206 || code == 416) {
            val match = CONTENT_RANGE_TOTAL.find(contentRange ?: "")
            val parsed = match?.groupValues?.getOrNull(1)?.toLongOrNull()
            if (parsed != null) return parsed
        }
        return contentLength?.trim()?.toLongOrNull() ?: -1L
    }

    /**
     * 文件名解析优先级：Content-Disposition(RFC 5987 filename*) > Content-Disposition(filename) > URL 末段。
     * 最后统一过 BatchRename.sanitize（非法字符 + 120 字符截断，保留扩展名）。
     */
    fun resolveFileName(url: String, contentDisposition: String?, contentType: String?): String {
        val mime = mimeOf(contentType)
        val fromHeader = parseContentDispositionName(contentDisposition)
        val fromUrl = fileNameFromUrl(url)
        val raw = when {
            !fromHeader.isNullOrBlank() -> fromHeader
            !fromUrl.isNullOrBlank() -> fromUrl
            else -> FALLBACK_NAME + "-" + System.currentTimeMillis()
        }
        val withExtension = FileNames.ensureExtension(stripPath(raw), mime)
        val sanitized = BatchRename.sanitize(withExtension, MAX_NAME_LENGTH)
        return if (sanitized.isBlank()) FALLBACK_NAME + FileNames.extensionFor(mime) else sanitized
    }

    fun parseContentDispositionName(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val star = FILENAME_STAR.find(value)
        if (star != null) {
            val charsetName = star.groupValues[1].ifBlank { "UTF-8" }
            val encoded = star.groupValues[3].trim().trim('"')
            val decoded = decodePercent(encoded, charsetName)
            if (decoded.isNotBlank()) return decoded
        }
        val plain = FILENAME_PLAIN.find(value) ?: return null
        val quoted = plain.groupValues[2]
        val bare = plain.groupValues[3]
        val candidate = if (quoted.isNotBlank()) quoted else decodePercent(bare.trim(), "UTF-8")
        return candidate.trim().ifBlank { null }
    }

    fun fileNameFromUrl(url: String): String? {
        val segment = runCatching { Uri.parse(url).pathSegments?.lastOrNull() }.getOrNull()
        val decoded = segment?.let { decodePercent(it, "UTF-8") }?.trim()
        return if (decoded.isNullOrBlank()) null else decoded
    }

    /** 去掉路径分隔符，防止服务端在 header 里塞 ../ 把文件写到别的目录 */
    fun stripPath(name: String): String {
        val cut = name.lastIndexOf('/')
        val cutWin = name.lastIndexOf('\\')
        val index = maxOf(cut, cutWin)
        val tail = if (index >= 0) name.substring(index + 1) else name
        return tail.trim().ifBlank { FALLBACK_NAME }
    }

    /**
     * 百分号解码。不用 java.net.URLDecoder：它会把 + 解成空格，
     * 而 Content-Disposition 里的 + 是字面字符。
     */
    fun decodePercent(raw: String, charsetName: String): String {
        if (!raw.contains('%')) return raw
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '%' && i + 2 < raw.length) {
                val value = raw.substring(i + 1, i + 3).toIntOrNull(16)
                if (value != null) {
                    out.write(value)
                    i += 3
                    continue
                }
            }
            out.write(raw.substring(i, i + 1).toByteArray(Charsets.UTF_8))
            i++
        }
        return try {
            val charset = if (charsetName.isBlank()) Charsets.UTF_8 else Charset.forName(charsetName)
            String(out.toByteArray(), charset)
        } catch (e: Exception) {
            String(out.toByteArray(), Charsets.UTF_8)
        }
    }
}
