package com.saki.videocut.imagetext

import android.content.Context
import com.saki.videocut.data.MediaStoreSaver
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.model.ImageTextPost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * 图文图片下载与保存到相册。
 *
 * 与直播封面加载同一套思路：只带 [SAFE_HEADERS] 里的展示头（Referer/UA），
 * 依次尝试 https（带 Referer）→ https（不带 Referer）→ http；绝不携带 Cookie/Authorization。
 * 下载到应用 cache 临时文件，校验图片魔数后交给 [MediaStoreSaver] 写入系统相册；
 * 单张上限 25MB，失败返回 false，不抛异常给 UI。
 */
object ImageTextSaver {

    private const val MAX_IMAGE_BYTES = 25L * 1024 * 1024
    private const val TEMP_DIR = "imgtext"
    private val SAFE_HEADERS = setOf("user-agent", "referer", "accept", "accept-language", "origin")

    /** 保存指定下标的一张图片；成功返回 true。权限由 UI 在旧系统上先行申请。 */
    suspend fun saveOne(context: Context, post: ImageTextPost, index: Int): Boolean =
        withContext(Dispatchers.IO) {
            val image = post.images.getOrNull(index) ?: return@withContext false
            val file = tryDownload(context, post, image.url, index) ?: return@withContext false
            try {
                runCatching { MediaStoreSaver.save(context.applicationContext, file) != null }
                    .getOrDefault(false)
            } finally {
                runCatching { file.delete() }
            }
        }

    /** 只保留展示图片安全的请求头；任何凭据/控制字符都丢弃。 */
    internal fun safeHeaders(raw: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((key, value) in raw) {
            val name = key.trim()
            if (name.isEmpty() || name.length > 64) continue
            if (name.lowercase() !in SAFE_HEADERS) continue
            if (value.length > 1024 || value.any { it.code < 0x20 || it.code > 0x7e }) continue
            out[name] = value.trim()
        }
        if (out.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            out["User-Agent"] = ExtractHttp.BROWSER_UA
        }
        if (out.keys.none { it.equals("Accept", ignoreCase = true) }) {
            out["Accept"] = "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"
        }
        return out
    }

    /**
     * 图片候选：https 带 Referer → https 不带 Referer → http 带 Referer → http 不带 Referer。
     * 返回 URL 与应发送的安全请求头（始终不含 Cookie/Authorization）。
     */
    internal fun candidates(url: String, rawHeaders: Map<String, String>): List<Pair<String, Map<String, String>>> {
        val raw = url.trim()
        if (raw.isEmpty() || raw.length > 8192) return emptyList()
        if (raw.any { it.code < 0x20 || it.code > 0x7e }) return emptyList()
        val bases = LinkedHashSet<String>()
        val withScheme = when {
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("https://", ignoreCase = true) -> raw
            raw.startsWith("http://", ignoreCase = true) -> raw
            else -> return emptyList()
        }
        val lower = withScheme.lowercase()
        if (lower.startsWith("https://")) {
            bases.add(withScheme)
            bases.add("http://" + withScheme.substring("https://".length))
        } else if (lower.startsWith("http://")) {
            bases.add("https://" + withScheme.substring("http://".length))
            bases.add(withScheme)
        }
        val headers = safeHeaders(rawHeaders)
        val noRef = headers.filterKeys { !it.equals("Referer", ignoreCase = true) }
            .ifEmpty { headers + ("User-Agent" to ExtractHttp.BROWSER_UA) }
        val out = LinkedHashSet<Pair<String, Map<String, String>>>()
        for (base in bases) {
            out.add(base to headers)
            if (noRef != headers) out.add(base to noRef)
        }
        return out.toList()
    }

    private fun tryDownload(context: Context, post: ImageTextPost, url: String, index: Int): File? {
        val dir = File(context.cacheDir, TEMP_DIR).apply { mkdirs() }
        val stamp = System.currentTimeMillis()
        val safePlatform = post.platform.id.filter { it.isLetterOrDigit() || it == '_' }.ifBlank { "web" }
        for ((candidate, headers) in candidates(url, post.headers)) {
            val tmp = File(dir, "tmp_${stamp}_$index.bin")
            try {
                val request = Request.Builder()
                    .url(candidate)
                    .apply { headers.forEach { (k, v) -> header(k, v) } }
                    .get()
                    .build()
                ExtractHttp.client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val body = response.body ?: return@use
                    if (body.contentLength() > MAX_IMAGE_BYTES) return@use
                    var total = 0L
                    tmp.outputStream().use { out ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                total += n
                                if (total > MAX_IMAGE_BYTES) throw IOException("image too large")
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                }
                val ext = imageExtension(tmp)
                if (ext == null) {
                    tmp.delete()
                    continue
                }
                val finalFile = File(dir, "saki_${safePlatform}_${stamp}_${index + 1}.$ext")
                if (tmp.renameTo(finalFile)) return finalFile
                if (tmp.copyTo(finalFile, overwrite = true).length() > 0) {
                    tmp.delete()
                    return finalFile
                }
                tmp.delete()
            } catch (_: IOException) {
                tmp.delete()
            } catch (_: Throwable) {
                tmp.delete()
            }
        }
        return null
    }

    /** 按文件头魔数识别 JPEG / PNG / GIF / WebP / BMP；无法识别返回 null。 */
    internal fun imageExtension(file: File): String? {
        val head = ByteArray(12)
        val n = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(-1)
        if (n < 4) return null
        fun at(i: Int): Int = if (i < n) head[i].toInt() and 0xff else -1
        return when {
            at(0) == 0xff && at(1) == 0xd8 && at(2) == 0xff -> "jpg"
            at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4e && at(3) == 0x47 -> "png"
            at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46 -> "gif"
            at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 &&
                at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50 -> "webp"
            at(0) == 0x42 && at(1) == 0x4d -> "bmp"
            else -> null
        }
    }
}
