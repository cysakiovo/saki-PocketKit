package com.saki.videocut.media

import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ExtractHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.math.BigInteger
import java.net.URI
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** master 列表里的一档清晰度 */
data class HlsVariant(val url: String, val bandwidth: Long, val height: Int, val codecs: String)

/** 播放列表概况，供解析器填时长 / 判断直播 */
data class HlsMeta(val variants: List<HlsVariant>, val durationSec: Int, val isLive: Boolean)

data class HlsResult(val file: File, val fragmentedMp4: Boolean, val segments: Int)

/**
 * m3u8 (HLS) 下载器：master 选档 -> media 列表解析 -> 分片顺序下载 -> 需要时 AES-128 解密 -> 拼成单文件。
 * 分片是 MPEG-TS 时拼出来是 .ts，由调用方用 [Muxer.remux] 转 MP4；带 EXT-X-MAP 的 fMP4 直接就是可播的 mp4。
 */
object HlsDownloader {

    private data class Segment(val url: String, val keyUrl: String?, val iv: ByteArray?, val seq: Long)

    private data class MediaPlaylist(
        val segments: List<Segment>,
        val initUrl: String?,
        val durationSec: Int,
        val isLive: Boolean
    )

    suspend fun probe(url: String, headers: Map<String, String> = emptyMap()): HlsMeta = withContext(Dispatchers.IO) {
        val text = playlist(url, headers)
        if (isMaster(text)) {
            val variants = parseMaster(text, url)
            if (variants.isEmpty()) throw ExtractException("m3u8 里没有可用的清晰度")
            val best = pick(variants, 0)
            val media = parseMedia(playlist(best.url, headers), best.url)
            HlsMeta(variants, media.durationSec, media.isLive)
        } else {
            val media = parseMedia(text, url)
            HlsMeta(emptyList(), media.durationSec, media.isLive)
        }
    }

    suspend fun download(
        url: String,
        dest: File,
        headers: Map<String, String> = emptyMap(),
        maxHeight: Int = 0,
        onProgress: (Float) -> Unit = {}
    ): HlsResult = withContext(Dispatchers.IO) {
        var text = playlist(url, headers)
        var base = url
        if (isMaster(text)) {
            val variants = parseMaster(text, url)
            if (variants.isEmpty()) throw ExtractException("m3u8 里没有可用的清晰度")
            val chosen = pick(variants, maxHeight)
            base = chosen.url
            text = playlist(base, headers)
        }
        val media = parseMedia(text, base)
        if (media.isLive) throw ExtractException("这是直播流，没有结束标记，暂时不能下载")
        if (media.segments.isEmpty()) throw ExtractException("m3u8 里没有分片")
        val total = media.segments.size
        var keyCache: Pair<String, ByteArray>? = null
        dest.parentFile?.mkdirs()
        dest.outputStream().use { out ->
            media.initUrl?.let { init ->
                currentCoroutineContext().ensureActive()
                out.write(fetch(init, headers))
            }
            media.segments.forEachIndexed { index, seg ->
                currentCoroutineContext().ensureActive()
                var data = fetch(seg.url, headers)
                if (seg.keyUrl != null) {
                    val key = keyCache?.takeIf { it.first == seg.keyUrl }?.second
                        ?: fetch(seg.keyUrl, headers).also { keyCache = seg.keyUrl to it }
                    data = decrypt(data, key, seg.iv ?: seqIv(seg.seq))
                }
                out.write(data)
                onProgress((index + 1).toFloat() / total)
            }
        }
        HlsResult(dest, media.initUrl != null, total)
    }

    private suspend fun playlist(url: String, headers: Map<String, String>): String {
        val text = ExtractHttp.getText(url, headers)
        if (!text.trimStart().startsWith("#EXTM3U")) {
            throw ExtractException("这不是 m3u8 播放列表，地址可能已失效")
        }
        return text
    }

    private fun isMaster(text: String) = text.contains("#EXT-X-STREAM-INF")

    private fun parseMaster(text: String, baseUrl: String): List<HlsVariant> {
        val out = ArrayList<HlsVariant>()
        val lines = text.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val bandwidth = attr(line, "BANDWIDTH")?.toLongOrNull() ?: 0L
                val resolution = attr(line, "RESOLUTION")
                val height = resolution?.substringAfter('x', "")?.toIntOrNull() ?: 0
                val codecs = attr(line, "CODECS").orEmpty()
                var j = i + 1
                while (j < lines.size && (lines[j].isBlank() || lines[j].trim().startsWith("#"))) j++
                if (j < lines.size) {
                    out.add(HlsVariant(resolve(baseUrl, lines[j].trim()), bandwidth, height, codecs))
                    i = j
                }
            }
            i++
        }
        return out
    }

    private fun pick(variants: List<HlsVariant>, maxHeight: Int): HlsVariant {
        val pool = if (maxHeight > 0) variants.filter { it.height in 1..maxHeight } else variants
        val list = pool.ifEmpty { variants }
        return list.maxByOrNull { if (it.bandwidth > 0) it.bandwidth else it.height.toLong() } ?: variants.first()
    }

    private fun parseMedia(text: String, baseUrl: String): MediaPlaylist {
        val segments = ArrayList<Segment>()
        var initUrl: String? = null
        var keyUrl: String? = null
        var keyIv: ByteArray? = null
        var seq = 0L
        var duration = 0.0
        var isLive = true
        val lines = text.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE") ->
                    seq = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                line.startsWith("#EXT-X-MAP") -> {
                    val uri = attr(line, "URI")
                    if (uri != null) initUrl = resolve(baseUrl, uri)
                }
                line.startsWith("#EXT-X-KEY") -> {
                    val method = attr(line, "METHOD").orEmpty()
                    if (method.equals("NONE", true)) {
                        keyUrl = null
                        keyIv = null
                    } else if (method.equals("AES-128", true)) {
                        keyUrl = attr(line, "URI")?.let { resolve(baseUrl, it) }
                        keyIv = attr(line, "IV")?.let { hexIv(it) }
                    } else {
                        throw ExtractException("这个流用了 " + method + " 加密，暂时解不开")
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE") ->
                    throw ExtractException("分片用了 EXT-X-BYTERANGE，暂时不支持")
                line.startsWith("#EXTINF") ->
                    duration += line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0
                line == "#EXT-X-ENDLIST" -> isLive = false
                line.isNotEmpty() && !line.startsWith("#") -> {
                    segments.add(Segment(resolve(baseUrl, line), keyUrl, keyIv, seq))
                    seq++
                }
            }
            i++
        }
        return MediaPlaylist(segments, initUrl, duration.toInt(), isLive)
    }

    private fun attr(line: String, name: String): String? {
        val idx = line.indexOf(name + "=")
        if (idx < 0) return null
        val v = line.substring(idx + name.length + 1)
        if (v.startsWith("\"")) {
            val end = v.indexOf('"', 1)
            return if (end > 0) v.substring(1, end) else null
        }
        return v.substringBefore(',').trim()
    }

    private fun resolve(baseUrl: String, ref: String): String = try {
        URI(baseUrl).resolve(ref).toString()
    } catch (e: Exception) {
        ref
    }

    private fun hexIv(text: String): ByteArray? {
        val hex = text.trim().removePrefix("0x").removePrefix("0X")
        if (hex.isEmpty()) return null
        return try {
            pad16(BigInteger(hex, 16).toByteArray())
        } catch (e: Exception) {
            null
        }
    }

    private fun seqIv(seq: Long): ByteArray = pad16(BigInteger.valueOf(seq).toByteArray())

    private fun pad16(src: ByteArray): ByteArray {
        if (src.size == 16) return src
        val out = ByteArray(16)
        if (src.size > 16) {
            System.arraycopy(src, src.size - 16, out, 0, 16)
        } else {
            System.arraycopy(src, 0, out, 16 - src.size, src.size)
        }
        return out
    }

    private fun decrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private suspend fun fetch(url: String, headers: Map<String, String>): ByteArray {
        var last: Exception? = null
        repeat(3) { attempt ->
            currentCoroutineContext().ensureActive()
            try {
                val req = Request.Builder().url(url).apply {
                    headers.forEach { (k, v) -> header(k, v) }
                }.build()
                ExtractHttp.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw ExtractException("分片下载失败（HTTP " + resp.code + "）")
                    return resp.body?.bytes() ?: throw ExtractException("分片是空的")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
                if (attempt < 2) kotlinx.coroutines.delay(600L * (attempt + 1))
            }
        }
        throw ExtractException("分片下载失败：" + (last?.message ?: "未知错误"))
    }
}
